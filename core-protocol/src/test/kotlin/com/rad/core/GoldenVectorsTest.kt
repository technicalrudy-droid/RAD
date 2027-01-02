package com.rad.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verifies Kotlin `:core-protocol` matches `../protocol-vectors/vectors.json`
 * byte-for-byte (shared golden test fixture consumed by `desktop-rust`).
 */
class GoldenVectorsTest {

    private fun loadVectorsText(): String {
        val candidates = listOf(
            File("../protocol-vectors/vectors.json"),
            File("protocol-vectors/vectors.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Missing protocol-vectors/vectors.json from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    private fun String.hexToBytes(): ByteArray = ByteArray(length / 2) { i ->
        substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }

    private fun extractString(json: String, key: String): String =
        Regex("\"$key\"\\s*:\\s*\"([^\"]+)\"").find(json)?.groupValues?.get(1)
            ?: error("Missing string key '$key'")

    private fun extractLong(json: String, key: String): Long =
        Regex("\"$key\"\\s*:\\s*(-?\\d+)").find(json)?.groupValues?.get(1)?.toLong()
            ?: error("Missing numeric key '$key'")

    private fun extractIntArray(json: String, key: String): IntArray {
        val body = Regex("\"$key\"\\s*:\\s*\\[([^]]+)]").find(json)?.groupValues?.get(1)
            ?: error("Missing int array '$key'")
        return body.split(",").map { it.trim().toInt() }.toIntArray()
    }

    @Test
    fun kotlinMatchesGoldenVectorsJson() {
        val json = loadVectorsText()
        val psk = extractString(json, "psk")
        val nowSec = extractLong(json, "now_epoch_sec")
        val maxSkew = extractLong(json, "max_clock_skew_sec")

        // 1. v1 control packets
        val v1Block = json.substringAfter("\"v1\"").substringBefore("\"v2\"")
        val v1Entries = Regex("\\{[^{}]+}").findAll(v1Block).toList()
        assertEquals(3, v1Entries.size)
        for (m in v1Entries) {
            val obj = m.value
            val pkt = ControlPacket(
                type = ControlMessageType.fromCode(extractLong(obj, "type").toInt())!!,
                ttl = extractLong(obj, "ttl").toInt(),
                channelId = extractLong(obj, "channel_id").toInt(),
                senderId = extractLong(obj, "sender_id").toInt(),
                packetId = java.lang.Long.parseUnsignedLong(extractString(obj, "packet_id_hex"), 16),
                senderUuidHash = extractLong(obj, "sender_uuid_hash").toInt(),
                version = RadProtocol.PROTOCOL_V1,
            )
            val expectedHex = extractString(obj, "hex")
            assertEquals(expectedHex, RadProtocol.encodeControl(pkt, psk = "").toHex())
            assertEquals(pkt, RadProtocol.decodeControl(expectedHex.hexToBytes(), psk = ""))
        }

        // 2. v2 TTL=3, relayed TTL=1, tampered, expired
        val v2Block = json.substringAfter("\"v2\"").substringBefore("\"adpcm\"")
        val ttl3Obj = Regex("\"valid_ttl3\"\\s*:\\s*(\\{[^{}]+})").find(v2Block)!!.groupValues[1]
        val v2Pkt = ControlPacket(
            type = ControlMessageType.fromCode(extractLong(ttl3Obj, "type").toInt())!!,
            ttl = extractLong(ttl3Obj, "ttl").toInt(),
            channelId = extractLong(ttl3Obj, "channel_id").toInt(),
            senderId = extractLong(ttl3Obj, "sender_id").toInt(),
            packetId = java.lang.Long.parseUnsignedLong(extractString(ttl3Obj, "packet_id_hex"), 16),
            senderUuidHash = extractLong(ttl3Obj, "sender_uuid_hash").toInt(),
            version = RadProtocol.PROTOCOL_V2,
            timestampEpochSec = extractLong(ttl3Obj, "timestamp_epoch_sec"),
        )
        val ttl3Hex = extractString(ttl3Obj, "hex")
        assertEquals(ttl3Hex, RadProtocol.encodeControl(v2Pkt, psk = psk, nowEpochSec = nowSec).toHex())
        assertNotNull(RadProtocol.decodeControl(ttl3Hex.hexToBytes(), psk = psk, nowEpochSec = nowSec, maxClockSkewSeconds = maxSkew))

        val ttl1Obj = Regex("\"valid_relayed_ttl1\"\\s*:\\s*(\\{[^{}]+})").find(v2Block)!!.groupValues[1]
        val ttl1Hex = extractString(ttl1Obj, "hex")
        val decodedTtl1 = RadProtocol.decodeControl(ttl1Hex.hexToBytes(), psk = psk, nowEpochSec = nowSec, maxClockSkewSeconds = maxSkew)
        assertNotNull(decodedTtl1)
        assertEquals(1, decodedTtl1!!.ttl)

        val tamperedHex = extractString(v2Block, "tampered_channel_hex")
        assertNull(RadProtocol.decodeControl(tamperedHex.hexToBytes(), psk = psk, nowEpochSec = nowSec, maxClockSkewSeconds = maxSkew))

        val expiredHex = extractString(v2Block, "expired_timestamp_hex")
        assertNull(RadProtocol.decodeControl(expiredHex.hexToBytes(), psk = psk, nowEpochSec = nowSec, maxClockSkewSeconds = maxSkew))

        // 3. IMA-ADPCM vectors
        val adpcmBlock = json.substringAfter("\"adpcm\"").substringBefore("\"voice_chunk\"")
        val adpcmEntries = Regex("\\{[^{}]+}").findAll(adpcmBlock).toList()
        assertEquals(3, adpcmEntries.size)
        for (m in adpcmEntries) {
            val obj = m.value
            val pcm = extractIntArray(obj, "pcm").map { it.toShort() }.toShortArray()
            val expectedEncoded = extractString(obj, "encoded_hex")
            val expectedDecoded = extractIntArray(obj, "decoded").map { it.toShort() }.toShortArray()
            val encoded = ImaAdpcmCodec.encodeFrame(pcm)
            assertEquals(expectedEncoded, encoded.toHex())
            assertArrayEquals(expectedDecoded, ImaAdpcmCodec.decodeFrame(encoded))
        }

        // 4. VoiceChunker vector
        val chunkBlock = json.substringAfter("\"voice_chunk\"").substringBefore("\"slot_sanitize\"")
        val chId = extractLong(chunkBlock, "channel_id").toInt()
        val sId = extractLong(chunkBlock, "sender_id").toInt()
        val uuidHash = extractLong(chunkBlock, "sender_uuid_hash").toInt()
        val firstSeq = extractLong(chunkBlock, "first_seq").toInt()
        val codec = VoiceCodec.fromCode(extractLong(chunkBlock, "codec").toInt())!!
        val framesHexBody = Regex("\"frame_hexes\"\\s*:\\s*\\[([^]]+)]").find(chunkBlock)!!.groupValues[1]
        val frameHexes = Regex("\"([0-9a-f]+)\"").findAll(framesHexBody).map { it.groupValues[1] }.toList()
        val frames = frameHexes.mapIndexed { idx, hex ->
            VoicePacket(chId, sId, uuidHash, (firstSeq + idx) and 0xFFFF, codec, hex.hexToBytes())
        }
        val expectedChunkHex = extractString(chunkBlock, "chunk_hex")
        val packed = VoiceChunker.pack(frames)
        assertEquals(expectedChunkHex, packed.toHex())
        val unpacked = VoiceChunker.unpack(packed)
        assertEquals(5, unpacked.size)
        assertTrue(unpacked.last().sequenceNumber == ((firstSeq + 4) and 0xFFFF))

        // 5. Slot sanitization vectors
        val slotBlock = json.substringAfter("\"slot_sanitize\"")
        val slotEntries = Regex("\\{[^{}]+}").findAll(slotBlock).toList()
        assertEquals(5, slotEntries.size)
        for (m in slotEntries) {
            val obj = m.value
            val raw = extractString(obj, "raw")
            val expMatch = Regex("\"expected\"\\s*:\\s*(null|\"([^\"]*)\")").find(obj)!!
            val expected = if (expMatch.groupValues[1] == "null") null else expMatch.groupValues[2]
            assertEquals(expected, SlotPresets.sanitizeAlias(raw))
        }
    }
}
