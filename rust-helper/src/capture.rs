//! Desktop capture (multi-monitor aware). Uses `scrap` (DXGI Desktop
//! Duplication on Windows) to grab whichever monitor is selected, JPEG/H.264
//! encodes each frame, and pushes it into the frame hub.

use std::io::ErrorKind::WouldBlock;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, RwLock};
use std::time::{Duration, Instant};

use image::codecs::jpeg::JpegEncoder;
use image::{ExtendedColorType, ImageEncoder};
use scrap::{Capturer, Display};
use tokio::sync::broadcast;

use crate::h264::H264;
use crate::protocol::{HelperEvent, MonitorInfo};

/// Tunables for the capture loop.
#[derive(Clone, Copy)]
pub struct CaptureOpts {
    pub max_w: u32,
    pub max_h: u32,
    pub quality: u8,
    pub fps: u32,
}

impl Default for CaptureOpts {
    fn default() -> Self {
        Self { max_w: 2560, max_h: 1600, quality: 62, fps: 20 }
    }
}

#[cfg(windows)]
mod win_monitors {
    use std::mem::{size_of, zeroed};

    const MONITORINFOF_PRIMARY: u32 = 1;

    #[repr(C)]
    #[derive(Clone, Copy)]
    pub struct RECT {
        pub left: i32,
        pub top: i32,
        pub right: i32,
        pub bottom: i32,
    }

    #[repr(C)]
    struct MONITORINFOEXW {
        cb_size: u32,
        rc_monitor: RECT,
        rc_work: RECT,
        dw_flags: u32,
        sz_device: [u16; 32],
    }

    type MonitorEnumProc =
        unsafe extern "system" fn(hmonitor: isize, hdc: isize, lprect: *mut RECT, lparam: isize) -> i32;

    #[link(name = "user32")]
    extern "system" {
        fn EnumDisplayMonitors(
            hdc: isize,
            lprc_clip: *const RECT,
            lpfn_enum: MonitorEnumProc,
            dw_data: isize,
        ) -> i32;
        fn GetMonitorInfoW(hmonitor: isize, lpmi: *mut MONITORINFOEXW) -> i32;
        fn SetProcessDPIAware() -> i32;
    }

    pub struct WinMonitorRect {
        pub device: String,
        pub x: i32,
        pub y: i32,
        pub primary: bool,
    }

    pub fn enable_dpi_awareness() {
        unsafe {
            SetProcessDPIAware();
        }
    }

    unsafe extern "system" fn enum_proc(
        hmonitor: isize,
        _hdc: isize,
        _lprect: *mut RECT,
        lparam: isize,
    ) -> i32 {
        let out = &mut *(lparam as *mut Vec<WinMonitorRect>);
        let mut info: MONITORINFOEXW = zeroed();
        info.cb_size = size_of::<MONITORINFOEXW>() as u32;
        if GetMonitorInfoW(hmonitor, &mut info) != 0 {
            let len = info.sz_device.iter().position(|&c| c == 0).unwrap_or(info.sz_device.len());
            let device = String::from_utf16_lossy(&info.sz_device[..len]);
            let r = info.rc_monitor;
            out.push(WinMonitorRect {
                device,
                x: r.left,
                y: r.top,
                primary: (info.dw_flags & MONITORINFOF_PRIMARY) != 0,
            });
        }
        1
    }

    pub fn list_win_monitors() -> Vec<WinMonitorRect> {
        let mut out = Vec::new();
        unsafe {
            EnumDisplayMonitors(
                0,
                std::ptr::null(),
                enum_proc,
                &mut out as *mut Vec<WinMonitorRect> as isize,
            );
        }
        out
    }
}

#[cfg(target_os = "macos")]
mod mac_monitors {
    type CGDirectDisplayID = u32;

    #[repr(C)]
    #[derive(Clone, Copy)]
    pub struct CGPoint {
        pub x: f64,
        pub y: f64,
    }

    #[repr(C)]
    #[derive(Clone, Copy)]
    pub struct CGSize {
        pub width: f64,
        pub height: f64,
    }

    #[repr(C)]
    #[derive(Clone, Copy)]
    pub struct CGRect {
        pub origin: CGPoint,
        pub size: CGSize,
    }

    #[link(name = "CoreGraphics", kind = "framework")]
    extern "C" {
        fn CGGetActiveDisplayList(
            max_displays: u32,
            active_displays: *mut CGDirectDisplayID,
            display_count: *mut u32,
        ) -> i32;
        fn CGDisplayBounds(display: CGDirectDisplayID) -> CGRect;
        fn CGDisplayIsMain(display: CGDirectDisplayID) -> u32;
        fn CGPreflightScreenCaptureAccess() -> bool;
        fn CGRequestScreenCaptureAccess() -> bool;
    }

    pub struct MacMonitorRect {
        pub x: i32,
        pub y: i32,
        pub width: u32,
        pub height: u32,
        pub primary: bool,
    }

    pub fn has_screen_capture_access() -> bool {
        unsafe { CGPreflightScreenCaptureAccess() }
    }

    pub fn request_screen_capture_access() -> bool {
        unsafe { CGRequestScreenCaptureAccess() }
    }

    pub fn list_mac_monitors() -> Vec<MacMonitorRect> {
        let mut ids = [0u32; 16];
        let mut count: u32 = 0;
        let err = unsafe { CGGetActiveDisplayList(ids.len() as u32, ids.as_mut_ptr(), &mut count) };
        if err != 0 || count == 0 {
            return Vec::new();
        }
        let mut out = Vec::with_capacity(count as usize);
        for &id in &ids[..(count as usize).min(ids.len())] {
            let b = unsafe { CGDisplayBounds(id) };
            let primary = unsafe { CGDisplayIsMain(id) != 0 };
            out.push(MacMonitorRect {
                x: b.origin.x.round() as i32,
                y: b.origin.y.round() as i32,
                width: b.size.width.round().max(1.0) as u32,
                height: b.size.height.round().max(1.0) as u32,
                primary,
            });
        }
        out
    }
}

pub fn enable_dpi_awareness() {
    #[cfg(windows)]
    win_monitors::enable_dpi_awareness();
    #[cfg(target_os = "macos")]
    {
        if !mac_monitors::has_screen_capture_access() {
            log::warn!(
                "macOS Screen Recording permission not granted yet — requesting access (System Settings -> Privacy & Security -> Screen Recording)"
            );
            mac_monitors::request_screen_capture_access();
        }
    }
}

/// Enumerate all capturable monitors in the exact index order of `scrap::Display::all()`,
/// enriched with exact Windows virtual-desktop origins `(x, y)` and `primary` flag.
pub fn enumerate_monitors() -> Result<Vec<MonitorInfo>, String> {
    #[cfg(windows)]
    {
        let win_list = win_monitors::list_win_monitors();
        let dxgi_displays = scrap::dxgi::Displays::new().map_err(|e| e.to_string())?;
        let mut result = Vec::new();
        for (idx, d) in dxgi_displays.enumerate() {
            let raw_name = String::from_utf16_lossy(d.name());
            let w = d.width().max(0) as u32;
            let h = d.height().max(0) as u32;
            let matched = win_list
                .iter()
                .find(|m| m.device.eq_ignore_ascii_case(&raw_name))
                .or_else(|| win_list.get(idx));
            let (x, y, primary) = match matched {
                Some(m) => (m.x, m.y, m.primary),
                None => (0, 0, idx == 0),
            };
            result.push(MonitorInfo {
                index: idx,
                name: if raw_name.is_empty() {
                    format!("显示器 {}", idx + 1)
                } else {
                    raw_name
                },
                width: w,
                height: h,
                x,
                y,
                primary,
            });
        }
        if result.is_empty() {
            return Err("no DXGI displays found".into());
        }
        Ok(result)
    }

    #[cfg(target_os = "macos")]
    {
        let mac_list = mac_monitors::list_mac_monitors();
        if !mac_list.is_empty() {
            return Ok(mac_list
                .into_iter()
                .enumerate()
                .map(|(idx, m)| MonitorInfo {
                    index: idx,
                    name: if m.primary {
                        format!("主显示器 {}", idx + 1)
                    } else {
                        format!("外接显示器 {}", idx + 1)
                    },
                    width: m.width,
                    height: m.height,
                    x: m.x,
                    y: m.y,
                    primary: m.primary,
                })
                .collect());
        }
        let displays = Display::all().map_err(|e| e.to_string())?;
        if displays.is_empty() {
            return Err("no displays found".into());
        }
        Ok(displays
            .into_iter()
            .enumerate()
            .map(|(idx, d)| MonitorInfo {
                index: idx,
                name: format!("Display {}", idx + 1),
                width: d.width() as u32,
                height: d.height() as u32,
                x: 0,
                y: 0,
                primary: idx == 0,
            })
            .collect())
    }

    #[cfg(all(not(windows), not(target_os = "macos")))]
    {
        let displays = Display::all().map_err(|e| e.to_string())?;
        if displays.is_empty() {
            return Err("no displays found".into());
        }
        Ok(displays
            .into_iter()
            .enumerate()
            .map(|(idx, d)| MonitorInfo {
                index: idx,
                name: format!("Display {}", idx + 1),
                width: d.width() as u32,
                height: d.height() as u32,
                x: 0,
                y: 0,
                primary: idx == 0,
            })
            .collect())
    }
}

/// Spawn the capture thread. It owns its Display/Capturer, reacts immediately
/// when `active_monitor` changes, and re-creates on DXGI errors.
pub fn spawn(
    frames_tx: broadcast::Sender<Vec<u8>>,
    events_tx: broadcast::Sender<HelperEvent>,
    monitors: Arc<RwLock<Vec<MonitorInfo>>>,
    active_monitor: Arc<AtomicUsize>,
    opts: CaptureOpts,
    h264: Arc<AtomicBool>,
) {
    std::thread::Builder::new()
        .name("capture".into())
        .spawn(move || loop {
            if let Err(e) = run_once(&frames_tx, &events_tx, &monitors, &active_monitor, opts, &h264) {
                log::warn!("capture restarting after error: {e}");
                std::thread::sleep(Duration::from_millis(300));
            }
        })
        .expect("spawn capture thread");
}

/// One capturer lifetime: grabs frames from the currently selected monitor
/// until either `active_monitor` changes (clean switch) or a DXGI error occurs.
fn run_once(
    frames_tx: &broadcast::Sender<Vec<u8>>,
    events_tx: &broadcast::Sender<HelperEvent>,
    monitors: &Arc<RwLock<Vec<MonitorInfo>>>,
    active_monitor: &Arc<AtomicUsize>,
    opts: CaptureOpts,
    h264: &AtomicBool,
) -> Result<(), String> {
    // Refresh monitor catalog before opening capturer (handles hot-plug / resolution changes).
    if let Ok(fresh) = enumerate_monitors() {
        if let Ok(mut guard) = monitors.write() {
            *guard = fresh;
        }
    }

    let mut displays = Display::all().map_err(|e| e.to_string())?;
    if displays.is_empty() {
        return Err("no display available".into());
    }

    let requested = active_monitor.load(Ordering::Relaxed);
    let idx = if requested < displays.len() { requested } else { 0 };
    if idx != requested {
        active_monitor.store(idx, Ordering::Relaxed);
    }

    let display = displays.swap_remove(idx);
    let w = display.width();
    let h = display.height();
    let mut cap = Capturer::new(display).map_err(|e| e.to_string())?;
    log::info!("capture started on monitor #{idx}: {w}x{h}");

    // Broadcast updated Hello so Node/phone know the active monitor & dimensions.
    let mon_list = monitors.read().map(|g| g.clone()).unwrap_or_default();
    let _ = events_tx.send(HelperEvent::Hello {
        width: w as u32,
        height: h as u32,
        monitor: idx,
        monitors: mon_list,
        pairing_code: None,
        elevated: crate::input::is_elevated(),
    });

    let factor = downsample_factor(w as u32, h as u32, opts.max_w, opts.max_h);
    let frame_interval = Duration::from_millis((1000 / opts.fps.max(1)) as u64);
    let mut enc: Option<H264> = None;

    loop {
        // React immediately if the user switched monitors from the phone.
        if active_monitor.load(Ordering::Relaxed) != idx {
            log::info!("switching capture from monitor #{idx} to #{}", active_monitor.load(Ordering::Relaxed));
            return Ok(());
        }

        let t0 = Instant::now();
        match cap.frame() {
            Ok(frame) => {
                let stride = frame.len() / h;
                if h264.load(Ordering::Relaxed) {
                    let (rgb, ow, oh) = downsample_rgb(&frame, w, h, stride, factor, true);
                    if enc.is_none() {
                        match H264::new(opts.fps, 2_500_000) {
                            Ok(e) => enc = Some(e),
                            Err(e) => log::warn!("h264 init failed, staying on JPEG: {e}"),
                        }
                    }
                    if let Some(e) = enc.as_mut() {
                        match e.encode(&rgb, ow, oh) {
                            Ok(pkt) => { let _ = frames_tx.send(pkt); }
                            Err(err) => log::debug!("h264 encode failed: {err}"),
                        }
                    }
                } else {
                    enc = None;
                    match encode_jpeg(&frame, w, h, stride, factor, opts.quality) {
                        Ok(mut jpeg) => {
                            jpeg.insert(0, 0x4A);
                            let _ = frames_tx.send(jpeg);
                        }
                        Err(e) => log::debug!("encode failed: {e}"),
                    }
                }
            }
            Err(ref e) if e.kind() == WouldBlock => {
                std::thread::sleep(Duration::from_millis(2));
                continue;
            }
            Err(e) => return Err(e.to_string()),
        }
        if let Some(rem) = frame_interval.checked_sub(t0.elapsed()) {
            std::thread::sleep(rem);
        }
    }
}

/// Smallest integer factor f such that ceil(w/f) <= max_w and ceil(h/f) <= max_h.
fn downsample_factor(w: u32, h: u32, max_w: u32, max_h: u32) -> u32 {
    let fw = (w + max_w - 1) / max_w.max(1);
    let fh = (h + max_h - 1) / max_h.max(1);
    fw.max(fh).max(1)
}

/// BGRA(+stride) -> tightly-packed RGB, integer-downsampled by `factor`.
fn downsample_rgb(
    src: &[u8],
    w: usize,
    h: usize,
    stride: usize,
    factor: u32,
    even: bool,
) -> (Vec<u8>, usize, usize) {
    let f = factor as usize;
    let mut out_w = (w + f - 1) / f;
    let mut out_h = (h + f - 1) / f;
    if even {
        out_w &= !1;
        out_h &= !1;
    }
    let mut rgb = Vec::with_capacity(out_w * out_h * 3);
    for oy in 0..out_h {
        let row = (oy * f) * stride;
        for ox in 0..out_w {
            let p = row + (ox * f) * 4;
            rgb.push(src[p + 2]); // R
            rgb.push(src[p + 1]); // G
            rgb.push(src[p]); // B
        }
    }
    (rgb, out_w, out_h)
}

/// BGRA(+stride) -> RGB (downsampled by `factor`) -> baseline JPEG bytes.
fn encode_jpeg(
    src: &[u8],
    w: usize,
    h: usize,
    stride: usize,
    factor: u32,
    quality: u8,
) -> Result<Vec<u8>, String> {
    let (rgb, out_w, out_h) = downsample_rgb(src, w, h, stride, factor, false);
    let mut out = Vec::new();
    JpegEncoder::new_with_quality(&mut out, quality)
        .write_image(&rgb, out_w as u32, out_h as u32, ExtendedColorType::Rgb8)
        .map_err(|e| e.to_string())?;
    Ok(out)
}
