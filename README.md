<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://i.postimg.cc/HkfCM52n/RAD-logo-white.png" />
    <source media="(prefers-color-scheme: light)" srcset="https://i.postimg.cc/7Zpyz7Vr/RAD-logo-black.png" />
    <img src="https://i.postimg.cc/7Zpyz7Vr/RAD-logo-black.png" width="320" alt="RAD logo" />
  </picture>
</p>

<h1 align="center">RAD</h1>

<p align="center">
  An offline-first walkie-talkie and alert pager for Android and desktop.<br />
  Talk or send quick pings over LAN Wi-Fi UDP, Google Nearby Connections, legacy BLE advertising, or optional TLS MQTT when you want to bridge over the internet.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/CI-GitHub%20Actions-2088FF?style=for-the-badge&logo=githubactions&logoColor=white" alt="CI" />
  <img src="https://img.shields.io/badge/Kotlin-2.3.20-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Desktop-Rust%20egui-DEA584?style=for-the-badge&logo=rust&logoColor=black" alt="Rust Desktop" />
  <img src="https://img.shields.io/badge/Android-API%2026%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android Min API" />
  <img src="https://img.shields.io/badge/License-MIT-007EC6?style=for-the-badge" alt="License" />
</p>

> **Note:** Dynamic GitHub Actions status badges referencing `<owner>/<repo>` won't render publicly while this repo is private, so the badge above is static for now.

---

RAD is built for situations where you just want a couple of nearby devices to ping each other or push quick voice without needing cell service or a cloud account. Leave the MQTT credentials empty and everything stays local on your network or over radio; wire in a broker later if you want WAN fallback.

## 💻 Tech Stack

![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)
![Android](https://img.shields.io/badge/Android-3DDC84?style=for-the-badge&logo=android&logoColor=white)
![Rust](https://img.shields.io/badge/Rust-000000?style=for-the-badge&logo=rust&logoColor=white)
![eframe + egui](https://img.shields.io/badge/eframe%20%2B%20egui-DEA584?style=for-the-badge&logo=rust&logoColor=black)
![cpal](https://img.shields.io/badge/cpal-2C3E50?style=for-the-badge)
![rumqttc](https://img.shields.io/badge/rumqttc-660066?style=for-the-badge)
![rustls](https://img.shields.io/badge/rustls-B7410E?style=for-the-badge&logo=rust&logoColor=white)
![Python](https://img.shields.io/badge/Python-3776AB?style=for-the-badge&logo=python&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-02303A?style=for-the-badge&logo=gradle&logoColor=white)
![GitHub Actions](https://img.shields.io/badge/GitHub%20Actions-2088FF?style=for-the-badge&logo=githubactions&logoColor=white)
![LAN Wi-Fi UDP](https://img.shields.io/badge/LAN%20Wi--Fi%20UDP-1D4ED8?style=for-the-badge)
![Google Nearby](https://img.shields.io/badge/Google%20Nearby-4285F4?style=for-the-badge&logo=google&logoColor=white)
![BLE Advertising](https://img.shields.io/badge/BLE%20Advertising-0082FC?style=for-the-badge&logo=bluetooth&logoColor=white)
![TLS MQTT](https://img.shields.io/badge/TLS%20MQTT-0F766E?style=for-the-badge)
![Windows](https://img.shields.io/badge/Windows-4D4D4D?style=for-the-badge&logo=windowsterminal&logoColor=white)
![Linux](https://img.shields.io/badge/Linux-FCC624?style=for-the-badge&logo=linux&logoColor=black)

## 📡 Channels & IDs

- **Starter lists:** You start with channels `ALL`, `CH1`, `CH2`, `CH3` (`0..3`) and sender IDs `ID1`–`ID4`. Out of the box, Android defaults to `ID1` and Desktop defaults to `ID2`.
- **Managing presets:** Single-tap `CH` or `ID` to cycle through your list. To edit them, press and hold, tap the top-right edit icon, or right-click (on Desktop) to open the `CHANNELS` / `IDS` overlay.
- **Local-only aliases:** You can give slots short custom labels (`[A-Z0-9-]`, up to 6 characters), and they stay strictly on that device. Only the 1-byte numeric ID (`0..255`) goes out on the wire, so everyone else still sees `CH<n>` / `ID<n>` no matter what you name it locally.

## 🛠️ Building & Running

### Android (`:app`)

On Windows (PowerShell):

```powershell
.\gradlew.bat :core-protocol:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

On Linux/macOS, run the same tasks with `./gradlew`. Prebuilt debug APKs are also uploaded as CI artifacts (`RAD-android-debug.apk`).

### Desktop (`desktop-rust/`)

A native single-binary client built with `eframe`/`egui`, `cpal`, and `rumqttc` (`rustls`).

```bash
cargo test --manifest-path desktop-rust/Cargo.toml
cargo build --release --manifest-path desktop-rust/Cargo.toml
```

- **Compiled binary:** `desktop-rust/target/release/RAD.exe` (Windows) or `desktop-rust/target/release/RAD` (Linux).
- **Windows first run:** Since the binary isn't signed yet, SmartScreen may warn you, and Windows Firewall will usually ask for access on **UDP ports `45678` / `45679`**.
- **Linux firewall:** If LAN traffic isn't getting through, allow **UDP `45678` / `45679`** in `ufw` or `firewalld`.

### Optional UDP Monitor (`tools/udp_monitor.py`)

A small stdlib-only Python helper for inspecting or injecting `v1`/`v2` control packets on UDP `45678`:

```bash
python tools/udp_monitor.py --send-ping --channel 0 --sender 2
```

## ⌨️ Desktop Shortcuts & Config

| Key | Action | Notes |
| --- | --- | --- |
| Hold `Space` | `HOLD TO TALK` | Key-repeat filtered |
| `P` | `PING / RING` | Sends an alert ping |
| `Esc` | `STOP / ACK` | Also closes the `CHANNELS` / `IDS` overlay |
| `M` | `ARMED` / `MUTED` | Toggles mute state |

Global hotkeys pause automatically while the preset overlay is open.

- **Preset storage:**
  - Windows: `%APPDATA%\RAD\presets.properties`
  - Linux / macOS: `${XDG_CONFIG_HOME:-$HOME/.config}/rad/presets.properties`
- **Optional config:** Set `RAD_MQTT_*` and `RAD_EVENT_PSK` via environment variables (debug builds also pick up root `local.properties`). Leaving them blank keeps the client strictly offline on LAN UDP.

## 📦 Wire Summary

Designed to stay within the 31-byte legacy BLE advertising limit.

| Packet | Magic | Size | Contents |
| --- | --- | --- | --- |
| Control `v1` (blank PSK) | `0x51` | `16 B` | `TTL\|type`, `channelId (0..255)`, `senderId (0..255)`, `packetId (8 B)`, `uuidHash (4 B)` |
| Control `v2` (with PSK) | `0x52` | `24 B` | Same + `uint32 epoch (4 B)` + truncated `HMAC-SHA256 (4 B)` (`TTL` nibble masked) |
| Voice frame (UDP/Nearby) | `0x04` | `10 B + N` | `channelId`, `senderId`, `uuidHash`, `seq (2 B)`, `codec`, payload (`160 B` IMA-ADPCM) |

Shared cross-language test vectors used by both Kotlin (`:core-protocol`) and Rust (`desktop-rust/`) live in [protocol-vectors/vectors.json](protocol-vectors/vectors.json).

## 📊 Field Benchmarks

Haven't run formal field sweeps yet—these slots are here to fill in real-world numbers once tested across rooms, walls, and WAN links.

| Transport | Environment | One-Way Latency (p50 / p95) | Packet Loss | Range |
| --- | --- | --- | --- | --- |
| Wi-Fi UDP | Open indoor | TBD | TBD | TBD |
| Nearby P2P | Open indoor | TBD | TBD | TBD |
| BLE Adv | Through wall / floor | TBD | TBD | TBD |
| MQTT TLS (`8883`) | Cellular / WAN | TBD | TBD | TBD |

## 📚 Documentation

[![Protocol](https://img.shields.io/badge/Protocol-Wire%20Format-1F2937?style=for-the-badge)](docs/PROTOCOL.md)
[![Security](https://img.shields.io/badge/Security-Threat%20Model-B91C1C?style=for-the-badge)](SECURITY.md)
[![Limitations](https://img.shields.io/badge/Limitations-Known%20Limits-D97706?style=for-the-badge)](LIMITATIONS.md)
[![ADRs](https://img.shields.io/badge/ADRs-001--004-4F46E5?style=for-the-badge)](docs/adr/)
[![License](https://img.shields.io/badge/License-MIT-007EC6?style=for-the-badge)](LICENSE)

- [docs/PROTOCOL.md](docs/PROTOCOL.md) — wire format, numeric slots, and chunking math
- [SECURITY.md](SECURITY.md) — threat model and Android `BuildConfig` secret handling
- [LIMITATIONS.md](LIMITATIONS.md) — RF, OS, battery, clock-skew, and SDK constraints
- [docs/adr/](docs/adr/) — architecture decision records (`001`–`004`)
- [LICENSE](LICENSE) — MIT License
