package com.mja.reyamf.manager.ui.window

import android.graphics.Bitmap
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import com.mja.reyamf.R

/**
 * The floating window.
 *
 * The three-dot control sits in a notch cut into the window's top edge, as before the move to
 * Compose: tapping it opens the action bubble, dragging it moves the window. The outline is drawn
 * from `Config.windowBorderWidth`, so the user's border thickness is kept.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun AppWindowScreen(
    surfaceView: View,
    isCollapsed: Boolean,
    isMini: Boolean,
    isSuperShown: Boolean,
    isClosing: Boolean,
    taskIcon: Bitmap?,
    windowWidthDp: Dp,
    windowHeightDp: Dp,
    cornerRadiusDp: Dp,
    borderWidthDp: Dp,
    orientation: Int, // kept for the call sites; the window is drawn the same way in both
    onExpand: () -> Unit,
    onMiniRestore: () -> Unit,
    onCloseSuper: () -> Unit,
    onMinimize: () -> Unit,
    onFullscreen: () -> Unit,
    onCollapse: () -> Unit,
    onClose: () -> Unit,
    onResizeStart: () -> Unit = {},
    onResizeDelta: (Float, Float) -> Unit,
    onResizeEnd: () -> Unit,
    onSuperTouch: (MotionEvent) -> Boolean
) {
    var isOpening by remember { mutableStateOf(true) }
    var isResizing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        isOpening = false
    }

    val windowScale by animateFloatAsState(
        targetValue = when {
            isClosing -> 0.7f
            isOpening -> 0.8f
            else -> 1f
        },
        animationSpec = tween(200, easing = FastOutSlowInEasing),
        label = "windowScale"
    )
    val windowAlpha by animateFloatAsState(
        targetValue = when {
            isClosing -> 0f
            isOpening -> 0f
            else -> 1f
        },
        animationSpec = tween(200, easing = FastOutSlowInEasing),
        label = "windowAlpha"
    )

    val currentWidth by animateDpAsState(
        targetValue = if (isMini) windowWidthDp / 2 else windowWidthDp,
        animationSpec = if (isResizing) snap() else tween(220, easing = FastOutSlowInEasing),
        label = "windowWidth"
    )
    val currentHeight by animateDpAsState(
        targetValue = if (isMini) windowHeightDp / 2 else windowHeightDp,
        animationSpec = if (isResizing) snap() else tween(220, easing = FastOutSlowInEasing),
        label = "windowHeight"
    )

    // The frame is the resize grip: a touch that starts on the right or bottom border resizes the
    // window, so a thicker border is a bigger (and easier) resize surface. The 30 dp corner handle
    // below stays on top of it for the exact corner.
    val borderPx = with(LocalDensity.current) { borderWidthDp.toPx() }
    val borderResize = if (isMini || borderPx <= 0f) {
        Modifier
    } else {
        Modifier.pointerInput(borderPx) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val onRight = down.position.x >= size.width - borderPx
                val onBottom = down.position.y >= size.height - borderPx
                if (!onRight && !onBottom) return@awaitEachGesture
                down.consume()
                isResizing = true
                onResizeStart()
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val drag = event.changes.firstOrNull() ?: break
                        if (!drag.pressed) {
                            drag.consume()
                            break
                        }
                        val delta = drag.position - drag.previousPosition
                        drag.consume()
                        onResizeDelta(
                            if (onRight) delta.x else 0f,
                            if (onBottom) delta.y else 0f
                        )
                    }
                } finally {
                    isResizing = false
                    onResizeEnd()
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .wrapContentSize()
            .graphicsLayer {
                scaleX = windowScale
                scaleY = windowScale
                alpha = windowAlpha
            }
    ) {
        Crossfade(
            targetState = isCollapsed,
            animationSpec = tween(200, easing = FastOutSlowInEasing),
            label = "collapsedCrossfade"
        ) { collapsed ->
            if (collapsed) {
                // Collapsed state: floating app icon that can be dragged or tapped
                Box(
                    modifier = Modifier
                        .border(
                            width = borderWidthDp,
                            color = colorResource(R.color.transparentOutline),
                            shape = RoundedCornerShape(cornerRadiusDp + borderWidthDp)
                        )
                        .padding(borderWidthDp)
                        .size(42.dp)
                        .clip(RoundedCornerShape(cornerRadiusDp))
                        .background(MaterialTheme.colorScheme.surface)
                        .pointerInteropFilter { event -> onSuperTouch(event) }
                        .padding(3.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (taskIcon != null) {
                        Image(
                            bitmap = remember(taskIcon) { taskIcon.asImageBitmap() },
                            contentDescription = stringResource(R.string.collapsed_app_icon),
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(CircleShape)
                        )
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.work_icon),
                            contentDescription = null,
                            modifier = Modifier.size(32.dp),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            } else {
                // Normal or Mini state: notch, then the window card
                Box(contentAlignment = Alignment.BottomEnd) {
                    Box(
                        modifier = Modifier
                            .then(borderResize)
                            .border(
                                width = borderWidthDp,
                                color = MaterialTheme.colorScheme.outline,
                                shape = RoundedCornerShape(cornerRadiusDp + borderWidthDp)
                            )
                            .padding(borderWidthDp)
                            // Mini window: entire surface is a drag/tap handle
                            .then(
                                if (isMini) Modifier.pointerInteropFilter { event -> onSuperTouch(event) }
                                else Modifier
                            )
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            if (!isMini) {
                                // The band that hosts the notch is painted solid black, so it reads
                                // as part of the frame instead of a see-through strip. The whole
                                // band is the handle: a tap anywhere on it opens the bubble and a
                                // drag moves the window, not just the 84 dp of the notch itself.
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(26.dp)
                                        .background(
                                            color = Color.Black,
                                            shape = RoundedCornerShape(
                                                topStart = cornerRadiusDp,
                                                topEnd = cornerRadiusDp
                                            )
                                        )
                                        .pointerInteropFilter { event -> onSuperTouch(event) },
                                    contentAlignment = Alignment.TopCenter
                                ) {
                                    NotchHandle(onSuperTouch)
                                }
                            }
                            // The band above already carries the rounded top edge, so only the
                            // bottom corners of the window are rounded here: a rounded top would
                            // leave the app's own corners poking out of the straight frame.
                            Card(
                                shape = RoundedCornerShape(
                                    bottomStart = cornerRadiusDp,
                                    bottomEnd = cornerRadiusDp
                                ),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surface
                                ),
                                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
                            ) {
                                DisplayContainer(
                                    surfaceView = surfaceView,
                                    widthDp = currentWidth,
                                    heightDp = currentHeight,
                                    isMini = isMini,
                                    cornerRadiusDp = cornerRadiusDp
                                )
                            }
                        }
                    }

                    // The action bubble floats over the whole window, with its pill on the notch
                    // where the three-dot handle sits. It is part of the window's own Compose
                    // tree, so raising the window can never leave it behind the window the way a
                    // separate overlay could.
                    if (!isMini) {
                        Box(modifier = Modifier.matchParentSize().zIndex(2f)) {
                            AnimatedVisibility(
                                visible = isSuperShown,
                                enter = fadeIn(tween(200)) + scaleIn(tween(200), initialScale = 0.9f),
                                exit = fadeOut(tween(150)) + scaleOut(tween(150), targetScale = 0.9f)
                            ) {
                                SuperMenuOverlay(
                                    onCloseSuper = onCloseSuper,
                                    onMinimize = onMinimize,
                                    onFullscreen = onFullscreen,
                                    onCollapse = onCollapse,
                                    onClose = onClose
                                )
                            }
                        }
                    }

                    // Resize handle at bottom-right corner
                    if (!isMini && !isSuperShown) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .pointerInput(Unit) {
                                    awaitEachGesture {
                                        // Claim the down immediately so Card/AndroidView can't steal it
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        down.consume()
                                        isResizing = true
                                        onResizeStart()
                                        try {
                                            while (true) {
                                                val event = awaitPointerEvent()
                                                val drag = event.changes.firstOrNull() ?: break
                                                if (drag.pressed) {
                                                    val delta = drag.position - drag.previousPosition
                                                    drag.consume()
                                                    onResizeDelta(delta.x, delta.y)
                                                } else {
                                                    // Finger lifted
                                                    drag.consume()
                                                    break
                                                }
                                            }
                                        } finally {
                                            isResizing = false
                                            onResizeEnd()
                                        }
                                    }
                                }
                        )
                    }
                }
            }
        }
    }
}

/**
 * The three-dot control, in a tab cut into the window's top edge.
 *
 * It is the move handle and the action-bubble trigger, exactly like the notch of the View-based
 * window: a tap opens the bubble, a drag moves the window.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun NotchHandle(onSuperTouch: (MotionEvent) -> Boolean) {
    Box(
        modifier = Modifier
            .width(84.dp)
            .height(26.dp)
            .background(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(bottomStart = 19.dp, bottomEnd = 19.dp)
            )
            .pointerInteropFilter { event -> onSuperTouch(event) },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(R.drawable.three_dot_horiz),
            contentDescription = stringResource(R.string.window_controls),
            modifier = Modifier.size(28.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DisplayContainer(
    surfaceView: View,
    widthDp: Dp,
    heightDp: Dp,
    isMini: Boolean,
    cornerRadiusDp: Dp
) {
    Box(
        modifier = Modifier
            .size(widthDp, heightDp)
            // Square top, rounded bottom, matching the card it sits in.
            .clip(RoundedCornerShape(bottomStart = cornerRadiusDp, bottomEnd = cornerRadiusDp))
    ) {
        AndroidView(
            factory = {
                (surfaceView.parent as? ViewGroup)?.removeView(surfaceView)
                surfaceView
            },
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun SuperMenuOverlay(
    onCloseSuper: () -> Unit,
    onMinimize: () -> Unit,
    onFullscreen: () -> Unit,
    onCollapse: () -> Unit,
    onClose: () -> Unit
) {
    // A touch outside the pill closes it. The window itself is left as it is: the controls float
    // over the app the way One UI's window buttons do, instead of dimming the whole window.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { onCloseSuper() } }
    ) {
        // The floating pill: the four controls in a rounded bar over the window's top edge,
        // centred on the notch so it opens where the three-dot handle is.
        Surface(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 2.dp)
                .zIndex(1f),
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
            shadowElevation = 8.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SuperMenuActionButton(
                    iconRes = R.drawable.ic_minimize,
                    label = stringResource(R.string.minimize),
                    onClick = onMinimize
                )
                SuperMenuActionButton(
                    iconRes = R.drawable.ic_maximize,
                    label = stringResource(R.string.fullscreen),
                    onClick = onFullscreen
                )
                SuperMenuActionButton(
                    iconRes = R.drawable.ic_collapse,
                    label = stringResource(R.string.collapse),
                    onClick = onCollapse
                )
                SuperMenuActionButton(
                    iconRes = R.drawable.ic_close,
                    label = stringResource(R.string.close),
                    onClick = onClose
                )
            }
        }
    }
}

@Composable
private fun SuperMenuActionButton(
    iconRes: Int,
    label: String,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(40.dp)
    ) {
        Icon(
            painter = painterResource(id = iconRes),
            contentDescription = label,
            modifier = Modifier.size(22.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
