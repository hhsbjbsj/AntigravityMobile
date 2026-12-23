//! Localhost WebSocket server. Node connects here as a client.
//!
//!   Helper -> Node : BINARY = encoded frames (JPEG / H.264)
//!   Helper -> Node : TEXT   = JSON `HelperEvent`s (Hello + monitor switches)
//!   Node   -> Helper: TEXT  = JSON `InputCommand`s (input / codec / monitor)

use std::net::SocketAddr;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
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
    pub monitors: Arc<RwLock<Vec<MonitorInfo>>>,
    pub active_monitor: Arc<AtomicUsize>,
}

impl Hub {
    pub fn new() -> Self {
        let (frames_tx, _) = broadcast::channel(8);
        let (events_tx, _) = broadcast::channel(16);
        let (input_tx, _) = broadcast::channel(256);
        Self {
            frames_tx,
            events_tx,
            input_tx,
            h264: Arc::new(AtomicBool::new(false)),
            monitors: Arc::new(RwLock::new(Vec::new())),
            active_monitor: Arc::new(AtomicUsize::new(0)),
        }
    }

    pub fn current_hello(&self) -> HelperEvent {
        let mon_list = self.monitors.read().map(|g| g.clone()).unwrap_or_default();
        let idx = self.active_monitor.load(Ordering::Relaxed);
        let active = mon_list.get(idx).or_else(|| mon_list.first());
        HelperEvent::Hello {
            width: active.map(|m| m.width).unwrap_or(0),
            height: active.map(|m| m.height).unwrap_or(0),
            monitor: active.map(|m| m.index).unwrap_or(idx),
            monitors: mon_list,
            pairing_code: None,
            elevated: crate::input::is_elevated(),
            keep_awake: crate::power::is_enabled(),
        }
    }
}

/// Accept loop. Binds to `addr` (127.0.0.1:<port>) and serves each Node client.
pub async fn run(addr: SocketAddr, hub: Hub) -> std::io::Result<()> {
    let listener = TcpListener::bind(addr).await?;
    log::info!("helper WS listening on ws://{addr}");
    loop {
        let (stream, peer) = listener.accept().await?;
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

    loop {
        tokio::select! {
            // Outbound: encoded frames -> Node as binary.
            frame = frames.recv() => match frame {
                Ok(bytes) => {
                    if sink.send(Message::Binary(bytes)).await.is_err() {
                        break;
                    }
                }
                Err(broadcast::error::RecvError::Lagged(n)) => {
                    log::debug!("client lagged, dropped {n} frames");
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
                        Ok(InputCommand::Video { codec }) => {
                            hub.h264.store(codec == "h264", Ordering::Relaxed);
                            log::info!("video codec set to {codec}");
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
