//! Pure-Rust port of `:core-protocol` matching Kotlin byte-for-byte.

use hmac::{Hmac, KeyInit, Mac};
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet, VecDeque};
use subtle::ConstantTimeEq;

type HmacSha256 = Hmac<Sha256>;

pub const CONTROL_PORT: u16 = 45678;
pub const VOICE_PORT: u16 = 45679;

pub const PROTOCOL_V1: u8 = 1;
pub const CONTROL_MAGIC_V1: u8 = 0x51;
pub const CONTROL_PACKET_V1_SIZE: usize = 16;

pub const PROTOCOL_V2: u8 = 2;
pub const CONTROL_MAGIC_V2: u8 = 0x52;
pub const CONTROL_PACKET_V2_SIZE: usize = 24;
pub const CONTROL_V2_HMAC_OFFSET: usize = 20;
pub const CONTROL_V2_HMAC_LENGTH: usize = 4;

pub const VOICE_TYPE_CODE: u8 = 0x04;
pub const VOICE_HEADER_SIZE: usize = 10;

pub const VOICE_CHUNK_MAGIC: u8 = 0x56;
pub const VOICE_CHUNK_HEADER_SIZE: usize = 11;
pub const MQTT_VOICE_FRAMES_PER_CHUNK: usize = 5;

pub const DEFAULT_TTL: u8 = 3;
pub const MAX_TTL: u8 = 7;
pub const DEFAULT_TIMESTAMP_SKEW_SECS: i64 = 120;

pub const VOICE_SAMPLE_RATE_HZ: u32 = 8000;
pub const VOICE_FRAME_SAMPLES: usize = 320;
pub const VOICE_FRAME_PCM_BYTES: usize = VOICE_FRAME_SAMPLES * 2;
pub const VOICE_FRAME_ADPCM_BYTES: usize = VOICE_FRAME_SAMPLES / 2;

pub const PING_BURST_COUNT: usize = 3;
pub const PING_BURST_INTERVAL_MS: u64 = 100;
pub const ALARM_AUTO_STOP_MS: u64 = 30_000;
pub const DEDUP_TTL_MS: u64 = 30_000;
pub const PEER_CACHE_TTL_MS: u64 = 120_000;

pub const MAX_SEEN_PACKETS: usize = 512;
pub const MAX_TRACKED_SENDERS: usize = 512;
pub const DEFAULT_PING_COOLDOWN_MS: u64 = 3_000;
pub const DEFAULT_PING_BURST: usize = 2;
pub const DEFAULT_SIGNAL_MAX_PER_SEC: usize = 5;

/// Preserved verbatim for wire-level HMAC compatibility with Kotlin `:core-protocol`.
const KDF_DOMAIN_PREFIX: &str = "squadping-v2:";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ControlMessageType {
    Ping = 1,
    Ack = 2,
    Stop = 3,
}

impl ControlMessageType {
    pub fn from_code(code: u8) -> Option<Self> {
        match code {
            1 => Some(Self::Ping),
            2 => Some(Self::Ack),
            3 => Some(Self::Stop),
            _ => None,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum VoiceCodec {
    Pcm8k = 0,
    Adpcm4 = 1,
}

impl VoiceCodec {
    pub fn from_code(code: u8) -> Option<Self> {
        match code {
            0 => Some(Self::Pcm8k),
            1 => Some(Self::Adpcm4),
            _ => None,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum TransportId {
    Udp,
    Mqtt,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ControlPacket {
    pub msg_type: ControlMessageType,
    pub ttl: u8,
    pub channel_id: u8,
    pub sender_id: u8,
    pub packet_id: u64,
    pub sender_uuid_hash: i32,
    pub version: u8,
    pub timestamp_epoch_sec: u32,
}

impl ControlPacket {
    pub fn hop_count(&self) -> u8 {
        DEFAULT_TTL.saturating_sub(self.ttl)
    }

    pub fn with_decremented_ttl(&self) -> Self {
        let mut c = self.clone();
        c.ttl = self.ttl.saturating_sub(1);
        c
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct VoicePacket {
    pub channel_id: u8,
    pub sender_id: u8,
    pub sender_uuid_hash: i32,
    pub sequence_number: u16,
    pub codec: VoiceCodec,
    pub payload: Vec<u8>,
}

/// Stable 32-bit FNV-1a hash matching Kotlin `RadProtocol.hashUuid` (guaranteed non-zero).
pub fn hash_uuid(uuid: &str) -> i32 {
    let mut hash: u32 = 0x811c_9dc5;
    for ch in uuid.chars() {
        hash ^= ch as u32;
        hash = hash.wrapping_mul(0x0100_0193);
    }
    if hash == 0 {
        1
    } else {
        hash as i32
    }
}

pub fn next_packet_id() -> u64 {
    let mut bytes = [0u8; 8];
    let _ = getrandom::fill(&mut bytes);
    let id = u64::from_be_bytes(bytes);
    if id == 0 { 1 } else { id }
}

pub fn should_accept_channel(packet_channel_id: u8, local_channel_id: u8) -> bool {
    packet_channel_id == 0 || local_channel_id == 0 || packet_channel_id == local_channel_id
}

pub fn derive_key(psk: &str) -> [u8; 32] {
    let mut hasher = Sha256::new();
    hasher.update(KDF_DOMAIN_PREFIX.as_bytes());
    hasher.update(psk.trim().as_bytes());
    let digest = hasher.finalize();
    let mut out = [0u8; 32];
    out.copy_from_slice(&digest);
    out
}

fn compute_v2_tag(frame_prefix: &[u8], psk: &str) -> [u8; CONTROL_V2_HMAC_LENGTH] {
    let mut signed = [0u8; CONTROL_V2_HMAC_OFFSET];
    signed.copy_from_slice(&frame_prefix[..CONTROL_V2_HMAC_OFFSET]);
    signed[1] &= 0x0F; // Zero mutable TTL nibble so intermediate relays preserve HMAC.
    let key = derive_key(psk);
    let mut mac = HmacSha256::new_from_slice(&key).expect("HMAC accepts 32-byte key");
    mac.update(&signed);
    let full = mac.finalize().into_bytes();
    let mut tag = [0u8; CONTROL_V2_HMAC_LENGTH];
    tag.copy_from_slice(&full[..CONTROL_V2_HMAC_LENGTH]);
    tag
}

pub fn encode_control(packet: &ControlPacket, psk: &str, now_epoch_sec: u32) -> Vec<u8> {
    let clamped_ttl = packet.ttl.min(MAX_TTL);
    let byte1 = ((clamped_ttl & 0x0F) << 4) | ((packet.msg_type as u8) & 0x0F);

    if !psk.trim().is_empty() {
        let mut out = vec![0u8; CONTROL_PACKET_V2_SIZE];
        let epoch_sec = if packet.timestamp_epoch_sec > 0 {
            packet.timestamp_epoch_sec
        } else {
            now_epoch_sec
        };
        out[0] = CONTROL_MAGIC_V2;
        out[1] = byte1;
        out[2] = packet.channel_id;
        out[3] = packet.sender_id;
        out[4..12].copy_from_slice(&packet.packet_id.to_be_bytes());
        out[12..16].copy_from_slice(&packet.sender_uuid_hash.to_be_bytes());
        out[16..20].copy_from_slice(&epoch_sec.to_be_bytes());
        let tag = compute_v2_tag(&out[..CONTROL_V2_HMAC_OFFSET], psk);
        out[CONTROL_V2_HMAC_OFFSET..CONTROL_PACKET_V2_SIZE].copy_from_slice(&tag);
        out
    } else {
        let mut out = vec![0u8; CONTROL_PACKET_V1_SIZE];
        out[0] = CONTROL_MAGIC_V1;
        out[1] = byte1;
        out[2] = packet.channel_id;
        out[3] = packet.sender_id;
        out[4..12].copy_from_slice(&packet.packet_id.to_be_bytes());
        out[12..16].copy_from_slice(&packet.sender_uuid_hash.to_be_bytes());
        out
    }
}

pub fn decode_control(
    buf: &[u8],
    psk: &str,
    now_epoch_sec: i64,
    max_clock_skew_secs: i64,
) -> Option<ControlPacket> {
    if buf.is_empty() {
        return None;
    }
    let require_auth = !psk.trim().is_empty();
    let magic = buf[0];

    if require_auth {
        if magic != CONTROL_MAGIC_V2 || buf.len() != CONTROL_PACKET_V2_SIZE {
            return None;
        }
        let type_and_ttl = buf[1];
        let msg_type = ControlMessageType::from_code(type_and_ttl & 0x0F)?;
        let ttl = (type_and_ttl >> 4) & 0x0F;
        if ttl > MAX_TTL {
            return None;
        }
        let channel_id = buf[2];
        let sender_id = buf[3];
        let packet_id = u64::from_be_bytes(buf[4..12].try_into().ok()?);
        let sender_uuid_hash = i32::from_be_bytes(buf[12..16].try_into().ok()?);
        if sender_uuid_hash == 0 {
            return None;
        }
        let epoch_sec = u32::from_be_bytes(buf[16..20].try_into().ok()?);
        let skew = (now_epoch_sec - (epoch_sec as i64)).abs();
        if skew > max_clock_skew_secs.max(0) {
            return None;
        }
        let expected_tag = compute_v2_tag(&buf[..CONTROL_V2_HMAC_OFFSET], psk);
        let received_tag = &buf[CONTROL_V2_HMAC_OFFSET..CONTROL_PACKET_V2_SIZE];
        if expected_tag.ct_eq(received_tag).unwrap_u8() != 1 {
            return None;
        }
        Some(ControlPacket {
            msg_type,
            ttl,
            channel_id,
            sender_id,
            packet_id,
            sender_uuid_hash,
            version: PROTOCOL_V2,
            timestamp_epoch_sec: epoch_sec,
        })
    } else {
        if magic != CONTROL_MAGIC_V1 || buf.len() != CONTROL_PACKET_V1_SIZE {
            return None;
        }
        let type_and_ttl = buf[1];
        let msg_type = ControlMessageType::from_code(type_and_ttl & 0x0F)?;
        let ttl = (type_and_ttl >> 4) & 0x0F;
        if ttl > MAX_TTL {
            return None;
        }
        let channel_id = buf[2];
        let sender_id = buf[3];
        let packet_id = u64::from_be_bytes(buf[4..12].try_into().ok()?);
        let sender_uuid_hash = i32::from_be_bytes(buf[12..16].try_into().ok()?);
        if sender_uuid_hash == 0 {
            return None;
        }
        Some(ControlPacket {
            msg_type,
            ttl,
            channel_id,
            sender_id,
            packet_id,
            sender_uuid_hash,
            version: PROTOCOL_V1,
            timestamp_epoch_sec: 0,
        })
    }
}

pub fn encode_voice(packet: &VoicePacket) -> Vec<u8> {
    let mut out = Vec::with_capacity(VOICE_HEADER_SIZE + packet.payload.len());
    out.push(VOICE_TYPE_CODE);
    out.push(packet.channel_id);
    out.push(packet.sender_id);
    out.extend_from_slice(&packet.sender_uuid_hash.to_be_bytes());
    out.extend_from_slice(&packet.sequence_number.to_be_bytes());
    out.push(packet.codec as u8);
    out.extend_from_slice(&packet.payload);
    out
}

pub fn decode_voice(buf: &[u8]) -> Option<VoicePacket> {
    if buf.len() <= VOICE_HEADER_SIZE || buf[0] != VOICE_TYPE_CODE {
        return None;
    }
    let channel_id = buf[1];
    let sender_id = buf[2];
    let sender_uuid_hash = i32::from_be_bytes(buf[3..7].try_into().ok()?);
    if sender_uuid_hash == 0 {
        return None;
    }
    let sequence_number = u16::from_be_bytes(buf[7..9].try_into().ok()?);
    let codec = VoiceCodec::from_code(buf[9])?;
    Some(VoicePacket {
        channel_id,
        sender_id,
        sender_uuid_hash,
        sequence_number,
        codec,
        payload: buf[VOICE_HEADER_SIZE..].to_vec(),
    })
}

// 4-bit IMA-ADPCM codec (matches Kotlin ImaAdpcmCodec)

const INDEX_TABLE: [i32; 16] = [-1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8];
const STEP_TABLE: [i32; 89] = [
    7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66,
    73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449,
    494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272,
    2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493,
    10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
];

pub fn adpcm_encode_frame(pcm: &[i16]) -> Vec<u8> {
    let mut out = vec![0u8; pcm.len().div_ceil(2)];
    let mut predictor: i32 = 0;
    let mut step_index: i32 = 0;

    for (i, &sample) in pcm.iter().enumerate() {
        let mut diff = (sample as i32) - predictor;
        let mut nibble: u8 = 0;
        if diff < 0 {
            nibble = 8;
            diff = -diff;
        }
        let mut step = STEP_TABLE[step_index as usize];
        let mut delta = step >> 3;
        if diff >= step {
            nibble |= 4;
            diff -= step;
            delta += step;
        }
        step >>= 1;
        if diff >= step {
            nibble |= 2;
            diff -= step;
            delta += step;
        }
        step >>= 1;
        if diff >= step {
            nibble |= 1;
            delta += step;
        }

        predictor = if (nibble & 8) != 0 {
            predictor - delta
        } else {
            predictor + delta
        }
        .clamp(i16::MIN as i32, i16::MAX as i32);

        step_index = (step_index + INDEX_TABLE[nibble as usize]).clamp(0, (STEP_TABLE.len() - 1) as i32);

        let bi = i >> 1;
        if (i & 1) == 0 {
            out[bi] = nibble & 0x0F;
        } else {
            out[bi] = (out[bi] & 0x0F) | ((nibble & 0x0F) << 4);
        }
    }
    out
}

pub fn adpcm_decode_frame(adpcm: &[u8]) -> Vec<i16> {
    let sample_count = adpcm.len() * 2;
    let mut out = Vec::with_capacity(sample_count);
    let mut predictor: i32 = 0;
    let mut step_index: i32 = 0;

    for i in 0..sample_count {
        let b = adpcm[i >> 1];
        let nibble = if (i & 1) == 0 { b & 0x0F } else { (b >> 4) & 0x0F };
        let step = STEP_TABLE[step_index as usize];
        let mut delta = step >> 3;
        if (nibble & 4) != 0 {
            delta += step;
        }
        if (nibble & 2) != 0 {
            delta += step >> 1;
        }
        if (nibble & 1) != 0 {
            delta += step >> 2;
        }

        predictor = if (nibble & 8) != 0 {
            predictor - delta
        } else {
            predictor + delta
        }
        .clamp(i16::MIN as i32, i16::MAX as i32);

        step_index = (step_index + INDEX_TABLE[nibble as usize]).clamp(0, (STEP_TABLE.len() - 1) as i32);
        out.push(predictor as i16);
    }
    out
}

// VoiceChunker (5 x 40 ms <-> 200 ms MQTT chunk)

pub fn pack_voice_chunk(frames: &[VoicePacket]) -> Option<Vec<u8>> {
    if frames.is_empty() || frames.len() > MQTT_VOICE_FRAMES_PER_CHUNK {
        return None;
    }
    let first = &frames[0];
    let mut total = VOICE_CHUNK_HEADER_SIZE;
    for f in frames {
        if f.payload.is_empty() || f.payload.len() > u16::MAX as usize {
            return None;
        }
        total += 2 + f.payload.len();
    }
    let mut out = Vec::with_capacity(total);
    out.push(VOICE_CHUNK_MAGIC);
    out.push(frames.len() as u8);
    out.push(first.channel_id);
    out.push(first.sender_id);
    out.extend_from_slice(&first.sender_uuid_hash.to_be_bytes());
    out.extend_from_slice(&first.sequence_number.to_be_bytes());
    out.push(first.codec as u8);
    for f in frames {
        out.extend_from_slice(&(f.payload.len() as u16).to_be_bytes());
        out.extend_from_slice(&f.payload);
    }
    Some(out)
}

pub fn unpack_voice_chunk(buf: &[u8]) -> Vec<VoicePacket> {
    if buf.len() < VOICE_CHUNK_HEADER_SIZE || buf[0] != VOICE_CHUNK_MAGIC {
        return Vec::new();
    }
    let frame_count = buf[1] as usize;
    if frame_count == 0 || frame_count > MQTT_VOICE_FRAMES_PER_CHUNK {
        return Vec::new();
    }
    let channel_id = buf[2];
    let sender_id = buf[3];
    let Ok(uh_bytes) = buf[4..8].try_into() else {
        return Vec::new();
    };
    let sender_uuid_hash = i32::from_be_bytes(uh_bytes);
    if sender_uuid_hash == 0 {
        return Vec::new();
    }
    let base_seq = u16::from_be_bytes([buf[8], buf[9]]);
    let Some(codec) = VoiceCodec::from_code(buf[10]) else {
        return Vec::new();
    };

    let mut out = Vec::with_capacity(frame_count);
    let mut cursor = VOICE_CHUNK_HEADER_SIZE;
    for i in 0..frame_count {
        if cursor + 2 > buf.len() {
            return Vec::new();
        }
        let len = u16::from_be_bytes([buf[cursor], buf[cursor + 1]]) as usize;
        cursor += 2;
        if len == 0 || cursor + len > buf.len() {
            return Vec::new();
        }
        out.push(VoicePacket {
            channel_id,
            sender_id,
            sender_uuid_hash,
            sequence_number: base_seq.wrapping_add(i as u16),
            codec,
            payload: buf[cursor..cursor + len].to_vec(),
        });
        cursor += len;
    }
    if cursor != buf.len() {
        return Vec::new();
    }
    out
}

#[derive(Default)]
pub struct VoiceChunkAccumulator {
    pending: Vec<VoicePacket>,
}

impl VoiceChunkAccumulator {
    pub fn push(&mut self, frame: VoicePacket) -> Option<Vec<u8>> {
        if let Some(head) = self.pending.first()
            && (head.sender_uuid_hash != frame.sender_uuid_hash
                || head.channel_id != frame.channel_id
                || head.codec != frame.codec)
        {
            self.pending.clear();
        }
        self.pending.push(frame);
        if self.pending.len() >= MQTT_VOICE_FRAMES_PER_CHUNK {
            let chunk = pack_voice_chunk(&self.pending);
            self.pending.clear();
            return chunk;
        }
        None
    }

    pub fn flush(&mut self) -> Option<Vec<u8>> {
        if self.pending.is_empty() {
            return None;
        }
        let chunk = pack_voice_chunk(&self.pending);
        self.pending.clear();
        chunk
    }
}

// Generic numeric slots (0..255) and local-only aliases

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SlotKind {
    Channel,
    Sender,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SlotEntry {
    pub id: u8,
    pub alias: Option<String>,
}

impl SlotEntry {
    pub fn display_label(&self, kind: SlotKind) -> String {
        if kind == SlotKind::Channel && self.id == 0 {
            return "ALL".to_string();
        }
        if let Some(clean) = self.alias.as_deref().and_then(sanitize_alias) {
            clean
        } else {
            default_slot_label(kind, self.id)
        }
    }
}

pub fn sanitize_alias(raw: &str) -> Option<String> {
    let cleaned: String = raw
        .trim()
        .to_uppercase()
        .chars()
        .filter(|c| c.is_ascii_uppercase() || c.is_ascii_digit() || *c == '-')
        .take(6)
        .collect();
    if cleaned.is_empty() {
        None
    } else {
        Some(cleaned)
    }
}

pub fn default_slot_label(kind: SlotKind, id: u8) -> String {
    match kind {
        SlotKind::Channel => {
            if id == 0 {
                "ALL".to_string()
            } else {
                format!("CH{id}")
            }
        }
        SlotKind::Sender => format!("ID{id}"),
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SlotBook {
    pub channels: Vec<SlotEntry>,
    pub senders: Vec<SlotEntry>,
    pub active_channel_id: u8,
    pub active_sender_id: u8,
}

impl SlotBook {
    pub fn default_desktop() -> Self {
        Self {
            channels: vec![
                SlotEntry { id: 0, alias: None },
                SlotEntry { id: 1, alias: None },
                SlotEntry { id: 2, alias: None },
                SlotEntry { id: 3, alias: None },
            ],
            senders: vec![
                SlotEntry { id: 1, alias: None },
                SlotEntry { id: 2, alias: None },
                SlotEntry { id: 3, alias: None },
                SlotEntry { id: 4, alias: None },
            ],
            active_channel_id: 0,
            active_sender_id: 2, // ID2 default on Desktop
        }
    }

    pub fn resolve_label(&self, kind: SlotKind, wire_id: u8) -> String {
        if kind == SlotKind::Channel && wire_id == 0 {
            return "ALL".to_string();
        }
        let list = match kind {
            SlotKind::Channel => &self.channels,
            SlotKind::Sender => &self.senders,
        };
        list.iter()
            .find(|e| e.id == wire_id)
            .map(|e| e.display_label(kind))
            .unwrap_or_else(|| default_slot_label(kind, wire_id))
    }

    pub fn next_unused_id(entries: &[SlotEntry]) -> Option<u8> {
        let used: HashSet<u8> = entries.iter().map(|e| e.id).collect();
        (1..=99).find(|cand| !used.contains(cand))
    }

    pub fn can_delete(&self, kind: SlotKind, id: u8) -> bool {
        match kind {
            SlotKind::Channel => id != 0 && self.channels.iter().any(|e| e.id == id),
            SlotKind::Sender => self.senders.len() > 1 && self.senders.iter().any(|e| e.id == id),
        }
    }

    pub fn add_next(&mut self, kind: SlotKind, raw_alias: &str) -> Option<u8> {
        let list = match kind {
            SlotKind::Channel => &mut self.channels,
            SlotKind::Sender => &mut self.senders,
        };
        let next_id = Self::next_unused_id(list)?;
        let alias = sanitize_alias(raw_alias);
        list.push(SlotEntry { id: next_id, alias });
        match kind {
            SlotKind::Channel => self.active_channel_id = next_id,
            SlotKind::Sender => self.active_sender_id = next_id,
        }
        Some(next_id)
    }

    pub fn delete(&mut self, kind: SlotKind, id: u8) -> bool {
        if !self.can_delete(kind, id) {
            return false;
        }
        match kind {
            SlotKind::Channel => {
                self.channels.retain(|e| e.id != id);
                if self.active_channel_id == id {
                    self.active_channel_id = 0;
                }
            }
            SlotKind::Sender => {
                self.senders.retain(|e| e.id != id);
                if self.active_sender_id == id {
                    self.active_sender_id = self.senders[0].id;
                }
            }
        }
        true
    }

    pub fn cycle(&mut self, kind: SlotKind) {
        match kind {
            SlotKind::Channel => {
                if let Some(pos) = self.channels.iter().position(|e| e.id == self.active_channel_id) {
                    self.active_channel_id = self.channels[(pos + 1) % self.channels.len()].id;
                } else {
                    self.active_channel_id = 0;
                }
            }
            SlotKind::Sender => {
                if let Some(pos) = self.senders.iter().position(|e| e.id == self.active_sender_id) {
                    self.active_sender_id = self.senders[(pos + 1) % self.senders.len()].id;
                } else {
                    self.active_sender_id = self.senders[0].id;
                }
            }
        }
    }

    pub fn serialize_list(entries: &[SlotEntry], kind: SlotKind) -> String {
        entries
            .iter()
            .map(|e| {
                let alias = if kind == SlotKind::Channel && e.id == 0 {
                    None
                } else {
                    e.alias.as_deref().and_then(sanitize_alias)
                };
                match alias {
                    Some(a) => format!("{}={a}", e.id),
                    None => format!("{}", e.id),
                }
            })
            .collect::<Vec<_>>()
            .join(",")
    }

    pub fn deserialize_list(raw: Option<&str>, kind: SlotKind) -> Vec<SlotEntry> {
        let fallback = || match kind {
            SlotKind::Channel => Self::default_desktop().channels,
            SlotKind::Sender => Self::default_desktop().senders,
        };
        let Some(text) = raw else {
            return fallback();
        };
        let mut out = Vec::new();
        let mut seen = HashSet::new();
        if kind == SlotKind::Channel {
            seen.insert(0);
            out.push(SlotEntry { id: 0, alias: None });
        }
        for tok in text.split(',') {
            let trimmed = tok.trim();
            if trimmed.is_empty() {
                continue;
            }
            let (id_str, alias_raw) = match trimmed.split_once('=') {
                Some((a, b)) => (a.trim(), Some(b)),
                None => (trimmed, None),
            };
            let Ok(id) = id_str.parse::<u8>() else {
                continue;
            };
            if kind == SlotKind::Sender && id == 0 {
                continue;
            }
            if !seen.insert(id) {
                continue;
            }
            let alias = alias_raw.and_then(sanitize_alias);
            out.push(SlotEntry { id, alias });
        }
        if out.is_empty() { fallback() } else { out }
    }

    pub fn to_properties(&self) -> String {
        format!(
            "# RAD desktop presets\nchannels={}\nsenders={}\nactive_channel_id={}\nactive_sender_id={}\n",
            Self::serialize_list(&self.channels, SlotKind::Channel),
            Self::serialize_list(&self.senders, SlotKind::Sender),
            self.active_channel_id,
            self.active_sender_id
        )
    }

    pub fn from_properties(text: &str) -> Self {
        let mut map = HashMap::new();
        for line in text.lines() {
            let trimmed = line.trim();
            if trimmed.is_empty() || trimmed.starts_with('#') {
                continue;
            }
            if let Some((k, v)) = trimmed.split_once('=') {
                map.insert(k.trim(), v.trim());
            }
        }
        let channels = Self::deserialize_list(map.get("channels").copied(), SlotKind::Channel);
        let senders = Self::deserialize_list(map.get("senders").copied(), SlotKind::Sender);
        let ch = map
            .get("active_channel_id")
            .and_then(|s| s.parse::<u8>().ok())
            .filter(|id| channels.iter().any(|e| e.id == *id))
            .unwrap_or(0);
        let sid = map
            .get("active_sender_id")
            .and_then(|s| s.parse::<u8>().ok())
            .filter(|id| senders.iter().any(|e| e.id == *id))
            .unwrap_or_else(|| {
                senders
                    .iter()
                    .find(|e| e.id == 2)
                    .map(|e| e.id)
                    .unwrap_or(senders[0].id)
            });
        Self {
            channels,
            senders,
            active_channel_id: ch,
            active_sender_id: sid,
        }
    }
}

// MeshRouter: bounded LRU dedup, token-bucket limiter, one-way MQTT bridge

#[derive(Clone, Debug)]
struct TokenBucket {
    capacity: f64,
    refill_per_ms: f64,
    tokens: f64,
    last_ms: u64,
}

impl TokenBucket {
    fn new(capacity: f64, refill_per_ms: f64, now_ms: u64) -> Self {
        Self {
            capacity,
            refill_per_ms,
            tokens: capacity,
            last_ms: now_ms,
        }
    }

    fn try_consume(&mut self, now_ms: u64) -> bool {
        if now_ms > self.last_ms {
            let elapsed = (now_ms - self.last_ms) as f64;
            self.tokens = (self.tokens + elapsed * self.refill_per_ms).min(self.capacity);
            self.last_ms = now_ms;
        }
        if self.tokens >= 1.0 {
            self.tokens -= 1.0;
            true
        } else {
            false
        }
    }
}

struct SenderLimiter {
    ping: TokenBucket,
    signal: TokenBucket,
}

#[derive(Clone, Debug, Default)]
pub struct RouteDecision {
    pub deliver_local: bool,
    pub relay_targets: Vec<TransportId>,
    pub forwarded_packet: Option<ControlPacket>,
}

pub struct MeshRouter {
    local_uuid_hash: i32,
    psk: String,
    seen_order: VecDeque<(u64, u64)>,
    seen_set: HashSet<u64>,
    limiters: HashMap<i32, SenderLimiter>,
    pub dropped_self_echo: u64,
    pub dropped_duplicate: u64,
    pub dropped_rate_limit: u64,
    pub dropped_downgrade: u64,
    pub dropped_stale: u64,
}

impl MeshRouter {
    pub fn new(local_uuid_hash: i32, psk: String) -> Self {
        Self {
            local_uuid_hash,
            psk,
            seen_order: VecDeque::new(),
            seen_set: HashSet::new(),
            limiters: HashMap::new(),
            dropped_self_echo: 0,
            dropped_duplicate: 0,
            dropped_rate_limit: 0,
            dropped_downgrade: 0,
            dropped_stale: 0,
        }
    }

    pub fn mark_local_originated(&mut self, packet_id: u64, now_ms: u64) {
        self.prune_seen(now_ms);
        if self.seen_set.insert(packet_id) {
            self.seen_order.push_back((packet_id, now_ms));
            self.enforce_seen_cap();
        }
    }

    pub fn on_control_received(
        &mut self,
        packet: ControlPacket,
        source: TransportId,
        local_channel_id: u8,
        udp_enabled: bool,
        mqtt_enabled: bool,
        allow_relay: bool,
        now_ms: u64,
    ) -> RouteDecision {
        // 1. Self-echo suppression
        if packet.sender_uuid_hash == self.local_uuid_hash {
            self.dropped_self_echo += 1;
            return RouteDecision::default();
        }
        // 2. Anti-downgrade & replay window when PSK configured
        if !self.psk.trim().is_empty() {
            if packet.version != PROTOCOL_V2 {
                self.dropped_downgrade += 1;
                return RouteDecision::default();
            }
            let now_sec = (now_ms / 1000) as i64;
            if (now_sec - packet.timestamp_epoch_sec as i64).abs() > DEFAULT_TIMESTAMP_SKEW_SECS {
                self.dropped_stale += 1;
                return RouteDecision::default();
            }
        }
        // 3. Bounded dedup (30 s TTL + MAX_SEEN_PACKETS cap)
        self.prune_seen(now_ms);
        if !self.seen_set.insert(packet.packet_id) {
            self.dropped_duplicate += 1;
            return RouteDecision::default();
        }
        self.seen_order.push_back((packet.packet_id, now_ms));
        self.enforce_seen_cap();

        // 4. Per-sender token-bucket rate limit
        if !self.allow_rate(&packet, now_ms) {
            self.dropped_rate_limit += 1;
            return RouteDecision::default();
        }

        let deliver_local = should_accept_channel(packet.channel_id, local_channel_id);
        let mut relay_targets = Vec::new();
        let mut forwarded_packet = None;

        // 5. Cross-transport relay with one-way MQTT anti-storm bridge rule
        if allow_relay && packet.ttl > 0 {
            if udp_enabled {
                relay_targets.push(TransportId::Udp);
            }
            // Packet from MQTT bridges to UDP ONLY — never back to MQTT.
            if mqtt_enabled && source != TransportId::Mqtt {
                relay_targets.push(TransportId::Mqtt);
            }
            if !relay_targets.is_empty() {
                forwarded_packet = Some(packet.with_decremented_ttl());
            }
        }

        RouteDecision {
            deliver_local,
            relay_targets,
            forwarded_packet,
        }
    }

    pub fn seen_len(&self) -> usize {
        self.seen_set.len()
    }

    fn prune_seen(&mut self, now_ms: u64) {
        while let Some(&(pid, ts)) = self.seen_order.front() {
            if now_ms.saturating_sub(ts) > DEDUP_TTL_MS {
                self.seen_order.pop_front();
                self.seen_set.remove(&pid);
            } else {
                break;
            }
        }
    }

    fn enforce_seen_cap(&mut self) {
        while self.seen_order.len() > MAX_SEEN_PACKETS {
            if let Some((pid, _)) = self.seen_order.pop_front() {
                self.seen_set.remove(&pid);
            }
        }
    }

    fn allow_rate(&mut self, packet: &ControlPacket, now_ms: u64) -> bool {
        if self.limiters.len() > MAX_TRACKED_SENDERS {
            self.limiters.retain(|_, l| {
                now_ms.saturating_sub(l.ping.last_ms.max(l.signal.last_ms)) < 10 * 60 * 1000
            });
        }
        let limiter = self.limiters.entry(packet.sender_uuid_hash).or_insert_with(|| {
            SenderLimiter {
                ping: TokenBucket::new(
                    DEFAULT_PING_BURST as f64,
                    1.0 / (DEFAULT_PING_COOLDOWN_MS as f64),
                    now_ms,
                ),
                signal: TokenBucket::new(
                    DEFAULT_SIGNAL_MAX_PER_SEC as f64,
                    (DEFAULT_SIGNAL_MAX_PER_SEC as f64) / 1000.0,
                    now_ms,
                ),
            }
        });
        match packet.msg_type {
            ControlMessageType::Ping => limiter.ping.try_consume(now_ms),
            ControlMessageType::Ack | ControlMessageType::Stop => limiter.signal.try_consume(now_ms),
        }
    }
}
