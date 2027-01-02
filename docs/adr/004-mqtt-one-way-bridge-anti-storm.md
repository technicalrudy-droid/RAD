# ADR 004: One-Way MQTT Anti-Storm Bridge Rule

- **Status:** Accepted
- **Date:** 2027-01-01

## Context

Devices on an event floor may simultaneously run local mesh transports (`UDP`, `NEARBY`, `BLE`) and an optional TLS `MQTT` fallback. If every bridge phone republished incoming MQTT messages back onto MQTT after a local hop, a single `PING` would trigger an amplification storm and exhaust broker message quotas (such as EMQX Serverless's `10 TPS` cap).

## Decision

Enforce two strict routing invariants in `MeshRouter`:

1. A control packet received from `TransportId.MQTT` is delivered locally and relayed to enabled local transports (`UDP`, `NEARBY`, `BLE`), **never** back to `TransportId.MQTT`.
2. A locally originated control packet is published to `TransportId.MQTT` **at most once** (no 3x `PING` burst over MQTT), and cross-transport dedup (`seenPackets`, 30 s LRU) suppresses re-publishes of already-seen `packetId` values.

## Consequences

- **Benefits:** Eliminates MQTT echo loops across multi-bridge deployments, reduces broker TPS usage by ~3x on local `PING` bursts, and keeps the rule verifiable via pure-JVM unit tests.
- **Trade-offs:** Remote MQTT-only peers rely on their own broker subscription to receive a message once rather than expecting mesh relays to re-broadcast it over MQTT.
