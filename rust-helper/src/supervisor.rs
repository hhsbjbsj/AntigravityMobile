//! Process supervision: the helper is the top-level launcher. It starts the
//! Node bridge via `scripts/start-bridge.bat` and relaunches it if it exits,
//! so a single double-click on the helper boots the whole stack and keeps it
//! up (no more "did I start the bridge?" failure).
//!
//! The bat is launched with MOBILE_SUPERVISED=1 so it skips its trailing
//! `pause` (see start-bridge.bat) and we can observe Node's real lifecycle.

use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::process::Command;
use tokio::time::{sleep, timeout};

/// Lightweight localhost health probe against Node's `/api/status` so a frozen/hung
/// Node event loop is detected and automatically recycled instead of stranding phones!
async fn probe_bridge_healthy() -> bool {
    let check = async {
        let mut s = TcpStream::connect("127.0.0.1:5000").await.ok()?;
        s.write_all(b"GET /api/status HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
            .await
            .ok()?;
        let mut buf = [0u8; 256];
        let n = s.read(&mut buf).await.ok()?;
        if n == 0 {
            return None;
        }
        let head = std::str::from_utf8(&buf[..n]).unwrap_or("");
        if head.contains("200 OK") { Some(()) } else { None }
    };
    timeout(Duration::from_secs(5), check).await.ok().flatten().is_some()
}

/// Locate `scripts/start-bridge.bat` (Windows) or `scripts/start-bridge.sh` (macOS/Linux),
/// honouring an override env var, else walking up from the executable's directory.
fn find_bridge_script() -> Option<PathBuf> {
    if let Ok(p) = std::env::var("HELPER_BRIDGE").or_else(|_| std::env::var("RUSTDESK_HELPER_BRIDGE")) {
        let pb = PathBuf::from(p);
        if pb.is_file() {
            return Some(pb);
        }
    }
    let script_name = if cfg!(windows) { "start-bridge.bat" } else { "start-bridge.sh" };
    let exe = std::env::current_exe().ok()?;
    let mut dir: &Path = exe.parent()?;
    loop {
        let candidate = dir.join("scripts").join(script_name);
        if candidate.is_file() {
            return Some(candidate);
        }
        dir = dir.parent()?;
    }
}

/// Spawn-and-supervise loop. Runs forever; never returns under normal use.
pub async fn supervise_bridge() {
    let script = match find_bridge_script() {
        Some(b) => b,
        None => {
            log::error!(
                "bridge startup script not found (set HELPER_BRIDGE to its full path). \
                 Node bridge will NOT be auto-started."
            );
            return;
        }
    };
    let repo_root = script
        .parent()
        .and_then(|p| p.parent())
        .unwrap_or_else(|| Path::new("."))
        .to_path_buf();

    log::info!("supervising Node bridge via {}", script.display());

    let no_window = std::env::var("MOBILE_NO_WINDOW").ok().as_deref() == Some("1");
    let mut backoff = Duration::from_secs(1);
    loop {
        let mut cmd = if cfg!(windows) {
            let mut c = Command::new("cmd");
            c.arg("/c").arg(&script);
            c
        } else {
            let mut c = Command::new("bash");
            c.arg(&script);
            c
        };
        cmd.current_dir(&repo_root)
            .env("MOBILE_SUPERVISED", "1");
        #[cfg(windows)]
        if no_window {
            const CREATE_NO_WINDOW: u32 = 0x0800_0000;
            cmd.creation_flags(CREATE_NO_WINDOW);
        }
        let mut child = match cmd.spawn()
        {
            Ok(c) => c,
            Err(e) => {
                log::error!("failed to launch bridge: {e}; retrying in {:?}", backoff);
                sleep(backoff).await;
                backoff = (backoff * 2).min(Duration::from_secs(30));
                continue;
            }
        };

        let started_at = Instant::now();
        let mut unhealthy_strikes: u32 = 0;

        loop {
            tokio::select! {
                res = child.wait() => {
                    match res {
                        Ok(status) => log::warn!("Node bridge exited ({status}); relaunching"),
                        Err(e) => log::error!("error waiting on bridge: {e}; relaunching"),
                    }
                    break;
                }
                _ = sleep(Duration::from_secs(30)) => {
                    // Allow initial 20s startup grace before enforcing health checks
                    if started_at.elapsed() < Duration::from_secs(20) {
                        continue;
                    }
                    if probe_bridge_healthy().await {
                        unhealthy_strikes = 0;
                    } else {
                        unhealthy_strikes += 1;
                        log::warn!("Node bridge HTTP :5000 health check failed ({unhealthy_strikes}/3)");
                        if unhealthy_strikes >= 3 {
                            log::error!("Node bridge unresponsive for 90s — killing hung process and relaunching!");
                            let _ = child.kill().await;
                            let _ = child.wait().await;
                            break;
                        }
                    }
                }
            }
        }

        // Bridge stayed up >= 30s -> reset backoff to 1s; crash-looping -> back off up to 30s.
        if started_at.elapsed() >= Duration::from_secs(30) {
            backoff = Duration::from_secs(1);
        }
        sleep(backoff).await;
        backoff = (backoff * 2).min(Duration::from_secs(30));
    }
}
