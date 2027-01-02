# ADR 001: Pure-Kotlin IMA-ADPCM Over Opus

- **Status:** Accepted
- **Date:** 2027-01-01

## Context

RAD requires low-bandwidth push-to-talk (PTT) audio at 8 kHz mono over local Wi-Fi UDP, Nearby Connections, and optional batched MQTT chunks. The project intentionally avoids heavy native build toolchains so contributors can build with standard JDK + Gradle tooling across Windows, Linux, and CI runners.

## Decision

Use a self-contained, pure-Kotlin 4-bit IMA-ADPCM codec (`ImaAdpcmCodec` in `:core-protocol`) with per-frame predictor/step-index reset instead of bundling native `libopus` via NDK/CMake.

## Consequences

- **Benefits:** Zero NDK/C++ setup, zero per-ABI `.so` bloat, identical codec shared in `:core-protocol` and mirrored in `desktop-rust/` (verified via `protocol-vectors/vectors.json`), and simple unit/fuzz testing. Resetting state per 40 ms frame prevents packet-loss drift.
- **Trade-offs:** 4:1 compression (`128 kbps -> 32 kbps`) yields lower speech quality and higher bitrate than Opus (`6–16 kbps`). Noise resilience is lower in very loud venues.
- **Mitigation:** Keep `VoiceCodec` extensible in the 10-byte voice header so another codec ID can be added later if field testing justifies the native dependency.
