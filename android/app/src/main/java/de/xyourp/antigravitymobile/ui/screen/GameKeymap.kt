package de.xyourp.antigravitymobile.ui.screen

import kotlinx.serialization.Serializable

/**
 * Customizable virtual gamepad / keyboard overlay layout for streaming PC games
 * (Genshin Impact, FPS, action games, etc.). All coordinates are normalized 0..1
 * relative to the landscape screen bounds so layouts adapt cleanly to any phone.
 */
@Serializable
data class VirtualControlItem(
    val id: String,
    val label: String,
    /** "joystick" (WASD 360°) | "key" (keyboard hold) | "mouse_left" | "mouse_right" */
    val kind: String = "key",
    /** Key name sent to desktop-helper ("e", "q", "Space", "Shift", "1", "Escape", etc.). */
    val key: String = "",
    /** Normalized center X (0.0 .. 1.0) */
    val x: Float = 0.5f,
    /** Normalized center Y (0.0 .. 1.0) */
    val y: Float = 0.5f,
    /** Diameter in dp (buttons: 42..96, joystick: 110..180) */
    val sizeDp: Float = 56f,
    /** Accent hex string for visual grouping (e.g. "#3B82F6", "#F59E0B") */
    val accentHex: String = "#38BDF8",
)

@Serializable
data class GameOverlayProfile(
    val presetName: String = "原神",
    val opacity: Float = 0.72f,
    val cameraSensitivity: Float = 1.35f,
    val items: List<VirtualControlItem> = genshinPreset().items,
)

enum class StreamQualityPreset(
    val label: String,
    val shortLabel: String,
    val codec: String,
    val fps: Int,
    val bitrateKbps: Int,
    val maxW: Int,
) {
    STREAM_60_FAST("流畅 1080p · 60fps", "流畅60", "h264", 60, 6000, 1920),
    STREAM_60_HD("超清 1080p · 60fps", "超清", "h264", 60, 11000, 1920),
    STREAM_60_RAW("原画 1080p · 60fps", "原画", "h264", 60, 16000, 1920),
    STREAM_30_SAVER("省流 720p · 30fps", "省流", "h264", 30, 2500, 1280),
    DESKTOP_JPEG("桌面兼容 · JPEG", "桌面", "jpeg", 20, 4000, 1440),
}

/** Curated Genshin Impact (原神) mobile-style ergonomics layout. */
fun genshinPreset(): GameOverlayProfile = GameOverlayProfile(
    presetName = "原神",
    opacity = 0.72f,
    cameraSensitivity = 1.35f,
    items = listOf(
        // Left-bottom 360° WASD virtual joystick
        VirtualControlItem("joy_wasd", "WASD", kind = "joystick", key = "wasd", x = 0.14f, y = 0.72f, sizeDp = 136f, accentHex = "#38BDF8"),

        // Right-bottom primary combat fan (Attack/Charged, E Skill, Q Burst, Dash, Jump)
        VirtualControlItem("btn_atk", "普攻", kind = "mouse_left", key = "left", x = 0.86f, y = 0.77f, sizeDp = 76f, accentHex = "#F97316"),
        VirtualControlItem("btn_dash", "冲刺", kind = "mouse_right", key = "right", x = 0.74f, y = 0.84f, sizeDp = 58f, accentHex = "#22C55E"),
        VirtualControlItem("btn_e", "E", kind = "key", key = "e", x = 0.74f, y = 0.65f, sizeDp = 62f, accentHex = "#38BDF8"),
        VirtualControlItem("btn_q", "Q", kind = "key", key = "q", x = 0.82f, y = 0.50f, sizeDp = 64f, accentHex = "#FBBF24"),
        VirtualControlItem("btn_jump", "跳", kind = "key", key = "Space", x = 0.93f, y = 0.59f, sizeDp = 56f, accentHex = "#A78BFA"),

        // Right side party character swap 1 - 4
        VirtualControlItem("btn_1", "1", kind = "key", key = "1", x = 0.95f, y = 0.18f, sizeDp = 42f, accentHex = "#94A3B8"),
        VirtualControlItem("btn_2", "2", kind = "key", key = "2", x = 0.95f, y = 0.28f, sizeDp = 42f, accentHex = "#94A3B8"),
        VirtualControlItem("btn_3", "3", kind = "key", key = "3", x = 0.95f, y = 0.38f, sizeDp = 42f, accentHex = "#94A3B8"),
        VirtualControlItem("btn_4", "4", kind = "key", key = "4", x = 0.95f, y = 0.48f, sizeDp = 42f, accentHex = "#94A3B8"),

        // Interact + utility shortcuts
        VirtualControlItem("btn_f", "F 拾取", kind = "key", key = "f", x = 0.64f, y = 0.56f, sizeDp = 50f, accentHex = "#34D399"),
        VirtualControlItem("btn_m", "地图", kind = "key", key = "m", x = 0.08f, y = 0.20f, sizeDp = 44f, accentHex = "#60A5FA"),
        VirtualControlItem("btn_b", "背包", kind = "key", key = "b", x = 0.16f, y = 0.20f, sizeDp = 44f, accentHex = "#60A5FA"),
        VirtualControlItem("btn_alt", "Alt", kind = "key", key = "Alt", x = 0.24f, y = 0.20f, sizeDp = 44f, accentHex = "#CBD5E1"),
        VirtualControlItem("btn_esc", "Esc", kind = "key", key = "Escape", x = 0.08f, y = 0.32f, sizeDp = 44f, accentHex = "#F87171"),
    ),
)

/** Generic FPS / Action PC game preset. */
fun fpsActionPreset(): GameOverlayProfile = GameOverlayProfile(
    presetName = "通用动作/FPS",
    opacity = 0.72f,
    cameraSensitivity = 1.4f,
    items = listOf(
        VirtualControlItem("joy_wasd", "WASD", kind = "joystick", key = "wasd", x = 0.14f, y = 0.72f, sizeDp = 136f, accentHex = "#38BDF8"),
        VirtualControlItem("btn_fire", "开火", kind = "mouse_left", key = "left", x = 0.86f, y = 0.75f, sizeDp = 76f, accentHex = "#EF4444"),
        VirtualControlItem("btn_aim", "瞄准", kind = "mouse_right", key = "right", x = 0.75f, y = 0.62f, sizeDp = 62f, accentHex = "#3B82F6"),
        VirtualControlItem("btn_jump", "跳", kind = "key", key = "Space", x = 0.92f, y = 0.56f, sizeDp = 56f, accentHex = "#A78BFA"),
        VirtualControlItem("btn_sprint", "疾跑", kind = "key", key = "Shift", x = 0.14f, y = 0.44f, sizeDp = 50f, accentHex = "#22C55E"),
        VirtualControlItem("btn_crouch", "蹲", kind = "key", key = "Ctrl", x = 0.75f, y = 0.83f, sizeDp = 52f, accentHex = "#F59E0B"),
        VirtualControlItem("btn_r", "R 换弹", kind = "key", key = "r", x = 0.84f, y = 0.44f, sizeDp = 50f, accentHex = "#38BDF8"),
        VirtualControlItem("btn_e", "E", kind = "key", key = "e", x = 0.65f, y = 0.72f, sizeDp = 50f, accentHex = "#34D399"),
        VirtualControlItem("btn_f", "F", kind = "key", key = "f", x = 0.65f, y = 0.56f, sizeDp = 50f, accentHex = "#34D399"),
        VirtualControlItem("btn_tab", "Tab", kind = "key", key = "Tab", x = 0.08f, y = 0.20f, sizeDp = 44f, accentHex = "#94A3B8"),
        VirtualControlItem("btn_esc", "Esc", kind = "key", key = "Escape", x = 0.16f, y = 0.20f, sizeDp = 44f, accentHex = "#F87171"),
    ),
)

/** Common bindable key choices in the visual keymap editor. */
val BINDABLE_KEYS: List<Pair<String, String>> = listOf(
    "mouse_left:left" to "鼠标左键 (普攻/射击)",
    "mouse_right:right" to "鼠标右键 (冲刺/瞄准)",
    "key:e" to "E 键",
    "key:q" to "Q 键",
    "key:f" to "F 键",
    "key:r" to "R 键",
    "key:Space" to "空格 Space (跳跃)",
    "key:Shift" to "Shift (冲刺/疾跑)",
    "key:Ctrl" to "Ctrl (下蹲)",
    "key:Alt" to "Alt (呼出鼠标)",
    "key:Tab" to "Tab",
    "key:Escape" to "Esc (菜单)",
    "key:1" to "数字 1",
    "key:2" to "数字 2",
    "key:3" to "数字 3",
    "key:4" to "数字 4",
    "key:5" to "数字 5",
    "key:m" to "M (地图)",
    "key:b" to "B (背包)",
    "key:c" to "C (角色)",
    "key:g" to "G",
    "key:t" to "T",
    "key:v" to "V",
    "key:x" to "X",
    "key:z" to "Z",
    "key:Enter" to "Enter 回车",
)
