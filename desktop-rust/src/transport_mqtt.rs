//! Optional TLS MQTT 5.0 relay via `rumqttc` (`use-rustls`, zero OpenSSL DLLs).
//! Remains cleanly disabled (`UNCFG`) when credentials are blank.

use crate::config::RadConfig;
use crate::protocol::{
    ControlPacket, VoiceChunkAccumulator, VoicePacket, decode_control, encode_control,
    unpack_voice_chunk,
};
use crate::transport_udp::epoch_secs;
use rumqttc::Transport;
use rumqttc::v5::mqttbytes::QoS;
use rumqttc::v5::mqttbytes::v5::{Packet, PublishProperties};
use rumqttc::v5::{AsyncClient, Event, MqttOptions};
use std::time::Duration;
use tokio::sync::mpsc;

pub enum MqttEvent {
    Connected(bool),
    Error(bool),
    Control(ControlPacket),
    Voice(VoicePacket),
}

pub enum MqttCmd {
    SendControl(ControlPacket),
    SendVoice(VoicePacket),
    FlushVoice(u8),
    Shutdown,
}

#[derive(Clone)]
pub struct MqttHandle {
    tx: mpsc::Sender<MqttCmd>,
}

impl MqttHandle {
    pub fn send_control(&self, pkt: ControlPacket) {
        let _ = self.tx.try_send(MqttCmd::SendControl(pkt));
    }

    pub fn send_voice(&self, pkt: VoicePacket) {
        let _ = self.tx.try_send(MqttCmd::SendVoice(pkt));
    }

    pub fn flush_voice(&self, channel_id: u8) {
        let _ = self.tx.try_send(MqttCmd::FlushVoice(channel_id));
    }

    pub fn shutdown(&self) {
        let _ = self.tx.try_send(MqttCmd::Shutdown);
    }
}

pub fn spawn_mqtt(
    runtime: &tokio::runtime::Handle,
    config: RadConfig,
    on_event: impl Fn(MqttEvent) + Send + Sync + 'static,
) -> MqttHandle {
    let (tx, mut rx) = mpsc::channel::<MqttCmd>(64);
    let prefix = config.mqtt_topic_prefix.clone();
    let psk = config.event_psk.clone();
    let client_id = format!("radd-{:08x}", config.local_uuid_hash as u32);

    let mut opts = MqttOptions::new(client_id, &config.mqtt_host, config.mqtt_port);
    opts.set_credentials(&config.mqtt_username, &config.mqtt_password);
    opts.set_keep_alive(Duration::from_secs(60));
    opts.set_clean_start(true);
    opts.set_session_expiry_interval(Some(0));
    opts.set_transport(Transport::tls_with_default_config());

    let (client, mut eventloop) = AsyncClient::new(opts, 32);
    let client_pub = client.clone();
    let prefix_pub = prefix.clone();
    let psk_pub = psk.clone();

    // Dedicated outgoing publish task so eventloop.poll() never blocks.
    runtime.spawn(async move {
        let mut accumulator = VoiceChunkAccumulator::default();
        while let Some(cmd) = rx.recv().await {
            match cmd {
                MqttCmd::SendControl(pkt) => {
                    let topic = format!("{prefix_pub}/v1/ctrl/{}", pkt.channel_id);
                    let payload = encode_control(&pkt, &psk_pub, epoch_secs() as u32);
                    let props = PublishProperties {
                        message_expiry_interval: Some(20),
                        ..Default::default()
                    };
                    let _ = client_pub
                        .publish_with_properties(topic, QoS::AtLeastOnce, false, payload, props)
                        .await;
                }
                MqttCmd::SendVoice(pkt) => {
                    let ch = pkt.channel_id;
                    if let Some(chunk) = accumulator.push(pkt) {
                        let topic = format!("{prefix_pub}/v1/voice/{ch}");
                        let props = PublishProperties {
                            message_expiry_interval: Some(3),
                            ..Default::default()
                        };
                        let _ = client_pub
                            .publish_with_properties(topic, QoS::AtMostOnce, false, chunk, props)
                            .await;
                    }
                }
                MqttCmd::FlushVoice(ch) => {
                    if let Some(tail) = accumulator.flush() {
                        let topic = format!("{prefix_pub}/v1/voice/{ch}");
                        let props = PublishProperties {
                            message_expiry_interval: Some(3),
                            ..Default::default()
                        };
                        let _ = client_pub
                            .publish_with_properties(topic, QoS::AtMostOnce, false, tail, props)
                            .await;
                    }
                }
                MqttCmd::Shutdown => {
                    let _ = client_pub.disconnect().await;
                    break;
                }
            }
        }
    });

    // Event loop task with capped reconnect backoff (2 s .. 30 s).
    let ctrl_filter = format!("{prefix}/v1/ctrl/+");
    let voice_filter = format!("{prefix}/v1/voice/+");
    runtime.spawn(async move {
        let mut backoff_secs = 2u64;
        loop {
            match eventloop.poll().await {
                Ok(Event::Incoming(Packet::ConnAck(_))) => {
                    backoff_secs = 2;
                    on_event(MqttEvent::Connected(true));
                    on_event(MqttEvent::Error(false));
                    let _ = client.subscribe(&ctrl_filter, QoS::AtLeastOnce).await;
                    let _ = client.subscribe(&voice_filter, QoS::AtMostOnce).await;
                }
                Ok(Event::Incoming(Packet::Publish(p))) => {
                    let topic = std::str::from_utf8(&p.topic).unwrap_or("");
                    if topic.contains("/v1/ctrl/") {
                        if let Some(pkt) = decode_control(
                            &p.payload,
                            &psk,
                            epoch_secs() as i64,
                            crate::protocol::DEFAULT_TIMESTAMP_SKEW_SECS,
                        ) {
                            on_event(MqttEvent::Control(pkt));
                        }
                    } else if topic.contains("/v1/voice/") {
                        for frame in unpack_voice_chunk(&p.payload) {
                            on_event(MqttEvent::Voice(frame));
                        }
                    }
                }
                Ok(_) => {}
                Err(_) => {
                    on_event(MqttEvent::Connected(false));
                    on_event(MqttEvent::Error(true));
                    tokio::time::sleep(Duration::from_secs(backoff_secs)).await;
                    backoff_secs = (backoff_secs * 2).min(30);
                }
            }
        }
    });

    MqttHandle { tx }
}
