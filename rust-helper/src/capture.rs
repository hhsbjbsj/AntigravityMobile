//! Desktop capture (multi-monitor aware).
//! - Windows / Linux: uses `scrap` (DXGI Desktop Duplication on Windows)
//! - macOS: uses Apple's native GPU-accelerated `ScreenCaptureKit` (`SCStream`)
//!   with hardware downscaling + non-blocking latest-frame conflation (eliminates
//!   legacy `CGDisplayStream` Sequoia freezes and Retina bandwidth bloat).

#[cfg(not(target_os = "macos"))]
use std::io::ErrorKind::WouldBlock;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicUsize, Ordering};
use std::sync::{Arc, RwLock};
use std::time::Duration;
#[cfg(not(target_os = "macos"))]
use std::time::Instant;

use image::codecs::jpeg::JpegEncoder;
use image::{ExtendedColorType, ImageEncoder};
#[cfg(not(target_os = "macos"))]
use scrap::{Capturer, Display};
use tokio::sync::broadcast;

use crate::h264::H264;
use crate::protocol::{HelperEvent, MonitorInfo};

/// Shared dynamic stream settings updated live from Node/phone (e.g. switching
/// between 20fps JPEG desktop mode and 60fps H.264 ultra-low-latency game streaming).
#[derive(Clone)]
pub struct StreamSettings {
    pub h264: Arc<AtomicBool>,
    pub target_fps: Arc<AtomicU32>,
    pub target_bitrate_kbps: Arc<AtomicU32>,
    pub target_max_w: Arc<AtomicU32>,
    pub force_keyframe: Arc<AtomicBool>,
    pub udp_active: Arc<AtomicBool>,
    pub screen_watching: Arc<AtomicBool>,
}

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
        // 1440x960 max @ quality 58 keeps phone display razor-sharp while reducing
        // Retina / 4K JPEG frame sizes by 4x-6x (~50-85 KB) for near-zero latency.
        Self { max_w: 1440, max_h: 960, quality: 58, fps: 20 }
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
        pub display_id: u32,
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
                display_id: id,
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
        Err("no active macOS displays found".into())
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
/// when `active_monitor` or stream settings change, and re-creates on DXGI errors.
pub fn spawn(
    frames_tx: broadcast::Sender<Vec<u8>>,
    events_tx: broadcast::Sender<HelperEvent>,
    monitors: Arc<RwLock<Vec<MonitorInfo>>>,
    active_monitor: Arc<AtomicUsize>,
    opts: CaptureOpts,
    stream: StreamSettings,
) {
    std::thread::Builder::new()
        .name("capture".into())
        .spawn(move || loop {
            if let Err(e) = run_once(&frames_tx, &events_tx, &monitors, &active_monitor, opts, &stream) {
                log::warn!("capture restarting after error: {e}");
                std::thread::sleep(Duration::from_millis(300));
            }
        })
        .expect("spawn capture thread");
}

/// Compute proportional even output dimensions fitting within `max_w` x `max_h`.
fn fit_even_dims(src_w: usize, src_h: usize, max_w: u32, max_h: u32) -> (usize, usize) {
    let sw = src_w.max(2) as f64;
    let sh = src_h.max(2) as f64;
    let scale = (max_w.max(320) as f64 / sw)
        .min(max_h.max(240) as f64 / sh)
        .min(1.0);
    let ow = (((sw * scale).round() as usize) & !1).max(2);
    let oh = (((sh * scale).round() as usize) & !1).max(2);
    (ow, oh)
}

/// One capturer lifetime on macOS using Apple's native ScreenCaptureKit (`SCStream`).
/// GPU hardware downscales Retina/4K displays directly into phone-friendly BGRA frames,
/// while a non-blocking latest-frame slot ensures the Apple dispatch queue never stalls
/// and stale intermediate frames are dropped automatically.
#[cfg(target_os = "macos")]
fn run_once(
    frames_tx: &broadcast::Sender<Vec<u8>>,
    events_tx: &broadcast::Sender<HelperEvent>,
    monitors: &Arc<RwLock<Vec<MonitorInfo>>>,
    active_monitor: &Arc<AtomicUsize>,
    opts: CaptureOpts,
    stream_cfg: &StreamSettings,
) -> Result<(), String> {
    use screencapturekit::cm::CMSampleBufferExt;
    use screencapturekit::cv::CVPixelBufferLockFlags;
    use screencapturekit::prelude::*;
    use std::sync::{Condvar, Mutex};

    struct RawFrame {
        bgra: Vec<u8>,
        w: usize,
        h: usize,
        stride: usize,
    }

    struct LatestFrameHandler {
        slot: Arc<(Mutex<Option<RawFrame>>, Condvar)>,
    }

    impl SCStreamOutputTrait for LatestFrameHandler {
        fn did_output_sample_buffer(&self, sample: CMSampleBuffer, output_type: SCStreamOutputType) {
            if !matches!(output_type, SCStreamOutputType::Screen) {
                return;
            }
            if let Some(pixel_buffer) = sample.pixel_buffer() {
                if let Ok(guard) = pixel_buffer.lock(CVPixelBufferLockFlags::READ_ONLY) {
                    let w = guard.width();
                    let h = guard.height();
                    let stride = guard.bytes_per_row();
                    if w > 0 && h > 0 && stride >= w * 4 {
                        if let Some(slice) = unsafe { guard.as_slice() } {
                            let need = stride.saturating_mul(h);
                            if slice.len() >= need {
                                let mut bgra = Vec::with_capacity(need);
                                bgra.extend_from_slice(&slice[..need]);
                                let (lock, cvar) = &*self.slot;
                                if let Ok(mut pending) = lock.lock() {
                                    *pending = Some(RawFrame { bgra, w, h, stride });
                                    cvar.notify_one();
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if let Ok(fresh) = enumerate_monitors() {
        if let Ok(mut guard) = monitors.write() {
            *guard = fresh;
        }
    }

    let mac_list = mac_monitors::list_mac_monitors();
    if mac_list.is_empty() {
        return Err("no active macOS displays found".into());
    }

    let requested = active_monitor.load(Ordering::Relaxed);
    let idx = if requested < mac_list.len() { requested } else { 0 };
    if idx != requested {
        active_monitor.store(idx, Ordering::Relaxed);
    }
    let target_mac = &mac_list[idx];

    let content = SCShareableContent::get().map_err(|e| format!("SCShareableContent failed: {e}"))?;
    let sc_displays = content.displays();
    if sc_displays.is_empty() {
        return Err("ScreenCaptureKit returned no displays (check Screen Recording permission)".into());
    }

    let sc_display = sc_displays
        .iter()
        .find(|d| d.display_id() == target_mac.display_id)
        .or_else(|| sc_displays.get(idx))
        .unwrap_or(&sc_displays[0]);

    let cur_fps = stream_cfg.target_fps.load(Ordering::Relaxed).clamp(10, 60);
    let cur_max_w = stream_cfg.target_max_w.load(Ordering::Relaxed).clamp(640, 2560);
    let cur_max_h = ((cur_max_w as u64 * 3) / 4).max(720) as u32;
    let src_w = sc_display.width().max(1);
    let src_h = sc_display.height().max(1);
    let (tw, th) = fit_even_dims(src_w as usize, src_h as usize, cur_max_w, cur_max_h);
    let target_w = tw as u32;
    let target_h = th as u32;

    let filter = SCContentFilter::create()
        .with_display(sc_display)
        .with_excluding_windows(&[])
        .build()
        .map_err(|e| format!("SCContentFilter build failed: {e}"))?;

    let config = SCStreamConfiguration::new()
        .with_width(target_w)
        .with_height(target_h)
        .with_pixel_format(PixelFormat::BGRA)
        .with_fps(cur_fps)
        .with_shows_cursor(true)
        .with_queue_depth(2);

    let slot = Arc::new((Mutex::new(None::<RawFrame>), Condvar::new()));
    let handler = LatestFrameHandler { slot: slot.clone() };

    let mut stream = SCStream::new(&filter, &config).map_err(|e| format!("SCStream::new failed: {e}"))?;
    stream
        .add_output_handler(handler, SCStreamOutputType::Screen)
        .map_err(|e| format!("add_output_handler failed: {e}"))?;
    stream
        .start_capture()
        .map_err(|e| format!("start_capture failed: {e}"))?;

    log::info!(
        "macOS ScreenCaptureKit started on monitor #{idx} (id={}, logical={}x{}, stream={}x{} @ {}fps)",
        sc_display.display_id(),
        target_mac.width,
        target_mac.height,
        target_w,
        target_h,
        cur_fps
    );

    let mon_list = monitors.read().map(|g| g.clone()).unwrap_or_default();
    let _ = events_tx.send(HelperEvent::Hello {
        width: target_mac.width,
        height: target_mac.height,
        monitor: idx,
        monitors: mon_list,
        pairing_code: None,
        elevated: crate::input::is_elevated(),
        keep_awake: crate::power::is_enabled(),
        version: Some("2.10.0".to_string()),
        encoder: Some(if stream_cfg.h264.load(Ordering::Relaxed) {
            crate::hw_stream::detected_encoder_name().unwrap_or("openh264").to_string()
        } else {
            "jpeg".to_string()
        }),
    });

    let mut enc: Option<H264> = None;
    let (lock, cvar) = &*slot;

    loop {
        if active_monitor.load(Ordering::Relaxed) != idx
            || stream_cfg.target_fps.load(Ordering::Relaxed).clamp(10, 60) != cur_fps
            || stream_cfg.target_max_w.load(Ordering::Relaxed).clamp(640, 2560) != cur_max_w
        {
            log::info!("restarting macOS ScreenCaptureKit for monitor/stream config change");
            let _ = stream.stop_capture();
            return Ok(());
        }

        let maybe_frame = {
            let guard = lock.lock().map_err(|_| "frame slot poisoned".to_string())?;
            let (mut guard, _) = cvar
                .wait_timeout(guard, Duration::from_millis(100))
                .map_err(|_| "frame slot wait poisoned".to_string())?;
            guard.take()
        };

        let Some(raw) = maybe_frame else {
            continue;
        };

        // Skip CPU encode completely when nobody (Node) is subscribed.
        if frames_tx.receiver_count() == 0 {
            continue;
        }

        if stream_cfg.h264.load(Ordering::Relaxed) {
            let bitrate_bps = stream_cfg.target_bitrate_kbps.load(Ordering::Relaxed).clamp(800, 12000) * 1000;
            let need_reinit = enc.as_ref().map(|e| !e.matches_params(cur_fps, bitrate_bps)).unwrap_or(true);
            if need_reinit {
                match H264::new(cur_fps, bitrate_bps) {
                    Ok(e) => enc = Some(e),
                    Err(e) => log::warn!("h264 init failed, staying on JPEG: {e}"),
                }
            }
            if let Some(e) = enc.as_mut() {
                let force_key = stream_cfg.force_keyframe.swap(false, Ordering::Relaxed);
                match e.encode_bgra(&raw.bgra, raw.w, raw.h, raw.stride, raw.w, raw.h, force_key) {
                    Ok(pkt) => { let _ = frames_tx.send(pkt); }
                    Err(err) => log::debug!("h264 encode failed: {err}"),
                }
            }
        } else {
            enc = None;
            match encode_jpeg(&raw.bgra, raw.w, raw.h, raw.stride, 1, opts.quality) {
                Ok(mut jpeg) => {
                    jpeg.insert(0, 0x4A);
                    let _ = frames_tx.send(jpeg);
                }
                Err(e) => log::debug!("jpeg encode failed: {e}"),
            }
        }
    }
}

/// One capturer lifetime on Windows/Linux: grabs frames from the currently selected
/// monitor until either `active_monitor` changes (clean switch) or a DXGI error occurs.
#[cfg(not(target_os = "macos"))]
fn run_once(
    frames_tx: &broadcast::Sender<Vec<u8>>,
    events_tx: &broadcast::Sender<HelperEvent>,
    monitors: &Arc<RwLock<Vec<MonitorInfo>>>,
    active_monitor: &Arc<AtomicUsize>,
    opts: CaptureOpts,
    stream_cfg: &StreamSettings,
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
        keep_awake: crate::power::is_enabled(),
        version: Some("2.10.0".to_string()),
        encoder: Some(if stream_cfg.h264.load(Ordering::Relaxed) {
            crate::hw_stream::detected_encoder_name().unwrap_or("openh264").to_string()
        } else {
            "jpeg".to_string()
        }),
    });

    let mut enc: Option<H264> = None;

    loop {
        // React immediately if the user switched monitors from the phone.
        if active_monitor.load(Ordering::Relaxed) != idx {
            log::info!("switching capture from monitor #{idx} to #{}", active_monitor.load(Ordering::Relaxed));
            return Ok(());
        }

        let use_h264 = stream_cfg.h264.load(Ordering::Relaxed);

        // On Windows, prefer zero-copy GPU VRAM capture + hardware HEVC/H.264 (NVENC/AMF/QSV/MF)
        // when in H.264/HEVC mode — automatically sleeps at 0W when nobody is watching the Screen tab!
        #[cfg(windows)]
        if use_h264 && crate::hw_stream::is_available() {
            if !stream_cfg.udp_active.load(Ordering::Relaxed)
                && !stream_cfg.screen_watching.load(Ordering::Relaxed)
            {
                std::thread::sleep(Duration::from_millis(60));
                continue;
            }
            // Release DXGI scrap capturer while ffmpeg ddagrab owns the output duplication
            drop(cap);
            match crate::hw_stream::run_windows_hw_h264(idx, frames_tx, active_monitor, stream_cfg) {
                Ok(()) => return Ok(()),
                Err(e) => {
                    log::warn!("GPU hw video stream exited ({e}), falling back to built-in capture");
                    return Err(e);
                }
            }
        }

        let cur_fps = stream_cfg.target_fps.load(Ordering::Relaxed).clamp(10, 60);
        let frame_interval = Duration::from_micros(1_000_000 / cur_fps as u64);

        let t0 = Instant::now();
        match cap.frame() {
            Ok(frame) => {
                if frames_tx.receiver_count() == 0 {
                    // Drain DXGI frame without spending CPU on JPEG/H264 encode.
                } else {
                    let stride = frame.len() / h;
                    let max_w = stream_cfg.target_max_w.load(Ordering::Relaxed).clamp(640, 2560);
                    let max_h = ((max_w as u64 * 3) / 4).max(720) as u32;
                    if use_h264 {
                        let (ow, oh) = fit_even_dims(w, h, max_w, max_h);
                        let bitrate_bps = stream_cfg.target_bitrate_kbps.load(Ordering::Relaxed).clamp(800, 12000) * 1000;
                        let need_reinit = enc.as_ref().map(|e| !e.matches_params(cur_fps, bitrate_bps)).unwrap_or(true);
                        if need_reinit {
                            match H264::new(cur_fps, bitrate_bps) {
                                Ok(e) => enc = Some(e),
                                Err(e) => log::warn!("h264 init failed, staying on JPEG: {e}"),
                            }
                        }
                        if let Some(e) = enc.as_mut() {
                            let force_key = stream_cfg.force_keyframe.swap(false, Ordering::Relaxed);
                            match e.encode_bgra(&frame, w, h, stride, ow, oh, force_key) {
                                Ok(pkt) => { let _ = frames_tx.send(pkt); }
                                Err(err) => log::debug!("h264 encode failed: {err}"),
                            }
                        }
                    } else {
                        enc = None;
                        let factor = downsample_factor(w as u32, h as u32, max_w, max_h);
                        match encode_jpeg(&frame, w, h, stride, factor, opts.quality) {
                            Ok(mut jpeg) => {
                                jpeg.insert(0, 0x4A);
                                let _ = frames_tx.send(jpeg);
                            }
                            Err(e) => log::debug!("encode failed: {e}"),
                        }
                    }
                }
            }
            Err(ref e) if e.kind() == WouldBlock => {
                std::thread::sleep(Duration::from_millis(1));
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
#[cfg(not(target_os = "macos"))]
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
            if p + 2 < src.len() {
                rgb.push(src[p + 2]); // R
                rgb.push(src[p + 1]); // G
                rgb.push(src[p]); // B
            } else {
                rgb.extend_from_slice(&[0, 0, 0]);
            }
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
