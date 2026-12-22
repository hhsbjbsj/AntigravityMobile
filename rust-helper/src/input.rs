//! Native input injection (multi-monitor aware) via Win32 `SendInput`
//! (`MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK`) + `enigo`.
//!
//! Why Win32 `SendInput` with `MOUSEEVENTF_VIRTUALDESK`?
//! 1. `enigo 0.2`'s `Coordinate::Abs` omits `MOUSEEVENTF_VIRTUALDESK`, clamping
//!    movement to the primary display only.
//! 2. `SetCursorPos` alone does not always drive Windows' modal titlebar drag
//!    loop (`WM_SYSCOMMAND` / `SC_MOVE`) reliably.
//! 3. `SendInput` with `MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK`
//!    maps physical virtual-desktop coordinates across ALL monitors (including
//!    negative offsets) and natively drives window dragging, resizing, and D&D.

use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, RwLock};

use enigo::{
    Axis, Button, Direction, Enigo, Key, Keyboard, Mouse, Settings,
};
use tokio::sync::broadcast;

use crate::protocol::{InputCommand, MonitorInfo};

#[cfg(windows)]
mod win_mouse {
    use std::mem::size_of;

    const INPUT_MOUSE: u32 = 0;
    const MOUSEEVENTF_MOVE: u32 = 0x0001;
    const MOUSEEVENTF_VIRTUALDESK: u32 = 0x4000;
    const MOUSEEVENTF_ABSOLUTE: u32 = 0x8000;

    const SM_XVIRTUALSCREEN: i32 = 76;
    const SM_YVIRTUALSCREEN: i32 = 77;
    const SM_CXVIRTUALSCREEN: i32 = 78;
    const SM_CYVIRTUALSCREEN: i32 = 79;

    #[repr(C)]
    #[derive(Clone, Copy)]
    struct MOUSEINPUT {
        dx: i32,
        dy: i32,
        mouse_data: u32,
        dw_flags: u32,
        time: u32,
        dw_extra_info: usize,
    }

    // MOUSEINPUT is the largest variant of the Win32 INPUT union (32 bytes on x64, 24 bytes on x86),
    // so this struct has the exact ABI size and alignment of Win32 INPUT (40 bytes on x64, 28 on x86).
    #[repr(C)]
    #[derive(Clone, Copy)]
    struct INPUT {
        r#type: u32,
        mi: MOUSEINPUT,
    }

    #[cfg(target_pointer_width = "64")]
    const _: () = assert!(size_of::<INPUT>() == 40);

    #[link(name = "user32")]
    extern "system" {
        fn GetSystemMetrics(n_index: i32) -> i32;
        fn SendInput(c_inputs: u32, p_inputs: *const INPUT, cb_size: i32) -> u32;
        fn SetCursorPos(x: i32, y: i32) -> i32;
    }

    /// Move the OS cursor to virtual-desktop physical pixel `(abs_x, abs_y)` using
    /// hardware-level `SendInput` with `MOUSEEVENTF_VIRTUALDESK`.
    pub fn move_virtual_desktop(abs_x: i32, abs_y: i32) {
        unsafe {
            let vx = GetSystemMetrics(SM_XVIRTUALSCREEN) as i64;
            let vy = GetSystemMetrics(SM_YVIRTUALSCREEN) as i64;
            let vw = GetSystemMetrics(SM_CXVIRTUALSCREEN) as i64;
            let vh = GetSystemMetrics(SM_CYVIRTUALSCREEN) as i64;

            if vw > 1 && vh > 1 {
                let nx = (((abs_x as i64 - vx) * 65535 + (vw - 1) / 2) / (vw - 1))
                    .clamp(0, 65535) as i32;
                let ny = (((abs_y as i64 - vy) * 65535 + (vh - 1) / 2) / (vh - 1))
                    .clamp(0, 65535) as i32;
                let input = INPUT {
                    r#type: INPUT_MOUSE,
                    mi: MOUSEINPUT {
                        dx: nx,
                        dy: ny,
                        mouse_data: 0,
                        dw_flags: MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK,
                        time: 0,
                        dw_extra_info: 0,
                    },
                };
                if SendInput(1, &input, size_of::<INPUT>() as i32) == 1 {
                    return;
                }
            }
            SetCursorPos(abs_x, abs_y);
        }
    }
}

/// Start the input executor. Reads the active monitor's virtual-desktop bounds
/// dynamically on every mouse event so switching monitors immediately re-maps
/// normalized (0..1) coordinates onto the newly selected display.
pub fn spawn(
    mut input_rx: broadcast::Receiver<InputCommand>,
    monitors: Arc<RwLock<Vec<MonitorInfo>>>,
    active_monitor: Arc<AtomicUsize>,
) {
    let (tx, rx) = std::sync::mpsc::channel::<InputCommand>();

    tokio::spawn(async move {
        loop {
            match input_rx.recv().await {
                Ok(cmd) => {
                    if tx.send(cmd).is_err() {
                        break;
                    }
                }
                Err(broadcast::error::RecvError::Lagged(_)) => continue,
                Err(broadcast::error::RecvError::Closed) => break,
            }
        }
    });

    std::thread::Builder::new()
        .name("input".into())
        .spawn(move || {
            let mut enigo = match Enigo::new(&Settings::default()) {
                Ok(e) => e,
                Err(e) => {
                    log::error!("enigo init failed, input disabled: {e}");
                    return;
                }
            };

            let fallback = enigo.main_display().unwrap_or((1920, 1080));
            log::info!("input ready (multi-monitor virtual-desktop SendInput mapping)");

            while let Ok(cmd) = rx.recv() {
                let (ox, oy, w, h) = active_bounds(&monitors, &active_monitor, fallback);
                if let Err(e) = dispatch(&mut enigo, &cmd, ox, oy, w, h) {
                    log::debug!("input dispatch error: {e}");
                }
            }
        })
        .expect("spawn input thread");
}

fn active_bounds(
    monitors: &Arc<RwLock<Vec<MonitorInfo>>>,
    active_monitor: &Arc<AtomicUsize>,
    fallback: (i32, i32),
) -> (i32, i32, i32, i32) {
    let idx = active_monitor.load(Ordering::Relaxed);
    if let Ok(list) = monitors.read() {
        if let Some(m) = list.get(idx).or_else(|| list.first()) {
            if m.width > 0 && m.height > 0 {
                return (m.x, m.y, m.width as i32, m.height as i32);
            }
        }
    }
    (0, 0, fallback.0, fallback.1)
}

fn to_abs_on_monitor(n: f64, origin: i32, span: i32) -> i32 {
    let local = ((n * span as f64).round() as i32).clamp(0, (span - 1).max(0));
    origin + local
}

fn move_pointer_virtual(enigo: &mut Enigo, abs_x: i32, abs_y: i32) -> Result<(), String> {
    #[cfg(windows)]
    {
        let _ = enigo;
        win_mouse::move_virtual_desktop(abs_x, abs_y);
        Ok(())
    }
    #[cfg(not(windows))]
    {
        enigo
            .move_mouse(abs_x, abs_y, enigo::Coordinate::Abs)
            .map_err(|e| e.to_string())
    }
}

fn dispatch(
    enigo: &mut Enigo,
    cmd: &InputCommand,
    ox: i32,
    oy: i32,
    w: i32,
    h: i32,
) -> Result<(), String> {
    match cmd {
        InputCommand::Move { x, y } => {
            move_pointer_virtual(
                enigo,
                to_abs_on_monitor(*x, ox, w),
                to_abs_on_monitor(*y, oy, h),
            )?;
        }
        InputCommand::Button { x, y, button, down } => {
            move_pointer_virtual(
                enigo,
                to_abs_on_monitor(*x, ox, w),
                to_abs_on_monitor(*y, oy, h),
            )?;
            let b = match button.as_str() {
                "right" => Button::Right,
                "middle" => Button::Middle,
                _ => Button::Left,
            };
            let dir = if *down { Direction::Press } else { Direction::Release };
            enigo.button(b, dir).map_err(|e| e.to_string())?;
        }
        InputCommand::Scroll { dy, .. } => {
            let lines = (dy / 40.0).round() as i32;
            let lines = if lines == 0 && *dy != 0.0 {
                if *dy > 0.0 { 1 } else { -1 }
            } else {
                lines
            };
            if lines != 0 {
                enigo.scroll(lines, Axis::Vertical).map_err(|e| e.to_string())?;
            }
        }
        InputCommand::Key { key, down, ctrl, alt, shift, meta } => {
            let k = map_key(key).ok_or_else(|| format!("unknown key: {key}"))?;
            if *down {
                if *ctrl { enigo.key(Key::Control, Direction::Press).ok(); }
                if *alt { enigo.key(Key::Alt, Direction::Press).ok(); }
                if *shift { enigo.key(Key::Shift, Direction::Press).ok(); }
                if *meta { enigo.key(Key::Meta, Direction::Press).ok(); }
                enigo.key(k, Direction::Press).map_err(|e| e.to_string())?;
            } else {
                enigo.key(k, Direction::Release).map_err(|e| e.to_string())?;
                if *meta { enigo.key(Key::Meta, Direction::Release).ok(); }
                if *shift { enigo.key(Key::Shift, Direction::Release).ok(); }
                if *alt { enigo.key(Key::Alt, Direction::Release).ok(); }
                if *ctrl { enigo.key(Key::Control, Direction::Release).ok(); }
            }
        }
        InputCommand::Text { text } => {
            enigo.text(text).map_err(|e| e.to_string())?;
        }
        InputCommand::Video { .. } | InputCommand::Monitor { .. } => {}
    }
    Ok(())
}

/// Map a logical key name (DOM-ish) to an enigo Key.
fn map_key(name: &str) -> Option<Key> {
    let k = match name {
        "Enter" | "Return" => Key::Return,
        "Backspace" => Key::Backspace,
        "Tab" => Key::Tab,
        "Escape" | "Esc" => Key::Escape,
        "Space" | " " => Key::Space,
        "Delete" | "Del" => Key::Delete,
        "Home" => Key::Home,
        "End" => Key::End,
        "PageUp" => Key::PageUp,
        "PageDown" => Key::PageDown,
        "ArrowUp" | "Up" => Key::UpArrow,
        "ArrowDown" | "Down" => Key::DownArrow,
        "ArrowLeft" | "Left" => Key::LeftArrow,
        "ArrowRight" | "Right" => Key::RightArrow,
        "F1" => Key::F1,
        "F2" => Key::F2,
        "F3" => Key::F3,
        "F4" => Key::F4,
        "F5" => Key::F5,
        "F6" => Key::F6,
        "F7" => Key::F7,
        "F8" => Key::F8,
        "F9" => Key::F9,
        "F10" => Key::F10,
        "F11" => Key::F11,
        "F12" => Key::F12,
        "Control" | "Ctrl" => Key::Control,
        "Alt" => Key::Alt,
        "Shift" => Key::Shift,
        "Meta" | "Win" | "Super" => Key::Meta,
        other => {
            let mut chars = other.chars();
            let c = chars.next()?;
            if chars.next().is_none() {
                Key::Unicode(c)
            } else {
                return None;
            }
        }
    };
    Some(k)
}
