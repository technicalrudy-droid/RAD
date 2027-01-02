package com.rad.core

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * Binary control packet shared across UDP, Nearby Connections, BLE legacy
 * Manufacturer Specific Data (<= 24 bytes), and optional TLS MQTT fallback.
 *
 * - v1 (magic 0x51, 16 bytes): unsigned legacy format for blank EVENT_PSK dev builds.
 * - v2 (magic 0x52, 24 bytes): HMAC-SHA256 truncated (4-byte tag) + uint32 timestamp.
 *
 * [channelId] and [senderId] are unsigned 1-byte generic slot IDs (`0..255`).
 */
data class ControlPacket(
    val type: ControlMessageType,
    val ttl: Int,
    val channelId: Int,
    val senderId: Int,
    val packetId: Long,
    val senderUuidHash: Int,
    val version: Int = RadProtocol.PROTOCOL_V1,
    val timestampEpochSec: Long = 0L,
) {
    val hopCount: Int
        get() = (RadProtocol.DEFAULT_TTL - ttl).coerceAtLeast(0)

    fun withDecrementedTtl(): ControlPacket = copy(ttl = (ttl - 1).coerceAtLeast(0))
}

/**
 * Binary voice packet (10-byte header + encoded audio payload).
 * Transmitted over UDP, Nearby Connections, and batched 200 ms MQTT chunks — never over BLE.
 */
class VoicePacket(
    val channelId: Int,
    val senderId: Int,
    val senderUuidHash: Int,
    val sequenceNumber: Int,
    val codec: VoiceCodec,
    val payload: ByteArray,
    val payloadOffset: Int = 0,
    val payloadLength: Int = payload.size - payloadOffset,
) {
    fun copyPayloadBytes(): ByteArray =
        payload.copyOfRange(payloadOffset, payloadOffset + payloadLength)
}

object RadProtocol {
    const val CONTROL_PORT = 45678
    const val VOICE_PORT = 45679

    // BLE Manufacturer Specific Data ID (Bluetooth SIG test/internal company ID)
    const val BLE_MANUFACTURER_ID = 0xFFFF
    const val BLE_MAX_MANUFACTURER_PAYLOAD = 24

    // Protocol v1 (unsigned, 16 bytes)
    const val PROTOCOL_V1 = 1
    const val CONTROL_MAGIC_V1: Byte = 0x51
    const val CONTROL_PACKET_V1_SIZE = 16

    // Protocol v2 (authenticated, 24 bytes — exact fit in 31-byte legacy BLE adv)
    const val PROTOCOL_V2 = 2
    const val CONTROL_MAGIC_V2: Byte = 0x52
    const val CONTROL_PACKET_V2_SIZE = 24
    const val CONTROL_V2_HMAC_OFFSET = 20
    const val CONTROL_V2_HMAC_LENGTH = 4

    // Voice packet framing: byte 0 = 0x04, 10-byte header
    const val VOICE_TYPE_CODE: Byte = 0x04
    const val VOICE_HEADER_SIZE = 10

    // MQTT batched voice chunk framing: 5 x 40 ms -> 200 ms chunk
    const val VOICE_CHUNK_MAGIC: Byte = 0x56
    const val VOICE_CHUNK_HEADER_SIZE = 11
    const val MQTT_VOICE_FRAMES_PER_CHUNK = 5

    const val DEFAULT_TTL = 3
    const val MAX_TTL = 7
    const val DEFAULT_TIMESTAMP_SKEW_SECONDS = 120L

    // Voice audio parameters: 8 kHz mono, 40 ms frames = 320 samples (160 bytes IMA-ADPCM)
    const val VOICE_SAMPLE_RATE_HZ = 8000
    const val VOICE_FRAME_SAMPLES = 320
    const val VOICE_FRAME_PCM_BYTES = VOICE_FRAME_SAMPLES * 2
    const val VOICE_FRAME_ADPCM_BYTES = VOICE_FRAME_SAMPLES / 2

    const val PING_BURST_COUNT = 3
    const val PING_BURST_INTERVAL_MS = 100L
    const val ALARM_AUTO_STOP_MS = 30_000L
    const val DEDUP_TTL_MS = 30_000L
    const val PEER_CACHE_TTL_MS = 120_000L

    private const val HMAC_ALGORITHM = "HmacSHA256"
    private const val KDF_DOMAIN_PREFIX = "squadping-v2:"
    private const val UINT32_MASK = 0xFFFFFFFFL

    private val secureRandom = SecureRandom()

    fun nextPacketId(): Long {
        var id = secureRandom.nextLong()
        if (id == 0L) id = 1L
        return id
    }

    /** Stable 32-bit FNV-1a hash of a UUID string (guaranteed non-zero). */
    fun hashUuid(uuid: String): Int {
        var hash = 0x811c9dc5.toInt()
        for (ch in uuid) {
            hash = hash xor ch.code
            hash *= 0x01000193
        }
        return if (hash == 0) 1 else hash
    }

    fun shouldAcceptChannel(packetChannelId: Int, localChannelId: Int): Boolean {
        val pktCh = packetChannelId and 0xFF
        val localCh = localChannelId and 0xFF
        return pktCh == SlotPresets.ALL_CHANNEL_ID ||
            localCh == SlotPresets.ALL_CHANNEL_ID ||
            pktCh == localCh
    }

    /**
     * Derives a fixed 32-byte HMAC-SHA256 key from the optional shared PSK string.
     * Domain-separated with `"squadping-v2:"` and SHA-256.
     */
    fun deriveKey(psk: String): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest((KDF_DOMAIN_PREFIX + psk.trim()).toByteArray(Charsets.UTF_8))
    }

    fun encodeControl(
        packet: ControlPacket,
        psk: String = "",
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): ByteArray {
        val clampedTtl = packet.ttl.coerceIn(0, MAX_TTL)
        return if (psk.isNotBlank()) {
            val out = ByteArray(CONTROL_PACKET_V2_SIZE)
            val epochSec = if (packet.timestampEpochSec > 0L) packet.timestampEpochSec else nowEpochSec
            out[0] = CONTROL_MAGIC_V2
            out[1] = (((clampedTtl and 0x0F) shl 4) or (packet.type.code and 0x0F)).toByte()
            out[2] = (packet.channelId and 0xFF).toByte()
            out[3] = (packet.senderId and 0xFF).toByte()
            writeLongBE(out, 4, packet.packetId)
            writeIntBE(out, 12, packet.senderUuidHash)
            writeIntBE(out, 16, (epochSec and UINT32_MASK).toInt())

            val tag = computeV2Tag(out, psk)
            System.arraycopy(tag, 0, out, CONTROL_V2_HMAC_OFFSET, CONTROL_V2_HMAC_LENGTH)
            out
        } else {
            val out = ByteArray(CONTROL_PACKET_V1_SIZE)
            out[0] = CONTROL_MAGIC_V1
            out[1] = (((clampedTtl and 0x0F) shl 4) or (packet.type.code and 0x0F)).toByte()
            out[2] = (packet.channelId and 0xFF).toByte()
            out[3] = (packet.senderId and 0xFF).toByte()
            writeLongBE(out, 4, packet.packetId)
            writeIntBE(out, 12, packet.senderUuidHash)
            out
        }
    }

    fun decodeControl(
        buffer: ByteArray,
        length: Int = buffer.size,
        psk: String = "",
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
        maxClockSkewSeconds: Long = DEFAULT_TIMESTAMP_SKEW_SECONDS,
    ): ControlPacket? {
        if (length <= 0 || length > buffer.size) return null

        val magic = buffer[0]
        val requireAuth = psk.isNotBlank()

        return if (requireAuth) {
            if (magic != CONTROL_MAGIC_V2) return null
            decodeControlV2(buffer, length, psk, nowEpochSec, maxClockSkewSeconds)
        } else {
            if (magic != CONTROL_MAGIC_V1) return null
            decodeControlV1(buffer, length)
        }
    }

    private fun decodeControlV1(buffer: ByteArray, length: Int): ControlPacket? {
        if (length != CONTROL_PACKET_V1_SIZE) return null

        val typeAndTtl = buffer[1].toInt() and 0xFF
        val typeCode = typeAndTtl and 0x0F
        val ttl = (typeAndTtl ushr 4) and 0x0F
        val type = ControlMessageType.fromCode(typeCode) ?: return null
        if (ttl > MAX_TTL) return null

        val channelId = buffer[2].toInt() and 0xFF
        val senderId = buffer[3].toInt() and 0xFF

        val packetId = readLongBE(buffer, 4)
        val senderUuidHash = readIntBE(buffer, 12)
        if (senderUuidHash == 0) return null

        return ControlPacket(
            type = type,
            ttl = ttl,
            channelId = channelId,
            senderId = senderId,
            packetId = packetId,
            senderUuidHash = senderUuidHash,
            version = PROTOCOL_V1,
            timestampEpochSec = 0L,
        )
    }

    private fun decodeControlV2(
        buffer: ByteArray,
        length: Int,
        psk: String,
        nowEpochSec: Long,
        maxClockSkewSeconds: Long,
    ): ControlPacket? {
        if (length != CONTROL_PACKET_V2_SIZE) return null

        val typeAndTtl = buffer[1].toInt() and 0xFF
        val typeCode = typeAndTtl and 0x0F
        val ttl = (typeAndTtl ushr 4) and 0x0F
        val type = ControlMessageType.fromCode(typeCode) ?: return null
        if (ttl > MAX_TTL) return null

        val channelId = buffer[2].toInt() and 0xFF
        val senderId = buffer[3].toInt() and 0xFF

        val packetId = readLongBE(buffer, 4)
        val senderUuidHash = readIntBE(buffer, 12)
        if (senderUuidHash == 0) return null

        val epochSec = readIntBE(buffer, 16).toLong() and UINT32_MASK
        val skew = abs(nowEpochSec - epochSec)
        if (skew > maxClockSkewSeconds.coerceAtLeast(0L)) return null

        val expectedTag = computeV2Tag(buffer, psk)
        val receivedTag = buffer.copyOfRange(CONTROL_V2_HMAC_OFFSET, CONTROL_V2_HMAC_OFFSET + CONTROL_V2_HMAC_LENGTH)
        if (!MessageDigest.isEqual(expectedTag, receivedTag)) return null

        return ControlPacket(
            type = type,
            ttl = ttl,
            channelId = channelId,
            senderId = senderId,
            packetId = packetId,
            senderUuidHash = senderUuidHash,
            version = PROTOCOL_V2,
            timestampEpochSec = epochSec,
        )
    }

    internal fun computeV2Tag(frame: ByteArray, psk: String): ByteArray {
        val signedBytes = frame.copyOfRange(0, CONTROL_V2_HMAC_OFFSET)
        signedBytes[1] = (signedBytes[1].toInt() and 0x0F).toByte()
        val mac = Mac.getInstance(HMAC_ALGORITHM)
        mac.init(SecretKeySpec(deriveKey(psk), HMAC_ALGORITHM))
        val fullDigest = mac.doFinal(signedBytes)
        return fullDigest.copyOfRange(0, CONTROL_V2_HMAC_LENGTH)
    }

    fun activeControlMagic(psk: String): Byte =
        if (psk.isNotBlank()) CONTROL_MAGIC_V2 else CONTROL_MAGIC_V1

    fun encodeVoice(packet: VoicePacket): ByteArray {
        val maxAvail = (packet.payload.size - packet.payloadOffset).coerceAtLeast(0)
        val len = packet.payloadLength.coerceIn(0, maxAvail)
        val out = ByteArray(VOICE_HEADER_SIZE + len)
        out[0] = VOICE_TYPE_CODE
        out[1] = (packet.channelId and 0xFF).toByte()
        out[2] = (packet.senderId and 0xFF).toByte()
        writeIntBE(out, 3, packet.senderUuidHash)
        val seq = packet.sequenceNumber and 0xFFFF
        out[7] = ((seq ushr 8) and 0xFF).toByte()
        out[8] = (seq and 0xFF).toByte()
        out[9] = (packet.codec.code and 0xFF).toByte()
        if (len > 0) {
            System.arraycopy(packet.payload, packet.payloadOffset, out, VOICE_HEADER_SIZE, len)
        }
        return out
    }

    fun decodeVoice(buffer: ByteArray, length: Int = buffer.size): VoicePacket? {
        if (length <= VOICE_HEADER_SIZE || length > buffer.size) return null
        if (buffer[0] != VOICE_TYPE_CODE) return null

        val channelId = buffer[1].toInt() and 0xFF
        val senderId = buffer[2].toInt() and 0xFF

        val senderUuidHash = readIntBE(buffer, 3)
        if (senderUuidHash == 0) return null

        val seq = ((buffer[7].toInt() and 0xFF) shl 8) or (buffer[8].toInt() and 0xFF)
        val codec = VoiceCodec.fromCode(buffer[9].toInt() and 0xFF) ?: return null

        val payloadLen = length - VOICE_HEADER_SIZE
        if (payloadLen <= 0) return null

        return VoicePacket(
            channelId = channelId,
            senderId = senderId,
            senderUuidHash = senderUuidHash,
            sequenceNumber = seq,
            codec = codec,
            payload = buffer,
            payloadOffset = VOICE_HEADER_SIZE,
            payloadLength = payloadLen,
        )
    }

    internal fun writeIntBE(out: ByteArray, offset: Int, value: Int) {
        out[offset] = ((value ushr 24) and 0xFF).toByte()
        out[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        out[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        out[offset + 3] = (value and 0xFF).toByte()
    }

    internal fun readIntBE(buf: ByteArray, offset: Int): Int {
        return ((buf[offset].toInt() and 0xFF) shl 24) or
            ((buf[offset + 1].toInt() and 0xFF) shl 16) or
            ((buf[offset + 2].toInt() and 0xFF) shl 8) or
            (buf[offset + 3].toInt() and 0xFF)
    }

    internal fun writeLongBE(out: ByteArray, offset: Int, value: Long) {
        out[offset] = ((value ushr 56) and 0xFF).toByte()
        out[offset + 1] = ((value ushr 48) and 0xFF).toByte()
        out[offset + 2] = ((value ushr 40) and 0xFF).toByte()
        out[offset + 3] = ((value ushr 32) and 0xFF).toByte()
        out[offset + 4] = ((value ushr 24) and 0xFF).toByte()
        out[offset + 5] = ((value ushr 16) and 0xFF).toByte()
        out[offset + 6] = ((value ushr 8) and 0xFF).toByte()
        out[offset + 7] = (value and 0xFF).toByte()
    }

    internal fun readLongBE(buf: ByteArray, offset: Int): Long {
        return ((buf[offset].toLong() and 0xFF) shl 56) or
            ((buf[offset + 1].toLong() and 0xFF) shl 48) or
            ((buf[offset + 2].toLong() and 0xFF) shl 40) or
            ((buf[offset + 3].toLong() and 0xFF) shl 32) or
            ((buf[offset + 4].toLong() and 0xFF) shl 24) or
            ((buf[offset + 5].toLong() and 0xFF) shl 16) or
            ((buf[offset + 6].toLong() and 0xFF) shl 8) or
            (buf[offset + 7].toLong() and 0xFF)
    }
}
