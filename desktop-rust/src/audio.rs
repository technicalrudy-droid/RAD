//! Cross-platform pure-Rust audio engine using `cpal 0.18.2`.
//! - Open-on-demand mic capture (opened ONLY while PTT / Space is held).
//! - Output idle tail closes stream after ~4 s of silence so newly plugged USB headsets recover.
//! - Clean linear resampler between negotiated hardware rate (e.g. 48 kHz / 44.1 kHz) and 8 kHz mono.
//! - Looping dual-tone alarm siren (auto-stops after 30 s or immediately on STOP / ACK).

use crate::protocol::{
    ALARM_AUTO_STOP_MS, VOICE_FRAME_SAMPLES, VOICE_SAMPLE_RATE_HZ, VoiceCodec, VoicePacket,
    adpcm_decode_frame, adpcm_encode_frame,
};
use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{SampleFormat, Stream, StreamConfig};
use std::collections::VecDeque;
use std::f32::consts::PI;
use std::sync::atomic::{AtomicBool, AtomicU16, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// Simple linear resampler between any hardware sample rate and the 8 kHz mono wire stream.
pub struct LinearResampler {
    ratio: f64,
    phase: f64,
    prev: f32,
}

impl LinearResampler {
    pub fn new(in_rate: u32, out_rate: u32) -> Self {
        let ratio = (in_rate.max(1) as f64) / (out_rate.max(1) as f64);
        Self {
            ratio,
            phase: 0.0,
            prev: 0.0,
        }
    }

    pub fn process(&mut self, input: &[f32], output: &mut Vec<f32>) {
        if input.is_empty() {
            return;
        }
        while self.phase < input.len() as f64 {
            let idx = self.phase.floor() as usize;
            let frac = (self.phase - idx as f64) as f32;
            let a = if idx == 0 { self.prev } else { input[idx - 1] };
            let b = input[idx];
            let s = a + (b - a) * frac;
            output.push(if s.is_finite() { s.clamp(-1.0, 1.0) } else { 0.0 });
            self.phase += self.ratio;
        }
        self.phase -= input.len() as f64;
        self.prev = *input.last().unwrap_or(&0.0);
    }
}

pub fn probe_mic_available() -> bool {
    let host = cpal::default_host();
    let Some(dev) = host.default_input_device() else {
        return false;
    };
    dev.default_input_config().is_ok()
}

pub struct AudioEngine {
    tx_stream: Option<Stream>,
    rx_stream: Option<Stream>,
    rx_queue: Arc<Mutex<VecDeque<i16>>>,
    alarm_active: Arc<AtomicBool>,
    alarm_started: Option<Instant>,
    last_rx_push: Option<Instant>,
    sequence: Arc<AtomicU16>,
    pub has_mic: bool,
}

impl AudioEngine {
    pub fn new() -> Self {
        Self {
            tx_stream: None,
            rx_stream: None,
            rx_queue: Arc::new(Mutex::new(VecDeque::with_capacity(VOICE_SAMPLE_RATE_HZ as usize))),
            alarm_active: Arc::new(AtomicBool::new(false)),
            alarm_started: None,
            last_rx_push: None,
            sequence: Arc::new(AtomicU16::new(0)),
            has_mic: probe_mic_available(),
        }
    }

    pub fn refresh_mic(&mut self) -> bool {
        self.has_mic = probe_mic_available();
        self.has_mic
    }

    pub fn start_tx(
        &mut self,
        channel_id: u8,
        sender_id: u8,
        local_uuid_hash: i32,
        on_packet: impl Fn(VoicePacket) + Send + 'static,
    ) -> bool {
        self.stop_tx();
        self.enqueue_chirp(880.0, 1320.0, 55);

        let host = cpal::default_host();
        let Some(device) = host.default_input_device() else {
            self.has_mic = false;
            return false;
        };
        let Ok(default_cfg) = device.default_input_config() else {
            self.has_mic = false;
            return false;
        };

        let in_rate = default_cfg.sample_rate();
        let channels = default_cfg.channels() as usize;
        let sample_format = default_cfg.sample_format();
        let config: StreamConfig = default_cfg.into();
        let seq = Arc::clone(&self.sequence);
        let mut resampler = LinearResampler::new(in_rate, VOICE_SAMPLE_RATE_HZ);
        let mut scratch_mono = Vec::with_capacity(1024);
        let mut scratch_8k = Vec::with_capacity(512);
        let mut pcm_accum: Vec<i16> = Vec::with_capacity(VOICE_FRAME_SAMPLES * 2);

        let build_res = match sample_format {
            SampleFormat::F32 => device.build_input_stream(
                config,
                move |data: &[f32], _| {
                    push_input_samples(
                        data,
                        channels,
                        &mut scratch_mono,
                        &mut scratch_8k,
                        &mut resampler,
                        &mut pcm_accum,
                        channel_id,
                        sender_id,
                        local_uuid_hash,
                        &seq,
                        &on_packet,
                    );
                },
                |_| {},
                None,
            ),
            SampleFormat::I16 => device.build_input_stream(
                config,
                move |data: &[i16], _| {
                    scratch_mono.clear();
                    for chunk in data.chunks(channels.max(1)) {
                        let sum: f32 = chunk.iter().map(|&s| s as f32 / 32768.0).sum();
                        scratch_mono.push(sum / channels.max(1) as f32);
                    }
                    scratch_8k.clear();
                    resampler.process(&scratch_mono, &mut scratch_8k);
                    emit_frames(&scratch_8k, &mut pcm_accum, channel_id, sender_id, local_uuid_hash, &seq, &on_packet);
                },
                |_| {},
                None,
            ),
            _ => {
                self.has_mic = false;
                return false;
            }
        };

        match build_res {
            Ok(stream) => {
                if stream.play().is_ok() {
                    self.tx_stream = Some(stream);
                    self.has_mic = true;
                    true
                } else {
                    self.has_mic = false;
                    false
                }
            }
            Err(_) => {
                self.has_mic = false;
                false
            }
        }
    }

    pub fn stop_tx(&mut self) {
        if self.tx_stream.take().is_some() {
            self.enqueue_chirp(1180.0, 720.0, 65);
        }
    }

    pub fn play_ack_chirp(&mut self) {
        self.enqueue_chirp(1046.0, 1568.0, 80);
    }

    pub fn push_incoming_voice(&mut self, pkt: &VoicePacket) {
        let samples = match pkt.codec {
            VoiceCodec::Adpcm4 => adpcm_decode_frame(&pkt.payload),
            VoiceCodec::Pcm8k => pkt
                .payload
                .chunks_exact(2)
                .map(|c| i16::from_le_bytes([c[0], c[1]]))
                .collect(),
        };
        if samples.is_empty() {
            return;
        }
        if let Ok(mut q) = self.rx_queue.lock() {
            for s in samples {
                if q.len() >= (VOICE_SAMPLE_RATE_HZ as usize) * 2 {
                    q.pop_front();
                }
                q.push_back(s);
            }
        }
        self.last_rx_push = Some(Instant::now());
        self.ensure_output_stream();
    }

    pub fn start_alarm(&mut self) {
        self.alarm_active.store(true, Ordering::SeqCst);
        self.alarm_started = Some(Instant::now());
        self.last_rx_push = Some(Instant::now());
        self.ensure_output_stream();
    }

    pub fn stop_alarm(&mut self) {
        self.alarm_active.store(false, Ordering::SeqCst);
        self.alarm_started = None;
    }

    /// Periodic maintenance called from UI/controller tick: handles 30 s auto-stop
    /// and closes the output stream after ~4 s of silence.
    pub fn tick(&mut self) -> bool {
        let mut alarm_auto_stopped = false;
        if self.alarm_active.load(Ordering::Relaxed)
            && let Some(started) = self.alarm_started
            && started.elapsed() >= Duration::from_millis(ALARM_AUTO_STOP_MS)
        {
            self.stop_alarm();
            alarm_auto_stopped = true;
        }

        let queue_empty = self.rx_queue.lock().map(|q| q.is_empty()).unwrap_or(true);
        if !self.alarm_active.load(Ordering::Relaxed)
            && queue_empty
            && let Some(last) = self.last_rx_push
            && last.elapsed() >= Duration::from_secs(4)
        {
            self.rx_stream = None;
            self.last_rx_push = None;
        }
        alarm_auto_stopped
    }

    pub fn stop_all(&mut self) {
        self.tx_stream = None;
        self.rx_stream = None;
        self.alarm_active.store(false, Ordering::SeqCst);
        self.alarm_started = None;
        if let Ok(mut q) = self.rx_queue.lock() {
            q.clear();
        }
    }

    fn enqueue_chirp(&mut self, f_start: f32, f_end: f32, duration_ms: u32) {
        let count = ((VOICE_SAMPLE_RATE_HZ * duration_ms) / 1000) as usize;
        let mut phase = 0.0f32;
        if let Ok(mut q) = self.rx_queue.lock() {
            for i in 0..count {
                let t = i as f32 / count.max(1) as f32;
                let freq = f_start + (f_end - f_start) * t;
                phase += 2.0 * PI * freq / VOICE_SAMPLE_RATE_HZ as f32;
                let env = (PI * t).sin();
                let s = (phase.sin() * env * 12000.0) as i16;
                if q.len() < (VOICE_SAMPLE_RATE_HZ as usize) * 2 {
                    q.push_back(s);
                }
            }
        }
        self.last_rx_push = Some(Instant::now());
        self.ensure_output_stream();
    }

    fn ensure_output_stream(&mut self) {
        if self.rx_stream.is_some() {
            return;
        }
        let host = cpal::default_host();
        let Some(device) = host.default_output_device() else {
            return;
        };
        let Ok(default_cfg) = device.default_output_config() else {
            return;
        };
        let out_rate = default_cfg.sample_rate();
        let channels = default_cfg.channels() as usize;
        let fmt = default_cfg.sample_format();
        let config: StreamConfig = default_cfg.into();
        let q = Arc::clone(&self.rx_queue);
        let alarm = Arc::clone(&self.alarm_active);
        let step_8k = VOICE_SAMPLE_RATE_HZ as f64 / out_rate.max(1) as f64;
        let mut pos = 0.0f64;
        let mut cur_sample = 0.0f32;
        let mut siren_idx = 0u64;

        let next_sample = move |q: &Arc<Mutex<VecDeque<i16>>>, alarm: &Arc<AtomicBool>, pos: &mut f64, cur: &mut f32, siren_idx: &mut u64| -> f32 {
            if alarm.load(Ordering::Relaxed) {
                let i = *siren_idx;
                *siren_idx = i.wrapping_add(1);
                let cycle = (out_rate as u64 * 600) / 1000;
                let f = if (i % cycle.max(1)) < cycle / 2 { 880.0 } else { 660.0 };
                let t = i as f32 / out_rate.max(1) as f32;
                let s = (2.0 * PI * f * t).sin() * 0.7 + (2.0 * PI * f * 1.5 * t).sin() * 0.3;
                return s * 0.55;
            }
            *pos += step_8k;
            while *pos >= 1.0 {
                *pos -= 1.0;
                *cur = q
                    .lock()
                    .ok()
                    .and_then(|mut guard| guard.pop_front())
                    .map(|v| v as f32 / 32768.0)
                    .unwrap_or(0.0);
            }
            *cur
        };

        let stream_res = match fmt {
            SampleFormat::F32 => {
                let ns = next_sample;
                device.build_output_stream(
                    config,
                    move |data: &mut [f32], _| {
                        for frame in data.chunks_mut(channels.max(1)) {
                            let s = ns(&q, &alarm, &mut pos, &mut cur_sample, &mut siren_idx);
                            for c in frame {
                                *c = s;
                            }
                        }
                    },
                    |_| {},
                    None,
                )
            }
            SampleFormat::I16 => {
                let ns = next_sample;
                device.build_output_stream(
                    config,
                    move |data: &mut [i16], _| {
                        for frame in data.chunks_mut(channels.max(1)) {
                            let s = (ns(&q, &alarm, &mut pos, &mut cur_sample, &mut siren_idx)
                                * 32767.0) as i16;
                            for c in frame {
                                *c = s;
                            }
                        }
                    },
                    |_| {},
                    None,
                )
            }
            _ => return,
        };

        if let Ok(stream) = stream_res
            && stream.play().is_ok()
        {
            self.rx_stream = Some(stream);
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn push_input_samples(
    data: &[f32],
    channels: usize,
    mono: &mut Vec<f32>,
    out_8k: &mut Vec<f32>,
    resampler: &mut LinearResampler,
    accum: &mut Vec<i16>,
    channel_id: u8,
    sender_id: u8,
    local_uuid_hash: i32,
    seq: &Arc<AtomicU16>,
    on_packet: &impl Fn(VoicePacket),
) {
    mono.clear();
    for frame in data.chunks(channels.max(1)) {
        let sum: f32 = frame.iter().copied().sum();
        mono.push(sum / channels.max(1) as f32);
    }
    out_8k.clear();
    resampler.process(mono, out_8k);
    emit_frames(out_8k, accum, channel_id, sender_id, local_uuid_hash, seq, on_packet);
}

fn emit_frames(
    samples_8k: &[f32],
    accum: &mut Vec<i16>,
    channel_id: u8,
    sender_id: u8,
    local_uuid_hash: i32,
    seq: &Arc<AtomicU16>,
    on_packet: &impl Fn(VoicePacket),
) {
    for &s in samples_8k {
        accum.push((s.clamp(-1.0, 1.0) * 32767.0) as i16);
        if accum.len() >= VOICE_FRAME_SAMPLES {
            let payload = adpcm_encode_frame(&accum[..VOICE_FRAME_SAMPLES]);
            accum.drain(..VOICE_FRAME_SAMPLES);
            let sn = seq.fetch_add(1, Ordering::Relaxed);
            on_packet(VoicePacket {
                channel_id,
                sender_id,
                sender_uuid_hash: local_uuid_hash,
                sequence_number: sn,
                codec: VoiceCodec::Adpcm4,
                payload,
            });
        }
    }
}
