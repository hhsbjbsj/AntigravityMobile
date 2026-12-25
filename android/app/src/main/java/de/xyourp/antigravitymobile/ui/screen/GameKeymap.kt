package de.xyourp.antigravitymobile.ui.screen

import kotlinx.serialization.Serializable

/**
 * Customizable virtual gamepad / keyboard overlay layout for streaming PC games
 * (Genshin Impact 5.x, Honkai: Star Rail 3.x, FPS/Action, Mouse-Lite, custom). All coordinates
 * are normalized 0..1 relative to the landscape screen bounds so layouts adapt cleanly.
 */
@Serializable
data class VirtualControlItem(
    val id: String,
    val label: String,
    /** "joystick" (WASD 360°) | "key" (keyboard hold) | "mouse_left" | "mouse_right" */
    val kind: String = "key",
    /** Key name sent to desktop-helper ("e", "q", "z", "t", "r", "Space", "Shift", "1", "Escape", etc.). */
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
    /** If true, neatly tucked inside the collapsible top-left Extra-Keys Drawer (zero screen clutter during combat!). */
    val inDrawer: Boolean = false,
    /** Optional modifier keys for single-tap combo shortcuts (e.g. Alt+1..4 instant Burst, Alt+Tab). */
    val ctrl: Boolean = false,
    val alt: Boolean = false,
    val shift: Boolean = false,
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
    /** Automatically holds Shift when the virtual WASD joystick is pushed past the outer ring (>88%). */
    val autoSprint: Boolean = false,
    val items: List<VirtualControlItem> = genshinPreset().items,
)

/**
 * Independent multi-game profile library persisted in DataStore.
 * Editing one game's layout/sensitivity/opacity never overwrites any other game!
 */
@Serializable
data class GameProfileLibrary(
    val activeId: String = "genshin",
    // Default = 1 so legacy v2.8-v2.10 JSON (without schemaVersion) runs the one-time v2.11 key upgrade!
    val schemaVersion: Int = 1,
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
        return copy(activeId = updated.id, schemaVersion = CURRENT_KEYMAP_SCHEMA, profiles = nextList)
    }

    fun withActiveId(id: String): GameProfileLibrary {
        val target = profiles.firstOrNull { it.id == id } ?: return this
        return copy(activeId = target.id)
    }

    /** Ensures all curated built-in profiles exist and performs one-time non-destructive key upgrades. */
    fun normalized(): GameProfileLibrary {
        val needsV2Upgrade = schemaVersion < 2
        val needsV3Upgrade = schemaVersion < 3
        val needsV4Upgrade = schemaVersion < 4
        val needsV5Upgrade = schemaVersion < CURRENT_KEYMAP_SCHEMA
        val byId = LinkedHashMap<String, GameOverlayProfile>()
        for (p in profiles) {
            if (p.items.isEmpty()) continue
            var cur = p
            // One-time seamless upgrade for pre-v2.10 Star Rail profiles: enable smart combat UI auto-hide
            if (cur.id == "hsr" && !cur.hideOnFreeCursor && cur.items.none { it.keepVisibleInUi }) {
                val keepIds = setOf("hsr_auto", "hsr_spd", "hsr_esc", "hsr_r")
                cur = cur.copy(
                    hideOnFreeCursor = true,
                    items = cur.items.map { it.copy(keepVisibleInUi = it.id in keepIds) },
                )
            }
            // One-time seamless v2.11 key补全: append missing modern Genshin (Z/T/R) & HSR (R/Tab) keys
            if (needsV2Upgrade) {
                val existingKeys = cur.items.map { it.key.lowercase() }.toSet()
                val extras = ArrayList<VirtualControlItem>()
                when (cur.id) {
                    "genshin" -> {
                        if ("z" !in existingKeys) {
                            extras.add(VirtualControlItem("btn_z", "Z 道具", kind = "key", key = "z", x = 0.63f, y = 0.74f, sizeDp = 48f, accentHex = "#F59E0B", inDrawer = true))
                        }
                        if ("t" !in existingKeys) {
                            extras.add(VirtualControlItem("btn_t", "T 交互", kind = "key", key = "t", x = 0.64f, y = 0.40f, sizeDp = 46f, accentHex = "#2DD4BF", inDrawer = true))
                        }
                        if ("r" !in existingKeys) {
                            extras.add(VirtualControlItem("btn_r", "R 瞄准", kind = "key", key = "r", x = 0.74f, y = 0.38f, sizeDp = 46f, accentHex = "#FB7185", inDrawer = true))
                        }
                    }
                    "hsr" -> {
                        if ("r" !in existingKeys) {
                            extras.add(VirtualControlItem("hsr_r", "R 拍/技", kind = "key", key = "r", x = 0.64f, y = 0.24f, sizeDp = 46f, accentHex = "#38BDF8", keepVisibleInUi = true))
                        }
                        if ("tab" !in existingKeys) {
                            extras.add(VirtualControlItem("hsr_tab", "轮盘", kind = "key", key = "Tab", x = 0.26f, y = 0.18f, sizeDp = 44f, accentHex = "#60A5FA", inDrawer = true))
                        }
                    }
                }
                if (extras.isNotEmpty()) {
                    cur = cur.copy(items = cur.items + extras)
                }
            }
            // One-time v2.12 declutter: tuck auxiliary/utility keys into the collapsible Extra-Keys Drawer
            // so the main combat viewport stays 100% open & unobstructed while every key stays 1 tap away!
            if (needsV3Upgrade && cur.items.none { it.inDrawer }) {
                val drawerIds = when (cur.id) {
                    "genshin" -> setOf("btn_z", "btn_t", "btn_r", "btn_m", "btn_b", "btn_alt", "btn_esc")
                    "hsr" -> setOf("hsr_m", "hsr_alt", "hsr_tab")
                    else -> emptySet()
                }
                if (drawerIds.isNotEmpty()) {
                    cur = cur.copy(items = cur.items.map {
                        if (it.id in drawerIds) it.copy(inDrawer = true) else it
                    })
                }
            }
            // One-time v3.0 upgrade: enable effortless outer-ring auto-sprint on Star Rail by default
            if (needsV4Upgrade && cur.id == "hsr" && !cur.autoSprint) {
                cur = cur.copy(autoSprint = true)
            }
            // One-time v3.0.1 upgrade: also enable outer-ring auto-sprint on Genshin by default
            if (needsV5Upgrade && cur.id == "genshin" && !cur.autoSprint) {
                cur = cur.copy(autoSprint = true)
            }
            byId[cur.id] = cur
        }
        for (builtin in defaultGameProfiles()) {
            byId.putIfAbsent(builtin.id, builtin)
        }
        val list = byId.values.toList()
        val effActive = if (byId.containsKey(activeId)) activeId else list.first().id
        return GameProfileLibrary(
            activeId = effActive,
            schemaVersion = CURRENT_KEYMAP_SCHEMA,
            profiles = list,
        )
    }
}

private const val CURRENT_KEYMAP_SCHEMA = 5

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

/**
 * Curated Genshin Impact (原神 5.x/最新) ergonomic layout:
 * - Includes Z (Gadget / long-press wheel), T (Special Interact / Natlan Indwelling / Four-Leaf Sigil),
 *   R (Bow Aim Mode), F (Pickup/Interact), WASD, Attack, Dash, E, Q, Jump, 1-4, M, B, Alt, Esc.
 */
fun genshinPreset(): GameOverlayProfile = GameOverlayProfile(
    id = "genshin",
    presetName = "原神",
    icon = "⚔️",
    opacity = 0.72f,
    cameraSensitivity = 1.35f,
    autoSprint = true,
    items = listOf(
        // Left-bottom 360° WASD virtual joystick
        VirtualControlItem("joy_wasd", "WASD", kind = "joystick", key = "wasd", x = 0.14f, y = 0.72f, sizeDp = 136f, accentHex = "#38BDF8"),

        // Right-bottom primary combat fan (Attack/Charged, E Skill, Q Burst, Dash, Jump)
        VirtualControlItem("btn_atk", "普攻", kind = "mouse_left", key = "left", x = 0.86f, y = 0.77f, sizeDp = 76f, accentHex = "#F97316"),
        VirtualControlItem("btn_dash", "冲刺", kind = "mouse_right", key = "right", x = 0.74f, y = 0.84f, sizeDp = 58f, accentHex = "#22C55E"),
        VirtualControlItem("btn_e", "E", kind = "key", key = "e", x = 0.74f, y = 0.65f, sizeDp = 62f, accentHex = "#38BDF8"),
        VirtualControlItem("btn_q", "Q", kind = "key", key = "q", x = 0.82f, y = 0.50f, sizeDp = 64f, accentHex = "#FBBF24"),
        VirtualControlItem("btn_jump", "跳", kind = "key", key = "Space", x = 0.93f, y = 0.59f, sizeDp = 56f, accentHex = "#A78BFA"),

        // Core pickup button stays on screen; auxiliary keys (Z/T/R/M/B/Alt/Esc) neatly fold into
        // the top-left Collapsible Drawer so combat vision stays 100% clean & unobstructed!
        VirtualControlItem("btn_f", "F 拾取", kind = "key", key = "f", x = 0.64f, y = 0.56f, sizeDp = 50f, accentHex = "#34D399"),
        VirtualControlItem("btn_z", "Z 道具", kind = "key", key = "z", x = 0.63f, y = 0.74f, sizeDp = 48f, accentHex = "#F59E0B", inDrawer = true),
        VirtualControlItem("btn_t", "T 交互", kind = "key", key = "t", x = 0.64f, y = 0.40f, sizeDp = 46f, accentHex = "#2DD4BF", inDrawer = true),
        VirtualControlItem("btn_r", "R 瞄准", kind = "key", key = "r", x = 0.74f, y = 0.38f, sizeDp = 46f, accentHex = "#FB7185", inDrawer = true),

        // Right side party character swap 1 - 4
        VirtualControlItem("btn_1", "1", kind = "key", key = "1", x = 0.95f, y = 0.18f, sizeDp = 42f, accentHex = "#94A3B8"),
        VirtualControlItem("btn_2", "2", kind = "key", key = "2", x = 0.95f, y = 0.28f, sizeDp = 42f, accentHex = "#94A3B8"),
        VirtualControlItem("btn_3", "3", kind = "key", key = "3", x = 0.95f, y = 0.38f, sizeDp = 42f, accentHex = "#94A3B8"),
        VirtualControlItem("btn_4", "4", kind = "key", key = "4", x = 0.95f, y = 0.48f, sizeDp = 42f, accentHex = "#94A3B8"),

        // Utility shortcuts neatly folded in the top-left drawer
        VirtualControlItem("btn_m", "地图", kind = "key", key = "m", x = 0.08f, y = 0.20f, sizeDp = 44f, accentHex = "#60A5FA", inDrawer = true),
        VirtualControlItem("btn_b", "背包", kind = "key", key = "b", x = 0.16f, y = 0.20f, sizeDp = 44f, accentHex = "#60A5FA", inDrawer = true),
        VirtualControlItem("btn_alt", "Alt", kind = "key", key = "Alt", x = 0.24f, y = 0.20f, sizeDp = 44f, accentHex = "#CBD5E1", inDrawer = true),
        VirtualControlItem("btn_esc", "Esc", kind = "key", key = "Escape", x = 0.08f, y = 0.32f, sizeDp = 44f, accentHex = "#F87171", inDrawer = true),
    ),
)

/**
 * Curated Honkai: Star Rail (崩坏：星穹铁道 3.x/最新) spacious layout:
 * - Auto-hides exploration keys when entering turn-based combat / menus / Simulated Universe!
 * - Keeps R (Camera/Photo/Regional Ability/Path Resonance), V (Auto-Battle), B (2x Speed) & Esc
 *   cleanly accessible at the top edges in BOTH exploration and combat!
 * - Includes Tab (Quick Wheel), M (Map), Alt (Cursor), Shift (Sprint), E (Technique), F (Interact),
 *   Space (Confirm), Left-Click (Attack), and 1-4 (Party/Ultimates).
 */
fun starRailPreset(): GameOverlayProfile = GameOverlayProfile(
    id = "hsr",
    presetName = "崩铁",
    icon = "🚂",
    opacity = 0.66f,
    cameraSensitivity = 1.15f,
    hideOnFreeCursor = true,
    autoSprint = true,
    items = listOf(
        // Left-bottom map exploration joystick + sprint (auto-hidden during turn-based combat & menus!)
        VirtualControlItem("hsr_wasd", "WASD", kind = "joystick", key = "wasd", x = 0.13f, y = 0.72f, sizeDp = 130f, accentHex = "#38BDF8"),
        VirtualControlItem("hsr_sprint", "疾跑", kind = "key", key = "Shift", x = 0.27f, y = 0.80f, sizeDp = 50f, accentHex = "#22C55E"),

        // Top-left utility shortcuts neatly folded into collapsible drawer (Esc stays always reachable!)
        VirtualControlItem("hsr_m", "地图", kind = "key", key = "m", x = 0.08f, y = 0.18f, sizeDp = 44f, accentHex = "#60A5FA", inDrawer = true),
        VirtualControlItem("hsr_alt", "Alt", kind = "key", key = "Alt", x = 0.17f, y = 0.18f, sizeDp = 44f, accentHex = "#CBD5E1", inDrawer = true),
        VirtualControlItem("hsr_tab", "轮盘", kind = "key", key = "Tab", x = 0.26f, y = 0.18f, sizeDp = 44f, accentHex = "#60A5FA", inDrawer = true),
        VirtualControlItem("hsr_esc", "Esc", kind = "key", key = "Escape", x = 0.08f, y = 0.32f, sizeDp = 44f, accentHex = "#F87171", keepVisibleInUi = true),

        // Right-bottom exploration controls (auto-hidden in combat so HSR native Skill/Basic/Ult UI is 100% clickable!)
        VirtualControlItem("hsr_atk", "攻击", kind = "mouse_left", key = "left", x = 0.86f, y = 0.78f, sizeDp = 68f, accentHex = "#F97316"),
        VirtualControlItem("hsr_e", "秘技/E", kind = "key", key = "e", x = 0.73f, y = 0.78f, sizeDp = 56f, accentHex = "#38BDF8"),
        VirtualControlItem("hsr_space", "确认", kind = "key", key = "Space", x = 0.86f, y = 0.56f, sizeDp = 52f, accentHex = "#FBBF24"),
        VirtualControlItem("hsr_f", "F 交互", kind = "key", key = "f", x = 0.73f, y = 0.58f, sizeDp = 48f, accentHex = "#34D399"),

        // Top-right QoL & special keys (stay visible in both exploration & turn-based combat!)
        VirtualControlItem("hsr_r", "R 拍/技", kind = "key", key = "r", x = 0.64f, y = 0.24f, sizeDp = 46f, accentHex = "#38BDF8", keepVisibleInUi = true),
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

/** Complete modern bindable key choices (Genshin 5.x + Star Rail 3.x + FPS) in the visual keymap editor. */
val BINDABLE_KEYS: List<Pair<String, String>> = listOf(
    "mouse_left:left" to "鼠标左键 (普攻/攻击)",
    "mouse_right:right" to "鼠标右键 (冲刺/瞄准)",
    "key:z" to "Z (原神小道具/长按切道具)",
    "key:t" to "T (原神特殊交互/纳塔魂附)",
    "key:r" to "R (崩铁拍照·回响 / 原神瞄准)",
    "key:e" to "E (战技/秘技)",
    "key:q" to "Q (原神大招 / 崩铁普攻)",
    "key:f" to "F (交互/拾取/快门)",
    "key:x" to "X (攀爬松手/下落攻击)",
    "key:v" to "V (崩铁自动战斗 / 原神导航)",
    "key:b" to "B (崩铁倍速 / 背包)",
    "key:Space" to "Space (确认/跳跃)",
    "key:Shift" to "Shift (疾跑/冲刺)",
    "key:Ctrl" to "Ctrl (走跑切换/下蹲)",
    "key:Alt" to "Alt (呼出鼠标)",
    "key:Tab" to "Tab (快捷轮盘)",
    "key:Escape" to "Esc (菜单)",
    "key:1" to "数字 1",
    "key:2" to "数字 2",
    "key:3" to "数字 3",
    "key:4" to "数字 4",
    "key:5" to "数字 5 (试用角色)",
    "key:m" to "M (地图)",
    "key:c" to "C (角色)",
    "key:j" to "J (任务)",
    "key:l" to "L (队伍配置)",
    "key:u" to "U (特殊环境说明)",
    "key:g" to "G (教程)",
    "key:p" to "P (中断挑战)",
    "key:F1" to "F1 (冒险之证)",
    "key:F3" to "F3 (祈愿/跃迁)",
    "key:F5" to "F5 (活动)",
    "combo:alt:1" to "Alt+1 (原神1号秒放大招)",
    "combo:alt:2" to "Alt+2 (原神2号秒放大招)",
    "combo:alt:3" to "Alt+3 (原神3号秒放大招)",
    "combo:alt:4" to "Alt+4 (原神4号秒放大招)",
    "combo:alt:Tab" to "Alt+Tab (切换窗口)",
)
