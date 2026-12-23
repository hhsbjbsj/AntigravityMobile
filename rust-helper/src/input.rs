//! Native multi-monitor input injection:
//! - Windows: Pure Win32 `SendInput` (`MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE |
//!   MOUSEEVENTF_VIRTUALDESK`, button down/up, wheel scroll with `dwExtraInfo = 0`)
//!   + `enigo` for keyboard.
//! - macOS: 100% pure thread-safe CoreGraphics `CGEvent` (`CGEventCreateMouseEvent`
//!   with proper Left/Right/OtherMouseDragged state + double-click state,
//!   `CGEventCreateScrollWheelEvent`, `CGEventCreateKeyboardEvent`, and
//!   `CGEventKeyboardSetUnicodeString` for Chinese/Unicode text). Never touches
//!   HIToolbox/AppKit on a background thread and never exits if Accessibility is
//!   granted after launch!
//! - Linux: `enigo`.

use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, RwLock};

#[cfg(not(target_os = "macos"))]
use enigo::{Direction, Enigo, Key, Keyboard, Mouse, Settings};
#[cfg(all(not(windows), not(target_os = "macos")))]
use enigo::{Axis, Button};
use tokio::sync::broadcast;

use crate::protocol::{InputCommand, MonitorInfo};

/// Returns true if the current process has full OS input-injection privileges:
/// - Windows: Administrator token (can interact with elevated windows across UIPI)
/// - macOS: Accessibility permission granted (`AXIsProcessTrusted()`)
/// - Linux: true
pub fn is_elevated() -> bool {
    #[cfg(windows)]
    {
        win_mouse::is_process_elevated()
    }
    #[cfg(target_os = "macos")]
    {
        mac_input::is_accessibility_trusted()
    }
    #[cfg(all(not(windows), not(target_os = "macos")))]
    {
        true
    }
}

/// On macOS, trigger the native system Accessibility prompt if not yet trusted so
/// Terminal / `desktop-helper` is automatically registered in System Settings ->
/// Privacy & Security -> Accessibility.
pub fn prompt_permissions_if_needed() {
    #[cfg(target_os = "macos")]
    {
        if !mac_input::is_accessibility_trusted() {
            log::warn!("macOS Accessibility permission not granted — triggering native macOS prompt");
            mac_input::prompt_accessibility_permission();
        }
    }
}

#[cfg(target_os = "macos")]
mod mac_input {
    use std::ffi::c_void;
    use std::time::{Duration, Instant};

    use crate::protocol::InputCommand;

    const K_CG_EVENT_LEFT_MOUSE_DOWN: u32 = 1;
    const K_CG_EVENT_LEFT_MOUSE_UP: u32 = 2;
    const K_CG_EVENT_RIGHT_MOUSE_DOWN: u32 = 3;
    const K_CG_EVENT_RIGHT_MOUSE_UP: u32 = 4;
    const K_CG_EVENT_MOUSE_MOVED: u32 = 5;
    const K_CG_EVENT_LEFT_MOUSE_DRAGGED: u32 = 6;
    const K_CG_EVENT_RIGHT_MOUSE_DRAGGED: u32 = 7;
    const K_CG_EVENT_OTHER_MOUSE_DOWN: u32 = 25;
    const K_CG_EVENT_OTHER_MOUSE_UP: u32 = 26;
    const K_CG_EVENT_OTHER_MOUSE_DRAGGED: u32 = 27;

    const K_CG_MOUSE_BUTTON_LEFT: u32 = 0;
    const K_CG_MOUSE_BUTTON_RIGHT: u32 = 1;
    const K_CG_MOUSE_BUTTON_CENTER: u32 = 2;

    const K_CG_HID_EVENT_TAP: u32 = 0;
    const K_CG_SCROLL_EVENT_UNIT_LINE: u32 = 1;
    const K_CG_MOUSE_EVENT_CLICK_STATE: u32 = 1;

    const K_CG_EVENT_FLAG_MASK_SHIFT: u64 = 0x0002_0000;
    const K_CG_EVENT_FLAG_MASK_CONTROL: u64 = 0x0004_0000;
    const K_CG_EVENT_FLAG_MASK_ALTERNATE: u64 = 0x0008_0000;
    const K_CG_EVENT_FLAG_MASK_COMMAND: u64 = 0x0010_0000;

    #[repr(C)]
    #[derive(Clone, Copy)]
    struct CGPoint {
        x: f64,
        y: f64,
    }

    #[link(name = "CoreGraphics", kind = "framework")]
    extern "C" {
        fn CGEventCreateMouseEvent(
            source: *const c_void,
            mouse_type: u32,
            mouse_cursor_position: CGPoint,
            mouse_button: u32,
        ) -> *mut c_void;
        fn CGEventCreateScrollWheelEvent(
            source: *const c_void,
            units: u32,
            wheel_count: u32,
            wheel1: i32,
            ...
        ) -> *mut c_void;
        fn CGEventCreateKeyboardEvent(
            source: *const c_void,
            virtual_key: u16,
            key_down: bool,
        ) -> *mut c_void;
        fn CGEventKeyboardSetUnicodeString(
            event: *mut c_void,
            string_length: usize,
            unicode_string: *const u16,
        );
        fn CGEventSetFlags(event: *mut c_void, flags: u64);
        fn CGEventSetIntegerValueField(event: *mut c_void, field: u32, value: i64);
        fn CGEventPost(tap: u32, event: *mut c_void);
    }

    #[link(name = "CoreFoundation", kind = "framework")]
    extern "C" {
        fn CFRelease(cf: *const c_void);
        fn CFDictionaryCreate(
            allocator: *const c_void,
            keys: *const *const c_void,
            values: *const *const c_void,
            num_values: isize,
            key_callbacks: *const c_void,
            value_callbacks: *const c_void,
        ) -> *const c_void;
        static kCFBooleanTrue: *const c_void;
    }

    #[link(name = "ApplicationServices", kind = "framework")]
    extern "C" {
        fn AXIsProcessTrusted() -> bool;
        fn AXIsProcessTrustedWithOptions(options: *const c_void) -> bool;
        static kAXTrustedCheckOptionPrompt: *const c_void;
    }

    pub fn is_accessibility_trusted() -> bool {
        unsafe { AXIsProcessTrusted() }
    }

    pub fn prompt_accessibility_permission() -> bool {
        unsafe {
            let keys = [kAXTrustedCheckOptionPrompt];
            let values = [kCFBooleanTrue];
            let dict = CFDictionaryCreate(
                std::ptr::null(),
                keys.as_ptr(),
                values.as_ptr(),
                1,
                std::ptr::null(),
                std::ptr::null(),
            );
            let trusted = if !dict.is_null() {
                let r = AXIsProcessTrustedWithOptions(dict);
                CFRelease(dict);
                r
            } else {
                AXIsProcessTrusted()
            };
            trusted
        }
    }

    pub struct MacExecutor {
        held_button: Option<u32>,
        last_down_at: Option<Instant>,
        last_down_pos: (i32, i32),
        click_count: i64,
    }

    impl MacExecutor {
        pub fn new() -> Self {
            Self {
                held_button: None,
                last_down_at: None,
                last_down_pos: (0, 0),
                click_count: 1,
            }
        }

        fn post_mouse(&self, ev_type: u32, x: i32, y: i32, btn: u32, click_state: Option<i64>) {
            unsafe {
                let pt = CGPoint { x: x as f64, y: y as f64 };
                let ev = CGEventCreateMouseEvent(std::ptr::null(), ev_type, pt, btn);
                if !ev.is_null() {
                    if let Some(cs) = click_state {
                        CGEventSetIntegerValueField(ev, K_CG_MOUSE_EVENT_CLICK_STATE, cs);
                    }
                    CGEventPost(K_CG_HID_EVENT_TAP, ev);
                    CFRelease(ev as *const c_void);
                }
            }
        }

        pub fn dispatch(&mut self, cmd: &InputCommand, ox: i32, oy: i32, w: i32, h: i32) {
            match cmd {
                InputCommand::Move { x, y } => {
                    let abs_x = super::to_abs_on_monitor(*x, ox, w);
                    let abs_y = super::to_abs_on_monitor(*y, oy, h);
                    let (ev_type, btn) = match self.held_button {
                        Some(K_CG_MOUSE_BUTTON_LEFT) => (K_CG_EVENT_LEFT_MOUSE_DRAGGED, K_CG_MOUSE_BUTTON_LEFT),
                        Some(K_CG_MOUSE_BUTTON_RIGHT) => (K_CG_EVENT_RIGHT_MOUSE_DRAGGED, K_CG_MOUSE_BUTTON_RIGHT),
                        Some(K_CG_MOUSE_BUTTON_CENTER) => (K_CG_EVENT_OTHER_MOUSE_DRAGGED, K_CG_MOUSE_BUTTON_CENTER),
                        _ => (K_CG_EVENT_MOUSE_MOVED, K_CG_MOUSE_BUTTON_LEFT),
                    };
                    self.post_mouse(ev_type, abs_x, abs_y, btn, None);
                }
                InputCommand::Button { x, y, button, down } => {
                    let abs_x = super::to_abs_on_monitor(*x, ox, w);
                    let abs_y = super::to_abs_on_monitor(*y, oy, h);
                    let (btn, ev_type) = match (button.as_str(), *down) {
                        ("right", true) => (K_CG_MOUSE_BUTTON_RIGHT, K_CG_EVENT_RIGHT_MOUSE_DOWN),
                        ("right", false) => (K_CG_MOUSE_BUTTON_RIGHT, K_CG_EVENT_RIGHT_MOUSE_UP),
                        ("middle", true) => (K_CG_MOUSE_BUTTON_CENTER, K_CG_EVENT_OTHER_MOUSE_DOWN),
                        ("middle", false) => (K_CG_MOUSE_BUTTON_CENTER, K_CG_EVENT_OTHER_MOUSE_UP),
                        (_, true) => (K_CG_MOUSE_BUTTON_LEFT, K_CG_EVENT_LEFT_MOUSE_DOWN),
                        (_, false) => (K_CG_MOUSE_BUTTON_LEFT, K_CG_EVENT_LEFT_MOUSE_UP),
                    };
                    if *down {
                        let now = Instant::now();
                        let near = (abs_x - self.last_down_pos.0).abs() <= 8
                            && (abs_y - self.last_down_pos.1).abs() <= 8;
                        let fast = self
                            .last_down_at
                            .map(|t| now.duration_since(t) <= Duration::from_millis(450))
                            .unwrap_or(false);
                        if near && fast && btn == K_CG_MOUSE_BUTTON_LEFT {
                            self.click_count = (self.click_count + 1).min(3);
                        } else {
                            self.click_count = 1;
                        }
                        self.last_down_at = Some(now);
                        self.last_down_pos = (abs_x, abs_y);
                        self.held_button = Some(btn);
                        // Ensure cursor is positioned at click point first
                        self.post_mouse(K_CG_EVENT_MOUSE_MOVED, abs_x, abs_y, btn, None);
                        self.post_mouse(ev_type, abs_x, abs_y, btn, Some(self.click_count));
                    } else {
                        self.held_button = None;
                        self.post_mouse(ev_type, abs_x, abs_y, btn, Some(self.click_count));
                    }
                }
                InputCommand::Scroll { dy, .. } => {
                    let v_lines = (dy / 40.0).round() as i32;
                    let v_lines = if v_lines == 0 && *dy != 0.0 {
                        if *dy > 0.0 { 1 } else { -1 }
                    } else {
                        v_lines
                    };
                    if v_lines != 0 {
                        unsafe {
                            // Positive dy from phone = scroll content down = negative CG wheel delta
                            let ev = CGEventCreateScrollWheelEvent(
                                std::ptr::null(),
                                K_CG_SCROLL_EVENT_UNIT_LINE,
                                1,
                                -v_lines,
                            );
                            if !ev.is_null() {
                                CGEventPost(K_CG_HID_EVENT_TAP, ev);
                                CFRelease(ev as *const c_void);
                            }
                        }
                    }
                }
                InputCommand::Key { key, down, ctrl, alt, shift, meta } => {
                    let mut flags: u64 = 0;
                    if *ctrl { flags |= K_CG_EVENT_FLAG_MASK_CONTROL; }
                    if *alt { flags |= K_CG_EVENT_FLAG_MASK_ALTERNATE; }
                    if *shift { flags |= K_CG_EVENT_FLAG_MASK_SHIFT; }
                    if *meta { flags |= K_CG_EVENT_FLAG_MASK_COMMAND; }

                    if let Some(vk) = map_mac_keycode(key) {
                        unsafe {
                            let ev = CGEventCreateKeyboardEvent(std::ptr::null(), vk, *down);
                            if !ev.is_null() {
                                if flags != 0 {
                                    CGEventSetFlags(ev, flags);
                                }
                                CGEventPost(K_CG_HID_EVENT_TAP, ev);
                                CFRelease(ev as *const c_void);
                            }
                        }
                    } else if *down {
                        // Fallback for single Unicode character keys
                        let utf16: Vec<u16> = key.encode_utf16().collect();
                        if !utf16.is_empty() {
                            self.post_unicode_key(&utf16, flags);
                        }
                    }
                }
                InputCommand::Text { text } => {
                    // Send in small UTF-16 chunks (CGEventKeyboardSetUnicodeString limit is 20 code units per event)
                    let utf16: Vec<u16> = text.encode_utf16().collect();
                    for chunk in utf16.chunks(16) {
                        self.post_unicode_key(chunk, 0);
                    }
                }
                InputCommand::Video { .. } | InputCommand::Monitor { .. } | InputCommand::KeepAwake { .. } => {}
            }
        }

        fn post_unicode_key(&self, utf16: &[u16], flags: u64) {
            unsafe {
                let down = CGEventCreateKeyboardEvent(std::ptr::null(), 0, true);
                if !down.is_null() {
                    if flags != 0 { CGEventSetFlags(down, flags); }
                    CGEventKeyboardSetUnicodeString(down, utf16.len(), utf16.as_ptr());
                    CGEventPost(K_CG_HID_EVENT_TAP, down);
                    CFRelease(down as *const c_void);
                }
                let up = CGEventCreateKeyboardEvent(std::ptr::null(), 0, false);
                if !up.is_null() {
                    if flags != 0 { CGEventSetFlags(up, flags); }
                    CGEventKeyboardSetUnicodeString(up, utf16.len(), utf16.as_ptr());
                    CGEventPost(K_CG_HID_EVENT_TAP, up);
                    CFRelease(up as *const c_void);
                }
            }
        }
    }

    fn map_mac_keycode(name: &str) -> Option<u16> {
        let vk = match name {
            "Enter" | "Return" => 0x24,
            "Tab" => 0x30,
            "Space" | " " => 0x31,
            "Backspace" => 0x33,
            "Escape" | "Esc" => 0x35,
            "Delete" | "Del" => 0x75,
            "Home" => 0x73,
            "End" => 0x77,
            "PageUp" => 0x74,
            "PageDown" => 0x79,
            "ArrowLeft" | "Left" => 0x7B,
            "ArrowRight" | "Right" => 0x7C,
            "ArrowDown" | "Down" => 0x7D,
            "ArrowUp" | "Up" => 0x7E,
            "F1" => 0x7A,
            "F2" => 0x78,
            "F3" => 0x63,
            "F4" => 0x76,
            "F5" => 0x60,
            "F6" => 0x61,
            "F7" => 0x62,
            "F8" => 0x64,
            "F9" => 0x65,
            "F10" => 0x6D,
            "F11" => 0x67,
            "F12" => 0x6F,
            "Control" | "Ctrl" => 0x3B,
            "Alt" => 0x3A,
            "Shift" => 0x38,
            "Meta" | "Win" | "Super" => 0x37,
            "a" | "A" => 0x00,
            "s" | "S" => 0x01,
            "d" | "D" => 0x02,
            "f" | "F" => 0x03,
            "h" | "H" => 0x04,
            "g" | "G" => 0x05,
            "z" | "Z" => 0x06,
            "x" | "X" => 0x07,
            "c" | "C" => 0x08,
            "v" | "V" => 0x09,
            "b" | "B" => 0x0B,
            "q" | "Q" => 0x0C,
            "w" | "W" => 0x0D,
            "e" | "E" => 0x0E,
            "r" | "R" => 0x0F,
            "y" | "Y" => 0x10,
            "t" | "T" => 0x11,
            "1" => 0x12,
            "2" => 0x13,
            "3" => 0x14,
            "4" => 0x15,
            "6" => 0x16,
            "5" => 0x17,
            "=" => 0x18,
            "9" => 0x19,
            "7" => 0x1A,
            "-" => 0x1B,
            "8" => 0x1C,
            "0" => 0x1D,
            "]" => 0x1E,
            "o" | "O" => 0x1F,
            "u" | "U" => 0x20,
            "[" => 0x21,
            "i" | "I" => 0x22,
            "p" | "P" => 0x23,
            "l" | "L" => 0x25,
            "j" | "J" => 0x26,
            "'" => 0x27,
            "k" | "K" => 0x28,
            ";" => 0x29,
            "\\" => 0x2A,
            "," => 0x2B,
            "/" => 0x2C,
            "n" | "N" => 0x2D,
            "m" | "M" => 0x2E,
            "." => 0x2F,
            "`" => 0x32,
            _ => return None,
        };
        Some(vk)
    }
}

#[cfg(windows)]
mod win_mouse {
    use std::mem::size_of;

    const INPUT_MOUSE: u32 = 0;
    const MOUSEEVENTF_MOVE: u32 = 0x0001;
    const MOUSEEVENTF_LEFTDOWN: u32 = 0x0002;
    const MOUSEEVENTF_LEFTUP: u32 = 0x0004;
    const MOUSEEVENTF_RIGHTDOWN: u32 = 0x0008;
    const MOUSEEVENTF_RIGHTUP: u32 = 0x0010;
    const MOUSEEVENTF_MIDDLEDOWN: u32 = 0x0020;
    const MOUSEEVENTF_MIDDLEUP: u32 = 0x0040;
    const MOUSEEVENTF_WHEEL: u32 = 0x0800;
    const MOUSEEVENTF_HWHEEL: u32 = 0x1000;
    const MOUSEEVENTF_VIRTUALDESK: u32 = 0x4000;
    const MOUSEEVENTF_ABSOLUTE: u32 = 0x8000;
    const WHEEL_DELTA: i32 = 120;

    const SM_XVIRTUALSCREEN: i32 = 76;
    const SM_YVIRTUALSCREEN: i32 = 77;
    const SM_CXVIRTUALSCREEN: i32 = 78;
    const SM_CYVIRTUALSCREEN: i32 = 79;

    const TOKEN_QUERY: u32 = 0x0008;
    const TOKEN_ELEVATION_CLASS: u32 = 20;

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

    #[link(name = "kernel32")]
    extern "system" {
        fn GetCurrentProcess() -> isize;
        fn CloseHandle(h_object: isize) -> i32;
    }

    #[link(name = "advapi32")]
    extern "system" {
        fn OpenProcessToken(
            process_handle: isize,
            desired_access: u32,
            token_handle: *mut isize,
        ) -> i32;
        fn GetTokenInformation(
            token_handle: isize,
            token_information_class: u32,
            token_information: *mut u32,
            token_information_length: u32,
            return_length: *mut u32,
        ) -> i32;
    }

    pub fn is_process_elevated() -> bool {
        unsafe {
            let mut token: isize = 0;
            if OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &mut token) == 0 {
                return false;
            }
            let mut elevated: u32 = 0;
            let mut ret_len: u32 = 0;
            let ok = GetTokenInformation(
                token,
                TOKEN_ELEVATION_CLASS,
                &mut elevated,
                size_of::<u32>() as u32,
                &mut ret_len,
            );
            CloseHandle(token);
            ok != 0 && elevated != 0
        }
    }

    fn make_move_input(abs_x: i32, abs_y: i32) -> Option<INPUT> {
        unsafe {
            let vx = GetSystemMetrics(SM_XVIRTUALSCREEN) as i64;
            let vy = GetSystemMetrics(SM_YVIRTUALSCREEN) as i64;
            let vw = GetSystemMetrics(SM_CXVIRTUALSCREEN) as i64;
            let vh = GetSystemMetrics(SM_CYVIRTUALSCREEN) as i64;

            if vw <= 1 || vh <= 1 {
                return None;
            }
            let nx = (((abs_x as i64 - vx) * 65535 + (vw - 1) / 2) / (vw - 1))
                .clamp(0, 65535) as i32;
            let ny = (((abs_y as i64 - vy) * 65535 + (vh - 1) / 2) / (vh - 1))
                .clamp(0, 65535) as i32;
            Some(INPUT {
                r#type: INPUT_MOUSE,
                mi: MOUSEINPUT {
                    dx: nx,
                    dy: ny,
                    mouse_data: 0,
                    dw_flags: MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK,
                    time: 0,
                    dw_extra_info: 0,
                },
            })
        }
    }

    pub fn move_virtual_desktop(abs_x: i32, abs_y: i32) {
        unsafe {
            if let Some(input) = make_move_input(abs_x, abs_y) {
                if SendInput(1, &input, size_of::<INPUT>() as i32) == 1 {
                    return;
                }
            }
            SetCursorPos(abs_x, abs_y);
        }
    }

    pub fn button_at_virtual_desktop(abs_x: i32, abs_y: i32, button: &str, down: bool) {
        let btn_flag = match (button, down) {
            ("right", true) => MOUSEEVENTF_RIGHTDOWN,
            ("right", false) => MOUSEEVENTF_RIGHTUP,
            ("middle", true) => MOUSEEVENTF_MIDDLEDOWN,
            ("middle", false) => MOUSEEVENTF_MIDDLEUP,
            (_, true) => MOUSEEVENTF_LEFTDOWN,
            (_, false) => MOUSEEVENTF_LEFTUP,
        };
        let btn_input = INPUT {
            r#type: INPUT_MOUSE,
            mi: MOUSEINPUT {
                dx: 0,
                dy: 0,
                mouse_data: 0,
                dw_flags: btn_flag,
                time: 0,
                dw_extra_info: 0,
            },
        };
        unsafe {
            if let Some(move_in) = make_move_input(abs_x, abs_y) {
                let batch = [move_in, btn_input];
                SendInput(2, batch.as_ptr(), size_of::<INPUT>() as i32);
            } else {
                SetCursorPos(abs_x, abs_y);
                SendInput(1, &btn_input, size_of::<INPUT>() as i32);
            }
        }
    }

    pub fn wheel_scroll(vertical_lines: i32, horizontal_lines: i32) {
        unsafe {
            if vertical_lines != 0 {
                let delta = (-vertical_lines).saturating_mul(WHEEL_DELTA) as u32;
                let input = INPUT {
                    r#type: INPUT_MOUSE,
                    mi: MOUSEINPUT {
                        dx: 0,
                        dy: 0,
                        mouse_data: delta,
                        dw_flags: MOUSEEVENTF_WHEEL,
                        time: 0,
                        dw_extra_info: 0,
                    },
                };
                SendInput(1, &input, size_of::<INPUT>() as i32);
            }
            if horizontal_lines != 0 {
                let delta = horizontal_lines.saturating_mul(WHEEL_DELTA) as u32;
                let input = INPUT {
                    r#type: INPUT_MOUSE,
                    mi: MOUSEINPUT {
                        dx: 0,
                        dy: 0,
                        mouse_data: delta,
                        dw_flags: MOUSEEVENTF_HWHEEL,
                        time: 0,
                        dw_extra_info: 0,
                    },
                };
                SendInput(1, &input, size_of::<INPUT>() as i32);
            }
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
            #[cfg(target_os = "macos")]
            {
                let mut mac = mac_input::MacExecutor::new();
                let fallback = (1440, 900);
                log::info!(
                    "input ready (pure thread-safe macOS CoreGraphics CGEvent, accessibility_trusted={})",
                    is_elevated()
                );
                while let Ok(cmd) = rx.recv() {
                    let (ox, oy, w, h) = active_bounds(&monitors, &active_monitor, fallback);
                    mac.dispatch(&cmd, ox, oy, w, h);
                }
                return;
            }

            #[cfg(not(target_os = "macos"))]
            {
                let mut enigo = match Enigo::new(&Settings::default()) {
                    Ok(e) => e,
                    Err(e) => {
                        log::error!("enigo init failed, input disabled: {e}");
                        return;
                    }
                };

                let fallback = enigo.main_display().unwrap_or((1920, 1080));
                log::info!(
                    "input ready (pure Win32 SendInput virtual-desktop mapping, elevated={})",
                    is_elevated()
                );

                while let Ok(cmd) = rx.recv() {
                    let (ox, oy, w, h) = active_bounds(&monitors, &active_monitor, fallback);
                    if let Err(e) = dispatch(&mut enigo, &cmd, ox, oy, w, h) {
                        log::debug!("input dispatch error: {e}");
                    }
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

#[cfg(not(target_os = "macos"))]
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

#[cfg(not(target_os = "macos"))]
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
            let abs_x = to_abs_on_monitor(*x, ox, w);
            let abs_y = to_abs_on_monitor(*y, oy, h);
            #[cfg(windows)]
            {
                win_mouse::button_at_virtual_desktop(abs_x, abs_y, button.as_str(), *down);
            }
            #[cfg(not(windows))]
            {
                move_pointer_virtual(enigo, abs_x, abs_y)?;
                let b = match button.as_str() {
                    "right" => Button::Right,
                    "middle" => Button::Middle,
                    _ => Button::Left,
                };
                let dir = if *down { Direction::Press } else { Direction::Release };
                enigo.button(b, dir).map_err(|e| e.to_string())?;
            }
        }
        InputCommand::Scroll { dx, dy, .. } => {
            let v_lines = (dy / 40.0).round() as i32;
            let v_lines = if v_lines == 0 && *dy != 0.0 {
                if *dy > 0.0 { 1 } else { -1 }
            } else {
                v_lines
            };
            let h_lines = (dx / 40.0).round() as i32;
            #[cfg(windows)]
            {
                win_mouse::wheel_scroll(v_lines, h_lines);
            }
            #[cfg(not(windows))]
            {
                if v_lines != 0 {
                    enigo.scroll(v_lines, Axis::Vertical).map_err(|e| e.to_string())?;
                }
                if h_lines != 0 {
                    enigo.scroll(h_lines, Axis::Horizontal).map_err(|e| e.to_string())?;
                }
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
        InputCommand::Video { .. } | InputCommand::Monitor { .. } | InputCommand::KeepAwake { .. } => {}
    }
    Ok(())
}

#[cfg(not(target_os = "macos"))]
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
