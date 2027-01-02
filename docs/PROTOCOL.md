# RAD Wire Protocol Specification

All multi-byte integer fields are encoded in big-endian (network) byte order unless stated otherwise. Implementation source of truth lives in `:core-protocol` (`com.rad.core`).

## Ports and Identifiers

| Constant | Value | Notes |
| --- | --- | --- |
| UDP Control Port | `45678` | Fixed 16 B (`v1`) or 24 B (`v2`) datagrams |
| UDP Voice Port | `45679` | 10-byte header + encoded audio frame |
| Nearby Service ID | `com.rad.app.mesh` | `Strategy.P2P_CLUSTER`, `Payload.Type.BYTES` only |
| BLE Company ID | `0xFFFF` | Bluetooth SIG reserved test/internal company ID |
| Default `TTL` | `3` | Maximum allowed `TTL` on wire is `7` |
| Dedup Window | `30 s` | LRU cache (`seenPackets`, max 512 entries) |

## Generic 1-Byte Numeric Slots (`0..255`)

Aliases are **local-only** (never sent over the wire). Peers render the unsigned byte using their own saved alias or default generic label:

| Field | Byte | Wire Range | Default Mapping |
| --- | --- | --- | --- |
| `channelId` | Byte `2` (ctrl), Byte `1` (voice) | `0..255` | `0 = ALL` (broadcast, pinned), `1..99 = CH1..CH99` (starter: `ALL`, `CH1`–`CH3`), unknown `100..255 = CH<byte>` |
| `senderId` | Byte `3` (ctrl), Byte `2` (voice) | `0..255` | `1..99 = ID1..ID99` (starter: `ID1`–`ID4`; Android defaults to `ID1`, Desktop to `ID2`), legacy `0 = ID0`, unknown `100..255 = ID<byte>` |

### Control Message Types (bits `0..3` of `Byte 1`)

| Code | Name |
| --- | --- |
| `1` | `PING` |
| `2` | `ACK` |
| `3` | `STOP` |

### Voice Codec IDs

| Code | Name | Format |
| --- | --- | --- |
| `0` | `PCM8K` | 8 kHz, 16-bit signed little-endian mono |
| `1` | `ADPCM4` | 8 kHz, 4-bit IMA-ADPCM mono (low nibble first) |

## Legacy 31-Byte BLE Advertising Budget

| Segment | Bytes | Purpose |
| --- | --- | --- |
| Flags AD structure | `3` | `0x02, 0x01, <flags>` |
| Manufacturer AD header | `4` | `len` (1 B) + type `0xFF` (1 B) + company ID `0xFFFF` (2 B) |
| Custom payload budget | `24` | Exact fit for `v2` (`24 B`) or `v1` (`16 B`) |
| **Total** | **31** | Matches Android legacy `AdvertiseData` limit |

## Control Packet `v1` (Unsigned, 16 Bytes Fixed)

| Offset | Size | Field | Description |
| --- | --- | --- | --- |
| `0` | `1` | `magic` | Fixed `0x51` |
| `1` | `1` | `ttl \| type` | Bits `4..7`: `TTL` (`0..7`); bits `0..3`: message type (`1..3`) |
| `2` | `1` | `channelId` | Unsigned `0..255` (`0 = ALL`) |
| `3` | `1` | `senderId` | Unsigned `0..255` |
| `4` | `8` | `packetId` | Random 64-bit non-zero identifier |
| `12` | `4` | `senderUuidHash` | 32-bit FNV-1a hash of persistent device UUID (non-zero) |

## Control Packet `v2` (Authenticated, 24 Bytes Fixed)

| Offset | Size | Field | Description |
| --- | --- | --- | --- |
| `0` | `1` | `magic` | Fixed `0x52` |
| `1` | `1` | `ttl \| type` | Bits `4..7`: `TTL` (`0..7`, zeroed before HMAC); bits `0..3`: message type (`1..3`) |
| `2` | `1` | `channelId` | Unsigned `0..255` (`0 = ALL`) |
| `3` | `1` | `senderId` | Unsigned `0..255` |
| `4` | `8` | `packetId` | Random 64-bit non-zero identifier |
| `12` | `4` | `senderUuidHash` | 32-bit FNV-1a hash of persistent device UUID (non-zero) |
| `16` | `4` | `timestamp` | Unsigned 32-bit big-endian Unix epoch seconds |
| `20` | `4` | `hmacTag` | First 4 bytes of `HMAC-SHA256(key, frame[0..19] with frame[1] &= 0x0F)` |

## MQTT Topics & Voice Chunk Batching

- Control wildcard subscription: `<prefix>/v1/ctrl/+` (QoS 1), published per numeric channel ID (`<prefix>/v1/ctrl/<chId>`).
- Voice wildcard subscription: `<prefix>/v1/voice/+` (QoS 0), published per numeric channel ID (`<prefix>/v1/voice/<chId>`).
- Batched chunk (`VoiceChunker`): `5 x 40 ms` IMA-ADPCM frames (`11 + 5 * (2 + 160) = 821 B`, `5 TPS`).
