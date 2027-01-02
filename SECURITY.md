# Security Model and Threat Notes

RAD is an offline-first event alert pager and intercom designed for operational coordination, not high-assurance or classified communications.

## Control Packet Security (`v2` vs `v1`)

| Mode | Trigger | Wire Format | Protection |
| --- | --- | --- | --- |
| `v2` Authenticated | `EVENT_PSK` non-blank | `0x52`, 24 bytes | 4-byte truncated `HMAC-SHA256`, `uint32` epoch timestamp (`±120 s` skew check), anti-downgrade (`v1` rejected), constant-time verification (`MessageDigest.isEqual`) |
| `v1` Dev / Unconfigured | `EVENT_PSK` blank | `0x51`, 16 bytes | None (unsigned); intended strictly for offline CI/demo builds |

### What `v2` Mitigates

- **Casual spoofing:** Packets without a valid HMAC derived from `EVENT_PSK` are rejected. Note that a 4-byte (32-bit) truncated tag provides roughly $2^{-32}$ per-packet forgery probability for a single guess; combined with per-sender rate limiting, online brute-forcing over radio is constrained but not equivalent to a 128-bit MAC.
- **Old replays:** Timestamps outside `±120 s` (configurable) are dropped, and `seenPackets` suppresses duplicate `packetId` values for 30 s.
- **Downgrade attempts:** When `EVENT_PSK` is configured, `v1` (`0x51`) packets are rejected outright in both `RadProtocol.decodeControl` and `MeshRouter.onControlReceived`.
- **Accidental floods:** `MeshRouter` enforces per-`senderUuidHash` token buckets (default `PING`: 1 per `3 s`, burst `2`; `ACK`/`STOP`: max `5/s`).

### Known Trade-offs and Unprotected Surfaces

- **Mutable `TTL` nibble:** Bits `4..7` of `Byte 1` (`TTL`, `0..7`) are zeroed before computing and verifying the `v2` HMAC so intermediate relays can decrement `TTL` without holding the key. A local observer could modify the `TTL` nibble within `0..7` on an in-flight packet. Impact is bounded by `seenPackets` deduplication (30 s TTL), `MAX_TTL = 7`, and per-sender rate limiting.
- **Unencrypted voice payloads:** Voice frames (`0x04`) and batched MQTT chunks (`0x56`) are **not** encrypted or authenticated at the application layer. Adding AES-GCM payload encryption is out of scope for the current release. Treat local Wi-Fi/Nearby audio as plaintext.
- **Unencrypted metadata:** Control packet headers (`channel`, `senderId`, `packetId`, `senderUuidHash`, `timestamp`) are transmitted in plaintext so BLE `ScanFilter` matching and relay forwarding can operate without decryption.
- **BLE company ID `0xFFFF`:** Bluetooth SIG reserves `0xFFFF` for internal/test use. It is not a unique vendor identifier, so other test beacons in the same room could collide on manufacturer ID (filtered by magic byte, length, and HMAC).
- **Randomness and ID collision:** `senderUuidHash` is a 32-bit FNV-1a hash of the device UUID. It is an identifier for echo suppression and rate-limiting buckets, not a cryptographic identity.

## Android Secret Handling Reality

- Placing `EVENT_PSK` and `MQTT_*` values in `local.properties` keeps them **out of Git** (enforced by `.gitignore` and CI `gitleaks` scanning).
- It does **not** keep them out of compiled APKs. `BuildConfig` fields are plaintext constants embedded in `classes.dex` and can be extracted with standard reverse-engineering tools.
- Mitigate operational risk by:
  1. Rotating `EVENT_PSK` per event (never reusing personal or long-lived passwords).
  2. Configuring EMQX/MQTT broker ACLs strictly scoped to `<topic_prefix>/v1/#` for each client credential.
  3. Using short broker message expiry intervals and disabled retention for alerts.
  4. Never transmitting sensitive personal, medical, or payment data over RAD.

## Reporting Issues

Do not commit credentials, real broker hostnames, or captured event logs containing device identifiers. Report security findings privately through the repository maintainer before public disclosure.
