package com.mja.reyamf.manager.window

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Context.DISPLAY_SERVICE
import android.content.Context.WINDOW_SERVICE
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.graphics.drawable.BitmapDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.PathInterpolator
import androidx.appcompat.view.ContextThemeWrapper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.dynamicanimation.animation.FlingAnimation
import androidx.dynamicanimation.animation.flingAnimationOf
import com.mja.reyamf.R
import com.mja.reyamf.common.gson
import com.mja.reyamf.common.model.Config
import com.mja.reyamf.manager.services.YAMFManagerProxy
import com.mja.reyamf.manager.sidebar.SidebarService
import com.mja.reyamf.manager.ui.theme.ReyamfTheme
import com.mja.reyamf.manager.ui.window.AppWindowScreen
import com.mja.reyamf.manager.utils.OverlayLifecycleOwner
import com.mja.reyamf.manager.utils.TipUtil
import com.mja.reyamf.xposed.utils.dpToPx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sqrt

@SuppressLint("ClickableViewAccessibility")
class AppWindow(
    val context: Context,
    val displayId: Int,
    val configBundle: Bundle,
    private val onDestroyCallback: (Int) -> Unit
) : TextureView.SurfaceTextureListener, SurfaceHolder.Callback {

    companion object {
        const val TAG = "reYAMF_AppWindow"
        const val ACTION_RESET_ALL_WINDOW = "com.mja.reyamf.ui.window.action.ACTION_RESET_ALL_WINDOW"

        /** How long the window takes to step out of, and back into, the keyboard's way. */
        private const val IME_MOVE_DURATION_MS = 180L
    }

    private val themedContext = ContextThemeWrapper(context, R.style.Theme_Reyamf)
    private val windowManager = context.getSystemService(WINDOW_SERVICE) as WindowManager
    val config: Config = configBundle.getString("configJson")?.let {
        runCatching { gson.fromJson(it, Config::class.java) }.getOrNull()
    } ?: runCatching {
        gson.fromJson(YAMFManagerProxy.getConfigJson(), Config::class.java)
    }.getOrNull() ?: Config()

    lateinit var surfaceView: View
    private lateinit var composeView: ComposeView
    private lateinit var leftBackGesture: View
    private lateinit var rightBackGesture: View

    private val surfaceOnTouchListener = SurfaceOnTouchListener()
    private val surfaceOnGenericMotionListener = SurfaceOnGenericMotionListener()

    private var isMini by mutableStateOf(false)
    private var isCollapsed by mutableStateOf(false)
    private var isSuperShown by mutableStateOf(false)
    private var isClosing by mutableStateOf(false)
    private var taskIcon by mutableStateOf<Bitmap?>(null)
    private var windowWidthDp by mutableStateOf(config.defaultWindowWidth.dp)
    private var windowHeightDp by mutableStateOf(config.defaultWindowHeight.dp)
    private var previewWidthDp by mutableStateOf(config.defaultWindowWidth.dp)
    private var previewHeightDp by mutableStateOf(config.defaultWindowHeight.dp)
    private var isResizingLayout = false
    private var orientation by mutableIntStateOf(0)

    private var halfWidth = 0
    private var halfHeight = 0
    private var newDpi = calculateDpi(
        config.defaultWindowWidth, config.defaultWindowHeight,
        calculateScreenInches(config.defaultWindowWidth, config.defaultWindowHeight)
    ) - config.reduceDPI
    private var originalWidthPx: Int = 0
    private var originalHeightPx: Int = 0
    private var isResize: Boolean = true
    private var params = WindowManager.LayoutParams()
    private var paramsBg = WindowManager.LayoutParams()
    private var superClickJob: Job? = null
    private var lastClickTime = 0L
    private val DOUBLE_CLICK_TIME_DELTA: Long = 300
    private var isDestroyed = false
    private var isTop = true
    private var isReordering = false
    private var isAnimatingSize = false
    private var sizeAnimationJob: Job? = null
    private var windowSurface: Surface? = null
    private var savedSurfaceTexture: SurfaceTexture? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null

    // Off-main-thread touch injection.
    private val injectionChannel = Channel<MotionEvent>(Channel.UNLIMITED)
    private var injectionJob: Job? = null

    private val broadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_RESET_ALL_WINDOW) {
                resetWindow()
            }
        }
    }

    init {
        runCatching {
            doInit()
        }.onFailure { e ->
            Log.e(TAG, "Failed to create new window view", e)
            TipUtil.showToast("Failed to create new window view")
        }
    }

    private fun doInit() {
        injectionJob = CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            for (event in injectionChannel) {
                runCatching {
                    YAMFManagerProxy.injectMotionEvent(displayId, event)
                }.onFailure { e ->
                    Log.e(TAG, "Failed to inject motion event", e)
                }
                event.recycle()
            }
        }

        surfaceView = when (config.surfaceView) {
            0 -> SurfaceView(themedContext).apply {
                holder.addCallback(this@AppWindow)
            }
            1 -> TextureView(themedContext).apply {
                surfaceTextureListener = this@AppWindow
            }
            else -> SurfaceView(themedContext).apply {
                holder.addCallback(this@AppWindow)
            }
        }

        surfaceView.setOnTouchListener(surfaceOnTouchListener)
        surfaceView.setOnGenericMotionListener(surfaceOnGenericMotionListener)

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
            PixelFormat.TRANSLUCENT
        )

        val displayManager = context.getSystemService(DISPLAY_SERVICE) as DisplayManager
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

        val cascadeOffset = ((displayId % 5) * 20).dpToPx().toInt()
        params.apply {
            if (orientation == 0) {
                gravity = Gravity.CENTER
                y = -80.dpToPx().toInt() + cascadeOffset
            } else {
                gravity = Gravity.TOP or Gravity.START
                y = cascadeOffset
            }
            x = cascadeOffset
        }

        paramsBg = WindowManager.LayoutParams(
            20.dpToPx().toInt(),
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            gravity = Gravity.START or Gravity.TOP
        }

        leftBackGesture = View(themedContext)
        windowManager.addView(leftBackGesture, paramsBg)

        val paramsBgR = WindowManager.LayoutParams(
            20.dpToPx().toInt(),
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            gravity = Gravity.END or Gravity.TOP
        }
        rightBackGesture = View(themedContext)
        windowManager.addView(rightBackGesture, paramsBgR)

        originalWidthPx = config.defaultWindowWidth.dpToPx().toInt()
        originalHeightPx = config.defaultWindowHeight.dpToPx().toInt()

        val owner = OverlayLifecycleOwner()
        lifecycleOwner = owner
        composeView = ComposeView(themedContext).apply {
            owner.attachTo(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(owner))
            setContent {
                ReyamfTheme {
                    AppWindowScreen(
                        surfaceView = surfaceView,
                        isCollapsed = isCollapsed,
                        isMini = isMini,
                        isSuperShown = isSuperShown,
                        isClosing = isClosing,
                        taskIcon = taskIcon,
                        windowWidthDp = previewWidthDp,
                        windowHeightDp = previewHeightDp,
                        cornerRadiusDp = config.windowRoundedCorner.dp,
                        borderWidthDp = config.windowBorderWidth.dp,
                        orientation = orientation,
                        onExpand = {
                            isCollapsed = false
                            leftBackGesture.visibility = View.VISIBLE
                            rightBackGesture.visibility = View.VISIBLE
                            updateWindowLayoutSize()
                        },
                        onMiniRestore = {
                            restoreMini()
                        },
                        onCloseSuper = {
                            hideSuperLayout()
                        },
                        onMinimize = {
                            hideSuperLayout {
                                startMinimize()
                            }
                        },
                        onFullscreen = {
                            hideSuperLayout {
                                YAMFManagerProxy.moveToFullscreen(displayId)
                                performClose()
                            }
                        },
                        onCollapse = {
                            hideSuperLayout {
                                isCollapsed = true
                                leftBackGesture.visibility = View.GONE
                                rightBackGesture.visibility = View.GONE
                                updateWindowLayoutSize()
                            }
                        },
                        onClose = {
                            performClose()
                        },
                        onResizeStart = {
                            isResizingLayout = true
                        },
                        onResizeDelta = { dx, dy ->
                            val density = themedContext.resources.displayMetrics.density
                            val newW = (previewWidthDp.value + dx / density).coerceAtLeast(120f)
                            val newH = (previewHeightDp.value + dy / density).coerceAtLeast(160f)
                            previewWidthDp = newW.dp
                            previewHeightDp = newH.dp
                            updateWindowLayoutSize()
                        },
                        onResizeEnd = {
                            isResizingLayout = false
                            windowWidthDp = previewWidthDp
                            windowHeightDp = previewHeightDp
                            updateWindowLayoutSize()
                            val wPx = previewWidthDp.value.dpToPx().toInt()
                            val hPx = previewHeightDp.value.dpToPx().toInt()
                            val targetDpi = calculateDpi(wPx, hPx, calculateScreenInches(wPx, hPx)) - config.reduceDPI
                            if (surfaceView is TextureView) {
                                (surfaceView as TextureView).surfaceTexture?.setDefaultBufferSize(wPx, hPx)
                            }
                            YAMFManagerProxy.resizeVirtualDisplay(displayId, wPx, hPx, targetDpi)
                        },
                        onSuperTouch = { event ->
                            handleSuperBarTouch(event)
                            moveToTopIfNeed(event)
                            true
                        }
                    )
                }
            }
        }

        params.width = computeTargetWindowWidthPx()
        windowManager.addView(composeView, params)
        runCatching { YAMFManagerProxy.setWindowInteractive(displayId, true) }
        SidebarService.bringToFront()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(broadcastReceiver, IntentFilter(ACTION_RESET_ALL_WINDOW), Context.RECEIVER_EXPORTED)
        } else {
            context.registerReceiver(broadcastReceiver, IntentFilter(ACTION_RESET_ALL_WINDOW))
        }
    }

    private fun handleSuperClick() {
        val clickTime = System.currentTimeMillis()
        if (clickTime - lastClickTime < DOUBLE_CLICK_TIME_DELTA) {
            superClickJob?.cancel()
            superClickJob = null
            lastClickTime = 0L
            performClose()
        } else {
            lastClickTime = clickTime
            superClickJob?.cancel()
            superClickJob = CoroutineScope(Dispatchers.Main).launch {
                delay(DOUBLE_CLICK_TIME_DELTA)
                if (!isDestroyed && !isSuperShown) {
                    showSuperLayout()
                }
            }
        }
    }

    private fun showSuperLayout() {
        isSuperShown = true
    }

    private fun hideSuperLayout(onEnd: (() -> Unit)? = null) {
        isSuperShown = false
        onEnd?.invoke()
    }

    private fun startMinimize() {
        if (isMini || isDestroyed) return
        sizeAnimationJob?.cancel()
        isAnimatingSize = true
        isMini = true
        leftBackGesture.visibility = View.GONE
        rightBackGesture.visibility = View.GONE
        updateWindowLayoutSize()

        sizeAnimationJob = CoroutineScope(Dispatchers.Main).launch {
            delay(240)
            isAnimatingSize = false
            if (!isDestroyed && isMini) {
                val wPx = (previewWidthDp.value / 2).dpToPx().toInt()
                val hPx = (previewHeightDp.value / 2).dpToPx().toInt()
//                val dpi = calculateDpi(wPx, hPx, calculateScreenInches(wPx, hPx)) - config.reduceDPI
//                if (surfaceView is TextureView) {
//                    (surfaceView as TextureView).surfaceTexture?.setDefaultBufferSize(wPx, hPx)
//                }
//                YAMFManagerProxy.resizeVirtualDisplay(displayId, wPx, hPx, dpi)
            }
        }
    }

    private fun restoreMini() {
        if (!isMini || isDestroyed) return
        sizeAnimationJob?.cancel()
        isAnimatingSize = true
        isMini = false
        leftBackGesture.visibility = View.VISIBLE
        rightBackGesture.visibility = View.VISIBLE
        updateWindowLayoutSize()

        sizeAnimationJob = CoroutineScope(Dispatchers.Main).launch {
            delay(240)
            isAnimatingSize = false
            if (!isDestroyed && !isMini) {
                val wPx = previewWidthDp.value.dpToPx().toInt()
                val hPx = previewHeightDp.value.dpToPx().toInt()
//                val dpi = calculateDpi(wPx, hPx, calculateScreenInches(wPx, hPx)) - config.reduceDPI
//                if (surfaceView is TextureView) {
//                    (surfaceView as TextureView).surfaceTexture?.setDefaultBufferSize(wPx, hPx)
//                }
//                YAMFManagerProxy.resizeVirtualDisplay(displayId, wPx, hPx, dpi)
            }
        }
    }

    private fun performClose() {
        sizeAnimationJob?.cancel()
        sizeAnimationJob = null
        superClickJob?.cancel()
        superClickJob = null
        isClosing = true
        CoroutineScope(Dispatchers.Main).launch {
            delay(200)
            onDestroy()
        }
    }

    /**
     * The window's home action: the app steps aside down to its icon. The system_server side asks
     * for this when the taskbar's home button is pressed while the window is in use.
     */
    fun navHome() {
        if (isDestroyed) return
        hideSuperLayout()
        if (!isMini && !isCollapsed) {
            isCollapsed = true
            leftBackGesture.visibility = View.GONE
            rightBackGesture.visibility = View.GONE
            updateWindowLayoutSize()
        }
    }

    /** Animation of the last keyboard-driven move, cancelled when a new one starts. */
    private var imeMoveAnimation: ValueAnimator? = null
    /** How far the window is currently lifted for the keyboard, given back when it goes away. */
    private var imeLiftPx = 0

    /**
     * Keeps the window out of the kept tablet keyboard's way.
     *
     * The keyboard is drawn on the tablet's display while the app runs on the window's, so its
     * insets never reach this window. The system_server side reports where its top is, and the
     * window is moved up just enough to stay above it; the lift is given back when it goes away.
     *
     * The move is animated (unless the user turned that off) and clamped to the status bar, so the
     * window can never end up with its notch hidden behind it and become impossible to grab.
     */
    fun onTabletKeyboardChanged(shown: Boolean, keyboardTop: Int) {
        if (isDestroyed || !::composeView.isInitialized) return
        composeView.post {
            if (isDestroyed) return@post
            if (!shown || keyboardTop <= 0 || isMini || isCollapsed) {
                if (imeLiftPx != 0) {
                    val restore = (params.y + imeLiftPx).coerceAtLeast(minWindowY())
                    imeLiftPx = 0
                    moveWindowY(restore)
                }
                return@post
            }
            val screenHeight = context.resources.displayMetrics.heightPixels
            val bottom = if (orientation == 0) {
                screenHeight / 2 + composeView.height / 2 + params.y
            } else {
                params.y + composeView.height
            }
            val overlap = bottom + 2.dpToPx().toInt() - keyboardTop
            if (overlap <= 0) return@post
            val target = (params.y - overlap).coerceAtLeast(minWindowY())
            imeLiftPx += params.y - target
            moveWindowY(target)
        }
    }

    /** The window's top edge on screen for a given [params.y]. */
    private fun windowTopFor(y: Int): Int =
        if (orientation == 0) {
            (context.resources.displayMetrics.heightPixels - composeView.height) / 2 + y
        } else {
            y
        }

    /** Height of the tablet's status bar in pixels. */
    private fun statusBarHeightPx(): Int {
        val inset = runCatching {
            windowManager.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        }.getOrDefault(0)
        if (inset > 0) return inset
        val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id != 0) runCatching { context.resources.getDimensionPixelSize(id) }.getOrDefault(0) else 0
    }

    /**
     * The smallest [params.y] that keeps the window's top edge, and with it the notch, below the
     * status bar.
     */
    private fun minWindowY(): Int =
        statusBarHeightPx() + 2.dpToPx().toInt() - windowTopFor(0)

    /** Moves the window's y, animated unless the user turned the animation off. */
    private fun moveWindowY(targetY: Int) {
        imeMoveAnimation?.cancel()
        imeMoveAnimation = null
        val startY = params.y
        if (targetY == startY) return
        if (!config.animateImeWindowMove) {
            applyWindowY(targetY)
            return
        }
        imeMoveAnimation = ValueAnimator.ofInt(startY, targetY).apply {
            duration = IME_MOVE_DURATION_MS
            interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
            addUpdateListener { applyWindowY(animatedValue as Int) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (imeMoveAnimation === animation) imeMoveAnimation = null
                }
            })
            start()
        }
    }

    private fun applyWindowY(y: Int) {
        params.y = y
        runCatching { windowManager.updateViewLayout(composeView, params) }
    }

    fun onDestroy() {
        if (isDestroyed) return
        isDestroyed = true
        Log.d(TAG, "onDestroy: displayId=$displayId")

        sizeAnimationJob?.cancel()
        sizeAnimationJob = null
        superClickJob?.cancel()
        superClickJob = null
        xAnimation?.cancel()
        yAnimation?.cancel()
        imeMoveAnimation?.cancel()
        imeMoveAnimation = null
        velocityTracker?.recycle()
        velocityTracker = null
        injectionJob?.cancel()
        injectionChannel.close()

        runCatching { context.unregisterReceiver(broadcastReceiver) }
        runCatching { windowManager.removeView(composeView) }
        runCatching { windowManager.removeView(leftBackGesture) }
        runCatching { windowManager.removeView(rightBackGesture) }
        YAMFManagerProxy.destroyWindow(displayId)
        lifecycleOwner?.destroy()
        lifecycleOwner = null
        windowSurface?.release()
        windowSurface = null
        savedSurfaceTexture?.release()
        savedSurfaceTexture = null
        onDestroyCallback(displayId)
    }

    private fun computeTargetWindowWidthPx(): Int {
        return when {
            isCollapsed || isMini -> WindowManager.LayoutParams.WRAP_CONTENT
            else -> {
                // The outline is drawn inside the window, on both sides of the app content.
                (previewWidthDp.value + 2f * config.windowBorderWidth).dpToPx().toInt()
            }
        }
    }

    private fun updateWindowLayoutSize() {
        if (!::composeView.isInitialized || isDestroyed) return
        // The navigation keys and the kept keyboard only act on a window with an app on screen.
        runCatching {
            YAMFManagerProxy.setWindowInteractive(displayId, !isMini && !isCollapsed)
        }
        val targetWidth = computeTargetWindowWidthPx()
        if (params.width != targetWidth) {
            params.width = targetWidth
            runCatching { windowManager.updateViewLayout(composeView, params) }
        }
    }

    fun resetWindow() {
        params.x = 0
        params.y = 0
        windowWidthDp = 200.dp
        windowHeightDp = 300.dp
        previewWidthDp = 200.dp
        previewHeightDp = 300.dp
        params.width = computeTargetWindowWidthPx()
        windowManager.updateViewLayout(composeView, params)
        val width = 200.dpToPx().toInt()
        val height = 300.dpToPx().toInt()
        val targetDpi = calculateDpi(width, height, calculateScreenInches(width, height)) - config.reduceDPI
        YAMFManagerProxy.resizeVirtualDisplay(displayId, width, height, targetDpi)
    }

    private fun bringViewsToFront() {
        if (isDestroyed) return
        runCatching {
            windowManager.removeViewImmediate(leftBackGesture)
            windowManager.removeViewImmediate(rightBackGesture)
            windowManager.addView(leftBackGesture, leftBackGesture.layoutParams)
            windowManager.addView(rightBackGesture, rightBackGesture.layoutParams)

            isReordering = true
            try {
                windowManager.removeViewImmediate(composeView)
                windowManager.addView(composeView, params)
                val textureView = surfaceView as? TextureView
                val preserved = savedSurfaceTexture
                if (textureView != null && preserved != null && textureView.surfaceTexture == null) {
                    runCatching { textureView.setSurfaceTexture(preserved) }
                    savedSurfaceTexture = null
                }
            } finally {
                isReordering = false
            }
            SidebarService.bringToFront()
        }
    }

    private fun moveToTop() {
        isTop = true
        bringViewsToFront()
        YAMFManagerProxy.windowMovedToTop(displayId)
    }

    private fun moveToTopIfNeed(event: MotionEvent) {
        if (event.action == MotionEvent.ACTION_UP && !isTop) {
            moveToTop()
        }
    }

    fun updateTask(taskData: Bundle) {
        val packageName = taskData.getString("packageName")
        val iconBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            taskData.getParcelable("icon", Bitmap::class.java)
        } else {
            @Suppress("DEPRECATION")
            taskData.getParcelable("icon")
        }

        if (iconBitmap != null) {
            taskIcon = iconBitmap
        } else if (packageName != null) {
            val drawable = runCatching { context.packageManager.getApplicationIcon(packageName) }.getOrNull()
            if (drawable is BitmapDrawable) {
                taskIcon = drawable.bitmap
            }
        }
    }

    fun onTopDisplayChanged(topDisplayId: Int) {
        val wasTop = isTop
        isTop = (topDisplayId == displayId)
        if (!wasTop && isTop) {
            bringViewsToFront()
        }
        if (isMini || isCollapsed || !isTop) {
            leftBackGesture.visibility = View.GONE
            rightBackGesture.visibility = View.GONE
        } else {
            leftBackGesture.visibility = View.VISIBLE
            rightBackGesture.visibility = View.VISIBLE
        }
    }

    fun rotate(rotation: Int) {
        if (rotation == 1 || rotation == 3) {
            val t = halfHeight
            halfHeight = halfWidth
            halfWidth = t
            val currentW = windowWidthDp
            val currentH = windowHeightDp
            windowWidthDp = currentH
            windowHeightDp = currentW
            previewWidthDp = currentH
            previewHeightDp = currentW
            updateWindowLayoutSize()
        }
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (!isMini && !isCollapsed) {
            newDpi = calculateDpi(width, height, calculateScreenInches(width, height)) - config.reduceDPI
            YAMFManagerProxy.resizeVirtualDisplay(displayId, width, height, newDpi)
            surface.setDefaultBufferSize(width, height)
            halfWidth = width % 2
            halfHeight = height % 2
        } else {
            newDpi = calculateDpi(width, height, calculateScreenInches(width, height)) - config.reduceDPI
            YAMFManagerProxy.resizeVirtualDisplay(displayId, width * 2 + halfWidth, height * 2 + halfHeight, newDpi)
            surface.setDefaultBufferSize(width * 2 + halfWidth, height * 2 + halfHeight)
        }
        windowSurface?.release()
        windowSurface = Surface(surface)
        YAMFManagerProxy.setWindowSurface(displayId, windowSurface)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        if (isResizingLayout || isAnimatingSize || isCollapsed || isMini) return
        if (isResize) {
            newDpi = calculateDpi(width, height, calculateScreenInches(width, height)) - config.reduceDPI
            YAMFManagerProxy.resizeVirtualDisplay(displayId, width, height, newDpi)
            surface.setDefaultBufferSize(width, height)
            halfWidth = width % 2
            halfHeight = height % 2
        }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        if (isReordering) {
            savedSurfaceTexture = surface
            return false
        }
        YAMFManagerProxy.setWindowSurface(displayId, null)
        windowSurface?.release()
        windowSurface = null
        savedSurfaceTexture = null
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    private fun calculateScreenInches(width: Int, height: Int): Float {
        val x = (width / context.resources.displayMetrics.xdpi).pow(2)
        val y = (height / context.resources.displayMetrics.ydpi).pow(2)
        return sqrt(x + y)
    }

    private fun calculateDpi(width: Int, height: Int, screenSizeInInches: Float): Int {
        val widthSqr = width.toFloat().pow(2)
        val heightSqr = height.toFloat().pow(2)
        val diagonalPixels = sqrt(widthSqr + heightSqr)
        return floor(diagonalPixels / screenSizeInInches).toInt()
    }

    fun forwardMotionEvent(event: MotionEvent) {
        if (!isSuperShown) {
            val eventCopy = MotionEvent.obtain(event)
            if (!injectionChannel.trySend(eventCopy).isSuccess) {
                eventCopy.recycle()
            }
        }
    }

    inner class SurfaceOnTouchListener : View.OnTouchListener {
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                // The system side needs to know a tap landed on the app: the taskbar's back press
                // belongs to this window again, and the tablet keyboard can be closed when the tap
                // left the editable field (the app's own display never reports that).
                YAMFManagerProxy.notifyWindowTapped(displayId)
            }
            if (isMini) {
                handleSuperBarTouch(event)
                moveToTopIfNeed(event)
                return true
            }
            if (!isCollapsed && leftBackGesture.visibility != View.VISIBLE) {
                leftBackGesture.visibility = View.VISIBLE
                rightBackGesture.visibility = View.VISIBLE
            }
            forwardMotionEvent(event)
            moveToTopIfNeed(event)
            return true
        }
    }

    inner class SurfaceOnGenericMotionListener : View.OnGenericMotionListener {
        override fun onGenericMotion(v: View, event: MotionEvent): Boolean {
            if (isMini) return true
            leftBackGesture.visibility = View.VISIBLE
            rightBackGesture.visibility = View.VISIBLE
            forwardMotionEvent(event)
            return true
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        YAMFManagerProxy.setWindowSurface(displayId, holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (isResizingLayout || isAnimatingSize || isCollapsed || isMini) return
        newDpi = calculateDpi(width, height, calculateScreenInches(width, height)) - config.reduceDPI
        YAMFManagerProxy.resizeVirtualDisplay(displayId, width, height, newDpi)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (isReordering) return
        YAMFManagerProxy.setWindowSurface(displayId, null)
    }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var dragStartX = 0
    private var dragStartY = 0
    private var downRawX = 0f
    private var downRawY = 0f
    private var isDraggingBar = false
    private var xAnimation: FlingAnimation? = null
    private var yAnimation: FlingAnimation? = null
    private var velocityTracker: VelocityTracker? = null

    /** Handles tap (super menu / double-tap close / uncollapse) and drag+fling on the window bar. */
    private fun handleSuperBarTouch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Dragging or tapping the bar is use of the window as well.
                YAMFManagerProxy.notifyWindowUsed(displayId)
                xAnimation?.cancel()
                yAnimation?.cancel()
                dragStartX = params.x
                dragStartY = params.y
                downRawX = event.rawX
                downRawY = event.rawY
                isDraggingBar = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()?.apply {
                    addScreenEvent(event)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!isDraggingBar && (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop)) {
                    isDraggingBar = true
                }
                if (isDraggingBar) {
                    params.x = (dragStartX + dx).toInt()
                    // The notch is the only handle, so the top edge is not allowed above the
                    // status bar where it could no longer be grabbed.
                    params.y = (dragStartY + dy).toInt().coerceAtLeast(minWindowY())
                    runCatching { windowManager.updateViewLayout(composeView, params) }
                }
                velocityTracker?.addScreenEvent(event)
            }
            MotionEvent.ACTION_UP -> {
                val tracker = velocityTracker
                velocityTracker = null
                if (isDraggingBar) {
                    isDraggingBar = false
                    if (tracker != null && event.source != InputDevice.SOURCE_MOUSE) {
                        tracker.addScreenEvent(event)
                        tracker.computeCurrentVelocity(1000)
                        startFling(tracker.xVelocity, tracker.yVelocity)
                    }
                } else {
                    if (isCollapsed) {
                        isCollapsed = false
                        leftBackGesture.visibility = View.VISIBLE
                        rightBackGesture.visibility = View.VISIBLE
                        updateWindowLayoutSize()
                    } else if (isMini) {
                        restoreMini()
                    } else {
                        handleSuperClick()
                    }
                }
                tracker?.recycle()
            }
            MotionEvent.ACTION_CANCEL -> {
                isDraggingBar = false
                velocityTracker?.recycle()
                velocityTracker = null
            }
        }
    }

    private fun VelocityTracker.addScreenEvent(event: MotionEvent) {
        val copy = MotionEvent.obtain(event)
        copy.setLocation(event.rawX, event.rawY)
        addMovement(copy)
        copy.recycle()
    }

    private fun startFling(velocityX: Float, velocityY: Float) {
        val minVelocity = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat()
        if (kotlin.math.abs(velocityX) > minVelocity) {
            runCatching {
                val displayWidth = context.resources.displayMetrics.widthPixels.toFloat()
                xAnimation = flingAnimationOf({
                    params.x = it.toInt()
                    runCatching { windowManager.updateViewLayout(composeView, params) }
                }, {
                    params.x.toFloat()
                })
                    .setStartVelocity(velocityX)
                    .setMinValue(0F)
                    .setMaxValue((displayWidth - composeView.width).coerceAtLeast(0f))
                xAnimation?.start()
            }
        }
        if (kotlin.math.abs(velocityY) > minVelocity) {
            runCatching {
                val displayHeight = context.resources.displayMetrics.heightPixels.toFloat()
                yAnimation = flingAnimationOf({
                    params.y = it.toInt()
                    runCatching { windowManager.updateViewLayout(composeView, params) }
                }, {
                    params.y.toFloat()
                })
                    .setStartVelocity(velocityY)
                    .setMinValue(minWindowY().toFloat())
                    .setMaxValue((displayHeight - composeView.height).coerceAtLeast(0f))
                yAnimation?.start()
            }
        }
    }
}
