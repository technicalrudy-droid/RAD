package com.rad.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.rad.core.RadProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class AlarmPlayer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onAutoStopped: () -> Unit,
) {
    private val lock = Any()
    private var mediaPlayer: MediaPlayer? = null
    private var fallbackTrack: AudioTrack? = null
    private var autoStopJob: Job? = null
    private var active = false

    private val sirenPcm: ShortArray by lazy { ToneSynth.buildSirenLoop() }

    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    fun isActive(): Boolean = synchronized(lock) { active }

    fun start() {
        synchronized(lock) {
            if (active) {
                scheduleAutoStopLocked()
                return
            }
            active = true
            startVibrationLocked()
            val startedRingtone = tryStartAlarmRingtoneLocked()
            if (!startedRingtone) {
                startFallbackSirenLocked()
            }
            scheduleAutoStopLocked()
        }
    }

    fun stop() {
        synchronized(lock) {
            if (!active) return
            active = false
            autoStopJob?.cancel()
            autoStopJob = null
            stopAudioLocked()
            stopVibrationLocked()
        }
    }

    private fun scheduleAutoStopLocked() {
        autoStopJob?.cancel()
        autoStopJob = scope.launch(Dispatchers.IO) {
            delay(RadProtocol.ALARM_AUTO_STOP_MS)
            val stopped = synchronized(lock) {
                if (active) {
                    active = false
                    autoStopJob = null
                    stopAudioLocked()
                    stopVibrationLocked()
                    true
                } else {
                    false
                }
            }
            if (stopped) {
                onAutoStopped()
            }
        }
    }

    private fun tryStartAlarmRingtoneLocked(): Boolean {
        val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: return false

        var player: MediaPlayer? = null
        return try {
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(context, alarmUri)
                isLooping = true
                setVolume(1.0f, 1.0f)
                prepare()
                start()
            }
            mediaPlayer = player
            true
        } catch (_: Exception) {
            try {
                player?.release()
            } catch (_: Exception) {
            }
            mediaPlayer = null
            false
        }
    }

    private fun startFallbackSirenLocked() {
        var track: AudioTrack? = null
        try {
            val samples = sirenPcm
            val byteSize = samples.size * 2
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(16000)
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
            track.setLoopPoints(0, samples.size, -1)
            track.setVolume(AudioTrack.getMaxVolume())
            track.play()
            fallbackTrack = track
        } catch (_: Exception) {
            try {
                track?.release()
            } catch (_: Exception) {
            }
            fallbackTrack = null
        }
    }

    private fun stopAudioLocked() {
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null

        try {
            fallbackTrack?.stop()
        } catch (_: Exception) {
        }
        try {
            fallbackTrack?.release()
        } catch (_: Exception) {
        }
        fallbackTrack = null
    }

    private fun startVibrationLocked() {
        try {
            val vib = vibrator ?: return
            if (!vib.hasVibrator()) return
            val timings = longArrayOf(0, 450, 180, 450, 180, 700, 320)
            val amplitudes = intArrayOf(0, 255, 0, 255, 0, 255, 0)
            val effect = if (vib.hasAmplitudeControl()) {
                VibrationEffect.createWaveform(timings, amplitudes, 0)
            } else {
                VibrationEffect.createWaveform(timings, 0)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vib.vibrate(
                    effect,
                    android.os.VibrationAttributes.Builder()
                        .setUsage(android.os.VibrationAttributes.USAGE_ALARM)
                        .build()
                )
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(
                    effect,
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun stopVibrationLocked() {
        try {
            vibrator?.cancel()
        } catch (_: Exception) {
        }
    }
}
