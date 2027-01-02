package com.rad.core

/**
 * Batches 5 x 40 ms [VoicePacket] frames into a single 200 ms chunk suitable for
 * MQTT TLS publishing (5 TPS vs. EMQX Serverless 10 TPS cap) and unpacks chunks
 * back into individual [VoicePacket] frames with sequential frame numbers.
 *
 * Chunk binary layout:
 * - Byte 0: magic `0x56` ('V')
 * - Byte 1: `frameCount` (`1..5`)
 * - Byte 2: `channel.id`
 * - Byte 3: `senderId.id`
 * - Bytes 4–7: `senderUuidHash` (big-endian int32)
 * - Bytes 8–9: `firstSequenceNumber` (big-endian uint16)
 * - Byte 10: `codec.code`
 * - Followed by `frameCount` entries of `[lenHi, lenLo, payloadBytes...]`.
 *
 * For 5 x 160-byte IMA-ADPCM frames: `11 + 5 * (2 + 160) = 821 bytes` (~4.1 KB/s @ 5 TPS).
 */
object VoiceChunker {

    const val MAX_FRAMES_PER_CHUNK = RadProtocol.MQTT_VOICE_FRAMES_PER_CHUNK

    fun pack(frames: List<VoicePacket>): ByteArray {
        require(frames.isNotEmpty()) { "Cannot pack empty voice frame list" }
        require(frames.size <= MAX_FRAMES_PER_CHUNK) {
            "Chunk frame count ${frames.size} exceeds max $MAX_FRAMES_PER_CHUNK"
        }

        val first = frames.first()
        var totalPayloadBytes = 0
        val payloadSlices = ArrayList<ByteArray>(frames.size)
        for (frame in frames) {
            val slice = frame.copyPayloadBytes()
            require(slice.isNotEmpty() && slice.size <= 0xFFFF) {
                "Invalid voice frame payload length: ${slice.size}"
            }
            payloadSlices.add(slice)
            totalPayloadBytes += 2 + slice.size
        }

        val out = ByteArray(RadProtocol.VOICE_CHUNK_HEADER_SIZE + totalPayloadBytes)
        out[0] = RadProtocol.VOICE_CHUNK_MAGIC
        out[1] = frames.size.toByte()
        out[2] = (first.channelId and 0xFF).toByte()
        out[3] = (first.senderId and 0xFF).toByte()
        RadProtocol.writeIntBE(out, 4, first.senderUuidHash)
        val seq = first.sequenceNumber and 0xFFFF
        out[8] = ((seq ushr 8) and 0xFF).toByte()
        out[9] = (seq and 0xFF).toByte()
        out[10] = (first.codec.code and 0xFF).toByte()

        var cursor = RadProtocol.VOICE_CHUNK_HEADER_SIZE
        for (slice in payloadSlices) {
            out[cursor] = ((slice.size ushr 8) and 0xFF).toByte()
            out[cursor + 1] = (slice.size and 0xFF).toByte()
            cursor += 2
            System.arraycopy(slice, 0, out, cursor, slice.size)
            cursor += slice.size
        }
        return out
    }

    /**
     * Unpacks a batched 200 ms chunk into individual [VoicePacket] frames.
     * Returns an empty list on any malformed, truncated, or invalid chunk.
     */
    fun unpack(buffer: ByteArray, length: Int = buffer.size): List<VoicePacket> {
        if (length < RadProtocol.VOICE_CHUNK_HEADER_SIZE || length > buffer.size) return emptyList()
        if (buffer[0] != RadProtocol.VOICE_CHUNK_MAGIC) return emptyList()

        val frameCount = buffer[1].toInt() and 0xFF
        if (frameCount == 0 || frameCount > MAX_FRAMES_PER_CHUNK) return emptyList()

        val channelId = buffer[2].toInt() and 0xFF
        val senderId = buffer[3].toInt() and 0xFF

        val senderUuidHash = RadProtocol.readIntBE(buffer, 4)
        if (senderUuidHash == 0) return emptyList()

        val baseSeq = ((buffer[8].toInt() and 0xFF) shl 8) or (buffer[9].toInt() and 0xFF)
        val codec = VoiceCodec.fromCode(buffer[10].toInt() and 0xFF) ?: return emptyList()

        val result = ArrayList<VoicePacket>(frameCount)

        var cursor = RadProtocol.VOICE_CHUNK_HEADER_SIZE
        for (i in 0 until frameCount) {
            if (cursor + 2 > length) return emptyList()
            val frameLen = ((buffer[cursor].toInt() and 0xFF) shl 8) or (buffer[cursor + 1].toInt() and 0xFF)
            cursor += 2
            if (frameLen == 0 || cursor + frameLen > length) return emptyList()

            val payload = buffer.copyOfRange(cursor, cursor + frameLen)
            cursor += frameLen

            result.add(
                VoicePacket(
                    channelId = channelId,
                    senderId = senderId,
                    senderUuidHash = senderUuidHash,
                    sequenceNumber = (baseSeq + i) and 0xFFFF,
                    codec = codec,
                    payload = payload,
                )
            )
        }

        // Reject trailing garbage bytes so fuzzing/corrupt payloads fail cleanly
        if (cursor != length) return emptyList()
        return result
    }

    /**
     * Stateful accumulator for collecting 40 ms frames into 200 ms chunks on PTT TX.
     */
    class Accumulator(private val framesPerChunk: Int = MAX_FRAMES_PER_CHUNK) {
        private val pending = ArrayList<VoicePacket>(framesPerChunk)

        init {
            require(framesPerChunk in 1..MAX_FRAMES_PER_CHUNK)
        }

        @Synchronized
        fun push(frame: VoicePacket): ByteArray? {
            if (pending.isNotEmpty()) {
                val head = pending.first()
                if (head.senderUuidHash != frame.senderUuidHash ||
                    head.channelId != frame.channelId ||
                    head.codec != frame.codec
                ) {
                    pending.clear()
                }
            }
            pending.add(frame)
            if (pending.size >= framesPerChunk) {
                val chunk = pack(pending)
                pending.clear()
                return chunk
            }
            return null
        }

        @Synchronized
        fun flush(): ByteArray? {
            if (pending.isEmpty()) return null
            val chunk = pack(pending)
            pending.clear()
            return chunk
        }
    }
}
