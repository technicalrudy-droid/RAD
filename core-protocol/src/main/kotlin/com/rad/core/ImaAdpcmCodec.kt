package com.rad.core

/**
 * Pure-Kotlin 4-bit IMA-ADPCM codec (zero NDK/C++ dependencies).
 * Compresses 8 kHz 16-bit mono PCM (~16 KB/s) down to ~4 KB/s (~160 bytes per 40 ms frame).
 * Each frame is self-contained (predictor/index reset per packet) so UDP/mesh packet loss
 * never causes persistent DC offset or drift.
 */
object ImaAdpcmCodec {

    private val INDEX_TABLE = intArrayOf(
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8,
    )

    private val STEP_TABLE = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
        19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
        130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
        337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
        876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
        5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
    )

    fun encodeFrame(pcm: ShortArray, sampleCount: Int = pcm.size): ByteArray {
        val count = sampleCount.coerceIn(0, pcm.size)
        val outLen = (count + 1) / 2
        val out = ByteArray(outLen)
        var predictor = 0
        var stepIndex = 0

        for (i in 0 until count) {
            val sample = pcm[i].toInt()
            var diff = sample - predictor
            var nibble = 0
            if (diff < 0) {
                nibble = 8
                diff = -diff
            }

            var step = STEP_TABLE[stepIndex]
            var delta = step shr 3
            if (diff >= step) {
                nibble = nibble or 4
                diff -= step
                delta += step
            }
            step = step shr 1
            if (diff >= step) {
                nibble = nibble or 2
                diff -= step
                delta += step
            }
            step = step shr 1
            if (diff >= step) {
                nibble = nibble or 1
                delta += step
            }

            predictor = if ((nibble and 8) != 0) predictor - delta else predictor + delta
            predictor = predictor.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())

            stepIndex = (stepIndex + INDEX_TABLE[nibble]).coerceIn(0, STEP_TABLE.lastIndex)

            val byteIdx = i ushr 1
            if ((i and 1) == 0) {
                out[byteIdx] = (nibble and 0x0F).toByte()
            } else {
                out[byteIdx] = ((out[byteIdx].toInt() and 0x0F) or ((nibble and 0x0F) shl 4)).toByte()
            }
        }
        return out
    }

    fun decodeFrame(
        adpcm: ByteArray,
        offset: Int = 0,
        length: Int = adpcm.size - offset,
    ): ShortArray {
        val safeOffset = offset.coerceIn(0, adpcm.size)
        val safeLen = length.coerceIn(0, adpcm.size - safeOffset)
        val sampleCount = safeLen * 2
        val out = ShortArray(sampleCount)
        var predictor = 0
        var stepIndex = 0

        for (i in 0 until sampleCount) {
            val b = adpcm[safeOffset + (i ushr 1)].toInt() and 0xFF
            val nibble = if ((i and 1) == 0) b and 0x0F else (b ushr 4) and 0x0F

            val step = STEP_TABLE[stepIndex]
            var delta = step shr 3
            if ((nibble and 4) != 0) delta += step
            if ((nibble and 2) != 0) delta += step shr 1
            if ((nibble and 1) != 0) delta += step shr 2

            predictor = if ((nibble and 8) != 0) predictor - delta else predictor + delta
            predictor = predictor.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())

            stepIndex = (stepIndex + INDEX_TABLE[nibble]).coerceIn(0, STEP_TABLE.lastIndex)
            out[i] = predictor.toShort()
        }
        return out
    }

    /** Encodes little-endian 16-bit PCM bytes directly to raw PCM16 fallback ShortArray. */
    fun pcmBytesToShorts(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): ShortArray {
        val safeOffset = offset.coerceIn(0, bytes.size)
        val safeLen = length.coerceIn(0, bytes.size - safeOffset)
        val count = (safeLen / 2).coerceAtLeast(0)
        val out = ShortArray(count)
        for (i in 0 until count) {
            val lo = bytes[safeOffset + i * 2].toInt() and 0xFF
            val hi = bytes[safeOffset + i * 2 + 1].toInt()
            out[i] = ((hi shl 8) or lo).toShort()
        }
        return out
    }

    fun shortsToPcmBytes(samples: ShortArray, count: Int = samples.size): ByteArray {
        val safeCount = count.coerceIn(0, samples.size)
        val out = ByteArray(safeCount * 2)
        for (i in 0 until safeCount) {
            val v = samples[i].toInt()
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        return out
    }
}
