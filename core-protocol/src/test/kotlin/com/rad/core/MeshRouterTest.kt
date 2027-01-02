package com.rad.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshRouterTest {

    @Test
    fun dropsSelfEchoAndDuplicates_andRelaysHighCustomSlots() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val udp = FakeTransportLayer(id = TransportId.UDP, supportsVoice = true)
            val ble = FakeTransportLayer(id = TransportId.BLE, supportsVoice = false)
            val received = mutableListOf<ControlPacket>()

            val router = MeshRouter(
                localUuidHash = 1001,
                scope = scope,
                transports = listOf(udp, ble),
                onLocalControl = { pkt, _ -> synchronized(received) { received.add(pkt) } },
                onLocalVoice = { _, _ -> },
                jitterMinMs = 0L,
                jitterMaxMs = 0L,
            )
            router.configure(0, 1, LinkMode.AUTO)
            router.start()

            udp.injectControl(ControlPacket(ControlMessageType.PING, 3, 0, 1, 77L, 1001))
            delay(40L)
            assertEquals(0, received.size)
            assertEquals(1L, router.droppedSelfEchoCount)

            val remotePing = ControlPacket(ControlMessageType.PING, 3, 42, 88, 88L, 2002)
            udp.injectControl(remotePing)
            ble.injectControl(remotePing)
            delay(60L)

            assertEquals(1, received.size)
            assertEquals(42, received[0].channelId)
            assertEquals(88, received[0].senderId)
            assertEquals(1L, router.droppedDuplicateCount)
            assertEquals(2, udp.sentControls[0].ttl)
            assertEquals(2, ble.sentControls[0].ttl)

            udp.injectControl(remotePing.copy(packetId = 99L, ttl = 0))
            delay(50L)
            assertEquals(2, received.size)
            assertEquals(1, udp.sentControls.size)
            assertEquals(1, ble.sentControls.size)

            router.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun antiDowngradeAndReplayWindow_dropV1AndStaleV2WhenPskSet() = runBlocking {
        val nowMs = 1_767_268_800_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val udp = FakeTransportLayer(id = TransportId.UDP, supportsVoice = true)
            val received = mutableListOf<ControlPacket>()

            val router = MeshRouter(
                localUuidHash = 1001,
                scope = scope,
                transports = listOf(udp),
                onLocalControl = { pkt, _ -> synchronized(received) { received.add(pkt) } },
                onLocalVoice = { _, _ -> },
                psk = "shared-psk-99",
                jitterMinMs = 0L,
                jitterMaxMs = 0L,
                clockMs = { nowMs },
            )
            router.configure(0, 1, LinkMode.WIFI)
            router.start()

            udp.injectControl(ControlPacket(ControlMessageType.PING, 3, 0, 1, 1L, 2002, RadProtocol.PROTOCOL_V1))
            udp.injectControl(ControlPacket(ControlMessageType.PING, 3, 0, 1, 2L, 2002, RadProtocol.PROTOCOL_V2, (nowMs / 1000L) - 125L))
            udp.injectControl(ControlPacket(ControlMessageType.PING, 3, 0, 1, 3L, 2002, RadProtocol.PROTOCOL_V2, nowMs / 1000L))
            delay(40L)

            assertEquals(1, received.size)
            assertEquals(3L, received[0].packetId)
            assertEquals(1L, router.droppedDowngradeCount)
            assertEquals(1L, router.droppedStaleCount)

            val localPing = router.sendLocalPing()
            assertEquals(RadProtocol.PROTOCOL_V2, localPing.version)
            router.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun perSenderRateLimiter_dropsPingFloodsButAllowsSignalsUntilFlood() = runBlocking {
        var nowMs = 10_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val udp = FakeTransportLayer(id = TransportId.UDP, supportsVoice = true)
            val received = mutableListOf<ControlPacket>()

            val router = MeshRouter(
                localUuidHash = 1001,
                scope = scope,
                transports = listOf(udp),
                onLocalControl = { pkt, _ -> synchronized(received) { received.add(pkt) } },
                onLocalVoice = { _, _ -> },
                jitterMinMs = 0L,
                jitterMaxMs = 0L,
                clockMs = { nowMs },
            )
            router.configure(0, 1, LinkMode.WIFI)
            router.start()

            for (i in 1L..3L) udp.injectControl(ControlPacket(ControlMessageType.PING, 3, 0, 1, i, 2002))
            assertEquals(2, received.size)
            assertEquals(1L, router.droppedRateLimitCount)

            udp.injectControl(ControlPacket(ControlMessageType.PING, 3, 0, 2, 10L, 3003))
            assertEquals(3, received.size)

            nowMs += 3_000L
            udp.injectControl(ControlPacket(ControlMessageType.PING, 3, 0, 1, 4L, 2002))
            assertEquals(4, received.size)

            for (i in 20L..25L) {
                val type = if (i % 2L == 0L) ControlMessageType.ACK else ControlMessageType.STOP
                udp.injectControl(ControlPacket(type, 3, 0, 1, i, 2002))
            }
            assertEquals(9, received.size)
            assertEquals(2L, router.droppedRateLimitCount)
            router.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun mqttAntiStorm_bridgesLocallyWithoutEchoingBackAndPublishesLocalPingOnce() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val udp = FakeTransportLayer(id = TransportId.UDP, supportsVoice = true)
            val ble = FakeTransportLayer(id = TransportId.BLE, supportsVoice = false)
            val mqtt = FakeTransportLayer(id = TransportId.MQTT, supportsVoice = false)
            val received = mutableListOf<ControlPacket>()

            val router = MeshRouter(
                localUuidHash = 1001,
                scope = scope,
                transports = listOf(udp, ble, mqtt),
                onLocalControl = { pkt, _ -> synchronized(received) { received.add(pkt) } },
                onLocalVoice = { _, _ -> },
                mqttEnabled = true,
                jitterMinMs = 0L,
                jitterMaxMs = 0L,
            )
            router.configure(0, 1, LinkMode.AUTO)
            router.start()

            mqtt.injectControl(ControlPacket(ControlMessageType.PING, 3, 0, 2, 500L, 9009), source = TransportId.MQTT)
            delay(80L)
            assertEquals(1, received.size)
            assertEquals(1, udp.sentControls.size)
            assertEquals(1, ble.sentControls.size)
            assertEquals(0, mqtt.sentControls.size)

            router.sendLocalPing()
            delay(350L)
            assertEquals(1, mqtt.sentControls.size)
            assertEquals(4, udp.sentControls.size)
            assertEquals(2, ble.sentControls.size)
            router.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun voiceNeverSentOverBleAndNeverRelayed() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val udp = FakeTransportLayer(id = TransportId.UDP, supportsVoice = true)
            val nearby = FakeTransportLayer(id = TransportId.NEARBY, supportsVoice = true)
            val ble = FakeTransportLayer(id = TransportId.BLE, supportsVoice = false)
            var rxVoiceCount = 0

            val router = MeshRouter(
                localUuidHash = 1001,
                scope = scope,
                transports = listOf(udp, nearby, ble),
                onLocalControl = { _, _ -> },
                onLocalVoice = { _, _ -> rxVoiceCount++ },
                jitterMinMs = 0L,
                jitterMaxMs = 0L,
            )
            router.configure(0, 1, LinkMode.AUTO)
            router.start()

            router.sendLocalVoice(VoicePacket(1, 1, 1001, 1, VoiceCodec.ADPCM4, ByteArray(160)))
            assertEquals(1, udp.sentVoices.size)
            assertEquals(1, nearby.sentVoices.size)
            assertEquals(0, ble.sentVoices.size)

            udp.injectVoice(VoicePacket(1, 3, 3003, 2, VoiceCodec.ADPCM4, ByteArray(160)))
            assertEquals(1, rxVoiceCount)
            assertTrue(udp.sentVoices.size == 1 && nearby.sentVoices.size == 1 && ble.sentVoices.size == 0)
            router.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun dedupCacheExpiresEntriesAfterTtl() = runBlocking {
        var now = 1_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val udp = FakeTransportLayer(id = TransportId.UDP, supportsVoice = true)
            val received = mutableListOf<ControlPacket>()

            val router = MeshRouter(
                localUuidHash = 1001,
                scope = scope,
                transports = listOf(udp),
                onLocalControl = { pkt, _ -> synchronized(received) { received.add(pkt) } },
                onLocalVoice = { _, _ -> },
                jitterMinMs = 0L,
                jitterMaxMs = 0L,
                dedupTtlMs = 30_000L,
                clockMs = { now },
            )
            router.configure(0, 1, LinkMode.WIFI)
            router.start()

            val pkt = ControlPacket(ControlMessageType.PING, 3, 0, 1, 555L, 4004)
            udp.injectControl(pkt)
            now += 10_000L
            udp.injectControl(pkt)
            assertEquals(1, received.size)

            now += 25_000L
            udp.injectControl(pkt)
            assertEquals(2, received.size)
            router.stop()
        } finally {
            scope.cancel()
        }
    }
}
