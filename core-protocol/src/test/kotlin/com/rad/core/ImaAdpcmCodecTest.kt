package com.rad.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin

class ImaAdpcmCodecTest {

    @Test
    fun adpcmFrame_silenceDecodesWithoutDriftOrOverflow() {
        val silence = ShortArray(RadProtocol.VOICE_FRAME_SAMPLES)
        val encoded = ImaAdpcmCodec.encodeFrame(silence)
        assertEquals(160, encoded.size)
        val decoded = ImaAdpcmCodec.decodeFrame(encoded)
        assertEquals(silence.size, decoded.size)
        for (s in decoded) {
            assertTrue("Expected near-silence sample, got $s", abs(s.toInt()) <= 2)
        }
    }

    @Test
    fun adpcmFrame_compresses40msSineWithGoodSnr() {
        val sampleCount = RadProtocol.VOICE_FRAME_SAMPLES
        val input = ShortArray(sampleCount) { i ->
            (sin(2.0 * PI * 440.0 * i / RadProtocol.VOICE_SAMPLE_RATE_HZ) * 18000.0)
                .toInt()
                .toShort()
        }
        val encoded = ImaAdpcmCodec.encodeFrame(input)
        assertEquals(160, encoded.size)
        val decoded = ImaAdpcmCodec.decodeFrame(encoded)

        var signalPower = 0.0
        var noisePower = 0.0
        var peakOutput = 0
        for (i in 0 until sampleCount) {
            val orig = input[i].toDouble()
            val err = orig - decoded[i].toDouble()
            signalPower += orig * orig
            noisePower += err * err
            peakOutput = maxOf(peakOutput, abs(decoded[i].toInt()))
        }
        val snrDb = 10.0 * log10(signalPower / noisePower.coerceAtLeast(1.0))
        assertTrue(snrDb.isFinite() && peakOutput > 10000 && snrDb > 14.0)
    }

    @Test
    fun adpcmFrame_handlesClippedFullScalePeaksSafely() {
        val extremes = ShortArray(RadProtocol.VOICE_FRAME_SAMPLES) { i ->
            if ((i / 4) % 2 == 0) Short.MAX_VALUE else Short.MIN_VALUE
        }
        val decoded = ImaAdpcmCodec.decodeFrame(ImaAdpcmCodec.encodeFrame(extremes))
        assertEquals(extremes.size, decoded.size)
        for (s in decoded) {
            assertTrue(s >= Short.MIN_VALUE && s <= Short.MAX_VALUE)
        }
    }

    @Test
    fun pcmBytesConversion_roundTripsLosslessly() {
        val original = shortArrayOf(0, 1234, -5678, Short.MAX_VALUE, Short.MIN_VALUE)
        assertEquals(original.toList(), ImaAdpcmCodec.pcmBytesToShorts(ImaAdpcmCodec.shortsToPcmBytes(original)).toList())
    }

    @Test
    fun voiceChunker_packs5FramesInto200msChunkWithCustomSlotIds() {
        val acc = VoiceChunker.Accumulator()
        val frames = (0 until 5).map { idx ->
            VoicePacket(
                channelId = 42,
                senderId = 88,
                senderUuidHash = 0x11223344,
                sequenceNumber = (65534 + idx) and 0xFFFF,
                codec = VoiceCodec.ADPCM4,
                payload = ByteArray(160) { i -> ((idx * 31 + i) and 0xFF).toByte() },
            )
        }
        for (i in 0 until 4) assertNull(acc.push(frames[i]))
        val emitted = acc.push(frames[4])
        assertNotNull(emitted)
        assertEquals(821, emitted!!.size)

        val unpacked = VoiceChunker.unpack(emitted)
        assertEquals(5, unpacked.size)
        for (i in 0 until 5) {
            assertEquals(42, unpacked[i].channelId)
            assertEquals(88, unpacked[i].senderId)
            assertEquals(frames[i].sequenceNumber, unpacked[i].sequenceNumber)
            assertArrayEquals(frames[i].copyPayloadBytes(), unpacked[i].copyPayloadBytes())
        }

        assertNull(acc.flush())
        assertNull(acc.push(frames[0]))
        assertEquals(1, VoiceChunker.unpack(acc.flush()!!).size)
    }

    @Test
    fun voiceChunker_rejectsTruncatedAndMalformedChunks() {
        val frame = VoicePacket(1, 2, 999, 1, VoiceCodec.ADPCM4, ByteArray(160) { 0x5A })
        val packed = VoiceChunker.pack(listOf(frame))
        assertTrue(VoiceChunker.unpack(packed, length = 5).isEmpty())
        assertTrue(VoiceChunker.unpack(packed, length = packed.size - 1).isEmpty())
        assertTrue(VoiceChunker.unpack(packed + byteArrayOf(0x00)).isEmpty())
        assertTrue(VoiceChunker.unpack(packed.copyOf().apply { this[0] = 0x00 }).isEmpty())
        assertTrue(VoiceChunker.unpack(packed.copyOf().apply { this[1] = 9 }).isEmpty())
    }
}
