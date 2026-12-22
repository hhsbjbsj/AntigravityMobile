//! Native input injection (multi-monitor aware) via `enigo` + Win32 `SetCursorPos`.
//!
//! Why Win32 `SetCursorPos` for pointer positioning on Windows?
//! `enigo 0.2`'s `Coordinate::Abs` uses `MOUSEEVENTF_ABSOLUTE` without
//! `MOUSEEVENTF_VIRTUALDESK`, which clamps cursor movement to the primary
//! display only. Using `SetCursorPos(mon.x + local_x, mon.y + local_y)` places
//! the cursor accurately on ANY monitor (including secondary / negative-offset
//! displays), followed by a 0-delta relative move so listeners see a real
//! mouse-move event, and `enigo` handles button presses, wheel, and keyboard.

use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, RwLock};

use enigo::{
    Axis, Button, Coordinate, Direction, Enigo, Key, Keyboard, Mouse, Settings,
};
use tokio::sync::broadcast;

use crate::protocol::{InputCommand, MonitorInfo};

#[cfg(windows)]
#[link(name = "user32")]
extern "system" {
    fn SetCursorPos(x: i32, y: i32) -> i32;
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
            log::info!("input ready (multi-monitor virtual-desktop mapping)");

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
        unsafe {
            SetCursorPos(abs_x, abs_y);
        }
        // Emit a zero-delta relative move so foreground apps update hover state.
        let _ = enigo.move_mouse(0, 0, Coordinate::Rel);
        Ok(())
    }
    #[cfg(not(windows))]
    {
        enigo
            .move_mouse(abs_x, abs_y, Coordinate::Abs)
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
        // Stream/monitor control commands are handled in server.rs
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
