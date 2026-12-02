package com.mja.reyamf.xposed.hook

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.IPackageManagerHidden
import android.content.pm.PackageManager
import android.content.pm.PackageManagerHidden
import android.os.Binder
import android.os.UserHandle
import com.mja.reyamf.common.HookPlatform
import com.mja.reyamf.common.reflect.argTypes
import com.mja.reyamf.common.reflect.args
import com.mja.reyamf.common.reflect.getObject
import com.mja.reyamf.common.reflect.getObjectAs
import com.mja.reyamf.common.reflect.invokeMethod
import com.mja.reyamf.common.reflect.newInstance
import com.mja.reyamf.common.runMain
import com.mja.reyamf.xposed.services.YAMFManager
import com.mja.reyamf.xposed.utils.Instances
import com.mja.reyamf.xposed.utils.getActivityInfoCompat
import com.mja.reyamf.xposed.utils.log

/**
 * Intercepts activity launches BEFORE they execute and redirects them to an active
 * reYAMF freeform window if — and ONLY if — the target package is already running on one
 * of reYAMF's virtual displays.
 *
 * Strategy: hookBefore ActivityStarter.execute():
 *   • Inspects mRequest BEFORE execution (note: afterHookedMethod cannot be used reliably
 *     because ActivityStarter.finally { onExecutionComplete() } resets mRequest to nulls).
 *   • When the target package matches an active reYAMF virtual display and isn't already
 *     targeting that display, ABORTS/KILLS the original launch (`START_ABORTED`)
 *     and relaunches the cloned Intent directly targeting `launchDisplayId = targetDisplayId`.
 *   • Uses a ThreadLocal [relaunching] flag so our synchronous relaunch passes through untouched.
 *
 * The hook registration itself belongs to the flavour: [install] takes the before-hook
 * implementation the entry point installed in [HookPlatform].
 */
object ActivityStarterHook {
    private const val TAG = "reYAMF_IntentRedirect"

    /**
     * ActivityManager.START_ABORTED (positive 102 in AOSP, fallback 102).
     * Returning a non-negative START_* code aborts the ActivityStarter without causing
     * Instrumentation.checkStartActivityResult() in the caller to throw an exception.
     */
    private val startAbortedCode: Int by lazy {
        runCatching {
            ActivityManager::class.java.getField("START_ABORTED").getInt(null)
        }.getOrElse {
            102
        }
    }

    /**
     * Set while we synchronously re-launch an intercepted intent from systemContext,
     * so the relaunched call passes straight through this hook untouched.
     */
    private val relaunching = ThreadLocal<Boolean>()

    fun install(hooker: HookPlatform.BeforeHooker, classLoader: ClassLoader) {
        log(TAG, "Installing ActivityStarterHook (START_ABORTED=$startAbortedCode)")

        // Preferred: ActivityStarter.execute() — covers every launch path
        val installedStarter = runCatching {
            val starterClass = Class.forName(
                "com.android.server.wm.ActivityStarter", false, classLoader
            )
            val executeMethod = starterClass.declaredMethods.firstOrNull { m ->
                m.name == "execute" && m.parameterTypes.isEmpty()
            }
            if (executeMethod != null) {
                executeMethod.isAccessible = true
                hooker.hookBefore(executeMethod) { thisObject, _ ->
                    runCatching { onExecuteBefore(thisObject) }.getOrElse {
                        log(TAG, "hook error in onExecuteBefore: ${it.message}", it)
                        HookPlatform.HookResult.Continue
                    }
                }
                log(TAG, "Hooked ActivityStarter.execute() [before]")
                true
            } else {
                log(TAG, "ActivityStarter.execute() not found, will try fallback")
                false
            }
        }.getOrDefault(false)

        if (installedStarter) return

        // Fallback: hook startActivityAsUser on ATMS
        runCatching {
            val atmsClass = Class.forName(
                "com.android.server.wm.ActivityTaskManagerService", false, classLoader
            )
            val method = atmsClass.declaredMethods.firstOrNull { m ->
                m.name == "startActivityAsUser" &&
                        m.parameterTypes.any { it == Intent::class.java }
            }
            if (method != null) {
                method.isAccessible = true
                hooker.hookBefore(method) { _, args ->
                    runCatching { onStartActivityAsUserBefore(args) }.getOrElse {
                        log(TAG, "fallback hook error: ${it.message}", it)
                        HookPlatform.HookResult.Continue
                    }
                }
                log(TAG, "Hooked ATMS.startActivityAsUser() [before, fallback]")
            } else {
                log(TAG, "No suitable ATMS.startActivityAsUser overload found")
            }
        }.onFailure {
            log(TAG, "Failed to install fallback hook", it)
        }
    }

    // -------------------------------------------------------------------------
    // Before-hook for ActivityStarter.execute()
    // -------------------------------------------------------------------------

    private fun onExecuteBefore(starter: Any?): HookPlatform.HookResult {
        if (!YAMFManager.isReady) return HookPlatform.HookResult.Continue
        starter ?: return HookPlatform.HookResult.Continue

        val request = runCatching { starter.getObject("mRequest") }.getOrNull()
            ?: return HookPlatform.HookResult.Continue

        val intent = runCatching {
            request.getObject("intent") as? Intent
        }.getOrNull() ?: return HookPlatform.HookResult.Continue

        val callingPackage = runCatching {
            request.getObject("callingPackage") as? String
        }.getOrNull()

        val userId = runCatching {
            request.getObjectAs<Int>("userId")
        }.getOrDefault(0)

        val requestActivityInfo = runCatching {
            request.getObject("activityInfo") as? ActivityInfo
        }.getOrNull()

        val safeOptions = runCatching {
            request.getObject("activityOptions")
        }.getOrNull()

        val existingLaunchDisplayId = extractLaunchDisplayId(safeOptions)

        return handleLaunch(
            intent = intent,
            callingPackage = callingPackage,
            userId = userId,
            requestActivityInfo = requestActivityInfo,
            existingLaunchDisplayId = existingLaunchDisplayId,
            sourceTag = "execute"
        )
    }

    // -------------------------------------------------------------------------
    // Before-hook for ATMS.startActivityAsUser() fallback
    // -------------------------------------------------------------------------

    private fun onStartActivityAsUserBefore(args: Array<Any?>): HookPlatform.HookResult {
        if (!YAMFManager.isReady) return HookPlatform.HookResult.Continue
        val intent = args.firstOrNull { it is Intent } as? Intent
            ?: return HookPlatform.HookResult.Continue
        val callingPackage = args.getOrNull(1) as? String
        return handleLaunch(
            intent = intent,
            callingPackage = callingPackage,
            userId = 0,
            requestActivityInfo = null,
            existingLaunchDisplayId = null,
            sourceTag = "atms"
        )
    }

    // -------------------------------------------------------------------------
    // Core decision, kill, and relaunch logic
    // -------------------------------------------------------------------------

    private fun handleLaunch(
        intent: Intent,
        callingPackage: String?,
        userId: Int,
        requestActivityInfo: ActivityInfo?,
        existingLaunchDisplayId: Int?,
        sourceTag: String
    ): HookPlatform.HookResult {
        val activeSessions = YAMFManager.hasActiveSessions()

        if (relaunching.get() == true) {
            if (activeSessions) {
                log(TAG, "[$sourceTag] RELAUNCH pass-through: intent=$intent launchDisplayId=$existingLaunchDisplayId")
            }
            return HookPlatform.HookResult.Continue
        }

        if (!activeSessions) return HookPlatform.HookResult.Continue

        val (resolvedInfo, targetPackage, pkgSource) = resolveTarget(intent, userId, requestActivityInfo)

        log(
            TAG,
            "[$sourceTag] caller=$callingPackage uid=${Binder.getCallingUid()} userId=$userId " +
                "targetPkg=$targetPackage($pkgSource) cmp=${intent.component} act=${intent.action} " +
                "flags=0x${Integer.toHexString(intent.flags)} reqDisplayId=$existingLaunchDisplayId " +
                "enabled=${YAMFManager.config.redirectIntentToFreeform} ${YAMFManager.debugActiveDisplays()}"
        )

        if (!YAMFManager.config.redirectIntentToFreeform) {
            log(TAG, "Skip: redirectIntentToFreeform is disabled")
            return HookPlatform.HookResult.Continue
        }

        if (targetPackage == null) {
            log(TAG, "Skip: targetPackage resolved to null for intent=$intent")
            return HookPlatform.HookResult.Continue
        }

        if (targetPackage == "com.mja.reyamf") {
            return HookPlatform.HookResult.Continue
        }

        val targetDisplayId = YAMFManager.findDisplayIdForPackage(targetPackage)
        if (targetDisplayId == null) {
            log(TAG, "No match: $targetPackage is not active in any reYAMF window")
            return HookPlatform.HookResult.Continue
        }

        if (existingLaunchDisplayId == targetDisplayId) {
            log(TAG, "Skip: $targetPackage is already targeting display $targetDisplayId")
            return HookPlatform.HookResult.Continue
        }

        // Kill the original launch on display 0 / caller stack
        log(
            TAG,
            "KILLED original intent ($sourceTag) for $targetPackage with START_ABORTED=$startAbortedCode; " +
                "relaunching to display=$targetDisplayId (launchMode=${resolvedInfo?.launchMode})"
        )

        val relaunchIntent = Intent(intent).apply {
            removeFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // For standard launchMode activities (when not singleTask/singleTop/singleInstance),
            // FLAG_ACTIVITY_NEW_TASK alone on an existing task can trigger START_TASK_TO_FRONT and
            // drop the new share intent instead of delivering it. Adding MULTIPLE_TASK ensures a
            // fresh ShareActivity instance is created on targetDisplayId if needed.
            if (resolvedInfo != null && resolvedInfo.launchMode == ActivityInfo.LAUNCH_MULTIPLE) {
                addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            }
        }

        val options = ActivityOptions.makeBasic().apply {
            launchDisplayId = targetDisplayId
            runCatching {
                invokeMethod("setCallerDisplayId", args(targetDisplayId), argTypes(Integer.TYPE))
            }
        }

        val userHandle = runCatching {
            UserHandle::class.java.newInstance(args(userId), argTypes(Integer.TYPE))
        }.getOrNull()

        relaunching.set(true)
        val token = Binder.clearCallingIdentity()
        try {
            log(
                TAG,
                "Relaunching via systemContext.startActivityAsUser: intent=$relaunchIntent " +
                    "flags=0x${Integer.toHexString(relaunchIntent.flags)} display=$targetDisplayId user=$userId"
            )
            Instances.systemContext.invokeMethod(
                "startActivityAsUser",
                args(relaunchIntent, options.toBundle(), userHandle),
                argTypes(Intent::class.java, android.os.Bundle::class.java, UserHandle::class.java)
            )
            log(TAG, "Relaunch startActivityAsUser succeeded for $targetPackage on display $targetDisplayId")
            runMain {
                YAMFManager.moveToTop(targetDisplayId)
            }
        } catch (t: Throwable) {
            log(TAG, "Relaunch FAILED for $targetPackage on display $targetDisplayId: ${t.message}", t)
        } finally {
            Binder.restoreCallingIdentity(token)
            relaunching.set(false)
        }

        return HookPlatform.HookResult.Replace(startAbortedCode)
    }

    private fun resolveTarget(
        intent: Intent,
        userId: Int,
        requestActivityInfo: ActivityInfo?
    ): Triple<ActivityInfo?, String?, String> {
        if (requestActivityInfo != null) {
            return Triple(requestActivityInfo, requestActivityInfo.packageName, "request.activityInfo")
        }

        val token = Binder.clearCallingIdentity()
        try {
            val component = intent.component
            if (component != null) {
                val info = runCatching {
                    (Instances.iPackageManager as IPackageManagerHidden)
                        .getActivityInfoCompat(component, 0, userId)
                }.getOrNull()
                return Triple(info, component.packageName, "intent.component")
            }

            val explicitPkg = intent.`package`
            if (explicitPkg != null) {
                val info = runCatching {
                    (Instances.packageManager as PackageManagerHidden)
                        .queryIntentActivitiesAsUser(intent, PackageManager.MATCH_DEFAULT_ONLY, userId)
                        .firstOrNull()?.activityInfo
                }.getOrNull()
                return Triple(info, info?.packageName ?: explicitPkg, "intent.package")
            }

            val resolved = runCatching {
                (Instances.packageManager as PackageManagerHidden)
                    .queryIntentActivitiesAsUser(intent, PackageManager.MATCH_DEFAULT_ONLY, userId)
                    .firstOrNull()?.activityInfo
            }.getOrNull()

            return Triple(resolved, resolved?.packageName, "pm.query")
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun extractLaunchDisplayId(safeOptions: Any?): Int? {
        if (safeOptions == null) return null
        return runCatching {
            val orig = safeOptions.getObject("mOriginalOptions") as? ActivityOptions
            if (orig != null) return@runCatching orig.launchDisplayId
            val caller = safeOptions.getObject("mCallerOptions") as? ActivityOptions
            caller?.launchDisplayId
        }.getOrNull()
    }
}
