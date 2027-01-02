# Known Limitations

This document records practical hardware, OS, and RF constraints observed in the current design.

## Radio and Physical Constraints

- **No direct cellular D2D or FM transmit:** Consumer Android hardware exposes neither direct cellular device-to-device radio nor FM transmission APIs. Offline operation relies solely on Wi-Fi UDP (LAN/hotspot), Google Nearby Connections, and legacy BLE advertising.
- **Concrete floor and wall attenuation:** 2.4 GHz Wi-Fi and BLE degrade sharply across reinforced concrete slabs, steel stairwells, elevators, and dense crowds. Multi-hop relaying (`TTL = 3`) helps only when a powered bridge phone sits at a midpoint with line-of-sight or partial coverage to both sides.
- **Non-guaranteed delivery:** UDP broadcasts, BLE bursts, and QoS 0 MQTT publishes are best-effort. Some venue routers drop or throttle IPv4 subnet broadcasts (`255.255.255.255` and directed broadcasts); the UDP peer unicast cache helps once peers have been seen at least once.
- **BLE payload ceiling:** Legacy BLE advertising limits custom manufacturer data to 24 bytes, preventing full 128-bit HMAC tags or any voice transport over BLE.

## Android Platform Constraints

- **Manual radio toggles required:** Modern Android prevents apps from silently enabling Wi-Fi, Bluetooth, or Location. Operators must turn them on manually before starting an event (the UI flags missing toggles on the bottom-right button).
- **OEM background battery restrictions:** Aggressive vendor power managers (Samsung, Xiaomi, OnePlus, etc.) may kill or defer foreground services and BLE scans unless battery usage is set to **Unrestricted** and auto-launch/sleeping-app exemptions are configured.
- **Location requirement on older Android:** Devices running Android 12 and older (`API <= 32`) require system Location enabled for BLE and Nearby discovery.
- **Offline clock skew:** When `EVENT_PSK` is enabled (`v2`), receivers enforce a `±120 s` timestamp replay window. Offline phones with drifted RTC clocks outside that window will silently drop authenticated packets until clocks are re-synced.
- **Android SDK 35 vs API 36:** This build targets `compileSdk = 35` / `targetSdk = 35` because only `android-35` is installed in the local SDK environment; the layout already constrains content to `widthIn(max = 480.dp)` with safe-area insets for Android 16 (API 36) tablet/foldable ergonomics.
- **Desktop audio backends:** `desktop-rust/` uses `cpal` (WASAPI on Windows; PipeWire/PulseAudio/ALSA on Linux), so Linux capture depends on the system default input device routing.

## Protocol and Scope Limits

- **No file transfers, chat, or settings UI:** Deliberately excluded to preserve single-screen buttons-only reliability under stress.
- **Single-speaker voice lock:** `AudioEngine` locks onto the active speaker until a brief pause (~450 ms) so ADPCM streams do not interleave; simultaneous talkers are ignored rather than mixed.
- **Optional MQTT stub:** `InternetRelayTransport` is disabled by default (`ENABLE_INTERNET_RELAY = false`) and ships without a bundled broker client dependency until explicitly wired and enabled.
