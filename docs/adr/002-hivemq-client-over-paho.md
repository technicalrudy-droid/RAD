# ADR 002: HiveMQ MQTT Client Over Eclipse Paho

- **Status:** Accepted (for optional MQTT relay activation)
- **Date:** 2027-01-01

## Context

The optional internet relay fallback targets TLS MQTT brokers such as EMQX Serverless on port `8883`. The repository currently ships `InternetRelayTransport` as a disabled stub (`ENABLE_INTERNET_RELAY = false`) so builds remain strictly offline with zero extra runtime dependencies when `MQTT_*` keys are blank.

## Decision

When activating the real TLS MQTT client implementation, standardize on `hivemq-mqtt-client` (modern async/reactive API, TLS 1.3 support, maintained Java 17 compatibility) rather than legacy Eclipse Paho (`org.eclipse.paho.android.service`).

## Consequences

- **Benefits:** Avoids Paho's unmaintained Android service wrapper (`PendingIntent` mutability crashes on Android 12+ and `LocalBroadcastManager` deprecation). Works cleanly inside both Android and JVM desktop clients.
- **Trade-offs:** Larger transitive dependency footprint (Netty/RxJava) than a minimal raw socket client when enabled.
- **Current State:** Kept out of `:app` dependencies until the stub in `InternetRelayTransport.kt` is flipped on, preserving fast offline builds and a small APK.
