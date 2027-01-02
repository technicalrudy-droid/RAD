<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://i.postimg.cc/HkfCM52n/RAD-logo-white.png" />
    <source media="(prefers-color-scheme: light)" srcset="https://i.postimg.cc/7Zpyz7Vr/RAD-logo-black.png" />
    <img src="https://i.postimg.cc/7Zpyz7Vr/RAD-logo-black.png" width="320" alt="RAD logo" />
  </picture>
</p>

# RAD

Offline-first walkie-talkie and alert pager for Android and desktop (Rust) over LAN Wi-Fi UDP, Google Nearby Connections, legacy BLE advertising, and optional TLS MQTT fallback.

![CI](https://img.shields.io/badge/CI-GitHub_Actions-2088FF)
![Kotlin](https://img.shields.io/badge/Kotlin-2.3.20-7F52FF)
![Rust](https://img.shields.io/badge/Desktop-Rust_egui-DEA584)
![MinAPI](https://img.shields.io/badge/Android-API_26%2B-3DDC84)
![License](https://img.shields.io/badge/License-MIT-blue)

> Note: Dynamic GitHub Actions status badges referencing `<owner>/<repo>` will not render publicly while the repository is private.

## Channels & IDs

- **Starter lists:** Channels `ALL`, `CH1`, `CH2`, `CH3` (`0..3`); IDs `ID1`–`ID4` (Android defaults to `ID1`, Desktop to `ID2`).
- **Manage presets:** Single-tap `CH` or `ID` to cycle; hold, tap the top-right edit icon, or right-click (Desktop) to open the `CHANNELS` / `IDS` overlay.
- **Local-only aliases:** Optional short labels (`[A-Z0-9-]`, max 6 chars) stay local to each device. Only the 1-byte numeric ID (`0..255`) goes on the wire, so peers always interoperate as `CH<n>` / `ID<n>`.

## Building & Running

### Android (`:app`)
```powershell
.\gradlew.bat :core-protocol:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```
On Linux/macOS, use `./gradlew` with the same tasks. Prebuilt APKs are uploaded as CI artifacts (`RAD-android-debug.apk`).

### Desktop (`desktop-rust/`)
Native single-binary client built with `eframe`/`egui`, `cpal`, and `rumqttc` (`rustls`).

```bash
cargo test --manifest-path desktop-rust/Cargo.toml
cargo build --release --manifest-path desktop-rust/Cargo.toml
```

- Output binary: `desktop-rust/target/release/RAD.exe` (Windows) or `desktop-rust/target/release/RAD` (Linux).
- First run on Windows may trigger SmartScreen (unsigned build) and a Windows Firewall dialog for **UDP ports `45678` / `45679`**.
- On Linux, allow **UDP `45678` / `45679`** in `ufw` or `firewalld` if LAN traffic is blocked.

### Desktop Shortcuts & Configuration
- **Shortcuts:** Hold `Space` (`HOLD TO TALK`, key-repeat filtered), `P` (`PING / RING`), `Esc` (`STOP / ACK`, or closes the `CHANNELS` / `IDS` overlay), `M` (`ARMED` / `MUTED`). Global hotkeys pause while the preset overlay is open.
- **Preset storage:** Windows `%APPDATA%\RAD\presets.properties`, Linux/macOS `${XDG_CONFIG_HOME:-$HOME/.config}/rad/presets.properties`.
- **Optional config:** `RAD_MQTT_*` and `RAD_EVENT_PSK` environment variables (debug builds also read root `local.properties`). Leaving credentials blank keeps the client offline on LAN UDP.

### Optional UDP Monitor (`tools/udp_monitor.py`)
Stdlib-only Python helper to inspect or inject `v1`/`v2` control packets on UDP `45678`:

```bash
python tools/udp_monitor.py --send-ping --channel 0 --sender 2
```

## Wire Summary (BLE 31-Byte Compatible)

| Packet | Magic | Size | Contents |
| --- | --- | --- | --- |
| Control `v1` (blank PSK) | `0x51` | `16 B` | `TTL\|type`, `channelId (0..255)`, `senderId (0..255)`, `packetId (8 B)`, `uuidHash (4 B)` |
| Control `v2` (with PSK) | `0x52` | `24 B` | Same + `uint32 epoch (4 B)` + truncated `HMAC-SHA256 (4 B)` (`TTL` nibble masked) |
| Voice frame (UDP/Nearby) | `0x04` | `10 B + N` | `channelId`, `senderId`, `uuidHash`, `seq (2 B)`, `codec`, payload (`160 B` IMA-ADPCM) |

Cross-language test vectors shared by Kotlin (`:core-protocol`) and Rust (`desktop-rust/`) live in [protocol-vectors/vectors.json](protocol-vectors/vectors.json).

## Field Benchmarks

| Transport | Environment | One-Way Latency (p50 / p95) | Packet Loss | Range |
| --- | --- | --- | --- | --- |
| Wi-Fi UDP | Open indoor | TBD | TBD | TBD |
| Nearby P2P | Open indoor | TBD | TBD | TBD |
| BLE Adv | Through wall / floor | TBD | TBD | TBD |
| MQTT TLS (`8883`) | Cellular / WAN | TBD | TBD | TBD |

## Documentation

- [docs/PROTOCOL.md](docs/PROTOCOL.md) — wire format, numeric slots, and chunking math
- [SECURITY.md](SECURITY.md) — threat model and Android `BuildConfig` secret handling
- [LIMITATIONS.md](LIMITATIONS.md) — RF, OS, battery, clock-skew, and SDK constraints
- [docs/adr/](docs/adr/) — architecture decision records (`001`–`004`)
- [LICENSE](LICENSE) — MIT License
