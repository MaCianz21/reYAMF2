package com.mja.reyamf.manager.sidebar

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.Surface
import android.view.ViewConfiguration
import android.view.WindowManager
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.app.NotificationCompat
import androidx.core.graphics.toColorInt
import com.juanarton.batterysense.batterymonitorservice.ServiceState
import com.juanarton.batterysense.batterymonitorservice.setServiceState
import com.mja.reyamf.R
import com.mja.reyamf.common.OneShotGuard
import com.mja.reyamf.common.gson
import com.mja.reyamf.databinding.SidebarLayoutBinding
import com.mja.reyamf.manager.services.YAMFManagerProxy
import com.mja.reyamf.manager.sidebar.SidebarMenuService.Companion.SERVICE_NOTIFICATION_ID
import com.mja.reyamf.manager.sidebar.SidebarMenuService.Companion.SERVICE_NOTIF_CHANNEL_ID
import com.mja.reyamf.xposed.utils.dpToPx
import com.mja.reyamf.xposed.utils.vibratePhone
import kotlin.math.hypot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.mja.reyamf.common.model.Config as YAMFConfig

/** How far the pill has to be swiped away from its edge to open the menu. */
private const val OPEN_SWIPE_DP = 48

class SidebarService : Service() {

    lateinit var config: YAMFConfig
    private lateinit var binding: SidebarLayoutBinding
    private lateinit var params : WindowManager.LayoutParams
    private lateinit var windowManager: WindowManager
    private var isServiceRunning = false
    private val teardown = OneShotGuard()

    private var initialX: Int = 0
    private var initialY: Int = 0
    private var initialTouchX: Float = 0.toFloat()
    private var initialTouchY: Float = 0.toFloat()
    private var job: Job? = null
    private var movable = false
    private val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop }

    var userId = 0
    private var orientation = 0
    private var isShown = false

    private var colorString = "#FFFFFF"

    override fun onBind(intent: Intent): IBinder? {
        return null
    }

    override fun onCreate() {
        super.onCreate()

        if (!isServiceRunning) {
            isServiceRunning = true
            // The app, the boot receiver and the menu all reach the service here, so the setting
            // is enforced here too: with it off, nothing used to check and the window came back
            // every time anything started the service.
            if (!isSidebarEnabled()) {
                isServiceRunning = false
                setServiceState(this, ServiceState.STOPPED)
                stopSelf()
                return
            }
            runCatching { initSidebar() }.onFailure {
                Log.e("reYAMF", "Failed to start the sidebar", it)
                isServiceRunning = false
                setServiceState(this, ServiceState.STOPPED)
                stopSelf()
            }
        }
    }

    /** The sidebar is turned on and off from the app's settings screen. */
    private fun isSidebarEnabled(): Boolean = runCatching {
        gson.fromJson(YAMFManagerProxy.configJson, YAMFConfig::class.java)?.enableSidebar ?: true
    }.getOrDefault(true)

    private fun initSidebar() {
        val themedContext = ContextThemeWrapper(this, R.style.Theme_Reyamf)
        val inflater = LayoutInflater.from(themedContext)
        binding = SidebarLayoutBinding.inflate(inflater)

        config = runCatching { gson.fromJson(YAMFManagerProxy.configJson, YAMFConfig::class.java) }
            .getOrNull() ?: YAMFConfig()

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )

        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS

        params.gravity = Gravity.NO_GRAVITY

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        windowManager.addView(binding.root, params)

        val displayManager = getSystemService(DISPLAY_SERVICE) as DisplayManager
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
        val rotation = display?.rotation ?: Surface.ROTATION_0
        params.y = when (rotation) {
            Surface.ROTATION_0, Surface.ROTATION_180 -> {
                orientation = 0
                config.portraitY
            }
            Surface.ROTATION_90, Surface.ROTATION_270 -> {
                orientation = 1
                config.landscapeY
            }
            else -> 0
        }

        colorString = if (config.sidebarTransparency == 100) {
            "#AAAAAA"
        } else {
            val alpha = (config.sidebarTransparency * 255 / 100)
            val alphaHex = String.format("%02X", alpha)
            "#${alphaHex}AAAAAA"
        }

        handleSidebar()

        setServiceState(this, ServiceState.STARTED)
//        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
//            // Android 14 / API 34 ke atas, wajib serviceType
//            startForeground(
//                SERVICE_NOTIFICATION_ID,
//                createNotification(),
//                ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
//            )
//        } else {
//            // Android 13 ke bawah, cukup notification saja
//            startForeground(
//                SERVICE_NOTIFICATION_ID,
//                createNotification()
//            )
//        }
    }

    private fun handleSidebar() {
        binding.clickMask.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    storeTouchs(event)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    moveSidebar(event)
                    true
                }

                MotionEvent.ACTION_UP -> {
                    openApp(event)
                    v.performClick()
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    // The gesture ended without a lift; the position it reached still stands.
                    if (movable) {
                        movable = false
                        persistPosition()
                    }
                    true
                }

                else -> false
            }
        }

        binding.rootSidebar.post {
            binding.cvSideBar.setCardBackgroundColor(colorString.toColorInt())
            if (config.sidebarPosition) {
                binding.rootSidebar.scaleX = -1f
            } else {
                binding.rootSidebar.scaleX = 1f
            }
        }

        binding.root.addOnLayoutChangeListener {  _, _, _, _, _, _, _, _, _ ->
            var newOrientation = 0
            val displayManager = getSystemService(DISPLAY_SERVICE) as DisplayManager
            val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
            val rotation = display?.rotation ?: Surface.ROTATION_0

            when (rotation) {
                Surface.ROTATION_0, Surface.ROTATION_180 -> {
                    params.y = config.portraitY
                    params.x = sidebarX()
                    updatePosition()
                    newOrientation = 0
                }
                Surface.ROTATION_90, Surface.ROTATION_270 -> {
                    params.y = config.landscapeY
                    params.x = sidebarX()
                    updatePosition()
                    newOrientation = 1
                }
            }


            if (orientation != newOrientation) {
                orientation = newOrientation
            }
        }
    }

    private fun openApp(event: MotionEvent): Boolean {
        job?.cancel()
        val dragged = movable
        movable = false
        if (dragged) persistPosition()

        val dx = event.rawX - initialTouchX
        val dy = event.rawY - initialTouchY
        // A tap is judged by how far the finger travelled: comparing the lift's position with the
        // press's only matched when the finger had not moved a single pixel, so a tap almost never
        // opened the menu. A short swipe away from the docked edge opens it as well, so the pill
        // does not have to be hit precisely.
        val tapped = hypot(dx, dy) < touchSlop
        // Away from the docked edge: rightwards on the left, leftwards on the right.
        val awayFromEdge = if (config.sidebarPosition) -dx else dx
        val swiped = awayFromEdge > OPEN_SWIPE_DP.dpToPx()
        if (tapped || swiped) {
            vibratePhone(this)
            // Android 12+ can refuse a background service start. Only collapse the sidebar
            // once the menu actually started, so a refusal leaves the user a working sidebar.
            val menuStarted = runCatching {
                startService(Intent(this, SidebarMenuService::class.java))
                true
            }.onFailure {
                Log.e("reYAMF", "cannot open the sidebar menu service", it)
            }.getOrDefault(false)

            if (menuStarted) {
                stopService()
                isShown = false
            }
        }

        return true
    }

    private fun moveSidebar(event: MotionEvent): Boolean {
        params.y = initialY + (event.rawY - initialTouchY).toInt()

        if (movable) {
            updatePosition()

            val displayManager = getSystemService(DISPLAY_SERVICE) as DisplayManager
            val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)

            display?.let {
                when (it.rotation) {
                    Surface.ROTATION_0, Surface.ROTATION_180 -> {
                        config.portraitY = params.y
                    }
                    Surface.ROTATION_90, Surface.ROTATION_270 -> {
                        config.landscapeY = params.y
                    }
                }
            }
        }
        return true
    }

    /**
     * Writes the dragged position once, when the gesture ends.
     *
     * Persisting it per ACTION_MOVE meant a binder call, a JSON serialisation and a write to
     * /data/system/reYAMF.json for every frame of the drag, for a position only the end of the
     * drag can settle.
     */
    private fun persistPosition() {
        YAMFManagerProxy.updateConfig(gson.toJson(config))
    }


    private fun storeTouchs(event: MotionEvent): Boolean {
        startCounter()
        initialX = params.x
        initialY = params.y
        initialTouchX = (event.rawX)
        initialTouchY = (event.rawY)
        return true
    }

    private fun startCounter() {
        job?.cancel()
        job = CoroutineScope(Dispatchers.IO).launch {
            delay(200)
            movable = true
            vibratePhone(this@SidebarService)
        }
    }

    private fun createNotification(): Notification {
        val channelId = SERVICE_NOTIF_CHANNEL_ID
        val channel = NotificationChannel(
            channelId,
            "reYAMF Sidebar Service",
            NotificationManager.IMPORTANCE_LOW
        )
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(channel)

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Sidebar Service Running")
            .setContentText("reYAMF Sidebar Service")
            .build()
    }

    private fun updatePosition() {
        if (!::windowManager.isInitialized || !::binding.isInitialized) return
        runCatching { windowManager.updateViewLayout(binding.root, params) }
            .onFailure { Log.d("reYAMF", "the sidebar window is gone", it) }
    }

    /**
     * Screen x that docks the pill against the edge it belongs to.
     *
     * It used to be placed at +/-100000, which put the window entirely off screen: the pill
     * could be neither seen nor touched, so the collapsed sidebar was unreachable.
     */
    private fun sidebarX(): Int {
        if (!::binding.isInitialized) return 0
        val screen = resources.displayMetrics.widthPixels
        return if (config.sidebarPosition) (screen - binding.root.width).coerceAtLeast(0) else 0
    }

    private fun detachWindow() {
        teardown.runOnce {
            if (!::windowManager.isInitialized || !::binding.isInitialized) return@runOnce
            runCatching { windowManager.removeView(binding.root) }
                .onFailure { Log.d("reYAMF", "the sidebar window is already detached", it) }
        }
    }

    private fun stopService() {
        job?.cancel()
        job = null
        detachWindow()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            .onFailure { Log.d("reYAMF", "the sidebar is not in the foreground", it) }
        setServiceState(this, ServiceState.STOPPED)
        stopSelf()
    }

    override fun onDestroy() {
        job?.cancel()
        job = null
        detachWindow()
        isServiceRunning = false
        setServiceState(this, ServiceState.STOPPED)
        super.onDestroy()
    }
}