//! Blocking LAN / hotspot UDP transport (control 45678, voice 45679).
//! Uses non-loopback IPv4 subnet broadcast + bounded 2-minute unicast peer cache.

use crate::protocol::{
    CONTROL_PORT, ControlPacket, PEER_CACHE_TTL_MS, VOICE_PORT, VoicePacket, decode_control,
    decode_voice, encode_control, encode_voice,
};
use std::collections::{HashMap, HashSet};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, UdpSocket};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

pub enum UdpEvent {
    Control(ControlPacket),
    Voice(VoicePacket),
    PeerCount(usize),
}

pub struct UdpTransport {
    local_uuid_hash: i32,
    psk: String,
    running: Arc<AtomicBool>,
    peers: Arc<Mutex<HashMap<Ipv4Addr, u64>>>,
    send_sock: Option<UdpSocket>,
    threads: Vec<thread::JoinHandle<()>>,
}

impl UdpTransport {
    pub fn start(
        local_uuid_hash: i32,
        psk: String,
        on_event: impl Fn(UdpEvent) + Send + Sync + 'static,
    ) -> Self {
        let running = Arc::new(AtomicBool::new(true));
        let peers: Arc<Mutex<HashMap<Ipv4Addr, u64>>> = Arc::new(Mutex::new(HashMap::new()));
        let cb: Arc<dyn Fn(UdpEvent) + Send + Sync> = Arc::new(on_event);
        let mut threads = Vec::new();

        let send_sock = UdpSocket::bind("0.0.0.0:0").ok().inspect(|s| {
            let _ = s.set_broadcast(true);
        });

        // Control RX thread
        if let Ok(sock) = bind_reuse(CONTROL_PORT) {
            let _ = sock.set_read_timeout(Some(Duration::from_millis(500)));
            let run = Arc::clone(&running);
            let p_map = Arc::clone(&peers);
            let cb_c = Arc::clone(&cb);
            let psk_c = psk.clone();
            threads.push(thread::spawn(move || {
                let mut buf = [0u8; 256];
                while run.load(Ordering::Relaxed) {
                    match sock.recv_from(&mut buf) {
                        Ok((len, src)) => {
                            let now_sec = epoch_secs() as i64;
                            if let Some(pkt) = decode_control(
                                &buf[..len],
                                &psk_c,
                                now_sec,
                                crate::protocol::DEFAULT_TIMESTAMP_SKEW_SECS,
                            ) {
                                if pkt.sender_uuid_hash != local_uuid_hash
                                    && let SocketAddr::V4(v4) = src
                                {
                                    record_peer(&p_map, *v4.ip(), &cb_c);
                                }
                                cb_c(UdpEvent::Control(pkt));
                            }
                        }
                        Err(e)
                            if e.kind() == std::io::ErrorKind::WouldBlock
                                || e.kind() == std::io::ErrorKind::TimedOut => {}
                        Err(_) => thread::sleep(Duration::from_millis(200)),
                    }
                }
            }));
        }

        // Voice RX thread
        if let Ok(sock) = bind_reuse(VOICE_PORT) {
            let _ = sock.set_read_timeout(Some(Duration::from_millis(500)));
            let run = Arc::clone(&running);
            let p_map = Arc::clone(&peers);
            let cb_v = Arc::clone(&cb);
            threads.push(thread::spawn(move || {
                let mut buf = [0u8; 1500];
                while run.load(Ordering::Relaxed) {
                    match sock.recv_from(&mut buf) {
                        Ok((len, src)) => {
                            if let Some(pkt) = decode_voice(&buf[..len]) {
                                if pkt.sender_uuid_hash != local_uuid_hash
                                    && let SocketAddr::V4(v4) = src
                                {
                                    record_peer(&p_map, *v4.ip(), &cb_v);
                                }
                                cb_v(UdpEvent::Voice(pkt));
                            }
                        }
                        Err(e)
                            if e.kind() == std::io::ErrorKind::WouldBlock
                                || e.kind() == std::io::ErrorKind::TimedOut => {}
                        Err(_) => thread::sleep(Duration::from_millis(200)),
                    }
                }
            }));
        }

        Self {
            local_uuid_hash,
            psk,
            running,
            peers,
            send_sock,
            threads,
        }
    }

    pub fn send_control(&self, pkt: &ControlPacket) {
        let Some(sock) = &self.send_sock else {
            return;
        };
        let bytes = encode_control(pkt, &self.psk, epoch_secs() as u32);
        for ip in self.targets() {
            let _ = sock.send_to(&bytes, SocketAddr::V4(std::net::SocketAddrV4::new(ip, CONTROL_PORT)));
        }
    }

    pub fn send_voice(&self, pkt: &VoicePacket) {
        let Some(sock) = &self.send_sock else {
            return;
        };
        let bytes = encode_voice(pkt);
        for ip in self.targets() {
            let _ = sock.send_to(&bytes, SocketAddr::V4(std::net::SocketAddrV4::new(ip, VOICE_PORT)));
        }
    }

    pub fn local_uuid_hash(&self) -> i32 {
        self.local_uuid_hash
    }

    fn targets(&self) -> Vec<Ipv4Addr> {
        let mut set = HashSet::new();
        for addr in resolve_broadcast_addresses() {
            set.insert(addr);
        }
        let now_ms = epoch_ms();
        if let Ok(mut guard) = self.peers.lock() {
            guard.retain(|_, ts| now_ms.saturating_sub(*ts) <= PEER_CACHE_TTL_MS);
            for &ip in guard.keys() {
                set.insert(ip);
            }
        }
        set.into_iter().collect()
    }

    pub fn stop(mut self) {
        self.running.store(false, Ordering::SeqCst);
        self.send_sock.take();
        for h in self.threads.drain(..) {
            let _ = h.join();
        }
    }
}

impl Drop for UdpTransport {
    fn drop(&mut self) {
        self.running.store(false, Ordering::SeqCst);
        self.send_sock.take();
    }
}

fn bind_reuse(port: u16) -> std::io::Result<UdpSocket> {
    let sock = UdpSocket::bind(SocketAddr::from(([0, 0, 0, 0], port)))?;
    let _ = sock.set_broadcast(true);
    Ok(sock)
}

fn record_peer(
    peers: &Arc<Mutex<HashMap<Ipv4Addr, u64>>>,
    ip: Ipv4Addr,
    cb: &Arc<dyn Fn(UdpEvent) + Send + Sync>,
) {
    if ip.is_loopback() || ip.is_unspecified() {
        return;
    }
    let now_ms = epoch_ms();
    let count = if let Ok(mut guard) = peers.lock() {
        guard.retain(|_, ts| now_ms.saturating_sub(*ts) <= PEER_CACHE_TTL_MS);
        guard.insert(ip, now_ms);
        if guard.len() > 256 {
            let oldest = guard.iter().min_by_key(|(_, ts)| *ts).map(|(k, _)| *k);
            if let Some(k) = oldest {
                guard.remove(&k);
            }
        }
        guard.len()
    } else {
        return;
    };
    cb(UdpEvent::PeerCount(count));
}

pub fn resolve_broadcast_addresses() -> Vec<Ipv4Addr> {
    let mut out = HashSet::new();
    if let Ok(ifaces) = if_addrs::get_if_addrs() {
        for iface in ifaces {
            if iface.is_loopback() {
                continue;
            }
            if let if_addrs::IfAddr::V4(v4) = iface.addr {
                let ip = v4.ip;
                let mask = v4.netmask;
                if let Some(bcast) = v4.broadcast {
                    if !bcast.is_loopback() && !bcast.is_unspecified() {
                        out.insert(bcast);
                    }
                } else {
                    let b = Ipv4Addr::from(u32::from(ip) | !u32::from(mask));
                    if !b.is_loopback() && !b.is_unspecified() {
                        out.insert(b);
                    }
                }
                let _ = IpAddr::V4(ip);
            }
        }
    }
    out.insert(Ipv4Addr::BROADCAST);
    out.into_iter().collect()
}

pub fn epoch_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

pub fn epoch_secs() -> u64 {
    epoch_ms() / 1000
}
