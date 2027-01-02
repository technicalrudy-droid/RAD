package com.rad.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

object ToneSynth {
    private const val SAMPLE_RATE = 16000

    /** Short crisp upward chirp played on PTT press. */
    fun buildStartChirp(): ShortArray {
        val part1 = tone(freqHz = 880.0, durationMs = 30, amplitude = 0.45)
        val part2 = tone(freqHz = 1320.0, durationMs = 40, amplitude = 0.50)
        return part1 + part2
    }

    /** Short crisp downward chirp played on PTT release. */
    fun buildEndChirp(): ShortArray {
        val part1 = tone(freqHz = 1046.5, durationMs = 30, amplitude = 0.42)
        val part2 = tone(freqHz = 659.25, durationMs = 40, amplitude = 0.35)
        return part1 + part2
    }

    /** Short confirmation double-blip played on ACK. */
    fun buildAckChirp(): ShortArray {
        val blip = tone(freqHz = 1568.0, durationMs = 35, amplitude = 0.48)
        val gap = ShortArray((SAMPLE_RATE * 0.025).toInt())
        return blip + gap + blip
    }

    /**
     * Piercing dual-tone alarm siren loop (~1.0s) used as fallback if the device
     * has no default alarm ringtone configured.
     */
    fun buildSirenLoop(): ShortArray {
        val high = tone(freqHz = 1480.0, durationMs = 240, amplitude = 0.90)
        val low = tone(freqHz = 980.0, durationMs = 240, amplitude = 0.90)
        val high2 = tone(freqHz = 1480.0, durationMs = 240, amplitude = 0.90)
        val gap = ShortArray((SAMPLE_RATE * 0.14).toInt())
        return high + low + high2 + gap
    }

    fun playOneShot(samples: ShortArray, usage: Int = AudioAttributes.USAGE_MEDIA) {
        if (samples.isEmpty()) return
        var track: AudioTrack? = null
        try {
            val byteSize = samples.size * 2
            val attrs = AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(byteSize)
                .build()
            track.write(samples, 0, samples.size)
            track.play()
            val durationMs = (samples.size * 1000L) / SAMPLE_RATE
            Thread.sleep(durationMs + 40L)
        } catch (_: Exception) {
            // Audio device busy or interrupted
        } finally {
            try {
                track?.stop()
            } catch (_: Exception) {
            }
            try {
                track?.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun tone(freqHz: Double, durationMs: Int, amplitude: Double): ShortArray {
        val count = (SAMPLE_RATE * durationMs) / 1000
        val out = ShortArray(count)
        val fadeSamples = minOf(48, count / 4)
        for (i in 0 until count) {
            val env = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > count - fadeSamples -> (count - i).toDouble() / fadeSamples
                else -> 1.0
            }
            val sample = sin(2.0 * PI * freqHz * i / SAMPLE_RATE) * amplitude * env
            out[i] = (sample * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }
}
