//! Cross-platform Keep-Awake (Caffeine) manager for unattended AI sessions.
//!
//! Prevents the PC/Mac from automatically sleeping, turning off the display,
//! or locking out remote screen capture while `desktop-helper` is running.
//! - Windows: pure Win32 `SetThreadExecutionState(ES_CONTINUOUS | ES_SYSTEM_REQUIRED | ES_DISPLAY_REQUIRED)`
//!   on a dedicated power thread (zero admin rights required).
//! - macOS: spawns Apple's built-in `/usr/bin/caffeinate -d -i -w <pid>` which
//!   automatically releases its IOKit assertion if `desktop-helper` ever exits.

use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

static KEEP_AWAKE: AtomicBool = AtomicBool::new(true);

pub fn is_enabled() -> bool {
    KEEP_AWAKE.load(Ordering::Relaxed)
}

pub fn set_enabled(on: bool) {
    let prev = KEEP_AWAKE.swap(on, Ordering::Relaxed);
    if prev != on {
        log::info!("keep-awake (anti-sleep) switched -> {on}");
    }
}

pub fn spawn() {
    std::thread::Builder::new()
        .name("power".into())
        .spawn(run_loop)
        .expect("spawn power keep-awake thread");
}

#[cfg(windows)]
fn run_loop() {
    const ES_SYSTEM_REQUIRED: u32 = 0x0000_0001;
    const ES_DISPLAY_REQUIRED: u32 = 0x0000_0002;
    const ES_CONTINUOUS: u32 = 0x8000_0000;

    #[link(name = "kernel32")]
    extern "system" {
        fn SetThreadExecutionState(es_flags: u32) -> u32;
    }

    let mut applied = false;
    let mut ticks: u32 = 0;

    loop {
        let want = KEEP_AWAKE.load(Ordering::Relaxed);
        if want {
            // Re-assert on enable and every ~30s so external power resets can't override it.
            if !applied || ticks % 30 == 0 {
                unsafe {
                    SetThreadExecutionState(ES_CONTINUOUS | ES_SYSTEM_REQUIRED | ES_DISPLAY_REQUIRED);
                }
                if !applied {
                    log::info!("Windows keep-awake active (preventing idle sleep & display lock)");
                }
                applied = true;
            }
        } else if applied {
            unsafe {
                SetThreadExecutionState(ES_CONTINUOUS);
            }
            log::info!("Windows keep-awake released (normal power policy restored)");
            applied = false;
        }
        ticks = ticks.wrapping_add(1);
        std::thread::sleep(Duration::from_secs(1));
    }
}

#[cfg(target_os = "macos")]
fn run_loop() {
    use std::process::{Child, Command, Stdio};

    let pid = std::process::id().to_string();
    let mut child: Option<Child> = None;

    loop {
        let want = KEEP_AWAKE.load(Ordering::Relaxed);
        if want {
            let alive = match child.as_mut() {
                Some(c) => matches!(c.try_wait(), Ok(None)),
                None => false,
            };
            if !alive {
                match Command::new("/usr/bin/caffeinate")
                    .args(["-d", "-i", "-w", &pid])
                    .stdin(Stdio::null())
                    .stdout(Stdio::null())
                    .stderr(Stdio::null())
                    .spawn()
                {
                    Ok(c) => {
                        log::info!("macOS keep-awake active (caffeinate -d -i -w {pid})");
                        child = Some(c);
                    }
                    Err(e) => {
                        log::warn!("failed to start macOS caffeinate: {e}");
                        std::thread::sleep(Duration::from_secs(10));
                        continue;
                    }
                }
            }
        } else if let Some(mut c) = child.take() {
            let _ = c.kill();
            let _ = c.wait();
            log::info!("macOS keep-awake released (caffeinate stopped)");
        }
        std::thread::sleep(Duration::from_secs(1));
    }
}

#[cfg(all(not(windows), not(target_os = "macos")))]
fn run_loop() {
    loop {
        std::thread::sleep(Duration::from_secs(60));
    }
}
