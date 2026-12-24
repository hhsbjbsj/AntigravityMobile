// desktop-helper — full-desktop capture + multi-monitor + input helper for Antigravity Mobile.

mod antigravity;
mod audio_stream;
mod capture;
mod h264;
mod hw_stream;
mod input;
mod power;
mod protocol;
mod server;
mod supervisor;
mod udp_stream;

use std::net::SocketAddr;
use std::sync::atomic::Ordering;

use server::Hub;

/// Localhost port the helper serves on. Override via HELPER_PORT
/// (legacy RUSTDESK_HELPER_PORT still honoured).
const DEFAULT_PORT: u16 = 47632;

#[cfg(windows)]
fn boost_process_priority() {
    const HIGH_PRIORITY_CLASS: u32 = 0x0000_0080;
    #[link(name = "kernel32")]
    extern "system" {
        fn GetCurrentProcess() -> isize;
        fn SetPriorityClass(h_process: isize, dw_priority_class: u32) -> i32;
    }
    unsafe {
        SetPriorityClass(GetCurrentProcess(), HIGH_PRIORITY_CLASS);
    }
}

#[tokio::main]
async fn main() {
    env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("info")).init();

    // Boost helper priority so 3D games at 99% CPU/GPU never starve capture or input injection.
    #[cfg(windows)]
    boost_process_priority();

    // Ensure physical pixel coordinates match DXGI Desktop Duplication across mixed-DPI displays,
    // and on macOS trigger native Screen Recording + Accessibility permission prompts if needed.
    capture::enable_dpi_awareness();
    input::prompt_permissions_if_needed();
    // Prevent Windows/macOS from automatically sleeping or locking the screen while remote-controlling.
    power::spawn();

    let port: u16 = std::env::var("HELPER_PORT")
        .or_else(|_| std::env::var("RUSTDESK_HELPER_PORT"))
        .ok()
        .and_then(|s| s.parse().ok())
        .unwrap_or(DEFAULT_PORT);
    let addr: SocketAddr = ([127, 0, 0, 1], port).into();

    if input::is_elevated() {
        log::info!("desktop-helper starting (multi-monitor enabled, full input permissions active)");
    } else if cfg!(target_os = "macos") {
        log::warn!("desktop-helper starting (macOS Accessibility permission not granted yet — enable Terminal / desktop-helper in System Settings -> Privacy & Security -> Accessibility for mouse/keyboard control)");
    } else {
        log::warn!("desktop-helper starting (multi-monitor enabled, STANDARD user — Windows UIPI blocks clicking Administrator windows like game launchers / Task Manager)");
    }

    let hub = Hub::new();

    // Enumerate all displays and default to the primary monitor.
    match capture::enumerate_monitors() {
        Ok(list) => {
            let primary_idx = list
                .iter()
                .find(|m| m.primary)
                .map(|m| m.index)
                .unwrap_or(0);
            for m in &list {
                log::info!(
                    "detected monitor #{}: {} ({}x{} @ {},{}){}",
                    m.index,
                    m.name,
                    m.width,
                    m.height,
                    m.x,
                    m.y,
                    if m.primary { " [PRIMARY]" } else { "" }
                );
            }
            if let Ok(mut guard) = hub.monitors.write() {
                *guard = list;
            }
            hub.active_monitor.store(primary_idx, Ordering::Relaxed);
            capture::spawn(
                hub.frames_tx.clone(),
                hub.events_tx.clone(),
                hub.monitors.clone(),
                hub.active_monitor.clone(),
                capture::CaptureOpts::default(),
                capture::StreamSettings {
                    h264: hub.h264.clone(),
                    target_fps: hub.target_fps.clone(),
                    target_bitrate_kbps: hub.target_bitrate_kbps.clone(),
                    target_max_w: hub.target_max_w.clone(),
                    force_keyframe: hub.force_keyframe.clone(),
                    udp_active: hub.udp_active.clone(),
                    screen_watching: hub.screen_watching.clone(),
                },
            );
        }
        Err(e) => log::error!("no display to capture: {e} (frames disabled)"),
    }

    // Native input executor: maps phone InputCommands to real OS mouse/keyboard on the active monitor.
    input::spawn(
        hub.input_tx.subscribe(),
        hub.monitors.clone(),
        hub.active_monitor.clone(),
    );

    // Bring up the Antigravity 2.0 app with CDP so the Chat tab + source toggle work.
    antigravity::ensure_running();

    // Launch + supervise the Node bridge unless running as a sidecar spawned by Node itself.
    if std::env::var("HELPER_NO_SUPERVISE").ok().as_deref() != Some("1") {
        tokio::spawn(supervisor::supervise_bridge());
    } else {
        log::info!("HELPER_NO_SUPERVISE=1 — running in sidecar mode (Node bridge already active)");
    }

    // On macOS, watch for Accessibility permission flip so granting it in System Settings
    // takes effect and notifies the phone immediately without needing a restart.
    #[cfg(target_os = "macos")]
    {
        let hub_watch = hub.clone();
        tokio::spawn(async move {
            let mut prev = input::is_elevated();
            loop {
                tokio::time::sleep(std::time::Duration::from_secs(2)).await;
                let now = input::is_elevated();
                if now != prev {
                    prev = now;
                    log::info!("macOS Accessibility permission changed -> trusted={now}");
                    let _ = hub_watch.events_tx.send(hub_watch.current_hello());
                }
            }
        });
    }

    // Direct Rust -> Android UDP H.264+FEC streamer + 8-byte UDP RelMove camera receiver (port 5002).
    udp_stream::spawn(hub.frames_tx.subscribe(), hub.input_tx.clone(), hub.udp_active.clone());

    // On Windows, poll OS cursor visibility/clip state every 60ms (~0% CPU) AND detect active
    // foreground game every ~480ms so the phone automatically switches between Genshin / Star Rail
    // AND automatically enters touch/map/combat mode when cursor is free!
    #[cfg(windows)]
    {
        let events_tx = hub.events_tx.clone();
        tokio::spawn(async move {
            let mut prev_cursor = input::is_cursor_free();
            let _ = events_tx.send(protocol::HelperEvent::CursorMode { free: prev_cursor });
            let mut prev_game: Option<&'static str> = input::detect_foreground_game();
            if let Some(g) = prev_game {
                let _ = events_tx.send(protocol::HelperEvent::GameDetected { profile: g.to_string() });
            }
            let mut tick: u32 = 0;
            loop {
                tokio::time::sleep(std::time::Duration::from_millis(60)).await;
                let now_cursor = input::is_cursor_free();
                if now_cursor != prev_cursor {
                    prev_cursor = now_cursor;
                    let _ = events_tx.send(protocol::HelperEvent::CursorMode { free: now_cursor });
                }
                tick = tick.wrapping_add(1);
                if tick % 8 == 0 {
                    if let Some(g) = input::detect_foreground_game() {
                        if prev_game != Some(g) {
                            prev_game = Some(g);
                            log::info!("foreground game detected -> auto-profile: {g}");
                            let _ = events_tx.send(protocol::HelperEvent::GameDetected {
                                profile: g.to_string(),
                            });
                        }
                    }
                }
            }
        });
    }

    // Serve the localhost WS until killed.
    if let Err(e) = server::run(addr, hub).await {
        log::error!("WS server failed: {e}");
        std::process::exit(1);
    }
}
