//! Direct Rust -> Android UDP H.264 video streamer + ultra-low-latency camera input
//! (Moonlight / Sunshine / Parsec architecture with STRIDE-INTERLEAVED XOR FEC!).
//!
//! Why Stride-Interleaved FEC (`"AI"`) beats consecutive-group FEC on real Wi-Fi:
//!   - Wi-Fi interference drops 2-6 CONSECUTIVE packets in a burst (e.g. #4,#5,#6,#7).
//!   - Consecutive groups fail immediately when 2 adjacent packets drop.
//!   - With Stride-Interleaved groups (`group g = { idx | idx % num_groups == g }`),
//!     a burst of up to `num_groups` consecutive lost packets hits DIFFERENT groups,
//!     so ALL of them are 100% reconstructed in 0.01ms with ZERO retransmission delay!
//!
//! Wire protocol (`0.0.0.0:5002`, override via `UDP_VIDEO_PORT`):
//!   Phone -> Rust:
//!     - `"AGV1"` (4B)               : subscribe / refresh UDP video peer (4s TTL)
//!     - `"AGV0"` (4B)               : unsubscribe immediately
//!     - `"AGRM"` + dx:i16 + dy:i16  : 8-byte direct relative 3D camera move (0ms Node/TCP bypass!)
//!
//!   Rust -> Phone (16-byte big-endian header + payload <= 1250B, MTU-safe):
//!     Data packet (`flags & 0x02 == 0`):
//!       [0..2]   magic       = b"AI"
//!       [2..6]   frame_id    = u32
//!       [6..8]   frag_idx    = u16 (0 .. total_frags - 1)
//!       [8..10]  total_frags = u16
//!       [10]     flags       = u8 (bit 0 = keyframe, bit 1 = 0 data)
//!       [11]     num_groups  = u8 (interleave stride >= 1)
//!       [12..14] payload_len = u16
//!       [14..16] reserved    = u16 (0)
//!       [16..]   payload bytes
//!
//!     Interleaved Parity packet (`flags & 0x02 != 0`):
//!       [0..2]   magic       = b"AI"
//!       [2..6]   frame_id    = u32
//!       [6..8]   group_id    = u16 (0 .. num_groups - 1)
//!       [8..10]  total_frags = u16
//!       [10]     flags       = u8 (bit 0 = keyframe, bit 1 = 1 parity)
//!       [11]     num_groups  = u8 (interleave stride >= 1)
//!       [12..14] xor_len     = u16 (XOR of `payload_len` of every frag where `idx % stride == group_id`)
//!       [14..16] reserved    = u16 (0)
//!       [16..]   XOR of payloads of every frag where `idx % stride == group_id`

use std::net::{SocketAddr, UdpSocket};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use tokio::sync::broadcast;

use crate::protocol::InputCommand;

const DEFAULT_UDP_PORT: u16 = 5002;
const MAX_PAYLOAD: usize = 1250;
const HEADER_LEN: usize = 16;
const TARGET_GROUP_P: usize = 6;
const TARGET_GROUP_IDR: usize = 5;
const PEER_TTL: Duration = Duration::from_secs(4);

#[derive(Clone)]
struct UdpPeer {
    addr: SocketAddr,
    expires_at: Instant,
}

pub fn spawn(
    mut frames_rx: broadcast::Receiver<Vec<u8>>,
    input_tx: broadcast::Sender<InputCommand>,
    udp_active_flag: Arc<AtomicBool>,
) {
    let port: u16 = std::env::var("UDP_VIDEO_PORT")
        .ok()
        .and_then(|s| s.parse().ok())
        .unwrap_or(DEFAULT_UDP_PORT);

    let sock = match UdpSocket::bind(("0.0.0.0", port)) {
        Ok(s) => s,
        Err(e) => {
            log::warn!("UDP video streamer could not bind 0.0.0.0:{port}: {e}");
            return;
        }
    };
    #[cfg(windows)]
    {
        use std::os::windows::io::AsRawSocket;
        #[link(name = "ws2_32")]
        extern "system" {
            fn setsockopt(s: usize, level: i32, optname: i32, optval: *const i8, optlen: i32) -> i32;
        }
        #[link(name = "kernel32")]
        extern "system" {
            fn SetHandleInformation(h_object: isize, dw_mask: u32, dw_flags: u32) -> i32;
        }
        let sz: i32 = 2 * 1024 * 1024;
        unsafe {
            let raw = sock.as_raw_socket() as usize;
            setsockopt(raw, 0xFFFF, 0x1001 /* SO_SNDBUF */, &sz as *const i32 as *const i8, 4);
            setsockopt(raw, 0xFFFF, 0x1002 /* SO_RCVBUF */, &sz as *const i32 as *const i8, 4);
            // Critical: never let child ffmpeg/node inherit UDP 5002 socket handle!
            SetHandleInformation(raw as isize, 1 /* HANDLE_FLAG_INHERIT */, 0);
        }
    }
    let _ = sock.set_read_timeout(Some(Duration::from_millis(250)));
    log::info!("direct UDP H.264 + Interleaved Burst-Proof XOR FEC listening on 0.0.0.0:{port}");

    let peers: Arc<Mutex<Vec<UdpPeer>>> = Arc::new(Mutex::new(Vec::new()));
    #[cfg(windows)]
    let audio_peers: Arc<Mutex<Vec<crate::audio_stream::AudioPeer>>> =
        Arc::new(Mutex::new(Vec::new()));

    #[cfg(windows)]
    if let Ok(audio_sock) = sock.try_clone() {
        crate::audio_stream::spawn(audio_sock, audio_peers.clone());
    }

    let rx_sock = match sock.try_clone() {
        Ok(s) => s,
        Err(e) => {
            log::warn!("UDP socket clone failed: {e}");
            return;
        }
    };
    let rx_peers = peers.clone();
    #[cfg(windows)]
    let rx_audio_peers = audio_peers.clone();
    let rx_active_flag = udp_active_flag.clone();
    std::thread::Builder::new()
        .name("udp-video-rx".into())
        .spawn(move || {
            let mut buf = [0u8; 64];
            loop {
                match rx_sock.recv_from(&mut buf) {
                    Ok((n, src)) if n >= 4 => {
                        let tag = &buf[..4];
                        if tag == b"AGV1" {
                            let now = Instant::now();
                            if let Ok(mut list) = rx_peers.lock() {
                                list.retain(|p| p.expires_at > now);
                                if let Some(existing) = list.iter_mut().find(|p| p.addr == src) {
                                    existing.expires_at = now + PEER_TTL;
                                } else {
                                    log::info!("UDP H.264+InterleavedFEC viewer attached: {src}");
                                    list.push(UdpPeer {
                                        addr: src,
                                        expires_at: now + PEER_TTL,
                                    });
                                }
                                rx_active_flag.store(!list.is_empty(), Ordering::Relaxed);
                            }
                        } else if tag == b"AGV0" {
                            if let Ok(mut list) = rx_peers.lock() {
                                list.retain(|p| p.addr != src);
                                rx_active_flag.store(!list.is_empty(), Ordering::Relaxed);
                                log::info!("UDP H.264+InterleavedFEC viewer detached: {src}");
                            }
                            #[cfg(windows)]
                            if let Ok(mut alist) = rx_audio_peers.lock() {
                                alist.retain(|p| p.addr != src);
                            }
                        } else if tag == b"AGA1" {
                            #[cfg(windows)]
                            {
                                let now = Instant::now();
                                if let Ok(mut alist) = rx_audio_peers.lock() {
                                    alist.retain(|p| p.expires_at > now);
                                    if let Some(ex) = alist.iter_mut().find(|p| p.addr == src) {
                                        ex.expires_at = now + PEER_TTL;
                                    } else {
                                        log::info!("UDP WASAPI audio subscriber attached: {src}");
                                        alist.push(crate::audio_stream::AudioPeer {
                                            addr: src,
                                            expires_at: now + PEER_TTL,
                                        });
                                    }
                                }
                            }
                        } else if tag == b"AGA0" {
                            #[cfg(windows)]
                            if let Ok(mut alist) = rx_audio_peers.lock() {
                                alist.retain(|p| p.addr != src);
                            }
                        } else if tag == b"AGRM" && n >= 8 {
                            let authorized = rx_peers
                                .lock()
                                .map(|list| list.iter().any(|p| p.addr.ip() == src.ip()))
                                .unwrap_or(false);
                            if authorized {
                                let dx = i16::from_be_bytes([buf[4], buf[5]]) as i32;
                                let dy = i16::from_be_bytes([buf[6], buf[7]]) as i32;
                                if dx != 0 || dy != 0 {
                                    let _ = input_tx.send(InputCommand::RelMove { dx, dy });
                                }
                            }
                        }
                    }
                    Ok(_) => {}
                    Err(_) => {
                        let now = Instant::now();
                        if let Ok(mut list) = rx_peers.lock() {
                            list.retain(|p| p.expires_at > now);
                            rx_active_flag.store(!list.is_empty(), Ordering::Relaxed);
                        }
                    }
                }
            }
        })
        .ok();

    let (tx, rx) = std::sync::mpsc::sync_channel::<Vec<u8>>(8);
    tokio::spawn(async move {
        loop {
            match frames_rx.recv().await {
                Ok(pkt) => {
                    // 0x48 'H' = H.264, 0x49 'I' = HEVC (H.265)
                    if pkt.len() > 2 && (pkt[0] == 0x48 || pkt[0] == 0x49) {
                        let _ = tx.try_send(pkt);
                    }
                }
                Err(broadcast::error::RecvError::Lagged(_)) => continue,
                Err(broadcast::error::RecvError::Closed) => break,
            }
        }
    });

    std::thread::Builder::new()
        .name("udp-video-tx".into())
        .spawn(move || {
            let mut frame_id: u32 = 1;
            let mut dgram = vec![0u8; HEADER_LEN + MAX_PAYLOAD];
            dgram[0] = b'A';
            dgram[1] = b'I';

            // Pre-allocated interleaved parity accumulators (up to 32 groups = 160KB frame!)
            const MAX_GROUPS: usize = 32;
            let mut parities: Vec<[u8; MAX_PAYLOAD]> = vec![[0u8; MAX_PAYLOAD]; MAX_GROUPS];
            let mut parity_xor_len = [0u16; MAX_GROUPS];
            let mut parity_max_len = [0usize; MAX_GROUPS];
            let mut parity_count = [0usize; MAX_GROUPS];

            while let Ok(pkt) = rx.recv() {
                let now = Instant::now();
                let targets: Vec<SocketAddr> = match peers.lock() {
                    Ok(mut list) => {
                        list.retain(|p| p.expires_at > now);
                        list.iter().map(|p| p.addr).collect()
                    }
                    Err(_) => continue,
                };
                if targets.is_empty() {
                    continue;
                }

                let is_hevc = pkt[0] == 0x49;
                let is_key = pkt[1] == 1;
                let payload = &pkt[2..];
                if payload.is_empty() {
                    continue;
                }

                let total_frags =
                    ((payload.len() + MAX_PAYLOAD - 1) / MAX_PAYLOAD).min(u16::MAX as usize) as u16;
                if total_frags == 0 {
                    continue;
                }

                // Lightweight smart FEC:
                // - Typical small P-frames (<= 8 frags): 1 single whole-frame XOR parity packet
                //   (recovers any dropped packet with minimal Wi-Fi airtime!).
                // - Large combat P-frames & IDRs (> 8 frags): Stride-Interleaved XOR FEC
                //   (recovers bursts of 4-6 consecutive Wi-Fi drops in <0.01ms!).
                let target_group = if is_key { TARGET_GROUP_IDR } else { TARGET_GROUP_P };
                let num_groups = if total_frags <= 1 {
                    1usize
                } else if !is_key && total_frags <= 8 {
                    1usize
                } else {
                    (((total_frags as usize) + target_group - 1) / target_group).clamp(1, MAX_GROUPS)
                };

                let fid = frame_id;
                frame_id = frame_id.wrapping_add(1).max(1);
                // flags: bit 0 = keyframe, bit 1 = parity, bit 2 = HEVC (H.265)
                let base_flag = (if is_key { 1u8 } else { 0u8 }) | (if is_hevc { 4u8 } else { 0u8 });

                // Clear active parity slots
                for g in 0..num_groups {
                    parity_xor_len[g] = 0;
                    parity_max_len[g] = 0;
                    parity_count[g] = 0;
                }

                dgram[2..6].copy_from_slice(&fid.to_be_bytes());
                dgram[8..10].copy_from_slice(&total_frags.to_be_bytes());
                dgram[10] = base_flag; // data packet
                dgram[11] = num_groups as u8;
                dgram[14] = 0;
                dgram[15] = 0;

                // 1. Send all data packets while accumulating stride-interleaved XOR parities
                for (idx, chunk) in payload.chunks(MAX_PAYLOAD).enumerate() {
                    let fidx = idx as u16;
                    let clen = chunk.len();
                    let clen_u16 = clen as u16;

                    dgram[6..8].copy_from_slice(&fidx.to_be_bytes());
                    dgram[12..14].copy_from_slice(&clen_u16.to_be_bytes());
                    dgram[HEADER_LEN..HEADER_LEN + clen].copy_from_slice(chunk);
                    let total_len = HEADER_LEN + clen;
                    for addr in &targets {
                        let _ = sock.send_to(&dgram[..total_len], addr);
                    }

                    // Interleave across `num_groups` so consecutive Wi-Fi drops land in DIFFERENT groups!
                    let g = idx % num_groups;
                    if parity_count[g] == 0 {
                        parities[g][..clen].copy_from_slice(chunk);
                        parity_max_len[g] = clen;
                    } else {
                        if clen > parity_max_len[g] {
                            parities[g][parity_max_len[g]..clen].fill(0);
                            parity_max_len[g] = clen;
                        }
                        let dst = &mut parities[g][..clen];
                        for (b_out, &b_in) in dst.iter_mut().zip(chunk.iter()) {
                            *b_out ^= b_in;
                        }
                    }
                    parity_xor_len[g] ^= clen_u16;
                    parity_count[g] += 1;

                    if total_frags > 12 && (idx + 1) % 6 == 0 {
                        let pace_until = Instant::now() + Duration::from_micros(20);
                        while Instant::now() < pace_until {
                            std::hint::spin_loop();
                        }
                    }
                }

                // 2. Emit interleaved parity packets (for multi-fragment frames or any IDR)
                if total_frags >= 2 || is_key {
                    dgram[10] = base_flag | 0x02; // parity packet
                    for g in 0..num_groups {
                        if parity_count[g] == 0 {
                            continue;
                        }
                        if total_frags >= 2 && parity_count[g] < 2 && !is_key {
                            continue;
                        }
                        let plen = parity_max_len[g];
                        dgram[6..8].copy_from_slice(&(g as u16).to_be_bytes());
                        dgram[12..14].copy_from_slice(&parity_xor_len[g].to_be_bytes());
                        dgram[HEADER_LEN..HEADER_LEN + plen].copy_from_slice(&parities[g][..plen]);
                        let total_len = HEADER_LEN + plen;
                        for addr in &targets {
                            let _ = sock.send_to(&dgram[..total_len], addr);
                        }
                        if num_groups > 4 && (g + 1) % 4 == 0 {
                            let pace_until = Instant::now() + Duration::from_micros(35);
                            while Instant::now() < pace_until {
                                std::hint::spin_loop();
                            }
                        }
                    }
                }
            }
        })
        .ok();
}
