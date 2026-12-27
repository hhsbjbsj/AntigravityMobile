package de.xyourp.antigravitymobile.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.roundToInt

private data class RemoteKeySpec(
    val key: String,
    val ctrl: Boolean = false,
    val alt: Boolean = false,
    val shift: Boolean = false,
)

private fun parseAccent(hex: String): Color = runCatching {
    Color(android.graphics.Color.parseColor(hex))
}.getOrDefault(Color(0xFF38BDF8))

/**
 * Moonlight/Genshin-style multi-touch virtual gamepad & keyboard mapping overlay.
 *
 * Play mode:
 * - Simultaneous independent multi-touch pointers for WASD 360° joystick, holdable
 *   combat/skill buttons (left/right click, E, Q, Space, 1-4, etc.), and free 3D
 *   camera panning (`RelMove`) on any empty area of the screen.
 *
 * Edit mode:
 * - Drag any button or joystick anywhere, resize, rebind keys, add/delete buttons,
 *   adjust camera sensitivity & opacity, or switch between Genshin / FPS presets.
 */
@Composable
fun GameOverlay(
    profile: GameOverlayProfile,
    allProfiles: List<GameOverlayProfile> = defaultGameProfiles(),
    editing: Boolean,
    autoMapDrag: Boolean = false,
    gamepadActive: Boolean = false,
    contentAspect: Float = 16f / 9f,
    onProfileChange: (GameOverlayProfile) -> Unit,
    onSelectProfile: (String) -> Unit = {},
    onCreateProfile: () -> Unit = {},
    onDeleteProfile: (String) -> Unit = {},
    onResetProfile: () -> Unit = {},
    onRestoreTouchOverlay: () -> Unit = {},
    onFinishEditing: () -> Unit,
    onKeyHold: (key: String, down: Boolean, ctrl: Boolean, alt: Boolean, shift: Boolean) -> Unit,
    onRelMove: (dx: Int, dy: Int) -> Unit,
    onRelButton: (button: String, down: Boolean) -> Unit,
    onMouseAbsolute: (type: String, nx: Float, ny: Float, button: String) -> Unit = { _, _, _, _ -> },
    onScroll: (deltaY: Float) -> Unit = {},
    onTapNormalized: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val latestProfile by rememberUpdatedState(profile)
    val latestAutoMapDrag by rememberUpdatedState(autoMapDrag)
    val latestAspect by rememberUpdatedState(contentAspect.coerceIn(0.5f, 3.0f))
    val latestOnKeyHold by rememberUpdatedState(onKeyHold)
    val latestOnRelMove by rememberUpdatedState(onRelMove)
    val latestOnRelButton by rememberUpdatedState(onRelButton)
    val latestOnMouseAbs by rememberUpdatedState(onMouseAbsolute)
    val latestOnScroll by rememberUpdatedState(onScroll)
    val latestOnTap by rememberUpdatedState(onTapNormalized)

    // Visual pressed state per control id + joystick thumb offset (-1..1).
    // Kept as a State object read ONLY inside Canvas draw phase so 120-240Hz thumb
    // movement while walking triggers ZERO Compose recompositions across buttons!
    val pressedIds = remember { mutableStateMapOf<String, Boolean>() }
    val pressedAtMs = remember { HashMap<String, Long>() }
    val joyKnobState = remember { mutableStateOf(Offset.Zero) }
    val joySprintingState = remember { mutableStateOf(false) }
    var selectedEditId by remember { mutableStateOf<String?>(null) }
    var drawerExpanded by remember(profile.id) { mutableStateOf(false) }

    // Track currently held remote keys & mouse buttons so we ALWAYS release cleanly on exit/pause
    val heldKeys = remember { linkedSetOf<RemoteKeySpec>() }
    val heldMouseButtons = remember { linkedSetOf<String>() }
    val longPressJobs = remember { HashMap<String, Job>() }
    val comboJobs = remember { HashMap<String, Job>() }
    val comboFiredIds = remember { HashSet<String>() }
    val activeItemSpecs = remember { HashMap<String, RemoteKeySpec>() }
    // Latched hold keys (e.g. Honkai Star Rail & Genshin Tab Quick Wheel):
    // short-tap latches Tab held open so you can freely pick any wheel slice with 1 finger,
    // and auto-releases right after you pick a slice (or tap Tab again)!
    val latchedIds = remember { mutableStateMapOf<String, Boolean>() }
    val latchedKeyById = remember { HashMap<String, String>() }
    val latchClosingIds = remember { HashSet<String>() }

    fun setRemoteSpec(spec: RemoteKeySpec, down: Boolean) {
        if (spec.key.isBlank()) return
        if (down) {
            if (heldKeys.add(spec)) latestOnKeyHold(spec.key, true, spec.ctrl, spec.alt, spec.shift)
        } else {
            if (heldKeys.remove(spec)) latestOnKeyHold(spec.key, false, spec.ctrl, spec.alt, spec.shift)
        }
    }

    fun setRemoteKey(key: String, down: Boolean) = setRemoteSpec(RemoteKeySpec(key), down)

    fun setRemoteMouse(button: String, down: Boolean) {
        if (down) {
            if (heldMouseButtons.add(button)) latestOnRelButton(button, true)
        } else {
            if (heldMouseButtons.remove(button)) latestOnRelButton(button, false)
        }
    }

    /**
     * Fires a real-human timed modifier chord (e.g. Genshin Alt+1~4 quick-swap Burst):
     *   1. Modifier DOWN (45ms lead so Unity/Genshin latches Alt across 2-3 game frames!)
     *   2. Target key DOWN (held 70ms = ~4 frames so game never drops the chord)
     *   3. Target key UP -> 25ms -> Modifier UP (immediately hides Genshin's Alt cursor!)
     */
    fun fireTimedCombo(
        itemId: String,
        key: String,
        ctrl: Boolean = false,
        alt: Boolean = false,
        shift: Boolean = false,
    ) {
        comboJobs.remove(itemId)?.cancel()
        comboFiredIds.add(itemId)
        comboJobs[itemId] = coroutineScope.launch {
            if (ctrl) setRemoteKey("Ctrl", true)
            if (alt) setRemoteKey("Alt", true)
            if (shift) setRemoteKey("Shift", true)
            delay(45L)
            setRemoteKey(key, true)
            delay(70L)
            setRemoteKey(key, false)
            delay(25L)
            if (shift) setRemoteKey("Shift", false)
            if (alt) setRemoteKey("Alt", false)
            if (ctrl) setRemoteKey("Ctrl", false)
            comboJobs.remove(itemId)
        }
    }

    /** Zero-space Genshin Alt+1~4 burst: quick tap sends 1..4; holding >=220ms fires timed Alt+1..4 Burst! */
    fun isGenshinQuickBurstSlot(item: VirtualControlItem): Boolean {
        return latestProfile.id == "genshin" &&
            item.kind == "key" &&
            !item.ctrl && !item.alt && !item.shift &&
            item.key in setOf("1", "2", "3", "4")
    }

    /** Wheel/radial menu hold keys (Tab in HSR & Genshin) support 1-tap latch-open + 2-finger hold! */
    fun isLatchableHoldKey(item: VirtualControlItem): Boolean {
        return item.kind == "key" &&
            !item.ctrl && !item.alt && !item.shift &&
            item.key.equals("Tab", ignoreCase = true)
    }

    fun releaseLatchedKeysAfterSelection() {
        if (latchedIds.isEmpty()) return
        val toRelease = latchedKeyById.entries.toList()
        latchedIds.clear()
        latchedKeyById.clear()
        coroutineScope.launch {
            delay(95L)
            toRelease.forEach { (id, keyName) ->
                pressedIds.remove(id)
                setRemoteKey(keyName, false)
            }
        }
    }

    fun pressControlItem(item: VirtualControlItem) {
        if (isLatchableHoldKey(item) && latchedIds[item.id] == true) {
            // Second tap on an already-latched wheel key -> close wheel immediately!
            latchedIds.remove(item.id)
            val keyName = latchedKeyById.remove(item.id) ?: item.key
            latchClosingIds.add(item.id)
            pressedIds.remove(item.id)
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            setRemoteKey(keyName, false)
            return
        }
        pressedIds[item.id] = true
        pressedAtMs[item.id] = android.os.SystemClock.uptimeMillis()
        comboFiredIds.remove(item.id)
        latchClosingIds.remove(item.id)
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (isGenshinQuickBurstSlot(item)) {
            longPressJobs.remove(item.id)?.cancel()
            activeItemSpecs.remove(item.id)
            setRemoteSpec(RemoteKeySpec(item.key), false)
            longPressJobs[item.id] = coroutineScope.launch {
                delay(220L)
                if (pressedAtMs[item.id] != null) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    fireTimedCombo(item.id, item.key, alt = true)
                }
            }
            return
        }
        if (item.kind == "key" && (item.ctrl || item.alt || item.shift)) {
            fireTimedCombo(item.id, item.key, item.ctrl, item.alt, item.shift)
            return
        }
        when (item.kind) {
            "mouse_left" -> setRemoteMouse("left", true)
            "mouse_right" -> setRemoteMouse("right", true)
            else -> {
                val spec = RemoteKeySpec(item.key)
                activeItemSpecs[item.id] = spec
                setRemoteSpec(spec, true)
            }
        }
    }

    fun releaseButtonWithMinHold(item: VirtualControlItem) {
        val downAt = pressedAtMs.remove(item.id) ?: 0L
        if (latchClosingIds.remove(item.id)) {
            pressedIds.remove(item.id)
            return
        }
        val pendingJob = longPressJobs.remove(item.id)
        if (pendingJob != null && pendingJob.isActive) {
            // Lifted before 220ms long-press threshold -> fire crisp normal 1/2/3/4 character swap!
            pendingJob.cancel()
            val tapSpec = RemoteKeySpec(item.key)
            setRemoteSpec(tapSpec, true)
            coroutineScope.launch {
                delay(65L)
                if (pressedAtMs[item.id] == null) {
                    pressedIds.remove(item.id)
                    setRemoteSpec(tapSpec, false)
                }
            }
            return
        }
        if (comboFiredIds.remove(item.id)) {
            // Timed combo self-releases Alt + key cleanly in 140ms; just clear button visual state!
            pressedIds.remove(item.id)
            return
        }
        val elapsed = android.os.SystemClock.uptimeMillis() - downAt
        if (isLatchableHoldKey(item) && elapsed < 320L) {
            // Short tap on Tab (轮盘): keep Tab HELD DOWN so the radial wheel stays open for 1-finger selection!
            latchedIds[item.id] = true
            latchedKeyById[item.id] = item.key
            pressedIds[item.id] = true
            return
        }
        val activeSpec = activeItemSpecs.remove(item.id) ?: RemoteKeySpec(item.key)
        val remaining = (65L - elapsed).coerceAtLeast(0L)
        if (remaining == 0L) {
            pressedIds.remove(item.id)
            when (item.kind) {
                "mouse_left" -> setRemoteMouse("left", false)
                "mouse_right" -> setRemoteMouse("right", false)
                else -> setRemoteSpec(activeSpec, false)
            }
        } else {
            // Keep key/button held for at least 65ms (~4 game frames) so Unity/Genshin Impact
            // NEVER misses quick touchscreen taps!
            coroutineScope.launch {
                delay(remaining)
                if (pressedAtMs[item.id] == null) {
                    pressedIds.remove(item.id)
                    when (item.kind) {
                        "mouse_left" -> setRemoteMouse("left", false)
                        "mouse_right" -> setRemoteMouse("right", false)
                        else -> setRemoteSpec(activeSpec, false)
                    }
                }
            }
        }
    }

    /**
     * Releases ONLY exploration movement keys (WASD / Shift) when entering HSR combat/UI cursor-free mode.
     * Crucially keeps held UI keys like Tab (Quick Wheel) & Alt alive so opening the radial wheel
     * (which unlocks the OS cursor!) NEVER auto-releases Tab and slams the wheel shut!
     */
    fun releaseExplorationKeys() {
        listOf("w", "a", "s", "d", "Shift").forEach { setRemoteKey(it, false) }
        joyKnobState.value = Offset.Zero
        joySprintingState.value = false
    }

    fun releaseAllHeld() {
        longPressJobs.values.forEach { it.cancel() }
        longPressJobs.clear()
        comboJobs.values.forEach { it.cancel() }
        comboJobs.clear()
        comboFiredIds.clear()
        latchedIds.clear()
        latchedKeyById.clear()
        latchClosingIds.clear()
        activeItemSpecs.clear()
        heldKeys.toList().forEach { setRemoteSpec(it, false) }
        heldMouseButtons.toList().forEach { setRemoteMouse(it, false) }
        pressedIds.clear()
        pressedAtMs.clear()
        joyKnobState.value = Offset.Zero
        joySprintingState.value = false
    }

    // Smart HSR / Mouse-Lite UI mode: when PC cursor is free (turn-based combat, Simulated Universe,
    // menus, dialogue), hide exploration buttons so native game UI is 100% unobstructed & clickable!
    val uiFreeMode = !editing && profile.hideOnFreeCursor && autoMapDrag
    val hideForGamepad = !editing && gamepadActive
    val latestUiFreeMode by rememberUpdatedState(uiFreeMode)
    val latestHideForGamepad by rememberUpdatedState(hideForGamepad)

    LaunchedEffect(uiFreeMode) {
        if (uiFreeMode) {
            releaseExplorationKeys()
        }
    }

    LaunchedEffect(hideForGamepad) {
        if (hideForGamepad) {
            releaseAllHeld()
        }
    }

    LaunchedEffect(profile.id) {
        releaseAllHeld()
    }

    DisposableEffect(editing) {
        if (editing) releaseAllHeld()
        onDispose { releaseAllHeld() }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val widthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val heightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)

        // ── VISUAL LAYER: Render on-screen (non-drawer) virtual buttons & joystick FIRST ──
        val onScreenItems = profile.items.filter { !it.inDrawer }
        val drawerItems = profile.items.filter { it.inDrawer }
        val visibleItems = when {
            hideForGamepad -> emptyList()
            uiFreeMode -> onScreenItems.filter { it.keepVisibleInUi }
            else -> onScreenItems
        }
        visibleItems.forEach { item ->
            val sizeDp = item.sizeDp.dp
            val sizePx = with(density) { sizeDp.toPx() }
            val leftPx = (item.x * widthPx - sizePx / 2f).roundToInt()
            val topPx = (item.y * heightPx - sizePx / 2f).roundToInt()
            val isPressed = pressedIds[item.id] == true
            val isSelected = editing && selectedEditId == item.id
            val accent = parseAccent(item.accentHex)

            val editModifier = if (editing) {
                Modifier
                    .clickable { selectedEditId = item.id }
                    .pointerInput(item.id, widthPx, heightPx) {
                        detectDragGestures(
                            onDragStart = { selectedEditId = item.id },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val updated = latestProfile.items.map { cur ->
                                    if (cur.id == item.id) {
                                        cur.copy(
                                            x = (cur.x + dragAmount.x / widthPx).coerceIn(0.04f, 0.96f),
                                            y = (cur.y + dragAmount.y / heightPx).coerceIn(0.06f, 0.94f),
                                        )
                                    } else cur
                                }
                                onProfileChange(latestProfile.copy(items = updated))
                            },
                        )
                    }
            } else {
                Modifier
            }

            if (item.kind == "joystick") {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(leftPx, topPx) }
                        .size(sizeDp)
                        .then(editModifier),
                    contentAlignment = Alignment.Center,
                ) {
                    val alpha = if (editing) 0.92f else profile.opacity
                    Canvas(Modifier.fillMaxSize()) {
                        val r = size.minDimension / 2f
                        val knob = joyKnobState.value
                        val sprintingGlow = profile.autoSprint && isPressed && joySprintingState.value
                        val ringColor = when {
                            isSelected -> Color(0xFFFBBF24)
                            sprintingGlow -> Color(0xFF22C55E)
                            else -> accent
                        }
                        drawCircle(
                            color = Color.Black.copy(alpha = 0.34f * alpha),
                            radius = r,
                        )
                        drawCircle(
                            color = ringColor.copy(alpha = (if (isPressed || isSelected) 0.95f else 0.55f) * alpha),
                            radius = r - 2.dp.toPx(),
                            style = Stroke(width = if (isSelected || sprintingGlow) 3.dp.toPx() else 2.dp.toPx()),
                        )
                        val knobR = r * 0.36f
                        val knobCenter = Offset(
                            center.x + knob.x * (r - knobR),
                            center.y + knob.y * (r - knobR),
                        )
                        drawCircle(
                            color = (if (sprintingGlow) Color(0xFF22C55E) else accent).copy(alpha = (if (isPressed) 0.85f else 0.50f) * alpha),
                            radius = knobR,
                            center = knobCenter,
                        )
                        drawCircle(
                            color = Color.White.copy(alpha = 0.85f * alpha),
                            radius = knobR,
                            center = knobCenter,
                            style = Stroke(width = 2.dp.toPx()),
                        )
                    }
                    if (!isPressed) {
                        Text(
                            text = "WASD",
                            color = Color.White.copy(alpha = 0.65f * alpha),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            } else {
                val alpha = if (editing) 0.95f else profile.opacity
                val bgColor = if (isPressed) {
                    accent.copy(alpha = 0.82f)
                } else {
                    Color(0xFF0F172A).copy(alpha = 0.58f * alpha)
                }
                val borderColor = if (isSelected) {
                    Color(0xFFFBBF24)
                } else {
                    accent.copy(alpha = (if (isPressed) 1f else 0.72f) * alpha)
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .offset { IntOffset(leftPx, topPx) }
                        .size(sizeDp)
                        .clip(CircleShape)
                        .background(bgColor, CircleShape)
                        .border(if (isSelected) 2.5.dp else 1.5.dp, borderColor, CircleShape)
                        .then(editModifier)
                        .padding(4.dp),
                ) {
                    Text(
                        text = item.label,
                        color = Color.White.copy(alpha = if (isPressed) 1f else (0.92f * alpha).coerceAtLeast(0.45f)),
                        fontSize = if (item.sizeDp >= 64f) 15.sp else if (item.label.length >= 3) 11.sp else 13.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                }
            }
        }

        // ── PLAY MODE: Unified multi-touch pointer dispatcher ON TOP of all visual buttons ──
        if (!editing) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(widthPx, heightPx) {
                        val btnPointers = HashMap<PointerId, VirtualControlItem>()
                        var joyPointer: PointerId? = null
                        var joyCenter = Offset.Zero
                        var joyRadius = 100f
                        var joyItemId = ""
                        var joyAutoSprinting = false

                        var camPointer: PointerId? = null
                        var camLastPos = Offset.Zero
                        var camStartPos = Offset.Zero
                        var camStartMs = 0L
                        var camMoved = false
                        var camDragActive = false // true when dragging map/UI with left button held!
                        var camCarryX = 0f
                        var camCarryY = 0f
                        var scrollAccum = 0f

                        // Map touch coordinates accurately onto the centered 16:9 video area
                        // (so 20:9 phone pillarboxes never shift map/waypoint taps!).
                        fun normX(px: Float): Float {
                            val asp = latestAspect
                            val fitW = if (widthPx / heightPx > asp) heightPx * asp else widthPx
                            val bx = (widthPx - fitW) / 2f
                            return ((px - bx) / fitW).coerceIn(0f, 1f)
                        }
                        fun normY(px: Float): Float {
                            val asp = latestAspect
                            val fitH = if (widthPx / heightPx > asp) heightPx else widthPx / asp
                            val by = (heightPx - fitH) / 2f
                            return ((px - by) / fitH).coerceIn(0f, 1f)
                        }

                        fun updateJoystick(pos: Offset) {
                            val d = pos - joyCenter
                            val dist = hypot(d.x, d.y)
                            val clamped = if (dist > joyRadius && dist > 0f) {
                                Offset(d.x / dist * joyRadius, d.y / dist * joyRadius)
                            } else d
                            val nx = (clamped.x / joyRadius).coerceIn(-1f, 1f)
                            val ny = (clamped.y / joyRadius).coerceIn(-1f, 1f)
                            joyKnobState.value = Offset(nx, ny)
                            val dead = 0.24f
                            setRemoteKey("w", ny < -dead)
                            setRemoteKey("s", ny > dead)
                            setRemoteKey("a", nx < -dead)
                            setRemoteKey("d", nx > dead)
                            // Unclamped distance ratio:
                            // - Star Rail (no stamina bar): triggers easily near outer ring (>= 0.84)
                            // - Genshin / stamina games: requires deliberately pushing BEYOND the joystick
                            //   rim (>= 1.25x radius) so normal walking never wastes stamina!
                            val rawMag = if (joyRadius > 0f) dist / joyRadius else 0f
                            val isHsr = latestProfile.id == "hsr"
                            val triggerMag = if (isHsr) 0.84f else 1.25f
                            val releaseMag = if (isHsr) 0.70f else 0.98f
                            if (latestProfile.autoSprint) {
                                if (rawMag >= triggerMag && !joyAutoSprinting) {
                                    joyAutoSprinting = true
                                    joySprintingState.value = true
                                    setRemoteKey("Shift", true)
                                } else if (rawMag < releaseMag && joyAutoSprinting) {
                                    joyAutoSprinting = false
                                    joySprintingState.value = false
                                    setRemoteKey("Shift", false)
                                }
                            } else if (joyAutoSprinting) {
                                joyAutoSprinting = false
                                joySprintingState.value = false
                                setRemoteKey("Shift", false)
                            }
                        }

                        fun releaseJoystick() {
                            joyPointer = null
                            if (joyItemId.isNotEmpty()) pressedIds.remove(joyItemId)
                            joyKnobState.value = Offset.Zero
                            joySprintingState.value = false
                            setRemoteKey("w", false)
                            setRemoteKey("s", false)
                            setRemoteKey("a", false)
                            setRemoteKey("d", false)
                            if (joyAutoSprinting) {
                                joyAutoSprinting = false
                                setRemoteKey("Shift", false)
                            }
                        }

                        fun hitTest(pos: Offset): VirtualControlItem? {
                            if (latestHideForGamepad) return null
                            val rawItems = latestProfile.items.filter { !it.inDrawer }
                            val items = if (latestUiFreeMode) rawItems.filter { it.keepVisibleInUi } else rawItems
                            var bestBtn: VirtualControlItem? = null
                            var bestDist = Float.MAX_VALUE
                            for (item in items) {
                                if (item.kind == "joystick") continue
                                val cx = item.x * widthPx
                                val cy = item.y * heightPx
                                val r = with(density) { (item.sizeDp * 0.62f).dp.toPx() }
                                val dist = hypot(pos.x - cx, pos.y - cy)
                                if (dist <= r && dist < bestDist) {
                                    bestDist = dist
                                    bestBtn = item
                                }
                            }
                            if (bestBtn != null) return bestBtn
                            for (item in items) {
                                if (item.kind != "joystick") continue
                                val cx = item.x * widthPx
                                val cy = item.y * heightPx
                                val r = with(density) { (item.sizeDp * 0.68f).dp.toPx() }
                                if (hypot(pos.x - cx, pos.y - cy) <= r) return item
                            }
                            return null
                        }

                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                // Two-finger vertical drag on empty space zooms the map in/out (zero extra buttons!).
                                val pressedChanges = event.changes.filter { it.pressed }
                                if (pressedChanges.size == 2 && joyPointer == null && btnPointers.isEmpty()) {
                                    if (camDragActive) {
                                        latestOnMouseAbs("mouseReleased", normX(camLastPos.x), normY(camLastPos.y), "left")
                                        camDragActive = false
                                    }
                                    camPointer = null
                                    val dy = pressedChanges.map { (it.position.y - it.previousPosition.y).toDouble() }.average().toFloat()
                                    scrollAccum += dy
                                    if (kotlin.math.abs(scrollAccum) >= 32f) {
                                        latestOnScroll(-scrollAccum)
                                        scrollAccum = 0f
                                    }
                                    event.changes.forEach { it.consume() }
                                    continue
                                } else {
                                    scrollAccum = 0f
                                }

                                for (change in event.changes) {
                                    val pid = change.id
                                    val pos = change.position

                                    // Pointer DOWN
                                    if (change.pressed && !change.previousPressed) {
                                        val hit = hitTest(pos)
                                        if (hit != null) {
                                            change.consume()
                                            if (hit.kind == "joystick" && joyPointer == null) {
                                                joyPointer = pid
                                                joyItemId = hit.id
                                                joyCenter = Offset(hit.x * widthPx, hit.y * heightPx)
                                                joyRadius = with(density) { (hit.sizeDp * 0.45f).dp.toPx() }.coerceAtLeast(48f)
                                                pressedIds[hit.id] = true
                                                updateJoystick(pos)
                                            } else if (hit.kind != "joystick") {
                                                btnPointers[pid] = hit
                                                pressControlItem(hit)
                                            }
                                        } else if (camPointer == null) {
                                            camPointer = pid
                                            camLastPos = pos
                                            camStartPos = pos
                                            camStartMs = change.uptimeMillis
                                            camMoved = false
                                            camDragActive = false
                                            camCarryX = 0f
                                            camCarryY = 0f
                                            change.consume()
                                        }
                                        continue
                                    }

                                    // Pointer MOVE
                                    if (change.pressed) {
                                        if (pid == joyPointer) {
                                            updateJoystick(pos)
                                            change.consume()
                                        } else if (btnPointers.containsKey(pid)) {
                                            change.consume()
                                        } else if (pid == camPointer) {
                                            val delta = pos - camLastPos
                                            camLastPos = pos
                                            val distFromStart = (pos - camStartPos).getDistance()
                                            // Zero-button automatic gesture engine (backed by Win32 GetCursorInfo!):
                                            // - When OS cursor is visible & unlocked (Genshin Map / Inventory / Menu):
                                            //   instant 1-finger drag holds left mouse button -> drags map like mobile Genshin!
                                            // - When OS cursor is hidden & locked (3D Open World):
                                            //   instant 1-finger swipe rotates 3D camera (RelMove)!
                                            //   (brief >=220ms hold + drag still works as fallback left-drag)
                                            val heldMs = change.uptimeMillis - camStartMs
                                            if (latchedIds.isNotEmpty()) {
                                                // While Tab Quick Wheel is latched open, glide PC mouse cursor smoothly
                                                // under the finger so wheel slices highlight in real time!
                                                if (distFromStart > 4f) camMoved = true
                                                if (delta != Offset.Zero) {
                                                    latestOnMouseAbs("mouseMoved", normX(pos.x), normY(pos.y), "none")
                                                }
                                            } else if (latestAutoMapDrag) {
                                                if (!camDragActive && distFromStart > 5f) {
                                                    camDragActive = true
                                                    camMoved = true
                                                    latestOnMouseAbs("mousePressed", normX(camStartPos.x), normY(camStartPos.y), "left")
                                                    latestOnMouseAbs("mouseMoved", normX(pos.x), normY(pos.y), "left")
                                                } else if (camDragActive && delta != Offset.Zero) {
                                                    latestOnMouseAbs("mouseMoved", normX(pos.x), normY(pos.y), "left")
                                                }
                                            } else if (!camMoved && !camDragActive) {
                                                if (heldMs >= 220L && distFromStart > 3f) {
                                                    camDragActive = true
                                                    camMoved = true
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    latestOnMouseAbs("mousePressed", normX(camStartPos.x), normY(camStartPos.y), "left")
                                                    latestOnMouseAbs("mouseMoved", normX(pos.x), normY(pos.y), "left")
                                                } else if (distFromStart > 10f) {
                                                    camMoved = true
                                                    val sens = latestProfile.cameraSensitivity * 2.4f
                                                    val initDelta = pos - camStartPos
                                                    camCarryX += initDelta.x * sens
                                                    camCarryY += initDelta.y * sens
                                                    val sx = camCarryX.toInt()
                                                    val sy = camCarryY.toInt()
                                                    if (sx != 0 || sy != 0) {
                                                        camCarryX -= sx
                                                        camCarryY -= sy
                                                        latestOnRelMove(sx, sy)
                                                    }
                                                }
                                            } else if (camDragActive && delta != Offset.Zero) {
                                                latestOnMouseAbs("mouseMoved", normX(pos.x), normY(pos.y), "left")
                                            } else if (camMoved && delta != Offset.Zero) {
                                                val sens = latestProfile.cameraSensitivity * 2.4f
                                                camCarryX += delta.x * sens
                                                camCarryY += delta.y * sens
                                                val sendX = camCarryX.toInt()
                                                val sendY = camCarryY.toInt()
                                                if (sendX != 0 || sendY != 0) {
                                                    camCarryX -= sendX
                                                    camCarryY -= sendY
                                                    latestOnRelMove(sendX, sendY)
                                                }
                                            }
                                            change.consume()
                                        }
                                        continue
                                    }

                                    // Pointer UP / CANCEL
                                    if (!change.pressed) {
                                        if (pid == joyPointer) {
                                            releaseJoystick()
                                            change.consume()
                                        } else if (btnPointers.containsKey(pid)) {
                                            val item = btnPointers.remove(pid)
                                            if (item != null) {
                                                val stillHeld = btnPointers.values.any { it.id == item.id }
                                                if (!stillHeld) {
                                                    releaseButtonWithMinHold(item)
                                                }
                                            }
                                            change.consume()
                                        } else if (pid == camPointer) {
                                            if (latchedIds.isNotEmpty()) {
                                                // Finger selected a slice on the latched Tab Quick Wheel:
                                                // click at final pointer position and auto-release Tab 95ms later!
                                                val tx = normX(pos.x)
                                                val ty = normY(pos.y)
                                                latestOnMouseAbs("mousePressed", tx, ty, "left")
                                                latestOnMouseAbs("mouseReleased", tx, ty, "left")
                                                releaseLatchedKeysAfterSelection()
                                            } else if (camDragActive) {
                                                latestOnMouseAbs("mouseReleased", normX(pos.x), normY(pos.y), "left")
                                                camDragActive = false
                                            } else if (!camMoved && (change.uptimeMillis - camStartMs) < 250L) {
                                                // Ultra-low-latency <3ms WebSocket click (instant enemy/skill/map tap in HSR & Genshin!)
                                                val tx = normX(camStartPos.x)
                                                val ty = normY(camStartPos.y)
                                                latestOnMouseAbs("mousePressed", tx, ty, "left")
                                                latestOnMouseAbs("mouseReleased", tx, ty, "left")
                                            }
                                            camPointer = null
                                            change.consume()
                                        }
                                    }
                                }
                            }
                        }
                    }
            )
        }

        // ── COLLAPSIBLE EXTRA-KEYS DRAWER (Play Mode, ON TOP of camera layer) ──
        // Keeps extra keys (Z gadget, T interact, R aim, M map, B bag, Alt, Esc, Tab) completely
        // out of your combat sightline until you tap the tiny top-left "扩展 ▾" pill!
        if (!editing && !hideForGamepad && drawerItems.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = 12.dp, start = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    onClick = { drawerExpanded = !drawerExpanded },
                    shape = RoundedCornerShape(16.dp),
                    color = if (drawerExpanded) Color(0xCC1E293B) else Color(0x880F172A),
                    border = BorderStroke(
                        1.dp,
                        if (drawerExpanded) Color(0xFF38BDF8).copy(alpha = 0.85f) else Color.White.copy(alpha = 0.28f),
                    ),
                ) {
                    Text(
                        text = if (drawerExpanded) "收起 ▲" else "扩展 ▾",
                        color = Color.White.copy(alpha = if (drawerExpanded) 1f else 0.88f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                    )
                }

                if (drawerExpanded) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = Color(0xCC0B1120),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                    ) {
                        Row(
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            drawerItems.forEach { dItem ->
                                val isLatched = latchedIds[dItem.id] == true
                                val isDown = pressedIds[dItem.id] == true || isLatched
                                val dAccent = if (isLatched) Color(0xFFFBBF24) else parseAccent(dItem.accentHex)
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isDown) dAccent.copy(alpha = 0.86f) else Color(0xFF0F172A).copy(alpha = 0.78f),
                                            CircleShape,
                                        )
                                        .border(
                                            1.5.dp,
                                            dAccent.copy(alpha = if (isDown) 1f else 0.78f),
                                            CircleShape,
                                        )
                                        .pointerInput(dItem.id, dItem.kind, dItem.key, dItem.ctrl, dItem.alt, dItem.shift) {
                                            // Full press & long-press hold support (e.g. hold Z for Genshin Gadget Wheel!)
                                            awaitEachGesture {
                                                val down = awaitFirstDown(requireUnconsumed = false)
                                                down.consume()
                                                pressControlItem(dItem)
                                                waitForUpOrCancellation()
                                                releaseButtonWithMinHold(dItem)
                                            }
                                        }
                                        .padding(3.dp),
                                ) {
                                    Text(
                                        text = dItem.label,
                                        color = Color.White,
                                        fontSize = if (dItem.label.length >= 3) 10.sp else 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // ── WHISPER-SUBTLE PHYSICAL GAMEPAD RESTORE PILL (only shown when controller auto-hid touch buttons) ──
        if (hideForGamepad) {
            Surface(
                onClick = onRestoreTouchOverlay,
                shape = RoundedCornerShape(14.dp),
                color = Color(0x660F172A),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 12.dp, bottom = 10.dp),
            ) {
                Text(
                    text = "🎮 手柄直连中 · 恢复触控",
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }

        // ── EDIT MODE FLOATING CONTROL BAR ──
        if (editing) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xE60B1120),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 10.dp, start = 16.dp, end = 16.dp),
            ) {
                Column(
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                    ) {
                        Text("配置:", color = Color(0xFFFBBF24), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        allProfiles.forEach { p ->
                            val isActive = p.id == profile.id
                            Surface(
                                onClick = {
                                    selectedEditId = null
                                    onSelectProfile(p.id)
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = if (isActive) Color(0xFF2563EB) else Color.White.copy(alpha = 0.14f),
                                border = if (isActive) BorderStroke(1.dp, Color(0xFF93C5FD)) else null,
                            ) {
                                Text(
                                    "${p.icon} ${p.presetName}",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                )
                            }
                        }
                        EditorPill("➕ 新配置") {
                            selectedEditId = null
                            onCreateProfile()
                        }
                        if (builtinDefaultForId(profile.id) != null) {
                            EditorPill("↺ 重置") {
                                selectedEditId = null
                                onResetProfile()
                            }
                        } else {
                            EditorPill("🗑 删配置") {
                                selectedEditId = null
                                onDeleteProfile(profile.id)
                            }
                        }
                        EditorPill(if (profile.hideOnFreeCursor) "👁 界面自动隐藏:开" else "👁 界面自动隐藏:关") {
                            onProfileChange(profile.copy(hideOnFreeCursor = !profile.hideOnFreeCursor))
                        }
                        EditorPill(if (profile.autoSprint) "🏃 满推疾跑:开" else "🏃 满推疾跑:关") {
                            onProfileChange(profile.copy(autoSprint = !profile.autoSprint))
                        }
                        EditorPill("➕ 加按键") {
                            val newId = "custom_${System.currentTimeMillis() % 100000}"
                            val added = VirtualControlItem(
                                id = newId,
                                label = "G",
                                kind = "key",
                                key = "g",
                                x = 0.50f,
                                y = 0.50f,
                                sizeDp = 52f,
                                accentHex = "#38BDF8",
                            )
                            onProfileChange(profile.copy(items = profile.items + added))
                            selectedEditId = newId
                        }
                        Surface(
                            onClick = onFinishEditing,
                            shape = RoundedCornerShape(14.dp),
                            color = Color(0xFF16A34A),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(15.dp))
                                Text("完成", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    // Global sensitivity & opacity row (or selected button inspector)
                    val selected = profile.items.firstOrNull { it.id == selectedEditId }
                    if (selected != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("已选「${selected.label}」大小", color = Color.White, fontSize = 11.sp)
                            val minS = if (selected.kind == "joystick") 100f else 38f
                            val maxS = if (selected.kind == "joystick") 190f else 96f
                            Slider(
                                value = selected.sizeDp.coerceIn(minS, maxS),
                                onValueChange = { sz ->
                                    onProfileChange(profile.copy(items = profile.items.map {
                                        if (it.id == selected.id) it.copy(sizeDp = sz) else it
                                    }))
                                },
                                valueRange = minS..maxS,
                                modifier = Modifier.weight(1f).height(24.dp),
                                colors = SliderDefaults.colors(thumbColor = Color(0xFFFBBF24), activeTrackColor = Color(0xFFFBBF24)),
                            )
                            if (selected.kind != "joystick") {
                                EditorPill(if (selected.inDrawer) "📦 已在扩展栏 · 点此移出" else "📍 常驻屏幕 · 点此收入扩展栏") {
                                    onProfileChange(profile.copy(items = profile.items.map {
                                        if (it.id == selected.id) it.copy(inDrawer = !it.inDrawer) else it
                                    }))
                                }
                                IconButton(
                                    onClick = {
                                        onProfileChange(profile.copy(items = profile.items.filterNot { it.id == selected.id }))
                                        selectedEditId = null
                                    },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(Icons.Filled.Delete, "删除按键", tint = Color(0xFFF87171), modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                        if (selected.kind != "joystick") {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                BINDABLE_KEYS.forEach { (spec, title) ->
                                    val parts = spec.split(":")
                                    val isCombo = parts[0] == "combo" && parts.size >= 3
                                    val kKind = if (isCombo) "key" else parts[0]
                                    val kCtrl = isCombo && parts[1] == "ctrl"
                                    val kAlt = isCombo && parts[1] == "alt"
                                    val kShift = isCombo && parts[1] == "shift"
                                    val kKey = if (isCombo) parts[2] else parts[1]
                                    val active = selected.kind == kKind &&
                                        selected.key.equals(kKey, ignoreCase = true) &&
                                        selected.ctrl == kCtrl &&
                                        selected.alt == kAlt &&
                                        selected.shift == kShift
                                    Surface(
                                        onClick = {
                                            val shortLabel = when {
                                                kAlt && kKey == "Tab" -> "切窗"
                                                kAlt -> "Alt+${kKey.uppercase()}"
                                                kCtrl -> "Ctrl+${kKey.uppercase()}"
                                                kShift -> "Shift+${kKey.uppercase()}"
                                                kKind == "mouse_left" -> "普攻"
                                                kKind == "mouse_right" -> "冲刺"
                                                kKey == "Space" -> "跳"
                                                kKey == "Escape" -> "Esc"
                                                else -> kKey.uppercase()
                                            }
                                            onProfileChange(profile.copy(items = profile.items.map {
                                                if (it.id == selected.id) {
                                                    it.copy(
                                                        kind = kKind,
                                                        key = kKey,
                                                        ctrl = kCtrl,
                                                        alt = kAlt,
                                                        shift = kShift,
                                                        label = shortLabel,
                                                    )
                                                } else it
                                            }))
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (active) Color(0xFF2563EB) else Color.White.copy(alpha = 0.12f),
                                    ) {
                                        Text(
                                            title,
                                            color = Color.White,
                                            fontSize = 11.sp,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        if (drawerItems.isNotEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                            ) {
                                Text("扩展栏内按键(点击编辑/移出):", color = Color(0xFF94A3B8), fontSize = 11.sp)
                                drawerItems.forEach { d ->
                                    EditorPill(d.label) { selectedEditId = d.id }
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("视角灵敏度 ${String.format("%.1f", profile.cameraSensitivity)}x", color = Color.White, fontSize = 11.sp)
                            Slider(
                                value = profile.cameraSensitivity,
                                onValueChange = { onProfileChange(profile.copy(cameraSensitivity = it)) },
                                valueRange = 0.5f..3.0f,
                                modifier = Modifier.weight(1f).height(24.dp),
                            )
                            Text("透明度 ${(profile.opacity * 100).roundToInt()}%", color = Color.White, fontSize = 11.sp)
                            Slider(
                                value = profile.opacity,
                                onValueChange = { onProfileChange(profile.copy(opacity = it)) },
                                valueRange = 0.30f..1.0f,
                                modifier = Modifier.weight(1f).height(24.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorPill(label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = Color.White.copy(alpha = 0.14f),
    ) {
        Text(
            label,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}
