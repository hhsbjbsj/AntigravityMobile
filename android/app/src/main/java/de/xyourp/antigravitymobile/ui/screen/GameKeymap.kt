package de.xyourp.antigravitymobile.ui.screen

import kotlinx.serialization.Serializable

/**
 * Customizable virtual gamepad / keyboard overlay layout for streaming PC games
 * (Genshin Impact, Honkai: Star Rail, FPS/Action, Mouse-Lite, custom). All coordinates
 * are normalized 0..1 relative to the landscape screen bounds so layouts adapt cleanly.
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
    /** Diameter in dp (buttons: 38..96, joystick: 100..190) */
    val sizeDp: Float = 56f,
    /** Accent hex string for visual grouping (e.g. "#3B82F6", "#F59E0B") */
    val accentHex: String = "#38BDF8",
    /** If true, stays visible even when `hideOnFreeCursor` hides exploration buttons in HSR combat/UI. */
    val keepVisibleInUi: Boolean = false,
)

@Serializable
data class GameOverlayProfile(
    val id: String = "genshin",
    val presetName: String = "原神",
    val icon: String = "⚔️",
    val opacity: Float = 0.72f,
    val cameraSensitivity: Float = 1.35f,
    /** Auto-hides exploration buttons whenever PC cursor is free (e.g. HSR turn-based combat / menus / Simulated Universe!). */
    val hideOnFreeCursor: Boolean = false,
    val items: List<VirtualControlItem> = genshinPreset().items,
)

/**
 * Independent multi-game profile library persisted in DataStore.
 * Editing one game's layout/sensitivity/opacity never overwrites any other game!
 */
@Serializable
data class GameProfileLibrary(
    val activeId: String = "genshin",
    val profiles: List<GameOverlayProfile> = defaultGameProfiles(),
) {
    fun activeProfile(): GameOverlayProfile =
        profiles.firstOrNull { it.id == activeId } ?: profiles.firstOrNull() ?: genshinPreset()

    fun withUpdatedActive(updated: GameOverlayProfile): GameProfileLibrary {
        val exists = profiles.any { it.id == updated.id }
        val nextList = if (exists) {
            profiles.map { if (it.id == updated.id) updated else it }
        } else {
            profiles + updated
        }
        return copy(activeId = updated.id, profiles = nextList)
    }

    fun withActiveId(id: String): GameProfileLibrary {
        val target = profiles.firstOrNull { it.id == id } ?: return this
        return copy(activeId = target.id)
    }

    /** Ensures all curated built-in profiles exist while preserving any user edits. */
    fun normalized(): GameProfileLibrary {
        val byId = LinkedHashMap<String, GameOverlayProfile>()
        for (p in profiles) {
            if (p.items.isNotEmpty()) {
                // One-time seamless upgrade for pre-v2.10 Star Rail profiles: enable smart combat UI auto-hide
                // while keeping all user-customized button positions intact!
                val upgraded = if (p.id == "hsr" && !p.hideOnFreeCursor && p.items.none { it.keepVisibleInUi }) {
                    val keepIds = setOf("hsr_auto", "hsr_spd", "hsr_esc")
                    p.copy(
                        hideOnFreeCursor = true,
                        items = p.items.map { it.copy(keepVisibleInUi = it.id in keepIds) },
                    )
                } else p
                byId[upgraded.id] = upgraded
            }
        }
        for (builtin in defaultGameProfiles()) {
            byId.putIfAbsent(builtin.id, builtin)
        }
        val list = byId.values.toList()
        val effActive = if (byId.containsKey(activeId)) activeId else list.first().id
        return GameProfileLibrary(activeId = effActive, profiles = list)
    }
}

fun defaultGameProfiles(): List<GameOverlayProfile> = listOf(
    genshinPreset(),
    starRailPreset(),
    fpsActionPreset(),
    mouseLitePreset(),
)

fun builtinDefaultForId(id: String): GameOverlayProfile? = when (id) {
    "genshin" -> genshinPreset()
    "hsr" -> starRailPreset()
    "fps" -> fpsActionPreset()
    "mouse_lite" -> mouseLitePreset()
    else -> null
}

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
    id = "genshin",
    presetName = "原神",
    icon = "⚔️",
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

/**
 * Curated Honkai: Star Rail (崩坏：星穹铁道) spacious layout:
 * - Wide-open center so turn-based combat, menus & Simulated Universe work directly via touch click!
 * - Ergonomic left WASD + Shift sprint for box-garden map exploration (箱庭地图跑图).
 * - Spacious right-side Technique/Skill (E), Attack/Basic (Left Click), Confirm/Release (Space),
 *   Interact (F), Ultimates/Party (1-4), plus Auto-Battle (V) & 2x Speed (B)!
 */
fun starRailPreset(): GameOverlayProfile = GameOverlayProfile(
    id = "hsr",
    presetName = "崩铁",
    icon = "🚂",
    opacity = 0.66f,
    cameraSensitivity = 1.15f,
    hideOnFreeCursor = true,
    items = listOf(
        // Left-bottom map exploration joystick + sprint (auto-hidden during turn-based combat & menus!)
        VirtualControlItem("hsr_wasd", "WASD", kind = "joystick", key = "wasd", x = 0.13f, y = 0.72f, sizeDp = 130f, accentHex = "#38BDF8"),
        VirtualControlItem("hsr_sprint", "疾跑", kind = "key", key = "Shift", x = 0.27f, y = 0.80f, sizeDp = 50f, accentHex = "#22C55E"),

        // Top-left clean exploration shortcuts (Esc stays visible in combat/menus!)
        VirtualControlItem("hsr_m", "地图", kind = "key", key = "m", x = 0.08f, y = 0.18f, sizeDp = 44f, accentHex = "#60A5FA"),
        VirtualControlItem("hsr_alt", "Alt", kind = "key", key = "Alt", x = 0.17f, y = 0.18f, sizeDp = 44f, accentHex = "#CBD5E1"),
        VirtualControlItem("hsr_esc", "Esc", kind = "key", key = "Escape", x = 0.08f, y = 0.32f, sizeDp = 44f, accentHex = "#F87171", keepVisibleInUi = true),

        // Right-bottom exploration controls (auto-hidden in combat so HSR native Skill/Basic/Ult UI is 100% clickable!)
        VirtualControlItem("hsr_atk", "攻击", kind = "mouse_left", key = "left", x = 0.86f, y = 0.78f, sizeDp = 68f, accentHex = "#F97316"),
        VirtualControlItem("hsr_e", "秘技/E", kind = "key", key = "e", x = 0.73f, y = 0.78f, sizeDp = 56f, accentHex = "#38BDF8"),
        VirtualControlItem("hsr_space", "确认", kind = "key", key = "Space", x = 0.86f, y = 0.56f, sizeDp = 52f, accentHex = "#FBBF24"),
        VirtualControlItem("hsr_f", "F 交互", kind = "key", key = "f", x = 0.73f, y = 0.58f, sizeDp = 48f, accentHex = "#34D399"),

        // Top-right combat QoL toggles (stay visible during turn-based battle!)
        VirtualControlItem("hsr_auto", "自动", kind = "key", key = "v", x = 0.74f, y = 0.24f, sizeDp = 44f, accentHex = "#A78BFA", keepVisibleInUi = true),
        VirtualControlItem("hsr_spd", "倍速", kind = "key", key = "b", x = 0.83f, y = 0.24f, sizeDp = 44f, accentHex = "#F59E0B", keepVisibleInUi = true),

        // Far-right party swap / Ultimate burst triggers 1 - 4 (clean vertical spacing)
        VirtualControlItem("hsr_1", "1", kind = "key", key = "1", x = 0.95f, y = 0.16f, sizeDp = 40f, accentHex = "#94A3B8"),
        VirtualControlItem("hsr_2", "2", kind = "key", key = "2", x = 0.95f, y = 0.27f, sizeDp = 40f, accentHex = "#94A3B8"),
        VirtualControlItem("hsr_3", "3", kind = "key", key = "3", x = 0.95f, y = 0.38f, sizeDp = 40f, accentHex = "#94A3B8"),
        VirtualControlItem("hsr_4", "4", kind = "key", key = "4", x = 0.95f, y = 0.49f, sizeDp = 40f, accentHex = "#94A3B8"),
    ),
)

/** Generic FPS / Action PC game preset. */
fun fpsActionPreset(): GameOverlayProfile = GameOverlayProfile(
    id = "fps",
    presetName = "动作/FPS",
    icon = "🎯",
    opacity = 0.72f,
    cameraSensitivity = 1.45f,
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

/** Ultra-spacious mouse-first preset (turn-based / strategy / galgame / light exploration). */
fun mouseLitePreset(): GameOverlayProfile = GameOverlayProfile(
    id = "mouse_lite",
    presetName = "键鼠轻控",
    icon = "🖱️",
    opacity = 0.60f,
    cameraSensitivity = 1.10f,
    hideOnFreeCursor = true,
    items = listOf(
        VirtualControlItem("ml_wasd", "WASD", kind = "joystick", key = "wasd", x = 0.12f, y = 0.75f, sizeDp = 118f, accentHex = "#38BDF8"),
        VirtualControlItem("ml_space", "Space", kind = "key", key = "Space", x = 0.89f, y = 0.78f, sizeDp = 56f, accentHex = "#FBBF24"),
        VirtualControlItem("ml_f", "F", kind = "key", key = "f", x = 0.89f, y = 0.58f, sizeDp = 46f, accentHex = "#34D399"),
        VirtualControlItem("ml_alt", "Alt", kind = "key", key = "Alt", x = 0.08f, y = 0.20f, sizeDp = 44f, accentHex = "#CBD5E1"),
        VirtualControlItem("ml_esc", "Esc", kind = "key", key = "Escape", x = 0.17f, y = 0.20f, sizeDp = 44f, accentHex = "#F87171", keepVisibleInUi = true),
    ),
)

/** Common bindable key choices in the visual keymap editor. */
val BINDABLE_KEYS: List<Pair<String, String>> = listOf(
    "mouse_left:left" to "鼠标左键 (普攻/攻击)",
    "mouse_right:right" to "鼠标右键 (冲刺/瞄准)",
    "key:e" to "E (战技/秘技)",
    "key:q" to "Q (普攻/大招)",
    "key:f" to "F (交互/拾取)",
    "key:v" to "V (崩铁自动战斗)",
    "key:b" to "B (倍速/背包)",
    "key:r" to "R (换弹/技能)",
    "key:Space" to "Space (确认/跳跃)",
    "key:Shift" to "Shift (疾跑/冲刺)",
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
    "key:c" to "C (角色)",
    "key:j" to "J (任务)",
    "key:z" to "Z (道具)",
    "key:g" to "G",
)
