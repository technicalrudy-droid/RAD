//! Integration tests verifying byte-for-byte parity with `../protocol-vectors/vectors.json`,
//! `MeshRouter` flooding/rate-limit/anti-storm rules, resampler sanity, key guard, and presets I/O.

#[path = "../src/audio.rs"]
mod audio;
#[path = "../src/config.rs"]
mod config;
#[path = "../src/glyphs.rs"]
mod glyphs;
#[path = "../src/protocol.rs"]
mod protocol;
#[path = "../src/transport_mqtt.rs"]
mod transport_mqtt;
#[path = "../src/transport_udp.rs"]
mod transport_udp;
#[path = "../src/ui.rs"]
mod ui;

use protocol::*;
use serde::Deserialize;
use std::fs;
use std::path::Path;

#[derive(Deserialize)]
struct Vectors {
    psk: String,
    now_epoch_sec: i64,
    max_clock_skew_sec: i64,
    v1: Vec<V1Vec>,
    v2: V2Vec,
    adpcm: Vec<AdpcmVec>,
    voice_chunk: ChunkVec,
    slot_sanitize: Vec<SanitizeVec>,
}

#[derive(Deserialize)]
struct V1Vec {
    #[serde(rename = "type")]
    msg_type: u8,
    ttl: u8,
    channel_id: u8,
    sender_id: u8,
    packet_id_hex: String,
    sender_uuid_hash: i32,
    hex: String,
}

#[derive(Deserialize)]
struct V2Vec {
    valid_ttl3: V2Valid,
    valid_relayed_ttl1: V2Relayed,
    tampered_channel_hex: String,
    expired_timestamp_hex: String,
}

#[derive(Deserialize)]
struct V2Valid {
    #[serde(rename = "type")]
    msg_type: u8,
    ttl: u8,
    channel_id: u8,
    sender_id: u8,
    packet_id_hex: String,
    sender_uuid_hash: i32,
    timestamp_epoch_sec: u32,
    hex: String,
}

#[derive(Deserialize)]
struct V2Relayed {
    ttl: u8,
    hex: String,
}

#[derive(Deserialize)]
struct AdpcmVec {
    pcm: Vec<i16>,
    encoded_hex: String,
    decoded: Vec<i16>,
}

#[derive(Deserialize)]
struct ChunkVec {
    channel_id: u8,
    sender_id: u8,
    sender_uuid_hash: i32,
    first_seq: u16,
    codec: u8,
    frame_hexes: Vec<String>,
    chunk_hex: String,
}

#[derive(Deserialize)]
struct SanitizeVec {
    raw: String,
    expected: Option<String>,
}

#[test]
fn matches_shared_golden_vectors_json() {
    let path = Path::new("../protocol-vectors/vectors.json");
    let v: Vectors = serde_json::from_str(&fs::read_to_string(path).unwrap()).unwrap();

    for c in &v.v1 {
        let pkt = ControlPacket {
            msg_type: ControlMessageType::from_code(c.msg_type).unwrap(),
            ttl: c.ttl,
            channel_id: c.channel_id,
            sender_id: c.sender_id,
            packet_id: u64::from_str_radix(&c.packet_id_hex, 16).unwrap(),
            sender_uuid_hash: c.sender_uuid_hash,
            version: PROTOCOL_V1,
            timestamp_epoch_sec: 0,
        };
        let encoded = encode_control(&pkt, "", 0);
        assert_eq!(hex::encode(&encoded), c.hex);
        assert_eq!(decode_control(&encoded, "", v.now_epoch_sec, v.max_clock_skew_sec), Some(pkt));
    }

    let p3 = ControlPacket {
        msg_type: ControlMessageType::from_code(v.v2.valid_ttl3.msg_type).unwrap(),
        ttl: v.v2.valid_ttl3.ttl,
        channel_id: v.v2.valid_ttl3.channel_id,
        sender_id: v.v2.valid_ttl3.sender_id,
        packet_id: u64::from_str_radix(&v.v2.valid_ttl3.packet_id_hex, 16).unwrap(),
        sender_uuid_hash: v.v2.valid_ttl3.sender_uuid_hash,
        version: PROTOCOL_V2,
        timestamp_epoch_sec: v.v2.valid_ttl3.timestamp_epoch_sec,
    };
    assert_eq!(hex::encode(encode_control(&p3, &v.psk, p3.timestamp_epoch_sec)), v.v2.valid_ttl3.hex);
    let r1 = hex::decode(&v.v2.valid_relayed_ttl1.hex).unwrap();
    let decoded_r1 = decode_control(&r1, &v.psk, v.now_epoch_sec, v.max_clock_skew_sec).unwrap();
    assert_eq!(decoded_r1.ttl, v.v2.valid_relayed_ttl1.ttl);
    assert!(decode_control(&hex::decode(&v.v2.tampered_channel_hex).unwrap(), &v.psk, v.now_epoch_sec, v.max_clock_skew_sec).is_none());
    assert!(decode_control(&hex::decode(&v.v2.expired_timestamp_hex).unwrap(), &v.psk, v.now_epoch_sec, v.max_clock_skew_sec).is_none());

    for a in &v.adpcm {
        let enc = adpcm_encode_frame(&a.pcm);
        assert_eq!(hex::encode(&enc), a.encoded_hex);
        assert_eq!(adpcm_decode_frame(&enc), a.decoded);
    }

    let frames: Vec<VoicePacket> = v
        .voice_chunk
        .frame_hexes
        .iter()
        .enumerate()
        .map(|(i, h)| VoicePacket {
            channel_id: v.voice_chunk.channel_id,
            sender_id: v.voice_chunk.sender_id,
            sender_uuid_hash: v.voice_chunk.sender_uuid_hash,
            sequence_number: v.voice_chunk.first_seq.wrapping_add(i as u16),
            codec: VoiceCodec::from_code(v.voice_chunk.codec).unwrap(),
            payload: hex::decode(h).unwrap(),
        })
        .collect();
    let packed = pack_voice_chunk(&frames).unwrap();
    assert_eq!(hex::encode(&packed), v.voice_chunk.chunk_hex);
    assert_eq!(unpack_voice_chunk(&packed).len(), 5);

    for s in &v.slot_sanitize {
        assert_eq!(sanitize_alias(&s.raw), s.expected);
    }
}

#[test]
fn mesh_router_bounded_cache_self_echo_rate_limit_and_mqtt_antistorm() {
    let mut r = MeshRouter::new(1001, String::new());
    // Self echo dropped
    let self_pkt = ControlPacket {
        msg_type: ControlMessageType::Ping,
        ttl: 3,
        channel_id: 0,
        sender_id: 2,
        packet_id: 1,
        sender_uuid_hash: 1001,
        version: PROTOCOL_V1,
        timestamp_epoch_sec: 0,
    };
    let d = r.on_control_received(self_pkt, TransportId::Udp, 0, true, true, true, 10_000);
    assert!(!d.deliver_local && r.dropped_self_echo == 1);

    // MQTT packet bridges to UDP only, NEVER back to MQTT
    let from_mqtt = ControlPacket {
        msg_type: ControlMessageType::Ping,
        ttl: 3,
        channel_id: 0,
        sender_id: 1,
        packet_id: 2,
        sender_uuid_hash: 2002,
        version: PROTOCOL_V1,
        timestamp_epoch_sec: 0,
    };
    let dm = r.on_control_received(from_mqtt, TransportId::Mqtt, 0, true, true, true, 10_000);
    assert!(dm.deliver_local);
    assert_eq!(dm.relay_targets, vec![TransportId::Udp]);

    // Bounded cache caps under flood
    for i in 10..800u64 {
        let p = ControlPacket {
            msg_type: ControlMessageType::Ack,
            ttl: 3,
            channel_id: 0,
            sender_id: (i % 200) as u8,
            packet_id: i,
            sender_uuid_hash: i as i32,
            version: PROTOCOL_V1,
            timestamp_epoch_sec: 0,
        };
        let _ = r.on_control_received(p, TransportId::Udp, 0, true, false, false, 10_000 + i);
    }
    assert!(r.seen_len() <= MAX_SEEN_PACKETS);
}

#[test]
fn resampler_48k_and_44k1_to_8k_are_finite_and_sized() {
    for rate in [48_000u32, 44_100u32] {
        let mut rs = audio::LinearResampler::new(rate, 8_000);
        let input: Vec<f32> = (0..rate).map(|i| (2.0 * std::f32::consts::PI * 440.0 * i as f32 / rate as f32).sin()).collect();
        let mut out = Vec::new();
        rs.process(&input, &mut out);
        assert!((out.len() as i32 - 8000).abs() <= 2);
        assert!(out.iter().all(|x| x.is_finite()));
    }
}

#[test]
fn key_guard_suppresses_hotkeys_in_modal_and_presets_persist_in_tempdir() {
    let mut kg = ui::KeyGuard::default();
    assert_eq!(kg.handle(ui::KeyName::Space, true, false, true), ui::KeyAction::None);
    assert_eq!(kg.handle(ui::KeyName::P, true, false, true), ui::KeyAction::None);
    assert_eq!(kg.handle(ui::KeyName::M, true, false, true), ui::KeyAction::None);
    assert_eq!(kg.handle(ui::KeyName::Escape, true, false, true), ui::KeyAction::CloseModal);

    let tmp = tempfile::tempdir().unwrap();
    let store = config::PresetsStore::new(tmp.path().join("presets.properties"));
    let mut book = store.load();
    assert_eq!(book.active_sender_id, 2);
    book.add_next(SlotKind::Channel, "LAB");
    store.save(&book).unwrap();
    let reloaded = store.load();
    assert_eq!(reloaded.active_channel_id, 4);
    assert_eq!(reloaded.resolve_label(SlotKind::Channel, 4), "LAB");
}
