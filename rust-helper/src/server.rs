//! Localhost WebSocket server. Node connects here as a client.
//!
//!   Helper -> Node : BINARY = encoded frames (JPEG / H.264)
//!   Helper -> Node : TEXT   = JSON `HelperEvent`s (Hello + monitor switches)
//!   Node   -> Helper: TEXT  = JSON `InputCommand`s (input / codec / monitor)

use std::net::SocketAddr;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicUsize, Ordering};
use std::sync::{Arc, RwLock};

use futures_util::{SinkExt, StreamExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::broadcast;
use tokio_tungstenite::tungstenite::Message;

use crate::protocol::{HelperEvent, InputCommand, MonitorInfo};

/// Shared handle wiring capture, input, and connected Node clients.
#[derive(Clone)]
pub struct Hub {
    pub frames_tx: broadcast::Sender<Vec<u8>>,
    pub events_tx: broadcast::Sender<HelperEvent>,
    pub input_tx: broadcast::Sender<InputCommand>,
    pub h264: Arc<AtomicBool>,
    pub target_fps: Arc<AtomicU32>,
    pub target_bitrate_kbps: Arc<AtomicU32>,
    pub target_max_w: Arc<AtomicU32>,
    pub force_keyframe: Arc<AtomicBool>,
    pub udp_active: Arc<AtomicBool>,
    pub screen_watching: Arc<AtomicBool>,
    pub monitors: Arc<RwLock<Vec<MonitorInfo>>>,
    pub active_monitor: Arc<AtomicUsize>,
}

impl Hub {
    pub fn new() -> Self {
        let (frames_tx, _) = broadcast::channel(32);
        let (events_tx, _) = broadcast::channel(16);
        let (input_tx, _) = broadcast::channel(512);
        Self {
            frames_tx,
            events_tx,
            input_tx,
            h264: Arc::new(AtomicBool::new(false)),
            target_fps: Arc::new(AtomicU32::new(60)),
            target_bitrate_kbps: Arc::new(AtomicU32::new(10000)),
            target_max_w: Arc::new(AtomicU32::new(1920)),
            force_keyframe: Arc::new(AtomicBool::new(false)),
            udp_active: Arc::new(AtomicBool::new(false)),
            screen_watching: Arc::new(AtomicBool::new(false)),
            monitors: Arc::new(RwLock::new(Vec::new())),
            active_monitor: Arc::new(AtomicUsize::new(0)),
        }
    }

    pub fn current_hello(&self) -> HelperEvent {
        let mon_list = self.monitors.read().map(|g| g.clone()).unwrap_or_default();
        let idx = self.active_monitor.load(Ordering::Relaxed);
        let active = mon_list.get(idx).or_else(|| mon_list.first());
        let encoder = if self.h264.load(Ordering::Relaxed) {
            let base = crate::hw_stream::detected_encoder_name().unwrap_or("openh264");
            let prio = crate::hw_stream::gpu_prio_tag();
            if prio.is_empty() {
                base.to_string()
            } else {
                format!("{base}:{prio}")
            }
        } else {
            "jpeg".to_string()
        };
        HelperEvent::Hello {
            width: active.map(|m| m.width).unwrap_or(0),
            height: active.map(|m| m.height).unwrap_or(0),
            monitor: active.map(|m| m.index).unwrap_or(idx),
            monitors: mon_list,
            pairing_code: None,
            elevated: crate::input::is_elevated(),
            keep_awake: crate::power::is_enabled(),
            version: Some("2.10.0".to_string()),
            encoder: Some(encoder),
        }
    }
}

/// Accept loop. Binds to `addr` (127.0.0.1:<port>) and serves each Node client.
pub async fn run(addr: SocketAddr, hub: Hub) -> std::io::Result<()> {
    let listener = TcpListener::bind(addr).await?;
    log::info!("helper WS listening on ws://{addr}");
    loop {
        let (stream, peer) = listener.accept().await?;
        // Disable Nagle's algorithm so video frames & game inputs never stall 40-200ms on localhost TCP!
        let _ = stream.set_nodelay(true);
        let hub = hub.clone();
        tokio::spawn(async move {
            if let Err(e) = serve_client(stream, hub).await {
                log::debug!("client {peer} ended: {e}");
            }
        });
    }
}

async fn serve_client(stream: TcpStream, hub: Hub) -> anyhow_lite::Result {
    let ws = tokio_tungstenite::accept_async(stream)
        .await
        .map_err(|e| e.to_string())?;
    let (mut sink, mut source) = ws.split();
    log::info!("Node connected to helper");

    let hello = serde_json::to_string(&hub.current_hello()).map_err(|e| e.to_string())?;
    sink.send(Message::Text(hello)).await.map_err(|e| e.to_string())?;

    let mut frames = hub.frames_tx.subscribe();
    let mut events = hub.events_tx.subscribe();
    let mut wait_h264_keyframe = false;

    loop {
        tokio::select! {
            // Outbound: encoded frames -> Node as binary.
            frame = frames.recv() => match frame {
                Ok(bytes) => {
                    let is_video = bytes.len() > 1 && (bytes[0] == 0x48 || bytes[0] == 0x49);
                    // While a phone is actively receiving direct UDP 5002 video, skip forwarding
                    // 60fps video over localhost WS to Node (saves ~100% Node V8 CPU during combat!).
                    if is_video && hub.udp_active.load(Ordering::Relaxed) {
                        wait_h264_keyframe = true;
                        continue;
                    }
                    let is_key = is_video && bytes[1] == 1;
                    if is_video && wait_h264_keyframe && !is_key {
                        continue;
                    }
                    if is_key {
                        wait_h264_keyframe = false;
                    }
                    if sink.send(Message::Binary(bytes)).await.is_err() {
                        break;
                    }
                }
                Err(broadcast::error::RecvError::Lagged(n)) => {
                    log::debug!("client lagged, dropped {n} frames — waiting for clean IDR keyframe");
                    if hub.h264.load(Ordering::Relaxed) {
                        wait_h264_keyframe = true;
                        hub.force_keyframe.store(true, Ordering::Relaxed);
                    }
                }
                Err(broadcast::error::RecvError::Closed) => break,
            },
            // Outbound: control events (e.g. monitor geometry updates) -> Node as text.
            ev = events.recv() => match ev {
                Ok(event) => {
                    if let Ok(txt) = serde_json::to_string(&event) {
                        if sink.send(Message::Text(txt)).await.is_err() {
                            break;
                        }
                    }
                }
                Err(broadcast::error::RecvError::Lagged(_)) => {}
                Err(broadcast::error::RecvError::Closed) => break,
            },
            // Inbound: JSON input/control commands from Node.
            msg = source.next() => match msg {
                Some(Ok(Message::Text(txt))) => {
                    match serde_json::from_str::<InputCommand>(&txt) {
                        Ok(InputCommand::Video { codec, fps, bitrate_kbps, max_w }) => {
                            let use_h264 = codec == "h264";
                            hub.h264.store(use_h264, Ordering::Relaxed);
                            let default_fps = if use_h264 { 60 } else { 20 };
                            let eff_fps = fps.unwrap_or(default_fps).clamp(10, 60);
                            hub.target_fps.store(eff_fps, Ordering::Relaxed);
                            if let Some(br) = bitrate_kbps {
                                hub.target_bitrate_kbps.store(br.clamp(800, 25000), Ordering::Relaxed);
                            }
                            let eff_w = max_w.unwrap_or(if use_h264 { 1920 } else { 1440 }).clamp(640, 2560);
                            hub.target_max_w.store(eff_w, Ordering::Relaxed);
                            if use_h264 {
                                hub.force_keyframe.store(true, Ordering::Relaxed);
                            }
                            let _ = hub.events_tx.send(hub.current_hello());
                            log::info!("video stream set: codec={codec} fps={eff_fps} max_w={eff_w} bitrate={}kbps", hub.target_bitrate_kbps.load(Ordering::Relaxed));
                        }
                        Ok(InputCommand::Keyframe {}) => {
                            hub.force_keyframe.store(true, Ordering::Relaxed);
                        }
                        Ok(InputCommand::Monitor { index }) => {
                            let count = hub.monitors.read().map(|g| g.len()).unwrap_or(0);
                            if count > 0 {
                                let clamped = index.min(count - 1);
                                hub.active_monitor.store(clamped, Ordering::Relaxed);
                                log::info!("active monitor requested: #{clamped} (of {count})");
                            }
                        }
                        Ok(InputCommand::KeepAwake { enabled }) => {
                            crate::power::set_enabled(enabled);
                            let _ = hub.events_tx.send(hub.current_hello());
                        }
                        Ok(InputCommand::Watch { active }) => {
                            hub.screen_watching.store(active, Ordering::Relaxed);
                        }
                        Ok(cmd) => { let _ = hub.input_tx.send(cmd); }
                        Err(e) => log::warn!("bad input command: {e}: {txt}"),
                    }
                }
                Some(Ok(Message::Close(_))) | None => break,
                Some(Ok(_)) => {}
                Some(Err(e)) => { log::debug!("ws error: {e}"); break; }
            },
        }
    }
    log::info!("Node disconnected from helper");
    Ok(())
}

mod anyhow_lite {
    pub type Result = std::result::Result<(), String>;
}
