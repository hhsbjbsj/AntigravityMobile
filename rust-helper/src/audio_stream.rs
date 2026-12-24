//! Ultra-low-latency Windows WASAPI Loopback system audio capture + 4:1 IMA-ADPCM encoder
//! streamed directly over the existing UDP 5002 socket (`"AGA1"`).
//!
//! Architecture:
//! - Captures PC playback audio (games, voice, music) via Windows WASAPI Loopback with
//!   `AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM | AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY` directly
//!   into 48,000 Hz stereo 16-bit PCM (works with any speaker/headset sample rate or surround setup!).
//! - Encodes 10ms frames (480 stereo pairs) using self-contained IMA-ADPCM (`497 bytes/pkt` = 396 kbps):
//!   every 10ms packet embeds its own stereo predictor + step index so a single lost Wi-Fi packet
//!   NEVER causes drift or static!
//! - Auto-sleeps at 0% CPU when no phone is subscribed (`"AGA1"` TTL = 4s, `"AGA0"` immediate mute),
//!   and auto-recovers seamlessly if the user plugs/unplugs headphones.

#[cfg(windows)]
use std::net::{SocketAddr, UdpSocket};
#[cfg(windows)]
use std::sync::{Arc, Mutex};
#[cfg(windows)]
use std::time::{Duration, Instant};

#[cfg(windows)]
#[derive(Clone)]
pub struct AudioPeer {
    pub addr: SocketAddr,
    pub expires_at: Instant,
}

#[cfg(windows)]
const STEP_TABLE: [i32; 89] = [
    7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66,
    73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449,
    494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272,
    2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493,
    10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
];

#[cfg(windows)]
const INDEX_TABLE: [i32; 16] = [-1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8];

#[cfg(windows)]
#[derive(Clone, Copy)]
struct ImaChannel {
    pred: i32,
    index: i32,
}

#[cfg(windows)]
impl ImaChannel {
    #[inline]
    fn encode_sample(&mut self, sample: i16) -> u8 {
        let mut step = STEP_TABLE[self.index as usize];
        let mut diff = sample as i32 - self.pred;
        let mut nibble: u8 = 0;
        if diff < 0 {
            nibble = 8;
            diff = -diff;
        }
        let mut vpdiff = step >> 3;
        if diff >= step {
            nibble |= 4;
            diff -= step;
            vpdiff += step;
        }
        step >>= 1;
        if diff >= step {
            nibble |= 2;
            diff -= step;
            vpdiff += step;
        }
        step >>= 1;
        if diff >= step {
            nibble |= 1;
            vpdiff += step;
        }
        if (nibble & 8) != 0 {
            self.pred = (self.pred - vpdiff).clamp(-32768, 32767);
        } else {
            self.pred = (self.pred + vpdiff).clamp(-32768, 32767);
        }
        self.index = (self.index + INDEX_TABLE[nibble as usize]).clamp(0, 88);
        nibble & 0x0F
    }
}

/// Encodes `pairs` (length >= 2, stereo `(left, right)` at 48kHz) into a self-contained
/// `"AGA1"` UDP datagram (`18 + pairs.len() - 1` bytes).
#[cfg(windows)]
fn encode_aga1_packet(
    seq: u32,
    pairs: &[(i16, i16)],
    l_state: &mut ImaChannel,
    r_state: &mut ImaChannel,
    out: &mut Vec<u8>,
) {
    out.clear();
    if pairs.is_empty() {
        return;
    }
    let (l0, r0) = pairs[0];
    l_state.pred = l0 as i32;
    r_state.pred = r0 as i32;

    out.extend_from_slice(b"AGA1");
    out.extend_from_slice(&seq.to_be_bytes());
    out.extend_from_slice(&l0.to_be_bytes());
    out.push(l_state.index as u8);
    out.push(0);
    out.extend_from_slice(&r0.to_be_bytes());
    out.push(r_state.index as u8);
    out.push(0);
    out.extend_from_slice(&(pairs.len() as u16).to_be_bytes());

    for &(ls, rs) in &pairs[1..] {
        let ln = l_state.encode_sample(ls);
        let rn = r_state.encode_sample(rs);
        out.push((ln & 0x0F) | ((rn & 0x0F) << 4));
    }
}

#[cfg(windows)]
pub fn spawn(sock: UdpSocket, peers: Arc<Mutex<Vec<AudioPeer>>>) {
    std::thread::Builder::new()
        .name("wasapi-audio-tx".into())
        .spawn(move || {
            use windows::Win32::System::Com::{CoInitializeEx, CoUninitialize, COINIT_MULTITHREADED};
            unsafe {
                let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
            }
            loop {
                // Sleep at 0% CPU while no phone is subscribed to audio
                let has_peer = peers
                    .lock()
                    .map(|mut list| {
                        let now = Instant::now();
                        list.retain(|p| p.expires_at > now);
                        !list.is_empty()
                    })
                    .unwrap_or(false);
                if !has_peer {
                    std::thread::sleep(Duration::from_millis(80));
                    continue;
                }

                if let Err(e) = run_wasapi_session(&sock, &peers) {
                    log::debug!("WASAPI audio loopback session ended ({e}); retrying if peers active");
                    std::thread::sleep(Duration::from_millis(500));
                }
            }
            #[allow(unreachable_code)]
            unsafe {
                CoUninitialize();
            }
        })
        .ok();
}

#[cfg(windows)]
fn run_wasapi_session(sock: &UdpSocket, peers: &Arc<Mutex<Vec<AudioPeer>>>) -> Result<(), String> {
    use windows::Win32::Media::Audio::{
        eConsole, eRender, IAudioCaptureClient, IAudioClient, IMMDeviceEnumerator,
        MMDeviceEnumerator, AUDCLNT_BUFFERFLAGS_SILENT, AUDCLNT_SHAREMODE_SHARED,
        AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM, AUDCLNT_STREAMFLAGS_LOOPBACK,
        AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY, WAVEFORMATEX,
    };
    use windows::Win32::System::Com::{CoCreateInstance, CLSCTX_ALL};

    const WAVE_FORMAT_PCM: u16 = 1;
    const TARGET_RATE: u32 = 48_000;
    const FRAME_PAIRS: usize = 480; // 10ms @ 48kHz stereo

    unsafe {
        let enumerator: IMMDeviceEnumerator = CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL)
            .map_err(|e| format!("CoCreateInstance MMDeviceEnumerator: {e}"))?;
        let device = enumerator
            .GetDefaultAudioEndpoint(eRender, eConsole)
            .map_err(|e| format!("GetDefaultAudioEndpoint: {e}"))?;
        let audio_client: IAudioClient = device
            .Activate(CLSCTX_ALL, None)
            .map_err(|e| format!("Activate IAudioClient: {e}"))?;

        let fmt = WAVEFORMATEX {
            wFormatTag: WAVE_FORMAT_PCM,
            nChannels: 2,
            nSamplesPerSec: TARGET_RATE,
            nAvgBytesPerSec: TARGET_RATE * 4,
            nBlockAlign: 4,
            wBitsPerSample: 16,
            cbSize: 0,
        };

        let flags = AUDCLNT_STREAMFLAGS_LOOPBACK
            | AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM
            | AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY;

        audio_client
            .Initialize(
                AUDCLNT_SHAREMODE_SHARED,
                flags,
                250_000, // 25ms buffer in 100ns units
                0,
                &fmt,
                None,
            )
            .map_err(|e| format!("IAudioClient::Initialize(loopback 48kHz stereo i16): {e}"))?;

        let capture: IAudioCaptureClient = audio_client
            .GetService()
            .map_err(|e| format!("GetService IAudioCaptureClient: {e}"))?;

        audio_client
            .Start()
            .map_err(|e| format!("IAudioClient::Start: {e}"))?;

        log::info!("WASAPI loopback audio streaming started (48kHz stereo IMA-ADPCM over UDP 5002)");

        struct StopGuard(IAudioClient);
        impl Drop for StopGuard {
            fn drop(&mut self) {
                unsafe {
                    let _ = self.0.Stop();
                }
            }
        }
        let _stop_guard = StopGuard(audio_client);

        let mut ring: Vec<(i16, i16)> = Vec::with_capacity(FRAME_PAIRS * 4);
        let mut pkt_out: Vec<u8> = Vec::with_capacity(512);
        let mut l_state = ImaChannel { pred: 0, index: 0 };
        let mut r_state = ImaChannel { pred: 0, index: 0 };
        let mut seq: u32 = 1;
        let mut silent_frames: u32 = 0;

        loop {
            let targets: Vec<SocketAddr> = match peers.lock() {
                Ok(mut list) => {
                    let now = Instant::now();
                    list.retain(|p| p.expires_at > now);
                    list.iter().map(|p| p.addr).collect()
                }
                Err(_) => Vec::new(),
            };
            if targets.is_empty() {
                log::info!("no active audio subscribers — pausing WASAPI loopback (0% CPU)");
                return Ok(());
            }

            let mut drained_any = false;
            loop {
                let next_sz = capture
                    .GetNextPacketSize()
                    .map_err(|e| format!("GetNextPacketSize: {e}"))?;
                if next_sz == 0 {
                    break;
                }
                drained_any = true;

                let mut data_ptr: *mut u8 = std::ptr::null_mut();
                let mut num_frames: u32 = 0;
                let mut buf_flags: u32 = 0;
                capture
                    .GetBuffer(&mut data_ptr, &mut num_frames, &mut buf_flags, None, None)
                    .map_err(|e| format!("GetBuffer: {e}"))?;

                let n = num_frames as usize;
                let is_silent = (buf_flags & (AUDCLNT_BUFFERFLAGS_SILENT.0 as u32)) != 0 || data_ptr.is_null();
                if is_silent {
                    for _ in 0..n {
                        ring.push((0, 0));
                    }
                } else {
                    let samples = std::slice::from_raw_parts(data_ptr as *const i16, n * 2);
                    for ch in samples.chunks_exact(2) {
                        ring.push((ch[0], ch[1]));
                    }
                }
                capture
                    .ReleaseBuffer(num_frames)
                    .map_err(|e| format!("ReleaseBuffer: {e}"))?;
            }

            while ring.len() >= FRAME_PAIRS {
                let mut chunk: Vec<(i16, i16)> = ring.drain(..FRAME_PAIRS).collect();
                let is_all_quiet = chunk.iter().all(|&(l, r)| l.abs() < 6 && r.abs() < 6);
                if is_all_quiet {
                    silent_frames = silent_frames.saturating_add(1);
                    // Skip sending pure digital silence after 500ms (saves Wi-Fi airtime & battery!)
                    if silent_frames > 50 {
                        continue;
                    }
                } else {
                    if silent_frames > 50 {
                        // Gentle 5ms linear fade-in on wake from silence (prevents speaker pop/click!)
                        let ramp = 240usize.min(chunk.len());
                        for i in 0..ramp {
                            let gain = i as i32;
                            let (l, r) = chunk[i];
                            chunk[i] = (
                                ((l as i32 * gain) / ramp as i32) as i16,
                                ((r as i32 * gain) / ramp as i32) as i16,
                            );
                        }
                    }
                    silent_frames = 0;
                }

                encode_aga1_packet(seq, &chunk, &mut l_state, &mut r_state, &mut pkt_out);
                seq = seq.wrapping_add(1).max(1);
                for addr in &targets {
                    let _ = sock.send_to(&pkt_out, addr);
                }
            }

            if !drained_any {
                std::thread::sleep(Duration::from_millis(3));
            }
        }
    }
}

#[cfg(not(windows))]
pub fn spawn(_sock: std::net::UdpSocket, _peers: std::sync::Arc<std::sync::Mutex<Vec<()>>>) {}
