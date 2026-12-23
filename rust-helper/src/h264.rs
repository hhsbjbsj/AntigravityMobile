//! Ultra-low-latency H.264 software encoding (OpenH264, 0 B-frames, multi-threaded)
//! with zero-allocation direct BGRA -> I420 (YUV420p) conversion for 60fps game streaming.
//!
//! Frames are emitted as Annex-B access units, tagged so Node & Android can demux them:
//!   [0x48 ('H'), keyflag(0|1), ...annexb NAL units]
//!
//! JPEG frames remain tagged [0x4A ('J'), ...jpeg] by the capture loop.

use openh264::encoder::{Encoder, EncoderConfig, FrameType, RateControlMode, UsageType};
use openh264::formats::YUVSlices;
use openh264::OpenH264API;

/// Periodic IDR keyframe interval (~2 seconds at 60fps, or instant via `force_key`).
const KEYFRAME_INTERVAL: u32 = 120;

pub struct H264 {
    enc: Encoder,
    dims: (usize, usize),
    fps: u32,
    bitrate_bps: u32,
    since_key: u32,
    y_plane: Vec<u8>,
    u_plane: Vec<u8>,
    v_plane: Vec<u8>,
}

impl H264 {
    pub fn new(fps: u32, bitrate_bps: u32) -> Result<Self, String> {
        let clamped_fps = fps.clamp(10, 60);
        let clamped_bps = bitrate_bps.clamp(1_500_000, 16_000_000);
        let config = EncoderConfig::new()
            .set_bitrate_bps(clamped_bps)
            .max_frame_rate(clamped_fps as f32)
            .rate_control_mode(RateControlMode::Quality)
            .usage_type(UsageType::ScreenContentRealTime)
            .enable_skip_frame(false)
            .set_multiple_thread_idc(0); // auto multi-thread across CPU cores
        let enc = Encoder::with_api_config(OpenH264API::from_source(), config)
            .map_err(|e| e.to_string())?;
        Ok(Self {
            enc,
            dims: (0, 0),
            fps: clamped_fps,
            bitrate_bps: clamped_bps,
            since_key: KEYFRAME_INTERVAL,
            y_plane: Vec::new(),
            u_plane: Vec::new(),
            v_plane: Vec::new(),
        })
    }

    pub fn matches_params(&self, fps: u32, bitrate_bps: u32) -> bool {
        self.fps == fps.clamp(10, 60) && self.bitrate_bps == bitrate_bps.clamp(1_500_000, 16_000_000)
    }

    /// Directly downscale BGRA(+stride) -> reusable I420 planes (zero intermediate RGB alloc)
    /// and encode to tagged H.264 Annex-B packet: [0x48, keyflag, ...annexb].
    pub fn encode_bgra(
        &mut self,
        src: &[u8],
        src_w: usize,
        src_h: usize,
        stride: usize,
        dst_w: usize,
        dst_h: usize,
        force_key: bool,
    ) -> Result<Vec<u8>, String> {
        let w = (dst_w & !1).max(2);
        let h = (dst_h & !1).max(2);

        if self.dims != (w, h) {
            self.dims = (w, h);
            self.since_key = KEYFRAME_INTERVAL;
            self.y_plane.resize(w * h, 0);
            self.u_plane.resize((w / 2) * (h / 2), 128);
            self.v_plane.resize((w / 2) * (h / 2), 128);
        }

        if force_key || self.since_key >= KEYFRAME_INTERVAL {
            self.enc.force_intra_frame();
            self.since_key = 0;
        }

        bgra_to_i420_scaled(
            src,
            src_w,
            src_h,
            stride,
            w,
            h,
            &mut self.y_plane,
            &mut self.u_plane,
            &mut self.v_plane,
        );

        let yuv = YUVSlices::new(
            (&self.y_plane, &self.u_plane, &self.v_plane),
            (w, h),
            (w, w / 2, w / 2),
        );
        let bs = self.enc.encode(&yuv).map_err(|e| e.to_string())?;
        let key = matches!(bs.frame_type(), FrameType::IDR | FrameType::I);

        let mut out = Vec::with_capacity(16384);
        out.push(0x48); // 'H'
        out.push(if key { 1 } else { 0 });
        bs.write_vec(&mut out);
        self.since_key += 1;
        Ok(out)
    }
}

/// Fast fixed-point BT.601 BGRA -> I420 converter with nearest-neighbor downscaling.
/// Operates directly on 2x2 pixel blocks in one pass with zero heap allocations.
#[inline]
fn bgra_to_i420_scaled(
    src: &[u8],
    src_w: usize,
    src_h: usize,
    stride: usize,
    dst_w: usize,
    dst_h: usize,
    y_out: &mut [u8],
    u_out: &mut [u8],
    v_out: &mut [u8],
) {
    let uv_w = dst_w / 2;
    let src_len = src.len();
    // Fixed-point 16.16 step avoids floating-point ops in the inner loop.
    let step_x = ((src_w as u64) << 16) / (dst_w as u64);
    let step_y = ((src_h as u64) << 16) / (dst_h as u64);

    for dy2 in 0..(dst_h / 2) {
        let dy0 = dy2 * 2;
        let dy1 = dy0 + 1;
        let sy0 = (((dy0 as u64 * step_y) >> 16) as usize).min(src_h.saturating_sub(1));
        let sy1 = (((dy1 as u64 * step_y) >> 16) as usize).min(src_h.saturating_sub(1));
        let row0 = sy0 * stride;
        let row1 = sy1 * stride;
        let y_row0 = dy0 * dst_w;
        let y_row1 = dy1 * dst_w;
        let uv_row = dy2 * uv_w;

        let mut sx_fp: u64 = 0;
        for dx2 in 0..uv_w {
            let sx0 = ((sx_fp >> 16) as usize).min(src_w.saturating_sub(1));
            sx_fp += step_x;
            let sx1 = ((sx_fp >> 16) as usize).min(src_w.saturating_sub(1));
            sx_fp += step_x;

            let p00 = row0 + sx0 * 4;
            let p01 = row0 + sx1 * 4;
            let p10 = row1 + sx0 * 4;
            let p11 = row1 + sx1 * 4;

            let (b00, g00, r00) = if p00 + 2 < src_len {
                (src[p00] as i32, src[p00 + 1] as i32, src[p00 + 2] as i32)
            } else {
                (0, 0, 0)
            };
            let (b01, g01, r01) = if p01 + 2 < src_len {
                (src[p01] as i32, src[p01 + 1] as i32, src[p01 + 2] as i32)
            } else {
                (0, 0, 0)
            };
            let (b10, g10, r10) = if p10 + 2 < src_len {
                (src[p10] as i32, src[p10 + 1] as i32, src[p10 + 2] as i32)
            } else {
                (0, 0, 0)
            };
            let (b11, g11, r11) = if p11 + 2 < src_len {
                (src[p11] as i32, src[p11 + 1] as i32, src[p11 + 2] as i32)
            } else {
                (0, 0, 0)
            };

            let dx0 = dx2 * 2;
            y_out[y_row0 + dx0] = (((66 * r00 + 129 * g00 + 25 * b00 + 128) >> 8) + 16).clamp(0, 255) as u8;
            y_out[y_row0 + dx0 + 1] = (((66 * r01 + 129 * g01 + 25 * b01 + 128) >> 8) + 16).clamp(0, 255) as u8;
            y_out[y_row1 + dx0] = (((66 * r10 + 129 * g10 + 25 * b10 + 128) >> 8) + 16).clamp(0, 255) as u8;
            y_out[y_row1 + dx0 + 1] = (((66 * r11 + 129 * g11 + 25 * b11 + 128) >> 8) + 16).clamp(0, 255) as u8;

            let r_avg = (r00 + r01 + r10 + r11) >> 2;
            let g_avg = (g00 + g01 + g10 + g11) >> 2;
            let b_avg = (b00 + b01 + b10 + b11) >> 2;

            u_out[uv_row + dx2] = (((-38 * r_avg - 74 * g_avg + 112 * b_avg + 128) >> 8) + 128).clamp(0, 255) as u8;
            v_out[uv_row + dx2] = (((112 * r_avg - 94 * g_avg - 18 * b_avg + 128) >> 8) + 128).clamp(0, 255) as u8;
        }
    }
}
