package de.xyourp.antigravitymobile.ui.screen

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Backspace
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.painterResource
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.withTimeoutOrNull
import de.xyourp.antigravitymobile.R
import de.xyourp.antigravitymobile.net.MonitorInfo
import de.xyourp.antigravitymobile.net.VideoPacket
import kotlinx.coroutines.flow.SharedFlow

enum class InputMode { Touch, Mouse }

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun ScreenScreen(
    currentFrame: android.graphics.Bitmap?,
    videoPackets: SharedFlow<VideoPacket>,
    streamPreset: StreamQualityPreset,
    liveFps: Int,
    gameMode: Boolean,
    cameraLookMode: Boolean = false,
    gameProfile: GameOverlayProfile,
    gameProfiles: List<GameOverlayProfile> = defaultGameProfiles(),
    audioEnabled: Boolean = true,
    gamepadActive: Boolean = false,
    autoRefresh: Boolean,
    cursorSize: Int,
    cursorAlpha: Float,
    cursorTilt: Float,
    cursorOffsetY: Float,
    isMouseMode: Boolean,
    monitors: List<MonitorInfo>,
    activeMonitor: Int,
    helperConnected: Boolean? = null,
    helperElevated: Boolean? = null,
    helperVersion: String? = null,
    activeEncoder: String? = null,
    cursorFree: Boolean = false,
    inputAuthorized: Boolean? = null,
    hostPlatform: String? = null,
    isFullscreen: Boolean,
    onSelectMonitor: (Int) -> Unit,
    onToggleFullscreen: () -> Unit,
    onCycleStreamPreset: () -> Unit,
    onRequestKeyframe: () -> Unit,
    onFpsUpdate: (Int) -> Unit,
    onDecoderTelemetry: (String, Int) -> Unit = { _, _ -> },
    onRegisterDirectSink: (((VideoPacket) -> Unit)?) -> Unit = {},
    onSetGameMode: (Boolean) -> Unit,
    onSetCameraLookMode: (Boolean) -> Unit = {},
    onGameProfileChange: (GameOverlayProfile) -> Unit,
    onGameProfileSave: (GameOverlayProfile) -> Unit,
    onSelectGameProfile: (String) -> Unit = {},
    onCreateGameProfile: () -> Unit = {},
    onDeleteGameProfile: (String) -> Unit = {},
    onResetGameProfile: () -> Unit = {},
    onToggleAudio: () -> Unit = {},
    onRestoreTouchOverlay: () -> Unit = {},
    onKeyHold: (String, Boolean, Boolean, Boolean, Boolean) -> Unit,
    onRelMove: (Int, Int) -> Unit,
    onRelButton: (String, Boolean) -> Unit,
    onSetMouseMode: (Boolean) -> Unit,
    onTap: (Float, Float) -> Unit,
    onMouse: (String, Float, Float, String, Float?, Float?) -> Unit,
    onScroll: (Float) -> Unit,           // deltaY (uses centre of screen)
    onSubmit: (String) -> Unit,
    onKey: (key: String, ctrl: Boolean, alt: Boolean, shift: Boolean, meta: Boolean) -> Unit,
    onToggleAuto: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var preferLandscape by remember { mutableStateOf(true) }
    var hudExpanded by remember { mutableStateOf(true) }
    var showFullscreenKeyboard by remember { mutableStateOf(false) }
    var editingKeymap by remember { mutableStateOf(false) }
    var dismissElevationHint by remember { mutableStateOf(false) }

    BackHandler(enabled = isFullscreen || gameMode) {
        when {
            editingKeymap -> {
                onGameProfileSave(gameProfile)
                editingKeymap = false
            }
            showFullscreenKeyboard -> showFullscreenKeyboard = false
            gameMode -> {
                onSetGameMode(false)
                if (isFullscreen) onToggleFullscreen()
            }
            else -> onToggleFullscreen()
        }
    }

    // Manage system bars + orientation cleanly while in fullscreen mode.
    DisposableEffect(isFullscreen, preferLandscape) {
        val activity = context.findActivity()
        val window = activity?.window
        if (activity != null && window != null) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            if (isFullscreen) {
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
                activity.requestedOrientation = if (preferLandscape) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                }
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
        onDispose {
            if (isFullscreen && activity != null && window != null) {
                WindowCompat.getInsetsController(window, window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    LaunchedEffect(isFullscreen) {
        if (!isFullscreen) {
            showFullscreenKeyboard = false
            editingKeymap = false
            hudExpanded = true
        }
    }

    Column(modifier.fillMaxSize().imePadding()) {
        val inputMode = if (isMouseMode) InputMode.Mouse else InputMode.Touch
        val haptic = LocalHapticFeedback.current
        var virtualCursor by remember { mutableStateOf(Offset(0.5f, 0.5f)) }
        var dragLock by remember { mutableStateOf(false) }
        var isDragging by remember { mutableStateOf(false) }

        val toggleDragLock: () -> Unit = {
            if (inputMode == InputMode.Mouse) {
                if (dragLock) {
                    onMouse("mouseReleased", virtualCursor.x, virtualCursor.y, "left", null, null)
                    dragLock = false
                } else {
                    onMouse("mousePressed", virtualCursor.x, virtualCursor.y, "left", null, null)
                    dragLock = true
                }
            } else {
                dragLock = !dragLock
            }
        }

        // Never leave the remote left mouse button stuck down when switching mode or leaving the screen.
        DisposableEffect(inputMode) {
            onDispose {
                if (dragLock || isDragging) {
                    onMouse("mouseReleased", virtualCursor.x, virtualCursor.y, "left", null, null)
                    dragLock = false
                    isDragging = false
                }
            }
        }

        val cursorPainter = painterResource(id = R.drawable.cursor_logo)

        Box(
            Modifier.weight(1f).fillMaxWidth().clipToBounds().background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            var containerSize by remember { mutableStateOf(IntSize.Zero) }
            var imgAspect by remember { mutableStateOf(1.6f) }
            var scale by remember { mutableStateOf(1f) }
            var offset by remember { mutableStateOf(Offset.Zero) }
            // Number of fingers currently down — used to stop the canvas from
            // panning during a 3-finger scroll.
            var activePointers by remember { mutableStateOf(0) }

            // Continuous, frame-driven edge-pan (RustDesk-style): while the virtual
            // cursor sits inside an edge margin and we're zoomed in, glide the
            // viewport every frame at a velocity that grows with how deep the
            // cursor pushes into the margin. Replaces the old per-event chunked
            // hops, which stepped instead of gliding.
            LaunchedEffect(inputMode) {
                if (inputMode != InputMode.Mouse) return@LaunchedEffect
                var last = 0L
                while (true) {
                    withFrameNanos { now ->
                        val dt = if (last == 0L) 0f else (now - last) / 1_000_000_000f
                        last = now
                        val cw = containerSize.width.toFloat()
                        val ch = containerSize.height.toFloat()
                        if (dt > 0f && scale > 1.01f && cw > 0f && ch > 0f) {
                            val fitW = if (cw / ch > imgAspect) ch * imgAspect else cw
                            val fitH = if (cw / ch > imgAspect) ch else cw / imgAspect
                            val curX = (virtualCursor.x - 0.5f) * (fitW * scale) + cw / 2f + offset.x
                            val curY = (virtualCursor.y - 0.5f) * (fitH * scale) + ch / 2f + offset.y
                            val marginX = cw * 0.18f
                            val marginY = ch * 0.18f
                            val maxSpeed = (cw.coerceAtLeast(ch)) * 1.6f // px/sec at full depth

                            // depth ratio 0..1, squared so it accelerates the deeper you push.
                            fun ratio(d: Float, m: Float) = (d / m).coerceIn(0f, 1f).let { it * it }
                            var vx = 0f
                            var vy = 0f
                            if (curX < marginX) vx = ratio(marginX - curX, marginX) * maxSpeed
                            else if (curX > cw - marginX) vx = -ratio(curX - (cw - marginX), marginX) * maxSpeed
                            if (curY < marginY) vy = ratio(marginY - curY, marginY) * maxSpeed
                            else if (curY > ch - marginY) vy = -ratio(curY - (ch - marginY), marginY) * maxSpeed

                            if (vx != 0f || vy != 0f) {
                                val maxX = ((fitW * scale) - cw).coerceAtLeast(0f) / 2f
                                val maxY = ((fitH * scale) - ch).coerceAtLeast(0f) / 2f
                                offset = Offset(
                                    (offset.x + vx * dt).coerceIn(-maxX, maxX),
                                    (offset.y + vy * dt).coerceIn(-maxY, maxY),
                                )
                            }
                        }
                    }
                }
            }

            var everLoaded by remember { mutableStateOf(false) }
            val activeMonInfo = monitors.getOrNull(activeMonitor) ?: monitors.firstOrNull()
            if (activeMonInfo != null && activeMonInfo.width > 0 && activeMonInfo.height > 0) {
                imgAspect = activeMonInfo.width.toFloat() / activeMonInfo.height.toFloat()
            }
            if (currentFrame != null) {
                everLoaded = true
                val w = currentFrame.width.toFloat()
                val h = currentFrame.height.toFloat()
                if (h > 0) imgAspect = w / h
            }
            val helperOutdated = helperConnected == true && helperVersion == null
            val useHardwareH264 = streamPreset.codec == "h264" && helperConnected == true && !helperOutdated
            if (useHardwareH264 && liveFps > 0) everLoaded = true

            Box(
                Modifier.fillMaxSize()
                    .onSizeChanged { containerSize = it }
                    .pointerInput(Unit) {
                        // Three-finger scroll (RustDesk Android: Three-Finger vertical drag →
                        // wheel). Accumulate raw pixel deltas and fire once we've built up
                        // ~40 px — matching the Rust-side divisor (dy/40 = lines) so each
                        // onScroll delivers ≥1 meaningful line rather than firing on every
                        // tiny finger movement.
                        var scrollAccum = 0f
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                // Track finger count first so the canvas-transform handler
                                // (declared after this one) can ignore 3-finger gestures.
                                activePointers = event.changes.count { it.pressed }
                                if (event.changes.size >= 3) {
                                    val dy = event.changes.map { (it.position.y - it.previousPosition.y).toDouble() }.average().toFloat()
                                    scrollAccum += dy
                                    if (kotlin.math.abs(scrollAccum) >= 40f) {
                                        // Inverted: swipe down scrolls content up (natural).
                                        onScroll(-scrollAccum)
                                        scrollAccum = 0f
                                    }
                                    event.changes.forEach { it.consume() }
                                } else {
                                    // Fingers lifted — discard any sub-threshold remainder.
                                    scrollAccum = 0f
                                }
                            }
                        }
                    }
                    .pointerInput(containerSize, imgAspect, inputMode) {
                        if (inputMode != InputMode.Mouse) return@pointerInput
                        // Unified Mouse-mode trackpad gesture handler:
                        //   • Single-finger slide             → move virtual cursor (or drag if dragLock is ON)
                        //   • Tap                             → left click (or release dragLock if ON)
                        //   • Double-tap                      → double click
                        //   • Long-press (~380ms) + lift      → right click
                        //   • Long-press (~380ms) + slide     → HOLD left button & drag window!
                        //   • Double-tap + slide              → HOLD left button & drag window!
                        val slop = viewConfiguration.touchSlop
                        val longPressMs = viewConfiguration.longPressTimeoutMillis.coerceAtMost(420L)
                        val doubleTapMs = viewConfiguration.doubleTapTimeoutMillis.coerceAtMost(240L)

                        fun moveVirtualBy(delta: Offset, holdingLeft: Boolean) {
                            val cw = containerSize.width.toFloat()
                            val ch = containerSize.height.toFloat()
                            if (cw <= 0f || ch <= 0f) return
                            val fitW = if (cw / ch > imgAspect) ch * imgAspect else cw
                            val fitH = if (cw / ch > imgAspect) ch else cw / imgAspect
                            val dx = delta.x / (fitW * scale)
                            val dy = delta.y / (fitH * scale)
                            virtualCursor = Offset(
                                (virtualCursor.x + dx).coerceIn(0f, 1f),
                                (virtualCursor.y + dy).coerceIn(0f, 1f),
                            )
                            onMouse(
                                "mouseMoved",
                                virtualCursor.x,
                                virtualCursor.y,
                                if (holdingLeft) "left" else "none",
                                null,
                                null,
                            )
                        }

                        suspend fun AwaitPointerEventScope.slideCursorUntilUp(
                            id: PointerId,
                            initialPrev: Offset,
                            holdingLeft: Boolean,
                        ) {
                            var prev = initialPrev
                            while (true) {
                                val e = awaitPointerEvent()
                                if (e.changes.count { it.pressed } > 1) break
                                val c = e.changes.firstOrNull { it.id == id } ?: break
                                val delta = c.position - prev
                                prev = c.position
                                if (!c.pressed) break
                                if (delta != Offset.Zero) {
                                    moveVirtualBy(delta, holdingLeft)
                                }
                                c.consume()
                            }
                        }

                        awaitPointerEventScope {
                            while (true) {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val id = down.id
                                val startPos = down.position
                                var pos = startPos
                                var moved = false
                                var multi = false
                                var longPressed = false
                                val startTime = down.uptimeMillis
                                var curTime = startTime

                                // Phase 1: wait for slide, lift, multi-touch, or long-press threshold.
                                while (true) {
                                    val remaining = longPressMs - (curTime - startTime)
                                    val e = if (!moved && !longPressed && remaining > 0)
                                        withTimeoutOrNull(remaining) { awaitPointerEvent() }
                                    else awaitPointerEvent()

                                    if (e == null) {
                                        longPressed = true
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        break
                                    }
                                    if (e.changes.count { it.pressed } > 1) { multi = true; break }
                                    val c = e.changes.firstOrNull { it.id == id } ?: break
                                    curTime = c.uptimeMillis
                                    pos = c.position
                                    if (!c.pressed) break
                                    if ((c.position - startPos).getDistance() > slop) {
                                        moved = true
                                        c.consume()
                                        break
                                    }
                                }

                                if (multi) continue

                                if (longPressed) {
                                    // Long-press armed: lift still → right click; slide → left-button drag!
                                    var dragStarted = false
                                    var prev = startPos
                                    while (true) {
                                        val e = awaitPointerEvent()
                                        if (e.changes.count { it.pressed } > 1) break
                                        val c = e.changes.firstOrNull { it.id == id } ?: break
                                        val delta = c.position - prev
                                        prev = c.position
                                        if (!c.pressed) break
                                        if (!dragStarted && (c.position - startPos).getDistance() > slop) {
                                            dragStarted = true
                                            isDragging = true
                                            if (!dragLock) {
                                                onMouse("mousePressed", virtualCursor.x, virtualCursor.y, "left", null, null)
                                            }
                                            moveVirtualBy(c.position - startPos, true)
                                            c.consume()
                                        } else if (dragStarted) {
                                            if (delta != Offset.Zero) moveVirtualBy(delta, true)
                                            c.consume()
                                        }
                                    }
                                    if (dragStarted) {
                                        isDragging = false
                                        if (!dragLock) {
                                            onMouse("mouseReleased", virtualCursor.x, virtualCursor.y, "left", null, null)
                                        }
                                    } else {
                                        onMouse("mousePressed", virtualCursor.x, virtualCursor.y, "right", null, null)
                                        onMouse("mouseReleased", virtualCursor.x, virtualCursor.y, "right", null, null)
                                    }
                                    continue
                                }

                                if (moved) {
                                    moveVirtualBy(pos - startPos, dragLock)
                                    slideCursorUntilUp(id, pos, dragLock)
                                    continue
                                }

                                // Quick tap: if dragLock was active, tap releases the held left button.
                                if (dragLock) {
                                    onMouse("mouseReleased", virtualCursor.x, virtualCursor.y, "left", null, null)
                                    dragLock = false
                                    continue
                                }

                                // Wait briefly for second tap (double click or double-tap-drag).
                                val second = withTimeoutOrNull(doubleTapMs) {
                                    var d: PointerInputChange? = null
                                    while (d == null) {
                                        val e = awaitPointerEvent()
                                        d = e.changes.firstOrNull { it.pressed && !it.previousPressed }
                                    }
                                    d
                                }

                                if (second == null) {
                                    onMouse("mousePressed", virtualCursor.x, virtualCursor.y, "left", null, null)
                                    onMouse("mouseReleased", virtualCursor.x, virtualCursor.y, "left", null, null)
                                    continue
                                }

                                val id2 = second.id
                                val start2 = second.position
                                var pos2 = start2
                                var moved2 = false
                                while (true) {
                                    val e = awaitPointerEvent()
                                    if (e.changes.count { it.pressed } > 1) break
                                    val c = e.changes.firstOrNull { it.id == id2 } ?: break
                                    pos2 = c.position
                                    if (!c.pressed) break
                                    if ((c.position - start2).getDistance() > slop) {
                                        moved2 = true
                                        c.consume()
                                        break
                                    }
                                }

                                if (moved2) {
                                    isDragging = true
                                    onMouse("mousePressed", virtualCursor.x, virtualCursor.y, "left", null, null)
                                    moveVirtualBy(pos2 - start2, true)
                                    slideCursorUntilUp(id2, pos2, true)
                                    onMouse("mouseReleased", virtualCursor.x, virtualCursor.y, "left", null, null)
                                    isDragging = false
                                } else {
                                    onMouse("mousePressed", virtualCursor.x, virtualCursor.y, "left", null, null)
                                    onMouse("mouseReleased", virtualCursor.x, virtualCursor.y, "left", null, null)
                                    onMouse("mousePressed", virtualCursor.x, virtualCursor.y, "left", null, null)
                                    onMouse("mouseReleased", virtualCursor.x, virtualCursor.y, "left", null, null)
                                }
                            }
                        }
                    }
                    .pointerInput(containerSize, imgAspect, inputMode) {
                        if (inputMode != InputMode.Touch) return@pointerInput
                        // Single-finger touch gesture model:
                        //   • Tap                      → left click
                        //   • Double-tap               → double click
                        //   • Long-press + lift still  → right click
                        //   • Long-press + drag        → HOLD left button & drag window!
                        //   • Double-tap + drag        → HOLD left button & drag window!
                        //   • Plain 1-finger drag      → move cursor (or HOLD left button if dragLock is ON!)
                        val slop = viewConfiguration.touchSlop
                        val longPressMs = viewConfiguration.longPressTimeoutMillis.coerceAtMost(420L)
                        val doubleTapMs = viewConfiguration.doubleTapTimeoutMillis
                        val doubleTapRadius = 48.dp.toPx()

                        fun send(action: String, p: Offset, button: String) {
                            normalize(p, containerSize, imgAspect, scale, offset)?.let {
                                onMouse(action, it.x, it.y, button, null, null)
                            }
                        }
                        fun click(p: Offset) {
                            normalize(p, containerSize, imgAspect, scale, offset)?.let { onTap(it.x, it.y) }
                        }
                        suspend fun AwaitPointerEventScope.dragUntilUp(id: PointerId, from: Offset, button: String): Offset {
                            var pos = from
                            send("mouseMoved", pos, button)
                            while (true) {
                                val e = awaitPointerEvent()
                                if (e.changes.count { it.pressed } > 1) break
                                val c = e.changes.firstOrNull { it.id == id } ?: break
                                pos = c.position
                                if (!c.pressed) break
                                send("mouseMoved", pos, button)
                                c.consume()
                            }
                            return pos
                        }

                        awaitPointerEventScope {
                            var carried: PointerInputChange? = null
                            while (true) {
                                val down = carried ?: awaitFirstDown(requireUnconsumed = false)
                                carried = null
                                val id = down.id
                                val startPos = down.position
                                var pos = startPos
                                var moved = false
                                var multi = false
                                var longPressed = false
                                val startTime = down.uptimeMillis
                                var curTime = startTime

                                // ── Phase 1: classify the first press ──────────────
                                while (true) {
                                    val remaining = longPressMs - (curTime - startTime)
                                    val e = if (!moved && !longPressed && remaining > 0)
                                        withTimeoutOrNull(remaining) { awaitPointerEvent() }
                                    else awaitPointerEvent()

                                    if (e == null) {
                                        longPressed = true
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        break
                                    }
                                    if (e.changes.count { it.pressed } > 1) { multi = true; break }
                                    val c = e.changes.firstOrNull { it.id == id } ?: break
                                    curTime = c.uptimeMillis
                                    pos = c.position
                                    if (!c.pressed) break
                                    if (!moved && (c.position - startPos).getDistance() > slop) {
                                        moved = true
                                        c.consume()
                                        break
                                    }
                                }

                                if (multi) continue

                                if (longPressed) {
                                    // Long-press armed: lift without moving → right click; move → HOLD LEFT & DRAG!
                                    var dragStarted = false
                                    var dragPos = startPos
                                    while (true) {
                                        val e = awaitPointerEvent()
                                        if (e.changes.count { it.pressed } > 1) break
                                        val c = e.changes.firstOrNull { it.id == id } ?: break
                                        dragPos = c.position
                                        if (!c.pressed) break
                                        if (!dragStarted && (c.position - startPos).getDistance() > slop) {
                                            dragStarted = true
                                            isDragging = true
                                            send("mousePressed", startPos, "left")
                                            send("mouseMoved", dragPos, "left")
                                            c.consume()
                                        } else if (dragStarted) {
                                            send("mouseMoved", dragPos, "left")
                                            c.consume()
                                        }
                                    }
                                    if (dragStarted) {
                                        send("mouseReleased", dragPos, "left")
                                        isDragging = false
                                    } else {
                                        send("mousePressed", startPos, "right")
                                        send("mouseReleased", startPos, "right")
                                    }
                                    continue
                                }

                                if (moved) {
                                    if (dragLock) {
                                        isDragging = true
                                        send("mousePressed", startPos, "left")
                                        val end = dragUntilUp(id, pos, "left")
                                        send("mouseReleased", end, "left")
                                        isDragging = false
                                        dragLock = false
                                    } else {
                                        dragUntilUp(id, pos, "none")
                                    }
                                    continue
                                }

                                // Lifted before slop & before long-press → a TAP. Wait briefly
                                // for a second press (double-tap or double-tap-drag).
                                val second = withTimeoutOrNull(doubleTapMs) {
                                    var d: PointerInputChange? = null
                                    while (d == null) {
                                        val e = awaitPointerEvent()
                                        d = e.changes.firstOrNull { it.pressed && !it.previousPressed }
                                    }
                                    d
                                }

                                if (second == null) {
                                    click(startPos)
                                    continue
                                }
                                if ((second.position - startPos).getDistance() > doubleTapRadius) {
                                    click(startPos)
                                    carried = second
                                    continue
                                }

                                val id2 = second.id
                                val start2 = second.position
                                var pos2 = start2
                                var moved2 = false
                                while (true) {
                                    val e = awaitPointerEvent()
                                    if (e.changes.count { it.pressed } > 1) break
                                    val c = e.changes.firstOrNull { it.id == id2 } ?: break
                                    pos2 = c.position
                                    if (!c.pressed) break
                                    if ((c.position - start2).getDistance() > slop) {
                                        moved2 = true
                                        c.consume()
                                        break
                                    }
                                }

                                if (moved2) {
                                    isDragging = true
                                    send("mousePressed", start2, "left")
                                    val end = dragUntilUp(id2, pos2, "left")
                                    send("mouseReleased", end, "left")
                                    isDragging = false
                                } else {
                                    click(startPos)
                                    click(startPos)
                                }
                            }
                        }
                    }
                    .pointerInput(containerSize, imgAspect, inputMode) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            // Only 2-finger gestures zoom/pan the viewport; 1-finger is mouse/touch
                            // control and 3+ fingers is wheel scroll.
                            if (activePointers != 2) return@detectTransformGestures
                            scale = (scale * zoom).coerceIn(1f, 5f)
                            offset = if (scale <= 1.01f) Offset.Zero else offset + pan
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (useHardwareH264) {
                    val hintW = (activeMonInfo?.width ?: streamPreset.maxW).coerceAtMost(streamPreset.maxW)
                    val hintH = (hintW / imgAspect.coerceIn(0.5f, 3.0f)).toInt().coerceAtLeast(360)
                    H264SurfaceView(
                        videoFlow = videoPackets,
                        widthHint = hintW,
                        heightHint = hintH,
                        onNeedKeyframe = onRequestKeyframe,
                        onFpsUpdate = onFpsUpdate,
                        onDecoderTelemetry = onDecoderTelemetry,
                        onRegisterDirectSink = onRegisterDirectSink,
                        modifier = Modifier.aspectRatio(imgAspect.coerceIn(0.5f, 3.0f)),
                    )
                } else if (currentFrame != null) {
                    Image(
                        bitmap = currentFrame.asImageBitmap(),
                        contentDescription = "实时画面",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().graphicsLayer(
                            scaleX = scale, scaleY = scale,
                            translationX = offset.x, translationY = offset.y,
                        ),
                    )
                }

                // Always draw the native Antigravity rainbow virtual cursor on top of BOTH
                // hardware H.264 SurfaceView and JPEG Image when in Mouse mode!
                if (inputMode == InputMode.Mouse && !gameMode) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = if (useHardwareH264) 1f else scale,
                                scaleY = if (useHardwareH264) 1f else scale,
                                translationX = if (useHardwareH264) 0f else offset.x,
                                translationY = if (useHardwareH264) 0f else offset.y,
                            ),
                    ) {
                        val cw = size.width
                        val ch = size.height
                        val fitW = if (cw / ch > imgAspect) ch * imgAspect else cw
                        val fitH = if (cw / ch > imgAspect) ch else cw / imgAspect
                        val bx = (cw - fitW) / 2f
                        val by = (ch - fitH) / 2f
                        val cx = bx + virtualCursor.x * fitW
                        val cy = by + virtualCursor.y * fitH
                        val sizePx = cursorSize.dp.toPx()
                        val offsetYPx = cursorOffsetY.dp.toPx()
                        val hotspotX = 0.502f
                        val hotspotY = 0.042f
                        val pivot = androidx.compose.ui.geometry.Offset(hotspotX * sizePx, hotspotY * sizePx)
                        translate(left = cx - hotspotX * sizePx, top = cy - hotspotY * sizePx + offsetYPx) {
                            rotate(cursorTilt, pivot = pivot) {
                                with(cursorPainter) {
                                    draw(size = androidx.compose.ui.geometry.Size(sizePx, sizePx), alpha = cursorAlpha)
                                }
                            }
                        }
                    }
                }

                if (!useHardwareH264 && (!everLoaded || currentFrame == null)) {
                    WaitingOverlay(everLoaded)
                }
            }

            // Standalone 3D Camera Swipe Overlay (swipe anywhere on screen to rotate 3D camera,
            // without needing virtual gamepad buttons on screen!).
            if (cameraLookMode && !gameMode) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(gameProfile.cameraSensitivity) {
                            awaitPointerEventScope {
                                var activeId: PointerId? = null
                                var startPos = Offset.Zero
                                var lastPos = Offset.Zero
                                var startMs = 0L
                                var moved = false
                                var carryX = 0f
                                var carryY = 0f
                                while (true) {
                                    val event = awaitPointerEvent()
                                    for (change in event.changes) {
                                        val pid = change.id
                                        val pos = change.position
                                        if (change.pressed && !change.previousPressed && activeId == null) {
                                            activeId = pid
                                            startPos = pos
                                            lastPos = pos
                                            startMs = change.uptimeMillis
                                            moved = false
                                            carryX = 0f
                                            carryY = 0f
                                            change.consume()
                                        } else if (change.pressed && pid == activeId) {
                                            val delta = pos - lastPos
                                            lastPos = pos
                                            if (!moved && (pos - startPos).getDistance() > 2.5f) {
                                                moved = true
                                            }
                                            if (moved && delta != Offset.Zero) {
                                                val sens = gameProfile.cameraSensitivity * 2.4f
                                                carryX += delta.x * sens
                                                carryY += delta.y * sens
                                                val sx = carryX.toInt()
                                                val sy = carryY.toInt()
                                                if (sx != 0 || sy != 0) {
                                                    carryX -= sx
                                                    carryY -= sy
                                                    onRelMove(sx, sy)
                                                }
                                            }
                                            change.consume()
                                        } else if (!change.pressed && pid == activeId) {
                                            if (!moved && (change.uptimeMillis - startMs) < 220L) {
                                                onRelButton("left", true)
                                                onRelButton("left", false)
                                            }
                                            activeId = null
                                            change.consume()
                                        }
                                    }
                                }
                            }
                        },
                )
            }

            // Virtual Gamepad / Keyboard Mapping Overlay (Genshin / Star Rail / FPS / Mouse-Lite / Custom)
            if (gameMode) {
                GameOverlay(
                    profile = gameProfile,
                    allProfiles = gameProfiles,
                    editing = editingKeymap,
                    autoMapDrag = cursorFree,
                    gamepadActive = gamepadActive,
                    contentAspect = imgAspect,
                    onProfileChange = onGameProfileChange,
                    onSelectProfile = onSelectGameProfile,
                    onCreateProfile = onCreateGameProfile,
                    onDeleteProfile = onDeleteGameProfile,
                    onResetProfile = onResetGameProfile,
                    onRestoreTouchOverlay = onRestoreTouchOverlay,
                    onFinishEditing = {
                        onGameProfileSave(gameProfile)
                        editingKeymap = false
                    },
                    onKeyHold = onKeyHold,
                    onRelMove = onRelMove,
                    onRelButton = onRelButton,
                    onMouseAbsolute = { type, nx, ny, button ->
                        onMouse(type, nx, ny, button, null, null)
                    },
                    onScroll = onScroll,
                    onTapNormalized = onTap,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Visual indicator when left button is held / dragging a window
            if (isDragging || dragLock) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.88f),
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp),
                ) {
                    Text(
                        text = if (isDragging) "拖拽中…" else if (inputMode == InputMode.Mouse) "左键已按住 · 滑动拖拽" else "拖拽已就绪 · 滑动拖拽",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            } else if (!isFullscreen && inputAuthorized == false) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xD9B91C1C),
                    contentColor = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp),
                ) {
                    Text(
                        text = "仅预览（未配对）· 请在设置扫码或输入6位配对码解锁操控",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            } else if (helperOutdated && !dismissElevationHint) {
                Surface(
                    onClick = { dismissElevationHint = true },
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xE6B45309),
                    contentColor = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp),
                ) {
                    Text(
                        text = "电脑端桌面助手是旧版 · 请右键电脑托盘「重启服务」升级（解锁显卡60fps与3D转视角）×",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            } else if (!isFullscreen && helperConnected == false && !dismissElevationHint) {
                Surface(
                    onClick = { dismissElevationHint = true },
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xD9B45309),
                    contentColor = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp),
                ) {
                    Text(
                        text = "仅窗口预览 · 桌面助手未运行（请用 start-tray.bat 启动）×",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            } else if (!isFullscreen && helperElevated == false && !dismissElevationHint) {
                Surface(
                    onClick = { dismissElevationHint = true },
                    shape = RoundedCornerShape(16.dp),
                    color = if (hostPlatform == "darwin") Color(0xD9B91C1C) else Color(0xCC92400E),
                    contentColor = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp),
                ) {
                    Text(
                        text = if (hostPlatform == "darwin") {
                            "Mac 未授权辅助功能 · 请在系统设置→隐私→辅助功能勾选终端/desktop-helper ×"
                        } else {
                            "普通权限 · 电脑端管理员运行可操控高权限窗口 ×"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            // Floating overlay bar: monitor switcher + zoom reset + fullscreen / HUD controls
            if (!isFullscreen) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (monitors.size > 1) {
                        MonitorSwitcherPill(
                            monitors = monitors,
                            activeMonitor = activeMonitor,
                            onSelect = { idx ->
                                scale = 1f
                                offset = Offset.Zero
                                onSelectMonitor(idx)
                            },
                        )
                    }
                    if (scale > 1.05f) {
                        OverlayChip(label = "1x") {
                            scale = 1f
                            offset = Offset.Zero
                        }
                    }
                    // Compact stream quality preset toggle (no noisy live FPS counter)
                    OverlayChip(label = streamPreset.shortLabel) { onCycleStreamPreset() }
                    // Compact Game Mode trigger (Landscape Fullscreen + Genshin Keymap + 3D Camera Swipe!)
                    Surface(
                        onClick = {
                            preferLandscape = true
                            onSetGameMode(true)
                            if (!isFullscreen) onToggleFullscreen()
                        },
                        shape = RoundedCornerShape(18.dp),
                        color = Color(0xCC2563EB),
                        contentColor = Color.White,
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.32f)),
                    ) {
                        Box(
                            Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Filled.SportsEsports, "游戏键位", modifier = Modifier.size(18.dp))
                        }
                    }
                    Surface(
                        onClick = onToggleFullscreen,
                        shape = RoundedCornerShape(18.dp),
                        color = Color(0xCC1E1E24),
                        contentColor = Color.White,
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(Icons.Filled.Fullscreen, "全屏", modifier = Modifier.size(17.dp))
                            Text("全屏", style = MaterialTheme.typography.labelMedium, color = Color.White, maxLines = 1, softWrap = false)
                        }
                    }
                }
            } else {
                // Fullscreen floating HUD (collapsible so 0 pixels are blocked when desired)
                if (!hudExpanded) {
                    Surface(
                        onClick = { hudExpanded = true },
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.55f),
                        contentColor = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp)
                            .size(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Tune, "展开控制栏", modifier = Modifier.size(20.dp))
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = Color.Black.copy(alpha = 0.68f),
                        contentColor = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp),
                    ) {
                        Row(
                            Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (monitors.size > 1) {
                                MonitorSwitcherPill(
                                    monitors = monitors,
                                    activeMonitor = activeMonitor,
                                    onSelect = { idx ->
                                        scale = 1f
                                        offset = Offset.Zero
                                        onSelectMonitor(idx)
                                    },
                                )
                            }
                            if (scale > 1.05f) {
                                OverlayChip(label = "1x") {
                                    scale = 1f
                                    offset = Offset.Zero
                                }
                            }
                            OverlayChip(label = streamPreset.shortLabel) { onCycleStreamPreset() }
                            IconButton(
                                onClick = onToggleAudio,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    if (audioEnabled) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                                    if (audioEnabled) "关闭电脑声音" else "开启电脑声音",
                                    tint = if (audioEnabled) Color(0xFF34D399) else Color.White.copy(alpha = 0.55f),
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    val next = !gameMode
                                    onSetGameMode(next)
                                    if (!next) editingKeymap = false
                                },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    Icons.Filled.SportsEsports,
                                    "开关游戏虚拟键位",
                                    tint = if (gameMode) Color(0xFF38BDF8) else Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            if (gameMode) {
                                var profileMenuOpen by remember { mutableStateOf(false) }
                                Box {
                                    OverlayChip(label = "${gameProfile.icon} ${gameProfile.presetName} ▾") {
                                        profileMenuOpen = true
                                    }
                                    DropdownMenu(
                                        expanded = profileMenuOpen,
                                        onDismissRequest = { profileMenuOpen = false },
                                    ) {
                                        gameProfiles.forEach { p ->
                                            val isCur = p.id == gameProfile.id
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = if (isCur) "${p.icon} ${p.presetName} ✓" else "${p.icon} ${p.presetName}",
                                                        color = if (isCur) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                                    )
                                                },
                                                onClick = {
                                                    profileMenuOpen = false
                                                    onSelectGameProfile(p.id)
                                                },
                                            )
                                        }
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        if (editingKeymap) onGameProfileSave(gameProfile)
                                        editingKeymap = !editingKeymap
                                    },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        Icons.Filled.Edit,
                                        "自定义键位布局",
                                        tint = if (editingKeymap) Color(0xFFFBBF24) else Color.White,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onSetMouseMode(inputMode == InputMode.Touch) },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    if (inputMode == InputMode.Touch) Icons.Filled.TouchApp else Icons.Filled.Mouse,
                                    "切换触控/鼠标",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(
                                onClick = toggleDragLock,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    Icons.Filled.PanTool,
                                    "按住左键拖拽",
                                    tint = if (dragLock || isDragging) MaterialTheme.colorScheme.primary else Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(
                                onClick = { showFullscreenKeyboard = !showFullscreenKeyboard },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Keyboard,
                                    "快捷键盘",
                                    tint = if (showFullscreenKeyboard) MaterialTheme.colorScheme.primary else Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(
                                onClick = { preferLandscape = !preferLandscape },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    Icons.Filled.ScreenRotation,
                                    "横竖屏切换",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(
                                onClick = { hudExpanded = false },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    Icons.Filled.KeyboardArrowUp,
                                    "收起浮窗",
                                    tint = Color.White.copy(alpha = 0.85f),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    if (editingKeymap) {
                                        onGameProfileSave(gameProfile)
                                        editingKeymap = false
                                    }
                                    onSetGameMode(false)
                                    onToggleFullscreen()
                                },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    Icons.Filled.FullscreenExit,
                                    "退出全屏",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        if (!isFullscreen || showFullscreenKeyboard) {
            ControlBar(
                inputMode = inputMode,
                onModeChange = { onSetMouseMode(it == InputMode.Mouse) },
                dragLock = dragLock || isDragging,
                onToggleDragLock = toggleDragLock,
                autoRefresh = autoRefresh,
                isFullscreen = isFullscreen,
                onToggleFullscreen = onToggleFullscreen,
                onScroll = onScroll,
                onSubmit = onSubmit,
                onKey = onKey,
                onToggleAuto = onToggleAuto,
                onRefresh = onRefresh,
            )
        }
    }
}

@Composable
private fun MonitorSwitcherPill(
    monitors: List<MonitorInfo>,
    activeMonitor: Int,
    onSelect: (Int) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xCC1E1E24),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
    ) {
        Row(
            Modifier.padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            monitors.forEachIndexed { i, mon ->
                val selected = mon.index == activeMonitor
                Surface(
                    onClick = { onSelect(mon.index) },
                    shape = RoundedCornerShape(14.dp),
                    color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                ) {
                    Text(
                        text = if (mon.primary) "屏${i + 1}·主" else "屏${i + 1}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) MaterialTheme.colorScheme.onPrimary else Color.White.copy(alpha = 0.88f),
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun OverlayChip(label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = Color.Black.copy(alpha = 0.62f),
        contentColor = Color.White,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun ControlBar(
    inputMode: InputMode,
    onModeChange: (InputMode) -> Unit,
    dragLock: Boolean,
    onToggleDragLock: () -> Unit,
    autoRefresh: Boolean,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    onScroll: (Float) -> Unit,
    onSubmit: (String) -> Unit,
    onKey: (key: String, ctrl: Boolean, alt: Boolean, shift: Boolean, meta: Boolean) -> Unit,
    onToggleAuto: () -> Unit,
    onRefresh: () -> Unit,
) {
    var text by remember { mutableStateOf("") }

    // Sticky modifiers (RustDesk-style): tap to arm, stays armed until tapped off,
    // and applies to every key fired — including Tab/Esc/arrows and typed letters.
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var shift by remember { mutableStateOf(false) }
    var meta by remember { mutableStateOf(false) }
    val anyMod = ctrl || alt || shift || meta
    val fire: (String) -> Unit = { key -> onKey(key, ctrl, alt, shift, meta) }

    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            // Sticky modifier + special-key row (horizontally scrollable).
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModChip("Ctrl", ctrl) { ctrl = !ctrl }
                ModChip("Alt", alt) { alt = !alt }
                ModChip("Shift", shift) { shift = !shift }
                ModChip("Win", meta) { meta = !meta }
                Spacer(Modifier.width(2.dp))
                KeyChip("Tab") { fire("Tab") }
                KeyChip("Esc") { fire("Escape") }
                KeyChip("↑") { fire("ArrowUp") }
                KeyChip("↓") { fire("ArrowDown") }
                KeyChip("←") { fire("ArrowLeft") }
                KeyChip("→") { fire("ArrowRight") }
                KeyChip("Del") { fire("Delete") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(if (anyMod) "修饰键已锁定，请输入按键…" else "输入文本到当前焦点…") },
                    shape = RoundedCornerShape(16.dp),
                    maxLines = 4,
                )
                Spacer(Modifier.width(6.dp))
                IconButton(
                    onClick = { if (text.isNotBlank()) { onSubmit(text); text = "" } },
                    enabled = text.isNotBlank(),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, "发送并回车", tint = MaterialTheme.colorScheme.primary)
                }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { onModeChange(if (inputMode == InputMode.Touch) InputMode.Mouse else InputMode.Touch) }, modifier = Modifier.size(40.dp)) {
                    Icon(
                        if (inputMode == InputMode.Touch) Icons.Filled.TouchApp else Icons.Filled.Mouse,
                        "切换触控/鼠标模式"
                    )
                }
                IconButton(onClick = onToggleDragLock, modifier = Modifier.size(40.dp)) {
                    Icon(
                        Icons.Filled.PanTool,
                        "按住左键拖拽",
                        tint = if (dragLock) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onToggleFullscreen, modifier = Modifier.size(40.dp)) {
                    Icon(
                        if (isFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                        if (isFullscreen) "退出全屏" else "全屏显示",
                    )
                }
                IconButton(onClick = onToggleAuto, modifier = Modifier.size(40.dp)) {
                    Icon(
                        if (autoRefresh) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        if (autoRefresh) "暂停实时画面" else "恢复实时画面",
                    )
                }
                IconButton(onClick = onRefresh, modifier = Modifier.size(40.dp)) { Icon(Icons.Filled.Refresh, "刷新") }
                IconButton(onClick = { onScroll(-400f) }, modifier = Modifier.size(40.dp)) { Icon(Icons.Filled.KeyboardArrowUp, "向上滚动") }
                IconButton(onClick = { onScroll(400f) }, modifier = Modifier.size(40.dp)) { Icon(Icons.Filled.KeyboardArrowDown, "向下滚动") }
                IconButton(onClick = { fire("Enter") }, modifier = Modifier.size(40.dp)) { Icon(Icons.AutoMirrored.Filled.KeyboardReturn, "回车") }
                IconButton(onClick = { fire("Backspace") }, modifier = Modifier.size(40.dp)) { Icon(Icons.Filled.Backspace, "退格") }
                Surface(
                    onClick = { fire("Escape") },
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Text(
                        "Esc",
                        maxLines = 1,
                        softWrap = false,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    )
                }
            }
        }
    }
}

/** A sticky modifier chip — highlighted while armed. */
@Composable
private fun ModChip(label: String, active: Boolean, onToggle: () -> Unit) {
    Surface(
        onClick = onToggle,
        shape = RoundedCornerShape(10.dp),
        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(label, modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp), style = MaterialTheme.typography.labelLarge)
    }
}

/** A momentary special-key chip (fires with whatever modifiers are armed). */
@Composable
private fun KeyChip(label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(label, modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp), style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun WaitingOverlay(everLoaded: Boolean) {
    Column(
        Modifier.fillMaxSize().padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Filled.DesktopWindows, null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.size(14.dp))
        Text(
            if (everLoaded) "实时画面已暂停" else "等待 Antigravity 窗口画面",
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.titleSmall,
        )
        Spacer(Modifier.size(6.dp))
        Text(
            "暂未收到画面帧。请确认电脑上的 Antigravity 窗口已打开且未被最小化——最小化的窗口无法被采集。",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

/** Map a tap in container coords to image-normalised (0..1), undoing zoom/pan + Fit letterbox. */
private fun normalize(tap: Offset, cont: IntSize, aspect: Float, scale: Float, offset: Offset): Offset? {
    if (cont.width == 0 || cont.height == 0) return null
    val cw = cont.width.toFloat(); val ch = cont.height.toFloat()
    val cx = cw / 2; val cy = ch / 2
    // undo graphicsLayer (transformOrigin = center)
    val lx = cx + (tap.x - cx - offset.x) / scale
    val ly = cy + (tap.y - cy - offset.y) / scale
    // fitted (ContentScale.Fit) image rect within the container
    val contAspect = cw / ch
    val fitW: Float; val fitH: Float
    if (contAspect > aspect) { fitH = ch; fitW = ch * aspect } else { fitW = cw; fitH = cw / aspect }
    val bx = (cw - fitW) / 2; val by = (ch - fitH) / 2
    val nx = (lx - bx) / fitW; val ny = (ly - by) / fitH
    if (nx < 0f || nx > 1f || ny < 0f || ny > 1f) return null
    return Offset(nx, ny)
}
