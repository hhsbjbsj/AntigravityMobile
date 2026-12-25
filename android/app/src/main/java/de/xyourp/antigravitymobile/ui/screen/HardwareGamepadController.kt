package de.xyourp.antigravitymobile.ui.screen

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Process-local bridge connecting `MainActivity.dispatchKeyEvent` / `dispatchGenericMotionEvent`
 * to the active Screen tab so any Bluetooth or USB-C physical controller (Xbox, PlayStation,
 * Backbone, GameSir, telescopic mobile gamepads) controls PC games with zero extra setup!
 */
object HardwareGamepadBus {
    @Volatile var keyHandler: ((KeyEvent) -> Boolean)? = null
    @Volatile var motionHandler: ((MotionEvent) -> Boolean)? = null
}

/**
 * Maps physical Android gamepad buttons, triggers & dual analog sticks onto PC game controls:
 * - Left Stick -> 360° WASD movement (`onKeyHold`)
 * - Right Stick -> silky 60Hz 3D camera rotation (`onRelMove` over direct 8-byte UDP 5002!)
 * - A / B / X / Y -> Space / Right-Click (Dash) / Left-Click (Attack) / E (Skill/Technique)
 * - L1 / R1 / L2 / R2 -> Shift / Q (Burst) / Right-Click / Left-Click
 * - D-Pad Up / Right / Down / Left -> 1 / 2 / 3 / 4 (Party swap / HSR Ultimates)
 * - Start / Select / L3 / R3 -> Escape / M (Map) / F (Interact) / V (HSR Auto-Battle)
 */
class HardwareGamepadController(
    private val scope: CoroutineScope,
    private val onKeyHold: (String, Boolean) -> Unit,
    private val onRelMove: (Int, Int) -> Unit,
    private val onRelButton: (String, Boolean) -> Unit,
    private val sensitivityProvider: () -> Float = { 1.35f },
    private val profileIdProvider: () -> String = { "genshin" },
    private val onGamepadActive: () -> Unit = {},
) {
    private val heldKeys = HashSet<String>()
    private val heldMouse = HashSet<String>()
    private var r2Held = false
    private var l2Held = false

    @Volatile private var rightStickX = 0f
    @Volatile private var rightStickY = 0f
    private var cameraLoopJob: Job? = null

    fun attach() {
        HardwareGamepadBus.keyHandler = { handleKeyEvent(it) }
        HardwareGamepadBus.motionHandler = { handleMotionEvent(it) }
        cameraLoopJob?.cancel()
        cameraLoopJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                val rx = rightStickX
                val ry = rightStickY
                if (rx != 0f || ry != 0f) {
                    val sens = sensitivityProvider().coerceIn(0.4f, 3.5f) * 18f
                    // Quadratic curve gives fine micro-aiming near center + snappy 180° turns at edge!
                    val dx = (rx * abs(rx) * sens).toInt()
                    val dy = (ry * abs(ry) * sens).toInt()
                    if (dx != 0 || dy != 0) onRelMove(dx, dy)
                    delay(16)
                } else {
                    delay(40)
                }
            }
        }
    }

    fun detach() {
        HardwareGamepadBus.keyHandler = null
        HardwareGamepadBus.motionHandler = null
        cameraLoopJob?.cancel()
        cameraLoopJob = null
        rightStickX = 0f
        rightStickY = 0f
        releaseAll()
    }

    private fun releaseAll() {
        heldKeys.toList().forEach { setKey(it, false) }
        heldMouse.toList().forEach { setMouse(it, false) }
        r2Held = false
        l2Held = false
    }

    private fun setKey(key: String, down: Boolean) {
        if (down) {
            if (heldKeys.add(key)) onKeyHold(key, true)
        } else {
            if (heldKeys.remove(key)) onKeyHold(key, false)
        }
    }

    private fun setMouse(btn: String, down: Boolean) {
        if (down) {
            if (heldMouse.add(btn)) onRelButton(btn, true)
        } else {
            if (heldMouse.remove(btn)) onRelButton(btn, false)
        }
    }

    private fun isGamepadSource(source: Int): Boolean {
        return (source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    }

    private fun handleKeyEvent(event: KeyEvent): Boolean {
        if (!isGamepadSource(event.source)) return false
        val down = when (event.action) {
            KeyEvent.ACTION_DOWN -> true
            KeyEvent.ACTION_UP -> false
            else -> return false
        }
        if (down && event.repeatCount > 0) return true

        val isHsr = profileIdProvider() == "hsr"
        when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> setKey("Space", down)
            KeyEvent.KEYCODE_BUTTON_B -> if (isHsr) setKey("Escape", down) else setMouse("right", down)
            KeyEvent.KEYCODE_BUTTON_X -> if (isHsr) setKey("q", down) else setMouse("left", down)
            KeyEvent.KEYCODE_BUTTON_Y -> setKey("e", down)
            KeyEvent.KEYCODE_BUTTON_L1 -> setKey("Shift", down)
            KeyEvent.KEYCODE_BUTTON_R1 -> if (isHsr) setKey("v", down) else setKey("q", down)
            KeyEvent.KEYCODE_BUTTON_L2 -> if (isHsr) setKey("b", down) else setMouse("right", down)
            KeyEvent.KEYCODE_BUTTON_R2 -> setMouse("left", down)
            KeyEvent.KEYCODE_BUTTON_START -> setKey("Escape", down)
            KeyEvent.KEYCODE_BUTTON_SELECT -> setKey("m", down)
            KeyEvent.KEYCODE_BUTTON_THUMBL -> setKey("f", down)
            KeyEvent.KEYCODE_BUTTON_THUMBR -> if (isHsr) setKey("r", down) else setKey("z", down)
            KeyEvent.KEYCODE_DPAD_UP -> setKey("1", down)
            KeyEvent.KEYCODE_DPAD_RIGHT -> setKey("2", down)
            KeyEvent.KEYCODE_DPAD_DOWN -> setKey("3", down)
            KeyEvent.KEYCODE_DPAD_LEFT -> setKey("4", down)
            else -> return false
        }
        if (down) onGamepadActive()
        return true
    }

    private fun deadzone(v: Float, dz: Float = 0.16f): Float = if (abs(v) < dz) 0f else v

    private fun handleMotionEvent(event: MotionEvent): Boolean {
        if (!isGamepadSource(event.source) || event.action != MotionEvent.ACTION_MOVE) return false

        // Left stick -> WASD 360°
        val lx = deadzone(event.getAxisValue(MotionEvent.AXIS_X), 0.24f)
        val ly = deadzone(event.getAxisValue(MotionEvent.AXIS_Y), 0.24f)
        setKey("w", ly < -0.24f)
        setKey("s", ly > 0.24f)
        setKey("a", lx < -0.24f)
        setKey("d", lx > 0.24f)

        // D-Pad Hat axes (standard on Xbox / PlayStation / Bluetooth controllers)
        val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        if (abs(hatX) > 0.5f || abs(hatY) > 0.5f ||
            heldKeys.contains("1") || heldKeys.contains("2") || heldKeys.contains("3") || heldKeys.contains("4")
        ) {
            setKey("1", hatY < -0.5f)
            setKey("2", hatX > 0.5f)
            setKey("3", hatY > 0.5f)
            setKey("4", hatX < -0.5f)
        }

        // Right stick -> 3D camera (AXIS_Z/AXIS_RZ standard on Xbox/PS; fallback AXIS_RX/AXIS_RY)
        val z = event.getAxisValue(MotionEvent.AXIS_Z)
        val rz = event.getAxisValue(MotionEvent.AXIS_RZ)
        val rx = if (abs(z) > 0.05f || abs(rz) > 0.05f) z else event.getAxisValue(MotionEvent.AXIS_RX)
        val ry = if (abs(z) > 0.05f || abs(rz) > 0.05f) rz else event.getAxisValue(MotionEvent.AXIS_RY)
        rightStickX = deadzone(rx, 0.14f)
        rightStickY = deadzone(ry, 0.14f)

        // Analog triggers (L2 / R2)
        val lt = maxOf(
            event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
            event.getAxisValue(MotionEvent.AXIS_BRAKE),
        )
        val rt = maxOf(
            event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
            event.getAxisValue(MotionEvent.AXIS_GAS),
        )
        val newL2 = lt > 0.45f
        val newR2 = rt > 0.45f
        if (newL2 != l2Held) {
            l2Held = newL2
            if (profileIdProvider() == "hsr") setKey("b", newL2) else setMouse("right", newL2)
        }
        if (newR2 != r2Held) {
            r2Held = newR2
            setMouse("left", newR2)
        }
        if (lx != 0f || ly != 0f || rightStickX != 0f || rightStickY != 0f ||
            abs(hatX) > 0.5f || abs(hatY) > 0.5f || newL2 || newR2
        ) {
            onGamepadActive()
        }
        return true
    }
}
