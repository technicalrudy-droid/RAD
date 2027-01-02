//! `eframe 0.38.1` / `egui` pixel-art monochrome + primary accent UI for **RAD**.
//! Near-zero idle CPU: never calls `request_repaint()` unconditionally.

use crate::audio::AudioEngine;
use crate::config::{PresetsStore, RadConfig, default_presets_path};
use crate::protocol::{
    ControlMessageType, ControlPacket, DEFAULT_TTL, MeshRouter, PING_BURST_COUNT,
    PING_BURST_INTERVAL_MS, PROTOCOL_V1, PROTOCOL_V2, SlotBook, SlotKind,
    TransportId, VoicePacket, next_packet_id, sanitize_alias,
};
use crate::transport_mqtt::{MqttEvent, MqttHandle, spawn_mqtt};
use crate::transport_udp::{UdpEvent, UdpTransport, epoch_ms, epoch_secs};
use eframe::egui::{
    self, Align, Align2, Color32, ColorImage, CornerRadius, FontData, FontDefinitions, FontFamily,
    FontId, Key, Layout, Pos2, Rect, Sense, Stroke, StrokeKind, TextureHandle, TextureOptions,
    Vec2, ViewportCommand,
};
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::Arc;
use std::time::{Duration, Instant};

// Palette (Nothing monochrome + primary state accents)
const BG_VOID: Color32 = Color32::from_rgb(0x0D, 0x0D, 0x0D);
const SURFACE_IDLE: Color32 = Color32::from_rgb(0x16, 0x16, 0x16);
const SURFACE_MUTED: Color32 = Color32::from_rgb(0x10, 0x10, 0x10);
const SURFACE_PRESSED: Color32 = Color32::from_rgb(0x22, 0x22, 0x25);
const BORDER_IDLE: Color32 = Color32::from_rgb(0x32, 0x32, 0x34);
const BORDER_MUTED: Color32 = Color32::from_rgb(0x22, 0x22, 0x26);
const TEXT_PRIMARY: Color32 = Color32::from_rgb(0xF5, 0xF5, 0xF5);
const TEXT_WHITE: Color32 = Color32::WHITE;
const TEXT_DARK: Color32 = Color32::from_rgb(0x0D, 0x0D, 0x0D);
const TEXT_DARK_SUB: Color32 = Color32::from_rgb(0x45, 0x45, 0x49);
const TEXT_MUTED: Color32 = Color32::from_rgb(0x9E, 0x9E, 0xA4);
const PRIMARY_RED: Color32 = Color32::from_rgb(0xD7, 0x19, 0x21);
const PRIMARY_YELLOW: Color32 = Color32::from_rgb(0xF5, 0xC4, 0x00);
const PRIMARY_BLUE: Color32 = Color32::from_rgb(0x00, 0x57, 0xFF);
const LINK_AUTO_COLOR: Color32 = Color32::from_rgb(0x7E, 0xD9, 0x57);
const LINK_WIFI_COLOR: Color32 = Color32::from_rgb(0xFF, 0x75, 0x1F);

// Embedded assets
const FONT_REGULAR: &[u8] = include_bytes!("../assets/fonts/inter_regular.ttf");
const FONT_SEMIBOLD: &[u8] = include_bytes!("../assets/fonts/inter_semibold.ttf");
const FONT_BOLD: &[u8] = include_bytes!("../assets/fonts/inter_bold.ttf");
const FONT_EXTRABOLD: &[u8] = include_bytes!("../assets/fonts/inter_extrabold.ttf");
const ICON_ACK_SENT: &[u8] = include_bytes!("../assets/icons/ack_sent.png");
const ICON_ADD: &[u8] = include_bytes!("../assets/icons/add.png");
const ICON_ARMED: &[u8] = include_bytes!("../assets/icons/armed.png");
const ICON_AUTO_PO: &[u8] = include_bytes!("../assets/icons/auto_po.png");
const ICON_EDIT: &[u8] = include_bytes!("../assets/icons/editicon.png");
const ICON_MIC_IDLE: &[u8] = include_bytes!("../assets/icons/mic_idle.png");
const ICON_PING: &[u8] = include_bytes!("../assets/icons/ping.png");
const ICON_PING_SENDING: &[u8] = include_bytes!("../assets/icons/ping_sending.png");
const ICON_RECEIVING: &[u8] = include_bytes!("../assets/icons/receiving.png");
const ICON_RECORDING: &[u8] = include_bytes!("../assets/icons/recording_sending.png");
const ICON_REMOVE: &[u8] = include_bytes!("../assets/icons/remove.png");
const ICON_STOP: &[u8] = include_bytes!("../assets/icons/stop.png");
const ICON_WARNING: &[u8] = include_bytes!("../assets/icons/warning.png");
const ICON_WIFI_PO: &[u8] = include_bytes!("../assets/icons/wifi_po.png");

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DesktopLinkMode {
    Auto,
    Wifi,
    Net,
}

impl DesktopLinkMode {
    pub fn label(self) -> &'static str {
        match self {
            Self::Auto => "AUTO",
            Self::Wifi => "WIFI",
            Self::Net => "NET",
        }
    }

    pub fn next(self) -> Self {
        match self {
            Self::Auto => Self::Wifi,
            Self::Wifi => Self::Auto,
            Self::Net => Self::Auto,
        }
    }

    pub fn uses_udp(self) -> bool {
        matches!(self, Self::Auto | Self::Wifi)
    }

    pub fn uses_mqtt(self) -> bool {
        matches!(self, Self::Auto | Self::Net)
    }
}

/// Pure keyboard routing state for testing modal hotkey suppression & Space repeat filtering.
#[derive(Default)]
pub struct KeyGuard {
    space_held: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum KeyAction {
    None,
    CloseModal,
    PttDown,
    PttUp,
    Ping,
    StopAck,
    ToggleArm,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum KeyName {
    Space,
    P,
    Escape,
    M,
}

impl KeyGuard {
    pub fn handle(&mut self, key: KeyName, pressed: bool, is_repeat: bool, modal_open: bool) -> KeyAction {
        if modal_open {
            if pressed && !is_repeat && key == KeyName::Escape {
                return KeyAction::CloseModal;
            }
            return KeyAction::None;
        }
        match key {
            KeyName::Space => {
                if pressed {
                    if !self.space_held && !is_repeat {
                        self.space_held = true;
                        KeyAction::PttDown
                    } else {
                        KeyAction::None
                    }
                } else if self.space_held {
                    self.space_held = false;
                    KeyAction::PttUp
                } else {
                    KeyAction::None
                }
            }
            KeyName::P if pressed && !is_repeat => KeyAction::Ping,
            KeyName::Escape if pressed && !is_repeat => KeyAction::StopAck,
            KeyName::M if pressed && !is_repeat => KeyAction::ToggleArm,
            _ => KeyAction::None,
        }
    }

    pub fn release_held_ptt(&mut self) -> bool {
        if self.space_held {
            self.space_held = false;
            true
        } else {
            false
        }
    }
}

enum AppEvent {
    UdpControl(ControlPacket),
    UdpVoice(VoicePacket),
    UdpPeers(usize),
    MqttConnected(bool),
    MqttError(bool),
    MqttControl(ControlPacket),
    MqttVoice(VoicePacket),
}

struct Icons {
    ack_sent: TextureHandle,
    add: TextureHandle,
    armed: TextureHandle,
    auto_po: TextureHandle,
    editicon: TextureHandle,
    mic_idle: TextureHandle,
    ping: TextureHandle,
    ping_sending: TextureHandle,
    receiving: TextureHandle,
    recording: TextureHandle,
    remove: TextureHandle,
    stop: TextureHandle,
    warning: TextureHandle,
    wifi_po: TextureHandle,
}

impl Icons {
    fn load(ctx: &egui::Context) -> Self {
        let mk = |name: &str, bytes: &[u8], opts: TextureOptions| -> TextureHandle {
            let img = image::load_from_memory(bytes)
                .expect("embedded PNG must decode")
                .to_rgba8();
            let size = [img.width() as usize, img.height() as usize];
            let color_img = ColorImage::from_rgba_unmultiplied(size, &img);
            ctx.load_texture(name, color_img, opts)
        };
        Self {
            ack_sent: mk("ack_sent", ICON_ACK_SENT, TextureOptions::NEAREST),
            add: mk("add", ICON_ADD, TextureOptions::LINEAR),
            armed: mk("armed", ICON_ARMED, TextureOptions::NEAREST),
            auto_po: mk("auto_po", ICON_AUTO_PO, TextureOptions::NEAREST),
            editicon: mk("editicon", ICON_EDIT, TextureOptions::LINEAR),
            mic_idle: mk("mic_idle", ICON_MIC_IDLE, TextureOptions::NEAREST),
            ping: mk("ping", ICON_PING, TextureOptions::NEAREST),
            ping_sending: mk("ping_sending", ICON_PING_SENDING, TextureOptions::NEAREST),
            receiving: mk("receiving", ICON_RECEIVING, TextureOptions::NEAREST),
            recording: mk("recording", ICON_RECORDING, TextureOptions::NEAREST),
            remove: mk("remove", ICON_REMOVE, TextureOptions::LINEAR),
            stop: mk("stop", ICON_STOP, TextureOptions::NEAREST),
            warning: mk("warning", ICON_WARNING, TextureOptions::NEAREST),
            wifi_po: mk("wifi_po", ICON_WIFI_PO, TextureOptions::NEAREST),
        }
    }
}

pub struct RadApp {
    config: RadConfig,
    presets_store: PresetsStore,
    book: SlotBook,
    link_mode: DesktopLinkMode,
    is_armed: bool,
    peer_count: usize,
    mqtt_connected: bool,
    mqtt_error: bool,
    router: MeshRouter,
    udp: Option<Arc<UdpTransport>>,
    mqtt: Option<MqttHandle>,
    runtime: tokio::runtime::Runtime,
    audio: AudioEngine,
    tx_events: Sender<AppEvent>,
    rx_events: Receiver<AppEvent>,
    icons: Icons,
    active_overlay: Option<SlotKind>,
    alias_input: String,
    key_guard: KeyGuard,
    tx_live: bool,
    rx_sender: Option<(u8, u8, bool, Instant)>,
    alarm_state: Option<(u8, u8, u8, bool, i32)>,
    alarm_strobe_on: bool,
    last_strobe_flip: Instant,
    ping_flash_until: Option<Instant>,
    ack_flash_until: Option<(Option<u8>, Instant)>,
    stop_flash_until: Option<Instant>,
}

impl RadApp {
    pub fn new(cc: &eframe::CreationContext<'_>) -> Self {
        install_fonts(&cc.egui_ctx);
        let config = RadConfig::load();
        let presets_store = PresetsStore::new(default_presets_path());
        let book = presets_store.load();
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .expect("tokio runtime");
        let (tx_events, rx_events) = mpsc::channel();
        let router = MeshRouter::new(config.local_uuid_hash, config.event_psk.clone());
        let icons = Icons::load(&cc.egui_ctx);
        let audio = AudioEngine::new();

        let mut app = Self {
            config,
            presets_store,
            book,
            link_mode: DesktopLinkMode::Auto,
            is_armed: true,
            peer_count: 0,
            mqtt_connected: false,
            mqtt_error: false,
            router,
            udp: None,
            mqtt: None,
            runtime,
            audio,
            tx_events,
            rx_events,
            icons,
            active_overlay: None,
            alias_input: String::new(),
            key_guard: KeyGuard::default(),
            tx_live: false,
            rx_sender: None,
            alarm_state: None,
            alarm_strobe_on: false,
            last_strobe_flip: Instant::now(),
            ping_flash_until: None,
            ack_flash_until: None,
            stop_flash_until: None,
        };
        app.reconcile_transports(&cc.egui_ctx);
        app
    }

    fn reconcile_transports(&mut self, ctx: &egui::Context) {
        let want_udp = self.is_armed && self.link_mode.uses_udp();
        let want_mqtt = self.is_armed && self.link_mode.uses_mqtt() && self.config.is_mqtt_configured();

        if want_udp && self.udp.is_none() {
            let tx = self.tx_events.clone();
            let c = ctx.clone();
            let transport = UdpTransport::start(
                self.config.local_uuid_hash,
                self.config.event_psk.clone(),
                move |ev| {
                    match ev {
                        UdpEvent::Control(p) => { let _ = tx.send(AppEvent::UdpControl(p)); }
                        UdpEvent::Voice(p) => { let _ = tx.send(AppEvent::UdpVoice(p)); }
                        UdpEvent::PeerCount(n) => { let _ = tx.send(AppEvent::UdpPeers(n)); }
                    }
                    c.request_repaint();
                },
            );
            self.udp = Some(Arc::new(transport));
        } else if !want_udp && self.udp.is_some() {
            self.udp = None;
            self.peer_count = 0;
        }

        if want_mqtt && self.mqtt.is_none() {
            let tx = self.tx_events.clone();
            let c = ctx.clone();
            let handle = spawn_mqtt(self.runtime.handle(), self.config.clone(), move |ev| {
                match ev {
                    MqttEvent::Connected(b) => { let _ = tx.send(AppEvent::MqttConnected(b)); }
                    MqttEvent::Error(b) => { let _ = tx.send(AppEvent::MqttError(b)); }
                    MqttEvent::Control(p) => { let _ = tx.send(AppEvent::MqttControl(p)); }
                    MqttEvent::Voice(p) => { let _ = tx.send(AppEvent::MqttVoice(p)); }
                }
                c.request_repaint();
            });
            self.mqtt = Some(handle);
        } else if !want_mqtt && let Some(h) = self.mqtt.take() {
            h.shutdown();
            self.mqtt_connected = false;
            self.mqtt_error = false;
        }
    }

    fn drain_events(&mut self, ctx: &egui::Context) {
        while let Ok(ev) = self.rx_events.try_recv() {
            match ev {
                AppEvent::UdpPeers(n) => self.peer_count = n,
                AppEvent::MqttConnected(b) => self.mqtt_connected = b,
                AppEvent::MqttError(b) => self.mqtt_error = b,
                AppEvent::UdpControl(pkt) => self.on_control(pkt, TransportId::Udp, ctx),
                AppEvent::MqttControl(pkt) => self.on_control(pkt, TransportId::Mqtt, ctx),
                AppEvent::UdpVoice(pkt) => self.on_voice(pkt, TransportId::Udp),
                AppEvent::MqttVoice(pkt) => self.on_voice(pkt, TransportId::Mqtt),
            }
        }
    }

    fn on_control(&mut self, pkt: ControlPacket, source: TransportId, ctx: &egui::Context) {
        if !self.is_armed {
            return;
        }
        let decision = self.router.on_control_received(
            pkt.clone(),
            source,
            self.book.active_channel_id,
            self.link_mode.uses_udp(),
            self.link_mode.uses_mqtt() && self.config.is_mqtt_configured(),
            self.link_mode == DesktopLinkMode::Auto,
            epoch_ms(),
        );
        if decision.deliver_local {
            match pkt.msg_type {
                ControlMessageType::Ping => {
                    self.alarm_state = Some((
                        pkt.sender_id,
                        pkt.channel_id,
                        pkt.hop_count(),
                        source == TransportId::Mqtt,
                        pkt.sender_uuid_hash,
                    ));
                    self.alarm_strobe_on = true;
                    self.last_strobe_flip = Instant::now();
                    self.audio.start_alarm();
                    ctx.send_viewport_cmd(ViewportCommand::RequestUserAttention(
                        egui::UserAttentionType::Critical,
                    ));
                }
                ControlMessageType::Ack => {
                    self.ack_flash_until = Some((Some(pkt.sender_id), Instant::now() + Duration::from_millis(1400)));
                    self.audio.play_ack_chirp();
                }
                ControlMessageType::Stop => {
                    let match_sender = self
                        .alarm_state
                        .map(|(_, _, _, _, h)| h == pkt.sender_uuid_hash)
                        .unwrap_or(true);
                    if match_sender {
                        self.alarm_state = None;
                        self.audio.stop_alarm();
                    }
                }
            }
        }
        if let Some(fwd) = decision.forwarded_packet {
            for target in decision.relay_targets {
                match target {
                    TransportId::Udp => {
                        if let Some(udp) = &self.udp {
                            udp.send_control(&fwd);
                        }
                    }
                    TransportId::Mqtt => {
                        if let Some(mqtt) = &self.mqtt {
                            mqtt.send_control(fwd.clone());
                        }
                    }
                }
            }
        }
    }

    fn on_voice(&mut self, pkt: VoicePacket, source: TransportId) {
        if !self.is_armed || self.tx_live || pkt.sender_uuid_hash == self.config.local_uuid_hash {
            return;
        }
        if !crate::protocol::should_accept_channel(pkt.channel_id, self.book.active_channel_id) {
            return;
        }
        self.rx_sender = Some((pkt.sender_id, pkt.channel_id, source == TransportId::Mqtt, Instant::now()));
        self.audio.push_incoming_voice(&pkt);
    }

    fn send_ping(&mut self) {
        let use_v2 = !self.config.event_psk.trim().is_empty();
        let pkt = ControlPacket {
            msg_type: ControlMessageType::Ping,
            ttl: DEFAULT_TTL,
            channel_id: self.book.active_channel_id,
            sender_id: self.book.active_sender_id,
            packet_id: next_packet_id(),
            sender_uuid_hash: self.config.local_uuid_hash,
            version: if use_v2 { PROTOCOL_V2 } else { PROTOCOL_V1 },
            timestamp_epoch_sec: if use_v2 { epoch_secs() as u32 } else { 0 },
        };
        self.router.mark_local_originated(pkt.packet_id, epoch_ms());
        self.ping_flash_until = Some(Instant::now() + Duration::from_millis(500));

        if let Some(mqtt) = &self.mqtt {
            mqtt.send_control(pkt.clone());
        }
        if let Some(udp) = self.udp.clone() {
            self.runtime.spawn(async move {
                for i in 0..PING_BURST_COUNT {
                    udp.send_control(&pkt);
                    if i + 1 < PING_BURST_COUNT {
                        tokio::time::sleep(Duration::from_millis(PING_BURST_INTERVAL_MS)).await;
                    }
                }
            });
        }
    }

    fn stop_and_ack(&mut self) {
        let was_ringing = self.alarm_state.is_some();
        self.alarm_state = None;
        self.audio.stop_alarm();
        self.stop_flash_until = Some(Instant::now() + Duration::from_millis(450));

        let use_v2 = !self.config.event_psk.trim().is_empty();
        let now_sec = if use_v2 { epoch_secs() as u32 } else { 0 };
        let ack = ControlPacket {
            msg_type: ControlMessageType::Ack,
            ttl: DEFAULT_TTL,
            channel_id: self.book.active_channel_id,
            sender_id: self.book.active_sender_id,
            packet_id: next_packet_id(),
            sender_uuid_hash: self.config.local_uuid_hash,
            version: if use_v2 { PROTOCOL_V2 } else { PROTOCOL_V1 },
            timestamp_epoch_sec: now_sec,
        };
        self.router.mark_local_originated(ack.packet_id, epoch_ms());
        if let Some(udp) = &self.udp {
            udp.send_control(&ack);
        }
        if let Some(mqtt) = &self.mqtt {
            mqtt.send_control(ack.clone());
        }
        if !was_ringing {
            let mut stop = ack;
            stop.msg_type = ControlMessageType::Stop;
            stop.packet_id = next_packet_id();
            self.router.mark_local_originated(stop.packet_id, epoch_ms());
            if let Some(udp) = &self.udp {
                udp.send_control(&stop);
            }
            if let Some(mqtt) = &self.mqtt {
                mqtt.send_control(stop);
            }
        }
        self.audio.play_ack_chirp();
    }

    fn start_ptt(&mut self) {
        if !self.is_armed || self.tx_live {
            return;
        }
        let udp_opt = self.udp.clone();
        let mqtt_opt = self.mqtt.clone();
        let ok = self.audio.start_tx(
            self.book.active_channel_id,
            self.book.active_sender_id,
            self.config.local_uuid_hash,
            move |pkt| {
                if let Some(udp) = &udp_opt {
                    udp.send_voice(&pkt);
                }
                if let Some(mqtt) = &mqtt_opt {
                    mqtt.send_voice(pkt);
                }
            },
        );
        self.tx_live = ok;
    }

    fn stop_ptt(&mut self) {
        if !self.tx_live {
            return;
        }
        self.tx_live = false;
        self.audio.stop_tx();
        if let Some(mqtt) = &self.mqtt {
            mqtt.flush_voice(self.book.active_channel_id);
        }
    }

    fn toggle_arm(&mut self, ctx: &egui::Context) {
        self.is_armed = !self.is_armed;
        if self.is_armed {
            self.audio.refresh_mic();
        } else {
            self.stop_ptt();
            self.alarm_state = None;
            self.rx_sender = None;
            self.audio.stop_all();
        }
        self.reconcile_transports(ctx);
    }

    fn handle_keyboard(&mut self, ctx: &egui::Context) {
        let modal_open = self.active_overlay.is_some();
        let events = ctx.input(|i| i.events.clone());
        for ev in events {
            if let egui::Event::Key {
                key,
                pressed,
                repeat,
                ..
            } = ev
            {
                let name = match key {
                    Key::Space => KeyName::Space,
                    Key::P => KeyName::P,
                    Key::Escape => KeyName::Escape,
                    Key::M => KeyName::M,
                    _ => continue,
                };
                match self.key_guard.handle(name, pressed, repeat, modal_open) {
                    KeyAction::CloseModal => self.active_overlay = None,
                    KeyAction::PttDown => self.start_ptt(),
                    KeyAction::PttUp => self.stop_ptt(),
                    KeyAction::Ping => self.send_ping(),
                    KeyAction::StopAck => self.stop_and_ack(),
                    KeyAction::ToggleArm => self.toggle_arm(ctx),
                    KeyAction::None => {}
                }
            }
        }
    }
}

impl Drop for RadApp {
    fn drop(&mut self) {
        self.audio.stop_all();
        if let Some(m) = self.mqtt.take() {
            m.shutdown();
        }
        self.udp = None;
    }
}

impl eframe::App for RadApp {
    fn ui(&mut self, ui: &mut egui::Ui, _frame: &mut eframe::Frame) {
        let ctx = ui.ctx().clone();
        self.drain_events(&ctx);
        self.handle_keyboard(&ctx);

        // Bounded timers only when active (near-zero idle CPU!)
        let now = Instant::now();
        if self.audio.tick() {
            self.alarm_state = None;
        }
        if let Some((_, _, _, ts)) = self.rx_sender
            && now.duration_since(ts) > Duration::from_millis(650)
        {
            self.rx_sender = None;
        }
        if self.ping_flash_until.is_some_and(|t| now >= t) {
            self.ping_flash_until = None;
        }
        if self.ack_flash_until.as_ref().is_some_and(|(_, t)| now >= *t) {
            self.ack_flash_until = None;
        }
        if self.stop_flash_until.is_some_and(|t| now >= t) {
            self.stop_flash_until = None;
        }
        if self.alarm_state.is_some() {
            if now.duration_since(self.last_strobe_flip) >= Duration::from_millis(220) {
                self.alarm_strobe_on = !self.alarm_strobe_on;
                self.last_strobe_flip = now;
            }
            ctx.request_repaint_after(Duration::from_millis(220));
        } else if self.tx_live || self.rx_sender.is_some() {
            ctx.request_repaint_after(Duration::from_millis(110));
        } else if let Some(t) = self.ping_flash_until
            .into_iter()
            .chain(self.ack_flash_until.as_ref().map(|(_, t)| *t))
            .chain(self.stop_flash_until)
            .min()
        {
            ctx.request_repaint_after(t.saturating_duration_since(now).max(Duration::from_millis(16)));
        }

        if let Some(kind) = self.active_overlay {
            self.render_slot_page(ui, kind);
            return;
        }

        let muted_idle = !self.is_armed && self.alarm_state.is_none();
        let ch_label = self.book.resolve_label(SlotKind::Channel, self.book.active_channel_id);
        let id_label = self.book.resolve_label(SlotKind::Sender, self.book.active_sender_id);

        egui::CentralPanel::default()
            .frame(egui::Frame::NONE.fill(BG_VOID).inner_margin(0.0))
            .show(ui, |ui| {
                let avail = ui.available_size();
                let gap = 0.0;
                let total_h = avail.y.max(200.0);
                let top_h = total_h * 0.15;
                let ptt_h = total_h * 0.44;
                let ping_h = total_h * 0.20;
                let bot_h = total_h - top_h - ptt_h - ping_h;

                ui.spacing_mut().item_spacing = Vec2::ZERO;

                // 1. TOP ROW: CH | ID | LINK
                ui.horizontal(|ui| {
                    let top_w = avail.x.max(150.0);
                    let w_ch = top_w * 0.31;
                    let w_id = top_w * 0.31;
                    let w_link = top_w - w_ch - w_id;
                    let bg = if muted_idle { SURFACE_MUTED } else { SURFACE_IDLE };
                    let brd = if muted_idle { BORDER_MUTED } else { BORDER_IDLE };
                    let fg = if muted_idle { TEXT_MUTED } else { TEXT_PRIMARY };

                    let (tap_ch, edit_ch) = slot_button(ui, Vec2::new(w_ch, top_h), "CH", &ch_label, &self.icons.editicon, bg, brd, fg);
                    if edit_ch {
                        self.alias_input.clear();
                        self.active_overlay = Some(SlotKind::Channel);
                    } else if tap_ch {
                        self.book.cycle(SlotKind::Channel);
                        let _ = self.presets_store.save(&self.book);
                    }

                    let (tap_id, edit_id) = slot_button(ui, Vec2::new(w_id, top_h), "ID", &id_label, &self.icons.editicon, bg, brd, fg);
                    if edit_id {
                        self.alias_input.clear();
                        self.active_overlay = Some(SlotKind::Sender);
                    } else if tap_id {
                        self.book.cycle(SlotKind::Sender);
                        let _ = self.presets_store.save(&self.book);
                    }

                    let link_brd = if muted_idle {
                        BORDER_MUTED
                    } else {
                        match self.link_mode {
                            DesktopLinkMode::Auto => LINK_AUTO_COLOR,
                            DesktopLinkMode::Wifi => LINK_WIFI_COLOR,
                            DesktopLinkMode::Net => PRIMARY_BLUE,
                        }
                    };
                    let (link_rect, link_resp) = ui.allocate_exact_size(Vec2::new(w_link, top_h), Sense::click());
                    draw_hw_box(ui, link_rect, bg, link_brd, 8.0, link_resp.is_pointer_button_down_on());
                    let link_tex = match self.link_mode {
                        DesktopLinkMode::Wifi => &self.icons.wifi_po,
                        _ => &self.icons.auto_po,
                    };
                    let link_tint = if muted_idle {
                        TEXT_MUTED
                    } else if self.link_mode == DesktopLinkMode::Net {
                        PRIMARY_BLUE
                    } else {
                        Color32::WHITE
                    };
                    draw_tex_centered(ui, link_tex, Pos2::new(link_rect.center().x, link_rect.center().y - 10.0), 26.0, link_tint);
                    let link_txt = if self.mqtt_connected {
                        format!("{} · P{} · MQ", self.link_mode.label(), self.peer_count)
                    } else {
                        format!("{} · P{}", self.link_mode.label(), self.peer_count)
                    };
                    if self.mqtt_connected {
                        ui.painter().rect_filled(
                            Rect::from_min_size(Pos2::new(link_rect.max.x - 12.0, link_rect.min.y + 6.0), Vec2::splat(6.0)),
                            0.0,
                            PRIMARY_BLUE,
                        );
                    }
                    ui.painter().text(
                        Pos2::new(link_rect.center().x, link_rect.center().y + 18.0),
                        Align2::CENTER_CENTER,
                        link_txt,
                        FontId::new(10.5, FontFamily::Name("bold".into())),
                        fg,
                    );
                    if link_resp.clicked() {
                        self.link_mode = self.link_mode.next();
                        self.reconcile_transports(&ctx);
                    }
                });

                // 2. CENTER: HOLD TO TALK
                let rx_active = self.rx_sender.is_some() && !self.tx_live;
                let no_mic = !self.audio.has_mic;
                let ptt_bg = if self.tx_live {
                    PRIMARY_RED
                } else if rx_active {
                    PRIMARY_YELLOW
                } else if muted_idle {
                    SURFACE_MUTED
                } else {
                    SURFACE_IDLE
                };
                let ptt_brd = if self.tx_live || rx_active {
                    TEXT_WHITE
                } else if no_mic {
                    PRIMARY_YELLOW
                } else if muted_idle {
                    BORDER_MUTED
                } else {
                    BORDER_IDLE
                };
                let (ptt_rect, ptt_resp) = ui.allocate_exact_size(Vec2::new(avail.x, ptt_h), Sense::click_and_drag());
                let ptt_down = ptt_resp.is_pointer_button_down_on();
                draw_hw_box(ui, ptt_rect, ptt_bg, ptt_brd, 12.0, ptt_down);
                if self.active_overlay.is_none() && self.is_armed && !no_mic {
                    if ptt_resp.drag_started() || (ptt_down && !self.key_guard.is_held_ptt() && !self.tx_live) {
                        self.start_ptt();
                    } else if !ptt_down && !self.key_guard.is_held_ptt() && self.tx_live {
                        self.stop_ptt();
                    }
                }
                let (ptt_tex, ptt_main, ptt_sub, ptt_fg, ptt_sub_fg, ptt_icon_h) = if self.tx_live {
                    (&self.icons.recording, "TX LIVE".to_string(), format!("{ch_label} · RELEASE"), TEXT_WHITE, TEXT_WHITE, 100.0)
                } else if let Some((sid, cid, from_net, _)) = self.rx_sender {
                    let s_lbl = self.book.resolve_label(SlotKind::Sender, sid);
                    let c_lbl = self.book.resolve_label(SlotKind::Channel, cid);
                    let sub = if from_net { format!("[NET] · {c_lbl}") } else { c_lbl };
                    (&self.icons.receiving, format!("RX: {s_lbl}"), sub, TEXT_DARK, TEXT_DARK_SUB, 100.0)
                } else if no_mic {
                    (&self.icons.warning, "NO MIC".to_string(), "PING ONLY · NO CAPTURE".to_string(), PRIMARY_YELLOW, TEXT_MUTED, 72.0)
                } else {
                    (&self.icons.mic_idle, "HOLD TO TALK".to_string(), format!("{ch_label} · ADPCM 8K"), if muted_idle { TEXT_MUTED } else { TEXT_PRIMARY }, TEXT_MUTED, 110.0)
                };
                draw_tex_centered(
                    ui,
                    ptt_tex,
                    Pos2::new(ptt_rect.center().x, ptt_rect.center().y - 26.0),
                    ptt_icon_h,
                    if muted_idle && !no_mic && !self.tx_live && !rx_active {
                        Color32::from_rgba_unmultiplied(255, 255, 255, 110)
                    } else {
                        Color32::WHITE
                    },
                );
                ui.painter().text(
                    Pos2::new(ptt_rect.center().x, ptt_rect.center().y + 52.0),
                    Align2::CENTER_CENTER,
                    ptt_main,
                    FontId::new(21.0, FontFamily::Name("extrabold".into())),
                    ptt_fg,
                );
                ui.painter().text(
                    Pos2::new(ptt_rect.center().x, ptt_rect.center().y + 78.0),
                    Align2::CENTER_CENTER,
                    ptt_sub,
                    FontId::new(11.5, FontFamily::Name("semibold".into())),
                    ptt_sub_fg,
                );

                // 3. MIDDLE: PING / RING
                let sending_ping = self.ping_flash_until.is_some();
                let incoming_ping = self.alarm_state.is_some();
                let (ping_rect, ping_resp) = ui.allocate_exact_size(Vec2::new(avail.x, ping_h), Sense::click());
                let ping_down = ping_resp.is_pointer_button_down_on();
                let ping_bg = if incoming_ping && self.alarm_strobe_on {
                    PRIMARY_RED
                } else if sending_ping || ping_down {
                    SURFACE_PRESSED
                } else if muted_idle {
                    SURFACE_MUTED
                } else {
                    SURFACE_IDLE
                };
                let ping_brd = if incoming_ping {
                    PRIMARY_RED
                } else if sending_ping || ping_down {
                    TEXT_WHITE
                } else if muted_idle {
                    BORDER_MUTED
                } else {
                    BORDER_IDLE
                };
                draw_hw_box(ui, ping_rect, ping_bg, ping_brd, 12.0, false);
                let (p_tex, p_tint, p_fg, p_sub_fg, p_main, p_sub) = if let Some((sid, cid, hops, from_net, _)) = self.alarm_state {
                    let s_lbl = self.book.resolve_label(SlotKind::Sender, sid);
                    let c_lbl = self.book.resolve_label(SlotKind::Channel, cid);
                    let hop_s = if hops > 0 { format!(" · H{hops}") } else { String::new() };
                    let net_s = if from_net { " · NET" } else { "" };
                    let tex = if self.alarm_strobe_on { &self.icons.ping_sending } else { &self.icons.ping };
                    let tint = if self.alarm_strobe_on { TEXT_WHITE } else { Color32::WHITE };
                    let fg = if self.alarm_strobe_on { TEXT_WHITE } else { PRIMARY_RED };
                    let sub_fg = if self.alarm_strobe_on { TEXT_WHITE } else { TEXT_PRIMARY };
                    (tex, tint, fg, sub_fg, format!("PING: {s_lbl}"), format!("[{c_lbl}{hop_s}{net_s}]"))
                } else if sending_ping || ping_down {
                    (&self.icons.ping_sending, TEXT_WHITE, TEXT_WHITE, TEXT_MUTED, "SENDING".to_string(), format!("TTL 3 · {}", self.link_mode.label()))
                } else {
                    (&self.icons.ping, Color32::WHITE, if muted_idle { TEXT_MUTED } else { TEXT_PRIMARY }, TEXT_MUTED, "PING / RING".to_string(), format!("{ch_label} · TTL 3"))
                };
                draw_tex_fit(ui, p_tex, Pos2::new(ping_rect.center().x - 84.0, ping_rect.center().y - 10.0), 34.0, 28.0, p_tint);
                ui.painter().text(
                    Pos2::new(ping_rect.center().x + 12.0, ping_rect.center().y - 10.0),
                    Align2::CENTER_CENTER,
                    p_main,
                    FontId::new(18.0, FontFamily::Name("extrabold".into())),
                    p_fg,
                );
                ui.painter().text(
                    Pos2::new(ping_rect.center().x, ping_rect.center().y + 19.0),
                    Align2::CENTER_CENTER,
                    p_sub,
                    FontId::new(11.0, FontFamily::Name("semibold".into())),
                    p_sub_fg,
                );
                if ping_resp.clicked() {
                    self.send_ping();
                }

                // 4. BOTTOM ROW: STOP / ACK | ARM / MUTE
                ui.horizontal(|ui| {
                    let half_w = avail.x.max(100.0) * 0.5;
                    let ack_active = self.ack_flash_until.is_some() || self.stop_flash_until.is_some();
                    let stop_bg = if ack_active {
                        PRIMARY_BLUE
                    } else if incoming_ping && self.alarm_strobe_on {
                        TEXT_WHITE
                    } else if incoming_ping {
                        PRIMARY_RED
                    } else if muted_idle {
                        SURFACE_MUTED
                    } else {
                        SURFACE_IDLE
                    };
                    let stop_brd = if ack_active {
                        PRIMARY_BLUE
                    } else if incoming_ping {
                        TEXT_WHITE
                    } else if muted_idle {
                        BORDER_MUTED
                    } else {
                        BORDER_IDLE
                    };
                    let (stop_rect, stop_resp) = ui.allocate_exact_size(Vec2::new(half_w, bot_h), Sense::click());
                    draw_hw_box(ui, stop_rect, if stop_resp.is_pointer_button_down_on() { PRIMARY_BLUE } else { stop_bg }, stop_brd, 12.0, stop_resp.is_pointer_button_down_on());
                    let stop_fg = if ack_active || stop_resp.is_pointer_button_down_on() {
                        TEXT_WHITE
                    } else if incoming_ping && self.alarm_strobe_on {
                        TEXT_DARK
                    } else if incoming_ping {
                        TEXT_WHITE
                    } else if muted_idle {
                        TEXT_MUTED
                    } else {
                        TEXT_PRIMARY
                    };
                    let stop_tex = if ack_active || stop_resp.is_pointer_button_down_on() { &self.icons.ack_sent } else { &self.icons.stop };
                    let stop_tint = if !ack_active && !stop_resp.is_pointer_button_down_on() && incoming_ping && self.alarm_strobe_on {
                        TEXT_DARK
                    } else {
                        Color32::WHITE
                    };
                    draw_tex_centered(ui, stop_tex, Pos2::new(stop_rect.center().x, stop_rect.center().y - 26.0), 28.0, stop_tint);
                    ui.painter().text(
                        Pos2::new(stop_rect.center().x, stop_rect.center().y + 12.0),
                        Align2::CENTER_CENTER,
                        if ack_active { "ACK SENT" } else { "STOP / ACK" },
                        FontId::new(14.0, FontFamily::Name("extrabold".into())),
                        stop_fg,
                    );
                    let stop_sub = if let Some((Some(sid), _)) = &self.ack_flash_until {
                        format!("OK · {}", self.book.resolve_label(SlotKind::Sender, *sid))
                    } else if ack_active {
                        "CONFIRMED".to_string()
                    } else {
                        ch_label.clone()
                    };
                    ui.painter().text(
                        Pos2::new(stop_rect.center().x, stop_rect.center().y + 34.0),
                        Align2::CENTER_CENTER,
                        stop_sub,
                        FontId::new(11.0, FontFamily::Name("semibold".into())),
                        if ack_active { TEXT_WHITE } else if incoming_ping && self.alarm_strobe_on { TEXT_DARK_SUB } else { TEXT_MUTED },
                    );
                    if stop_resp.clicked() {
                        self.stop_and_ack();
                    }

                    // ARM / MUTE
                    let warn_net = self.is_armed && self.mqtt_error && self.link_mode == DesktopLinkMode::Net;
                    let arm_bg = if self.is_armed { PRIMARY_RED } else { SURFACE_MUTED };
                    let arm_brd = if warn_net { PRIMARY_YELLOW } else if self.is_armed { PRIMARY_RED } else { BORDER_MUTED };
                    let (arm_rect, arm_resp) = ui.allocate_exact_size(Vec2::new(half_w, bot_h), Sense::click());
                    draw_hw_box(ui, arm_rect, arm_bg, arm_brd, 12.0, arm_resp.is_pointer_button_down_on());
                    let arm_tex = if warn_net { &self.icons.warning } else { &self.icons.armed };
                    let arm_tint = if warn_net || self.is_armed {
                        Color32::WHITE
                    } else {
                        Color32::from_rgba_unmultiplied(255, 255, 255, 110)
                    };
                    draw_tex_centered(ui, arm_tex, Pos2::new(arm_rect.center().x, arm_rect.center().y - 26.0), 28.0, arm_tint);
                    ui.painter().text(
                        Pos2::new(arm_rect.center().x, arm_rect.center().y + 12.0),
                        Align2::CENTER_CENTER,
                        if self.is_armed { "ARMED" } else { "MUTED" },
                        FontId::new(14.5, FontFamily::Name("extrabold".into())),
                        if self.is_armed { TEXT_WHITE } else { TEXT_MUTED },
                    );
                    ui.painter().text(
                        Pos2::new(arm_rect.center().x, arm_rect.center().y + 34.0),
                        Align2::CENTER_CENTER,
                        if warn_net { "NET ERR" } else if self.is_armed { "ACTIVE" } else { "STANDBY" },
                        FontId::new(11.0, FontFamily::Name("semibold".into())),
                        if self.is_armed { Color32::from_rgba_unmultiplied(255, 255, 255, 225) } else { TEXT_MUTED },
                    );
                    if arm_resp.clicked() {
                        self.toggle_arm(&ctx);
                    }
                });
            });
    }
}

impl RadApp {
    fn render_slot_page(&mut self, ui: &mut egui::Ui, kind: SlotKind) {
        let title = if kind == SlotKind::Channel { "CHANNELS" } else { "IDS" };
        let entries = match kind {
            SlotKind::Channel => self.book.channels.clone(),
            SlotKind::Sender => self.book.senders.clone(),
        };
        let active_id = match kind {
            SlotKind::Channel => self.book.active_channel_id,
            SlotKind::Sender => self.book.active_sender_id,
        };
        let next_id = SlotBook::next_unused_id(&entries);

        egui::CentralPanel::default()
            .frame(egui::Frame::NONE.fill(BG_VOID).inner_margin(16.0))
            .show(ui, |ui| {
                ui.horizontal(|ui| {
                    ui.label(
                        egui::RichText::new(title)
                            .font(FontId::new(18.0, FontFamily::Name("extrabold".into())))
                            .color(TEXT_PRIMARY),
                    );
                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        let (close_rect, close_resp) = ui.allocate_exact_size(Vec2::new(68.0, 30.0), Sense::click());
                        ui.painter().rect(
                            close_rect,
                            CornerRadius::ZERO,
                            if close_resp.hovered() { SURFACE_PRESSED } else { Color32::TRANSPARENT },
                            Stroke::new(1.0, if close_resp.hovered() { TEXT_WHITE } else { BORDER_IDLE }),
                            StrokeKind::Inside,
                        );
                        ui.painter().text(
                            close_rect.center(),
                            Align2::CENTER_CENTER,
                            "CLOSE",
                            FontId::new(11.5, FontFamily::Name("semibold".into())),
                            if close_resp.hovered() { TEXT_WHITE } else { TEXT_MUTED },
                        );
                        if close_resp.clicked() {
                            self.active_overlay = None;
                        }
                    });
                });
                ui.add_space(12.0);

                let add_bar_h = if next_id.is_some() { 50.0 } else { 0.0 };
                let list_h = (ui.available_height() - add_bar_h).max(120.0);
                let mut changed = false;

                egui::ScrollArea::vertical().max_height(list_h).show(ui, |ui| {
                    ui.spacing_mut().item_spacing = Vec2::ZERO;
                    for entry in &entries {
                        let selected = entry.id == active_id;
                        let can_del = self.book.can_delete(kind, entry.id);
                        let label = entry.display_label(kind);
                        let (row_rect, row_resp) = ui.allocate_exact_size(Vec2::new(ui.available_width(), 44.0), Sense::click());
                        if selected {
                            ui.painter().rect_filled(row_rect, CornerRadius::ZERO, TEXT_WHITE);
                        } else if row_resp.hovered() {
                            ui.painter().rect_filled(row_rect, CornerRadius::ZERO, SURFACE_IDLE);
                        }
                        ui.painter().text(
                            Pos2::new(row_rect.min.x + 12.0, row_rect.center().y),
                            Align2::LEFT_CENTER,
                            label,
                            FontId::new(15.0, FontFamily::Name("bold".into())),
                            if selected { TEXT_DARK } else { TEXT_PRIMARY },
                        );
                        let del_rect = Rect::from_min_size(Pos2::new(row_rect.max.x - 38.0, row_rect.min.y + 6.0), Vec2::splat(32.0));
                        let show_x = !(kind == SlotKind::Channel && entry.id == 0);
                        if show_x {
                            draw_tex_fit(
                                ui,
                                &self.icons.remove,
                                del_rect.center(),
                                14.0,
                                14.0,
                                if !can_del {
                                    BORDER_IDLE
                                } else if selected {
                                    TEXT_DARK_SUB
                                } else {
                                    TEXT_MUTED
                                },
                            );
                        }
                        if row_resp.clicked() {
                            let click_pos = ui.input(|i| i.pointer.interact_pos());
                            if show_x && can_del && click_pos.is_some_and(|p| del_rect.contains(p)) {
                                self.book.delete(kind, entry.id);
                                changed = true;
                            } else {
                                match kind {
                                    SlotKind::Channel => self.book.active_channel_id = entry.id,
                                    SlotKind::Sender => self.book.active_sender_id = entry.id,
                                }
                                changed = true;
                            }
                        }
                    }
                });

                if next_id.is_some() {
                    ui.add_space(10.0);
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing = Vec2::ZERO;
                        let input_w = (ui.available_width() - 40.0).max(100.0);
                        let (box_rect, _) = ui.allocate_exact_size(Vec2::new(input_w, 38.0), Sense::hover());
                        ui.painter().rect(
                            box_rect,
                            CornerRadius::ZERO,
                            SURFACE_IDLE,
                            Stroke::new(1.0, BORDER_IDLE),
                            StrokeKind::Inside,
                        );
                        ui.scope_builder(egui::UiBuilder::new().max_rect(box_rect.shrink2(Vec2::new(10.0, 8.0))), |ui| {
                            ui.add_sized(
                                ui.available_size(),
                                egui::TextEdit::singleline(&mut self.alias_input)
                                    .frame(egui::Frame::NONE)
                                    .font(FontId::new(13.0, FontFamily::Name("semibold".into())))
                                    .text_color(TEXT_PRIMARY)
                                    .hint_text(
                                        egui::RichText::new("LABEL (OPT)")
                                            .font(FontId::new(12.0, FontFamily::Proportional))
                                            .color(TEXT_MUTED),
                                    ),
                            );
                        });
                        if let Some(clean) = sanitize_alias(&self.alias_input) {
                            self.alias_input = clean;
                        }
                        let (add_rect, add_resp) = ui.allocate_exact_size(Vec2::new(40.0, 38.0), Sense::click());
                        ui.painter().rect(
                            add_rect,
                            CornerRadius::ZERO,
                            if add_resp.is_pointer_button_down_on() {
                                TEXT_PRIMARY
                            } else {
                                TEXT_WHITE
                            },
                            Stroke::NONE,
                            StrokeKind::Inside,
                        );
                        draw_tex_fit(ui, &self.icons.add, add_rect.center(), 16.0, 16.0, TEXT_DARK);
                        if add_resp.on_hover_text("Add").clicked() {
                            self.book.add_next(kind, &self.alias_input);
                            self.alias_input.clear();
                            changed = true;
                        }
                    });
                }

                if changed {
                    let _ = self.presets_store.save(&self.book);
                }
            });
    }
}

impl KeyGuard {
    fn is_held_ptt(&self) -> bool {
        self.space_held
    }
}

fn slot_button(
    ui: &mut egui::Ui,
    size: Vec2,
    top_label: &str,
    val_label: &str,
    edit_tex: &TextureHandle,
    bg: Color32,
    border: Color32,
    fg: Color32,
) -> (bool, bool) {
    let (rect, resp) = ui.allocate_exact_size(size, Sense::click());
    let pen_rect = Rect::from_min_size(Pos2::new(rect.max.x - 32.0, rect.min.y + 2.0), Vec2::splat(30.0));
    let hovering_pen = resp.hover_pos().is_some_and(|p| pen_rect.contains(p));
    draw_hw_box(ui, rect, bg, border, 8.0, resp.is_pointer_button_down_on());
    ui.painter().text(
        Pos2::new(rect.center().x, rect.center().y - 10.0),
        Align2::CENTER_CENTER,
        top_label,
        FontId::new(11.0, FontFamily::Name("semibold".into())),
        TEXT_MUTED,
    );
    ui.painter().text(
        Pos2::new(rect.center().x, rect.center().y + 12.0),
        Align2::CENTER_CENTER,
        val_label,
        FontId::new(16.0, FontFamily::Name("extrabold".into())),
        fg,
    );
    draw_tex_fit(
        ui,
        edit_tex,
        Pos2::new(rect.max.x - 16.0, rect.min.y + 16.0),
        18.0,
        18.0,
        if hovering_pen { TEXT_WHITE } else { TEXT_MUTED },
    );

    let right_clicked = resp.secondary_clicked();
    let long_pressed = resp.is_pointer_button_down_on()
        && ui.input(|i| i.pointer.press_start_time().is_some_and(|st| i.time - st > 0.55));
    let pen_clicked = resp.clicked() && ui.input(|i| i.pointer.interact_pos().is_some_and(|p| pen_rect.contains(p)));
    let edit = right_clicked || long_pressed || pen_clicked;
    let tap = resp.clicked() && !edit;
    (tap, edit)
}

fn draw_hw_box(ui: &egui::Ui, rect: Rect, bg: Color32, border: Color32, _radius: f32, pressed: bool) {
    let fill = if pressed && bg == SURFACE_IDLE { SURFACE_PRESSED } else { bg };
    let brd = if pressed { TEXT_WHITE } else { border };
    ui.painter().rect(
        rect,
        CornerRadius::ZERO,
        fill,
        Stroke::new(1.0, brd),
        StrokeKind::Inside,
    );
}

fn draw_tex_centered(ui: &egui::Ui, tex: &TextureHandle, center: Pos2, target_h: f32, tint: Color32) {
    let sz = tex.resolution_vec2();
    let scale = target_h / sz.y.max(1.0);
    let draw_sz = Vec2::new(sz.x * scale, target_h);
    let rect = Rect::from_center_size(center, draw_sz);
    ui.painter().image(
        tex.id(),
        rect,
        Rect::from_min_max(Pos2::ZERO, Pos2::new(1.0, 1.0)),
        tint,
    );
}

fn draw_tex_fit(ui: &egui::Ui, tex: &TextureHandle, center: Pos2, max_w: f32, max_h: f32, tint: Color32) {
    let sz = tex.resolution_vec2();
    let scale = (max_w / sz.x.max(1.0)).min(max_h / sz.y.max(1.0));
    let draw_sz = Vec2::new(sz.x * scale, sz.y * scale);
    let rect = Rect::from_center_size(center, draw_sz);
    ui.painter().image(
        tex.id(),
        rect,
        Rect::from_min_max(Pos2::ZERO, Pos2::new(1.0, 1.0)),
        tint,
    );
}

fn install_fonts(ctx: &egui::Context) {
    let mut defs = FontDefinitions::default();
    defs.font_data.insert(
        "inter_regular".to_owned(),
        Arc::new(FontData::from_static(FONT_REGULAR)),
    );
    defs.font_data.insert(
        "inter_semibold".to_owned(),
        Arc::new(FontData::from_static(FONT_SEMIBOLD)),
    );
    defs.font_data.insert(
        "inter_bold".to_owned(),
        Arc::new(FontData::from_static(FONT_BOLD)),
    );
    defs.font_data.insert(
        "inter_extrabold".to_owned(),
        Arc::new(FontData::from_static(FONT_EXTRABOLD)),
    );
    defs.families
        .entry(FontFamily::Proportional)
        .or_default()
        .insert(0, "inter_regular".to_owned());
    defs.families
        .entry(FontFamily::Name("semibold".into()))
        .or_default()
        .insert(0, "inter_semibold".to_owned());
    defs.families
        .entry(FontFamily::Name("bold".into()))
        .or_default()
        .insert(0, "inter_bold".to_owned());
    defs.families
        .entry(FontFamily::Name("extrabold".into()))
        .or_default()
        .insert(0, "inter_extrabold".to_owned());
    ctx.set_fonts(defs);
}
