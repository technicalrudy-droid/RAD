package com.rad.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RadProtocolTest {

    private val testPsk = "test-shared-secret-2027"
    private val fixedNowSec = 1_767_268_800L

    @Test
    fun slotSanitization_uppercasesStripsInvalidAndCapsAt6() {
        assertEquals("CREW-1", SlotPresets.sanitizeAlias("  crew-!1@# "))
        assertEquals("CREW1", SlotPresets.sanitizeAlias("  crew_!1@# "))
        assertEquals("ABCDEF", SlotPresets.sanitizeAlias("abcdefghij"))
        assertNull(SlotPresets.sanitizeAlias("   "))
        assertNull(SlotPresets.sanitizeAlias("!@#$%"))

        assertEquals("CH7", SlotEntry(7, "!!!").displayLabel(SlotKind.CHANNEL))
        assertEquals("ID4", SlotEntry(4, null).displayLabel(SlotKind.SENDER))
        assertEquals("ALL", SlotEntry(0, "NOPE").displayLabel(SlotKind.CHANNEL))
    }

    @Test
    fun slotPresets_enforcesDeleteRulesGapFillAndSerialization() {
        val channels = SlotPresets.defaultChannels()
        assertEquals(listOf(0, 1, 2, 3), channels.map { it.id })

        // ALL (0) cannot be deleted
        assertFalse(SlotPresets.canDelete(channels, SlotKind.CHANNEL, 0))
        val (sameCh, chAfterAttempt) = SlotPresets.delete(channels, SlotKind.CHANNEL, 0, 0)
        assertEquals(4, sameCh.size)
        assertEquals(0, chAfterAttempt)

        // Delete active CH2 -> falls back to ALL (0) and nextUnusedId fills gap (2)
        val (afterDel2, activeFallback) = SlotPresets.delete(channels, SlotKind.CHANNEL, 2, 2)
        assertEquals(0, activeFallback)
        assertEquals(2, SlotPresets.nextUnusedId(afterDel2))

        val (withGapFilled, added) = SlotPresets.addNext(afterDel2, SlotKind.CHANNEL, "base")
        assertEquals(2, added?.id)
        assertEquals("BASE", added?.alias)

        // Serialize / deserialize round-trip
        val raw = SlotPresets.serialize(withGapFilled, SlotKind.CHANNEL)
        val restored = SlotPresets.deserialize(raw, SlotKind.CHANNEL)
        assertEquals(withGapFilled.map { it.id to it.alias }, restored.map { it.id to it.alias })

        // Corrupt / empty input recovers cleanly to defaults
        assertEquals(SlotPresets.defaultChannels(), SlotPresets.deserialize("", SlotKind.CHANNEL))
        assertEquals(SlotPresets.defaultChannels(), SlotPresets.deserialize("abc,999,-1", SlotKind.CHANNEL))
        assertEquals(SlotPresets.defaultSenders(), SlotPresets.deserialize("0,bad,300", SlotKind.SENDER))

        // Cannot delete final remaining sender ID
        val singleSender = listOf(SlotEntry(4))
        assertFalse(SlotPresets.canDelete(singleSender, SlotKind.SENDER, 4))
        val (afterLastAttempt, sidAfter) = SlotPresets.delete(singleSender, SlotKind.SENDER, 4, 4)
        assertEquals(listOf(SlotEntry(4)), afterLastAttempt)
        assertEquals(4, sidAfter)

        // Unknown incoming high byte renders safely
        assertEquals("CH150", SlotPresets.resolveLabel(channels, SlotKind.CHANNEL, 150))
        assertEquals("ID0", SlotPresets.resolveLabel(SlotPresets.defaultSenders(), SlotKind.SENDER, 0))
        assertEquals("ID220", SlotPresets.resolveLabel(SlotPresets.defaultSenders(), SlotKind.SENDER, 220))
    }

    @Test
    fun v1AndV2ControlPackets_roundTripHighCustomSlots42And88() {
        val v1Orig = ControlPacket(
            type = ControlMessageType.PING,
            ttl = 3,
            channelId = 42,
            senderId = 88,
            packetId = 0x1122334455667788L,
            senderUuidHash = 0x0A0B0C0D,
            version = RadProtocol.PROTOCOL_V1,
        )
        val v1Bytes = RadProtocol.encodeControl(v1Orig, psk = "")
        assertEquals(16, v1Bytes.size)
        assertEquals(v1Orig, RadProtocol.decodeControl(v1Bytes, psk = ""))

        val v2Orig = ControlPacket(
            type = ControlMessageType.PING,
            ttl = 3,
            channelId = 255,
            senderId = 150,
            packetId = 0x0102030405060708L,
            senderUuidHash = 0x0F1E2D3C,
            version = RadProtocol.PROTOCOL_V2,
            timestampEpochSec = fixedNowSec,
        )
        val v2Bytes = RadProtocol.encodeControl(v2Orig, psk = testPsk, nowEpochSec = fixedNowSec)
        assertEquals(24, v2Bytes.size)
        assertTrue(v2Bytes.size <= RadProtocol.BLE_MAX_MANUFACTURER_PAYLOAD)
        val v2Decoded = RadProtocol.decodeControl(v2Bytes, psk = testPsk, nowEpochSec = fixedNowSec + 10L)
        assertEquals(v2Orig, v2Decoded)
        assertEquals("CH255", SlotPresets.defaultLabel(SlotKind.CHANNEL, v2Decoded!!.channelId))
        assertEquals("ID150", SlotPresets.defaultLabel(SlotKind.SENDER, v2Decoded.senderId))
    }

    @Test
    fun v2ControlPacket_hmacSurvivesTtlDecrementFrom3To0() {
        val original = ControlPacket(
            type = ControlMessageType.PING,
            ttl = 3,
            channelId = 12,
            senderId = 4,
            packetId = -9876543210123456L,
            senderUuidHash = 0x44556677,
            timestampEpochSec = fixedNowSec,
        )
        val wire = RadProtocol.encodeControl(original, psk = testPsk, nowEpochSec = fixedNowSec)

        for (ttl in 3 downTo 0) {
            val hopped = wire.copyOf()
            val msgType = hopped[1].toInt() and 0x0F
            hopped[1] = ((ttl shl 4) or msgType).toByte()
            val decoded = RadProtocol.decodeControl(hopped, psk = testPsk, nowEpochSec = fixedNowSec)
            assertNotNull("Expected valid HMAC for TTL=$ttl", decoded)
            assertEquals(ttl, decoded!!.ttl)
            assertEquals(RadProtocol.DEFAULT_TTL - ttl, decoded.hopCount)
        }
    }

    @Test
    fun v2ControlPacket_rejectsFlipInAnyAuthenticatedByte() {
        val original = ControlPacket(
            type = ControlMessageType.ACK,
            ttl = 3,
            channelId = 1,
            senderId = 2,
            packetId = 0x123456789ABCDEF0L,
            senderUuidHash = 0x22334455,
            timestampEpochSec = fixedNowSec,
        )
        val wire = RadProtocol.encodeControl(original, psk = testPsk, nowEpochSec = fixedNowSec)
        for (idx in wire.indices) {
            val tampered = wire.copyOf()
            tampered[idx] = (tampered[idx].toInt() xor 0x01).toByte()
            assertNull("Expected rejection when flipping byte $idx", RadProtocol.decodeControl(tampered, psk = testPsk, nowEpochSec = fixedNowSec))
        }
    }

    @Test
    fun v2ControlPacket_enforcesReplayWindowAndAntiDowngrade() {
        val v1Pkt = ControlPacket(ControlMessageType.PING, 3, 0, 1, 100L, 200)
        val v1Bytes = RadProtocol.encodeControl(v1Pkt, psk = "")
        assertNull(RadProtocol.decodeControl(v1Bytes, psk = testPsk, nowEpochSec = fixedNowSec))

        val forcedV2 = RadProtocol.encodeControl(v1Pkt, psk = testPsk, nowEpochSec = fixedNowSec)
        assertEquals(24, forcedV2.size)
        assertNull(RadProtocol.decodeControl(forcedV2, psk = "", nowEpochSec = fixedNowSec))
        assertNull(RadProtocol.decodeControl(forcedV2, psk = "wrong-psk", nowEpochSec = fixedNowSec))
        assertNotNull(RadProtocol.decodeControl(forcedV2, psk = testPsk, nowEpochSec = fixedNowSec + 120L))
        assertNotNull(RadProtocol.decodeControl(forcedV2, psk = testPsk, nowEpochSec = fixedNowSec - 120L))
        assertNull(RadProtocol.decodeControl(forcedV2, psk = testPsk, nowEpochSec = fixedNowSec + 121L))
        assertNull(RadProtocol.decodeControl(forcedV2, psk = testPsk, nowEpochSec = fixedNowSec - 121L))
    }

    @Test
    fun controlPacket_rejectsMalformedSizesTtlAndTypes() {
        assertNull(RadProtocol.decodeControl(ByteArray(0)))
        assertNull(RadProtocol.decodeControl(ByteArray(15)))
        assertNull(RadProtocol.decodeControl(ByteArray(17)))
        assertNull(RadProtocol.decodeControl(ByteArray(16) { 0x00 }))

        val validV1 = RadProtocol.encodeControl(ControlPacket(ControlMessageType.PING, 3, 0, 1, 1L, 42))
        assertNull(RadProtocol.decodeControl(validV1.copyOf().apply { this[1] = ((15 shl 4) or 1).toByte() }))
        assertNull(RadProtocol.decodeControl(validV1.copyOf().apply { this[1] = ((3 shl 4) or 0).toByte() }))
        assertNull(RadProtocol.decodeControl(validV1.copyOf().apply { this[1] = ((3 shl 4) or 9).toByte() }))
    }

    @Test
    fun fuzzDecoder_neverThrowsAcrossRandomLengthsAndPayloads() {
        val rng = Random(42)
        repeat(1500) {
            val len = rng.nextInt(0, 65)
            val buf = rng.nextBytes(len)
            RadProtocol.decodeControl(buf, len, psk = "")
            RadProtocol.decodeControl(buf, len, psk = testPsk, nowEpochSec = fixedNowSec)
            RadProtocol.decodeVoice(buf, len)
            VoiceChunker.unpack(buf, len)
            ImaAdpcmCodec.decodeFrame(buf, 0, len)
            ImaAdpcmCodec.pcmBytesToShorts(buf, 0, len)
        }
    }

    @Test
    fun voicePacket_roundTripsHighSlotIdsAndRejectsZeroLengthPayload() {
        val payload = ByteArray(160) { i -> (i * 3).toByte() }
        val pkt = VoicePacket(
            channelId = 42,
            senderId = 180,
            senderUuidHash = 0x55AA1234,
            sequenceNumber = 65535,
            codec = VoiceCodec.ADPCM4,
            payload = payload,
        )
        val bytes = RadProtocol.encodeVoice(pkt)
        assertEquals(170, bytes.size)

        val decoded = RadProtocol.decodeVoice(bytes)
        assertNotNull(decoded)
        decoded!!
        assertEquals(42, decoded.channelId)
        assertEquals(180, decoded.senderId)
        assertEquals(65535, decoded.sequenceNumber)
        assertArrayEquals(payload, decoded.copyPayloadBytes())

        assertNull(RadProtocol.decodeVoice(bytes, length = RadProtocol.VOICE_HEADER_SIZE))
        assertNull(RadProtocol.decodeVoice(bytes, length = 5))
    }

    @Test
    fun channelFiltering_acceptsAllOrExactMatchOnly() {
        assertTrue(RadProtocol.shouldAcceptChannel(0, 42))
        assertTrue(RadProtocol.shouldAcceptChannel(42, 0))
        assertTrue(RadProtocol.shouldAcceptChannel(15, 15))
        assertFalse(RadProtocol.shouldAcceptChannel(1, 3))
    }

    @Test
    fun pixelGlyphs_includingEditPenAndCloseX_areRectangular() {
        val allGlyphs = listOf(
            PixelGlyphs.EDIT_PEN,
            PixelGlyphs.CLOSE_X,
            PixelGlyphs.PIXEL_DOT,
            PixelGlyphs.SPEAKER_MUTED,
            PixelGlyphs.WALKIE_RADIO,
        )
        for (grid in allGlyphs) {
            val w = grid.first().length
            assertTrue(w > 0)
            for (row in grid) {
                assertEquals(w, row.length)
                assertTrue(row.all { it == '#' || it == '.' })
            }
        }
    }
}
