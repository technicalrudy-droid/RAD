# ADR 003: Legacy BLE Advertising Over GATT Connections

- **Status:** Accepted
- **Date:** 2027-01-01

## Context

Event staff carry mixed Android devices across venues where pairing, GATT connection slots, and background reconnection overhead fail under crowd density and locked screens. Only tiny control signals (`PING`, `ACK`, `STOP`) need to traverse BLE; audio never uses BLE.

## Decision

Use non-connectable legacy BLE Manufacturer Specific Data advertisements (company ID `0xFFFF`, `<= 24` bytes custom payload inside the 31-byte AD budget) with explicit `ScanFilter` matching on the protocol magic byte (`0x52` when `EVENT_PSK` is set, `0x51` when blank). Do not open GATT connections.

## Consequences

- **Benefits:** Zero pairing UX, unbounded broadcast fan-out, works across locked screens on Android with an explicit `ScanFilter`, and fits authenticated `v2` control packets (24 B exact fit).
- **Trade-offs:** Strictly limited to 24 custom bytes (`3 B` flags + `4 B` AD header + `24 B` payload = `31 B`), forces a 4-byte truncated HMAC-SHA256 tag in `v2`, and relies on burst duration (~3 s for `PING`) rather than delivery acknowledgements.
- **Mitigation:** Pair BLE with `MeshRouter` multi-hop relay (`TTL = 3`) and concurrent Wi-Fi UDP / Nearby P2P transports in `AUTO` mode.
