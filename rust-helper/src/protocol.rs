//! Wire protocol between the Rust helper and the Node bridge over the localhost
//! WebSocket.
//!
//!   Helper -> Node : BINARY messages  = encoded video frames (JPEG / H.264).
//!   Node   -> Helper: TEXT (JSON)      = input & control commands (`InputCommand`).
//!
//! Coordinates are normalised 0.0..=1.0 over the currently captured display, so
//! the phone never needs to know the host resolution or multi-monitor layout.

use serde::{Deserialize, Serialize};

/// Geometry of one physical monitor on the host.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MonitorInfo {
    /// Zero-based DXGI display index used by `scrap::Display::all()`.
    pub index: usize,
    /// Display name (e.g. `\\.\DISPLAY1` or friendly label).
    pub name: String,
    pub width: u32,
    pub height: u32,
    /// Virtual-desktop top-left origin in physical pixels (may be negative).
    pub x: i32,
    pub y: i32,
    pub primary: bool,
}

/// One input or control command from the phone, relayed verbatim by Node.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum InputCommand {
    /// Absolute pointer move to a normalised position on the active monitor.
    Move { x: f64, y: f64 },
    /// Relative mouse delta in raw pixels (for 3D game camera rotation like Genshin Impact / FPS).
    RelMove { dx: i32, dy: i32 },
    /// Mouse button down/up at a normalised position. button = left|right|middle.
    Button {
        x: f64,
        y: f64,
        button: String,
        down: bool,
    },
    /// Mouse button down/up at the current cursor position without warping (for 3D games).
    RelButton {
        button: String,
        down: bool,
    },
    /// Wheel scroll. Positive `dy` scrolls the page down (matches the phone gesture).
    Scroll { x: f64, y: f64, dx: f64, dy: f64 },
    /// A single key event with active modifiers (the sticky chip row, E1/F1, or game overlay).
    /// `key` is a logical name: "a", "w", "Enter", "Escape", "Space", "Shift", "F5", ...
    Key {
        key: String,
        down: bool,
        #[serde(default)]
        ctrl: bool,
        #[serde(default)]
        alt: bool,
        #[serde(default)]
        shift: bool,
        #[serde(default)]
        meta: bool,
    },
    /// Type a literal string into the focused OS window (the input field, F1).
    Text { text: String },
    /// Switch outbound video codec and optional stream tuning: "h264" | "jpeg".
    /// Handled in the WS server (toggles the capture encoder), not the input task.
    Video {
        codec: String,
        #[serde(default)]
        fps: Option<u32>,
        #[serde(default)]
        bitrate_kbps: Option<u32>,
        #[serde(default)]
        max_w: Option<u32>,
    },
    /// Request an immediate H.264 IDR keyframe (on viewer attach or packet drop recovery).
    Keyframe {},
    /// Switch the active captured monitor by index (0..monitors.len()).
    Monitor { index: usize },
    /// Toggle host anti-sleep / keep-awake (Caffeine) mode.
    #[serde(rename = "keep_awake")]
    KeepAwake { enabled: bool },
    /// Notify helper whether any phone is actively watching the Screen tab (auto-sleep GPU encoder at 0W when idle!).
    Watch { active: bool },
}

fn default_true() -> bool {
    true
}

/// Control/status messages the helper may send to Node as TEXT alongside the
/// binary frame stream (kept separate from frames, which are always BINARY).
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "event", rename_all = "camelCase")]
pub enum HelperEvent {
    /// Sent on connect and whenever the active monitor changes so Node & phone
    /// know the capture geometry, available monitor list, and pairing state.
    Hello {
        width: u32,
        height: u32,
        monitor: usize,
        #[serde(default)]
        monitors: Vec<MonitorInfo>,
        pairing_code: Option<String>,
        #[serde(default)]
        elevated: bool,
        #[serde(default = "default_true")]
        keep_awake: bool,
        #[serde(default)]
        version: Option<String>,
        #[serde(default)]
        encoder: Option<String>,
    },
    /// Emitted within 60ms whenever the OS cursor transitions between hidden/locked
    /// (3D game camera mode, `free = false`) and visible/unlocked (Map/Menu/UI, `free = true`).
    CursorMode { free: bool },
    /// Emitted when a supported PC game becomes the foreground window (`"genshin"` | `"hsr"`),
    /// so the phone can automatically switch to that game's saved keymap profile!
    GameDetected { profile: String },
}
