package com.mja.reyamf.common

import android.content.Context
import android.content.res.Resources
import android.util.Log
import java.lang.reflect.Method

/**
 * Seam between the shared module code and whichever hook framework was compiled in.
 *
 * The legacy Xposed API hands modules static helpers (XposedBridge, AndroidAppHelper, EzXHelper's
 * module resources) while the modern libxposed API only hands out the module object. Each entry
 * point installs these callbacks once it is loaded, so code outside the hook packages does not
 * need to know which framework is running.
 */
object HookPlatform {
    /** What a before-hook wants done with the call it intercepted. */
    sealed interface HookResult {
        /** Replace the method's result and skip its body. */
        data class Replace(val value: Any?) : HookResult

        /** Let the call proceed untouched. */
        data object Continue : HookResult
    }

    /**
     * One hook framework's before-hook registration.
     *
     * Shared system_server code needs a handful of hooks, but XposedBridge is only linked into
     * the legacy flavour and libxposed only into the vector one. Each entry point installs its own
     * implementation here; the hook target and the decision stay shared.
     */
    interface BeforeHooker {
        fun hookBefore(method: Method, block: (thisObject: Any?, args: Array<Any?>) -> HookResult)
    }

    @Volatile
    var beforeHooker: BeforeHooker? = null

    @Volatile
    var logSink: ((Int, String, String, Throwable?) -> Unit)? = null

    @Volatile
    var moduleAssetPathAdder: ((Resources) -> Unit)? = null

    @Volatile
    var applicationProvider: (() -> Context?)? = null

    fun log(priority: Int, tag: String, message: String, t: Throwable? = null) {
        val sink = logSink
        if (sink != null && runCatching { sink(priority, tag, message, t) }.isSuccess) return
        runCatching {
            Log.println(priority, tag, message)
            if (t != null) Log.println(Log.ERROR, tag, Log.getStackTraceString(t))
        }
    }

    fun addModuleAssetPath(resources: Resources) {
        runCatching { moduleAssetPathAdder?.invoke(resources) }
    }

    fun currentApplication(): Context? =
        runCatching { applicationProvider?.invoke() }.getOrNull()
}
