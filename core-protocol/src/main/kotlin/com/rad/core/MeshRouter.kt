package com.rad.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.random.Random

/**
 * Thread-safe deduplication, rate-limiting, anti-downgrade, and cross-transport
 * multi-hop relay engine (pure Kotlin, zero Android SDK imports).
 *
 * Rules:
 * - Drops self-echoes (`senderUuidHash == localUuidHash`) and duplicate `packetId`s (30 s TTL).
 * - Anti-downgrade: when `psk` is non-blank, rejects v1 packets outright and enforces
 *   `±maxClockSkewSeconds` replay window on v2 packets.
 * - Per-sender token-bucket rate limiting:
 *   - `PING`: max 1 accepted every [pingCooldownMs] (default 3 s), burst [pingBurst] (default 2).
 *   - `ACK` / `STOP`: never dropped unless flooding above [signalMaxPerSecond] (default 5/s).
 * - MQTT anti-storm bridge rule:
 *   - Packets received from [TransportId.MQTT] bridge locally, NEVER back to [TransportId.MQTT].
 *   - Local packets publish to [TransportId.MQTT] at most once.
 * - Voice frames are NEVER relayed and NEVER sent over [TransportId.BLE].
 */
class MeshRouter(
    private val localUuidHash: Int,
    private val scope: CoroutineScope,
    private val transports: List<TransportLayer>,
    private val onLocalControl: (ControlPacket, TransportId) -> Unit,
    private val onLocalVoice: (VoicePacket, TransportId) -> Unit,
    private val psk: String = "",
    private val mqttEnabled: Boolean = false,
    private val jitterMinMs: Long = 80L,
    private val jitterMaxMs: Long = 250L,
    private val dedupTtlMs: Long = RadProtocol.DEDUP_TTL_MS,
    private val maxClockSkewSeconds: Long = RadProtocol.DEFAULT_TIMESTAMP_SKEW_SECONDS,
    private val pingCooldownMs: Long = DEFAULT_PING_COOLDOWN_MS,
    private val pingBurst: Int = DEFAULT_PING_BURST,
    private val signalMaxPerSecond: Int = DEFAULT_SIGNAL_MAX_PER_SEC,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val packetIdGenerator: () -> Long = RadProtocol::nextPacketId,
) : TransportListener {

    private class TokenBucket(
        private val capacity: Double,
        private val refillPerMs: Double,
        initialTimeMs: Long,
    ) {
        private var tokens: Double = capacity
        var lastUpdateMs: Long = initialTimeMs
            private set

        fun tryConsume(nowMs: Long): Boolean {
            if (nowMs > lastUpdateMs) {
                val elapsed = nowMs - lastUpdateMs
                tokens = (tokens + elapsed * refillPerMs).coerceAtMost(capacity)
                lastUpdateMs = nowMs
            }
            return if (tokens >= 1.0) {
                tokens -= 1.0
                true
            } else {
                false
            }
        }
    }

    private class SenderLimiters(
        val pingBucket: TokenBucket,
        val signalBucket: TokenBucket,
    ) {
        fun lastSeenMs(): Long = maxOf(pingBucket.lastUpdateMs, signalBucket.lastUpdateMs)
    }

    private val dedupLock = Any()
    private val seenPackets = object : LinkedHashMap<Long, Long>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Long>?): Boolean {
            return size > MAX_SEEN_PACKETS
        }
    }

    private val rateLock = Any()
    private val senderLimiters = object : LinkedHashMap<Int, SenderLimiters>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, SenderLimiters>?): Boolean {
            return size > MAX_TRACKED_SENDERS
        }
    }

    private val _droppedSelfEchoCount = AtomicLong(0L)
    private val _droppedDuplicateCount = AtomicLong(0L)
    private val _droppedRateLimitCount = AtomicLong(0L)
    private val _droppedDowngradeCount = AtomicLong(0L)
    private val _droppedStaleCount = AtomicLong(0L)

    val droppedSelfEchoCount: Long get() = _droppedSelfEchoCount.get()
    val droppedDuplicateCount: Long get() = _droppedDuplicateCount.get()
    val droppedRateLimitCount: Long get() = _droppedRateLimitCount.get()
    val droppedDowngradeCount: Long get() = _droppedDowngradeCount.get()
    val droppedStaleCount: Long get() = _droppedStaleCount.get()

    @Volatile
    private var currentChannelId: Int = SlotPresets.ALL_CHANNEL_ID
    @Volatile
    private var currentSenderId: Int = 1
    @Volatile
    private var currentMode: LinkMode = LinkMode.AUTO
    @Volatile
    private var customPolicy: RoutePolicy? = null
    @Volatile
    private var running: Boolean = false

    data class RoutePolicy(
        val usesWifi: Boolean,
        val usesNearby: Boolean,
        val usesBle: Boolean,
        val usesMqtt: Boolean,
        val allowsVoice: Boolean,
        val allowsRelay: Boolean,
    )

    private var peerAggregateJob: Job? = null
    private val _totalPeerCount = MutableStateFlow(0)
    val totalPeerCount: StateFlow<Int> = _totalPeerCount.asStateFlow()

    private val _activeTransportBadges = MutableStateFlow<Set<TransportId>>(emptySet())
    val activeTransportBadges: StateFlow<Set<TransportId>> = _activeTransportBadges.asStateFlow()

    fun configure(channelId: Int, senderId: Int, mode: LinkMode) {
        val changed = mode != currentMode || customPolicy != null
        currentChannelId = channelId and 0xFF
        currentSenderId = senderId and 0xFF
        currentMode = mode
        customPolicy = null
        if (running && changed) {
            reconcileTransports()
        }
    }

    /** Configures an explicit transport routing policy (used by `:desktop` for AUTO/WIFI/NET). */
    fun configurePolicy(channelId: Int, senderId: Int, policy: RoutePolicy) {
        val changed = customPolicy != policy
        currentChannelId = channelId and 0xFF
        currentSenderId = senderId and 0xFF
        customPolicy = policy
        if (running && changed) {
            reconcileTransports()
        }
    }

    private fun allowsVoiceNow(): Boolean = customPolicy?.allowsVoice ?: currentMode.allowsVoice
    private fun allowsRelayNow(): Boolean = customPolicy?.allowsRelay ?: currentMode.allowsRelay

    fun start() {
        if (running) {
            reconcileTransports()
            return
        }
        running = true
        reconcileTransports()
        observePeerCounts()
    }

    fun stop() {
        running = false
        peerAggregateJob?.cancel()
        peerAggregateJob = null
        transports.forEach { it.stop() }
        _activeTransportBadges.value = emptySet()
        _totalPeerCount.value = 0
    }

    private fun buildOutgoingPacket(
        type: ControlMessageType,
        channelId: Int,
        senderId: Int,
    ): ControlPacket {
        val useV2 = psk.isNotBlank()
        val nowSec = if (useV2) clockMs() / 1000L else 0L
        return ControlPacket(
            type = type,
            ttl = RadProtocol.DEFAULT_TTL,
            channelId = channelId and 0xFF,
            senderId = senderId and 0xFF,
            packetId = packetIdGenerator(),
            senderUuidHash = localUuidHash,
            version = if (useV2) RadProtocol.PROTOCOL_V2 else RadProtocol.PROTOCOL_V1,
            timestampEpochSec = nowSec,
        )
    }

    fun sendLocalPing(
        channelId: Int = currentChannelId,
        senderId: Int = currentSenderId,
    ): ControlPacket {
        val packet = buildOutgoingPacket(ControlMessageType.PING, channelId, senderId)
        markSeen(packet.packetId)
        scope.launch(Dispatchers.IO) {
            val enabled = enabledTransports()
            // BLE runs its own timed advertise burst and MQTT must publish at most once.
            enabled.filter { it.id == TransportId.BLE || it.id == TransportId.MQTT }
                .forEach { it.sendControl(packet) }
            // Burst 3x spaced 100 ms apart on UDP / Nearby / other local transports.
            val burstTransports = enabled.filter { it.id != TransportId.BLE && it.id != TransportId.MQTT }
            repeat(RadProtocol.PING_BURST_COUNT) { idx ->
                burstTransports.forEach { it.sendControl(packet) }
                if (idx < RadProtocol.PING_BURST_COUNT - 1) {
                    delay(RadProtocol.PING_BURST_INTERVAL_MS)
                }
            }
        }
        return packet
    }

    fun sendLocalAck(
        channelId: Int = currentChannelId,
        senderId: Int = currentSenderId,
    ): ControlPacket {
        val packet = buildOutgoingPacket(ControlMessageType.ACK, channelId, senderId)
        markSeen(packet.packetId)
        scope.launch(Dispatchers.IO) {
            enabledTransports().forEach { it.sendControl(packet) }
        }
        return packet
    }

    fun sendLocalStop(
        channelId: Int = currentChannelId,
        senderId: Int = currentSenderId,
    ): ControlPacket {
        val packet = buildOutgoingPacket(ControlMessageType.STOP, channelId, senderId)
        markSeen(packet.packetId)
        scope.launch(Dispatchers.IO) {
            enabledTransports().forEach { it.sendControl(packet) }
        }
        return packet
    }

    /** Sends a voice frame strictly to enabled non-BLE transports. Never relays voice. */
    fun sendLocalVoice(packet: VoicePacket) {
        if (!allowsVoiceNow()) return
        enabledTransports()
            .filter { it.supportsVoice && it.id != TransportId.BLE }
            .forEach { it.sendVoice(packet) }
    }

    override fun onControlReceived(packet: ControlPacket, source: TransportId) {
        // 1. Self-echo suppression
        if (packet.senderUuidHash == localUuidHash) {
            _droppedSelfEchoCount.incrementAndGet()
            return
        }

        // 2. Anti-downgrade & replay-window checks when PSK is configured
        if (psk.isNotBlank()) {
            if (packet.version != RadProtocol.PROTOCOL_V2) {
                _droppedDowngradeCount.incrementAndGet()
                return
            }
            val nowSec = clockMs() / 1000L
            if (abs(nowSec - packet.timestampEpochSec) > maxClockSkewSeconds.coerceAtLeast(0L)) {
                _droppedStaleCount.incrementAndGet()
                return
            }
        }

        // 3. Deduplication check + insert (30 s TTL LRU)
        if (!markSeenIfNew(packet.packetId)) {
            _droppedDuplicateCount.incrementAndGet()
            return
        }

        // 4. Per-sender token-bucket rate limit
        if (!allowByRateLimit(packet)) {
            _droppedRateLimitCount.incrementAndGet()
            return
        }

        // 5. Local delivery if channel matches (or either side is ALL)
        if (RadProtocol.shouldAcceptChannel(packet.channelId, currentChannelId)) {
            onLocalControl(packet, source)
        }

        // 6. Cross-transport multi-hop relay with randomized jitter & MQTT anti-storm rule
        if (packet.ttl > 0 && allowsRelayNow() && running) {
            val forwarded = packet.withDecrementedTtl()
            val jitterMs = if (jitterMaxMs > jitterMinMs) {
                Random.nextLong(jitterMinMs, jitterMaxMs + 1)
            } else {
                jitterMinMs.coerceAtLeast(0L)
            }
            scope.launch(Dispatchers.IO) {
                if (jitterMs > 0L) delay(jitterMs)
                if (!running || !allowsRelayNow()) return@launch
                enabledTransports().forEach { transport ->
                    // Anti-storm: packet received from MQTT bridges locally, NEVER back to MQTT.
                    if (source == TransportId.MQTT && transport.id == TransportId.MQTT) {
                        return@forEach
                    }
                    transport.sendControl(forwarded)
                }
            }
        }
    }

    override fun onVoiceReceived(packet: VoicePacket, source: TransportId) {
        if (source == TransportId.BLE) return
        if (packet.senderUuidHash == localUuidHash) return
        if (!allowsVoiceNow()) return
        if (!RadProtocol.shouldAcceptChannel(packet.channelId, currentChannelId)) return
        onLocalVoice(packet, source)
    }

    private fun allowByRateLimit(packet: ControlPacket): Boolean {
        val now = clockMs()
        synchronized(rateLock) {
            val iter = senderLimiters.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (now - entry.value.lastSeenMs() > LIMITER_IDLE_EVICT_MS) {
                    iter.remove()
                }
            }

            val limiters = senderLimiters.getOrPut(packet.senderUuidHash) {
                SenderLimiters(
                    pingBucket = TokenBucket(
                        capacity = pingBurst.coerceAtLeast(1).toDouble(),
                        refillPerMs = 1.0 / pingCooldownMs.coerceAtLeast(1L).toDouble(),
                        initialTimeMs = now,
                    ),
                    signalBucket = TokenBucket(
                        capacity = signalMaxPerSecond.coerceAtLeast(1).toDouble(),
                        refillPerMs = signalMaxPerSecond.coerceAtLeast(1).toDouble() / 1000.0,
                        initialTimeMs = now,
                    ),
                )
            }

            return when (packet.type) {
                ControlMessageType.PING -> limiters.pingBucket.tryConsume(now)
                ControlMessageType.ACK, ControlMessageType.STOP -> limiters.signalBucket.tryConsume(now)
            }
        }
    }

    private fun reconcileTransports() {
        val activeIds = mutableSetOf<TransportId>()
        for (transport in transports) {
            val shouldRun = isTransportEnabledForMode(transport.id, currentMode)
            if (shouldRun && running) {
                transport.start(this)
                if (transport.isAvailable) {
                    activeIds.add(transport.id)
                }
            } else {
                transport.stop()
            }
        }
        _activeTransportBadges.value = activeIds
    }

    private fun enabledTransports(): List<TransportLayer> {
        return transports.filter { isTransportEnabledForMode(it.id, currentMode) && it.isAvailable }
    }

    private fun isTransportEnabledForMode(id: TransportId, mode: LinkMode): Boolean {
        val policy = customPolicy
        if (policy != null) {
            return when (id) {
                TransportId.UDP -> policy.usesWifi
                TransportId.NEARBY -> policy.usesNearby
                TransportId.BLE -> policy.usesBle
                TransportId.MQTT -> policy.usesMqtt && mqttEnabled
                TransportId.FAKE -> true
            }
        }
        return when (id) {
            TransportId.UDP -> mode.usesWifi
            TransportId.NEARBY -> mode.usesNearby
            TransportId.BLE -> mode.usesBle
            TransportId.MQTT -> mqttEnabled
            TransportId.FAKE -> true
        }
    }

    private fun observePeerCounts() {
        peerAggregateJob?.cancel()
        if (transports.isEmpty()) return
        peerAggregateJob = scope.launch {
            combine(transports.map { it.peerCountFlow }) { counts ->
                var total = 0
                val badges = mutableSetOf<TransportId>()
                transports.forEachIndexed { i, transport ->
                    val enabled = isTransportEnabledForMode(transport.id, currentMode)
                    if (enabled) {
                        total += counts[i].coerceAtLeast(0)
                        if (transport.isAvailable) badges.add(transport.id)
                    }
                }
                total to badges
            }.collect { (total, badges) ->
                _totalPeerCount.value = total
                _activeTransportBadges.value = badges
            }
        }
    }

    private fun markSeen(packetId: Long) {
        val now = clockMs()
        synchronized(dedupLock) {
            pruneExpiredLocked(now)
            seenPackets[packetId] = now
        }
    }

    private fun markSeenIfNew(packetId: Long): Boolean {
        val now = clockMs()
        synchronized(dedupLock) {
            pruneExpiredLocked(now)
            if (seenPackets.containsKey(packetId)) return false
            seenPackets[packetId] = now
            return true
        }
    }

    private fun pruneExpiredLocked(now: Long) {
        val iter = seenPackets.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (now - entry.value > dedupTtlMs) {
                iter.remove()
            }
        }
    }

    companion object {
        private const val MAX_SEEN_PACKETS = 512
        private const val MAX_TRACKED_SENDERS = 512
        private const val LIMITER_IDLE_EVICT_MS = 10 * 60 * 1000L
        const val DEFAULT_PING_COOLDOWN_MS = 3_000L
        const val DEFAULT_PING_BURST = 2
        const val DEFAULT_SIGNAL_MAX_PER_SEC = 5
    }
}
