package com.rad.app

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.MediaRecorder
import com.rad.core.ImaAdpcmCodec
import com.rad.core.RadProtocol
import com.rad.core.VoiceCodec
import com.rad.core.VoicePacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * 8 kHz mono PTT voice engine with pure-Kotlin IMA-ADPCM 4-bit compression (~4 KB/s,
 * 40 ms frames = 320 samples -> 160-byte payload). Also supports decoding raw PCM8k fallback.
 *
 * Plays `R.raw.walkie_talkie_cambio` before and after each incoming voice burst, buffering
 * opening audio frames while the opening cue plays so no speech is clipped.
 */
class AudioEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onSendVoicePacket: (VoicePacket) -> Unit,
    private val onTxStateChanged: (Boolean) -> Unit,
    private val onRxStateChanged: (Boolean, Int?, Int?) -> Unit,
) {
    private val txLock = Any()
    private val rxLock = Any()
    private val cueLock = Any()

    private val transmitting = AtomicBoolean(false)
    private val sequence = AtomicInteger(0)
    private var txJob: Job? = null
    private var audioRecord: AudioRecord? = null

    private var audioTrack: AudioTrack? = null
    private var rxSessionJob: Job? = null
    private var activeCuePlayer: MediaPlayer? = null
    private val rxFrameQueue = ConcurrentLinkedQueue<ShortArray>()
    private val rxQueuedCount = AtomicInteger(0)

    @Volatile
    private var lastRxTimestampMs = 0L
    @Volatile
    private var activeRxSenderHash = 0
    @Volatile
    private var activeRxSenderId: Int? = null
    @Volatile
    private var activeRxChannelId: Int? = null

    private val startChirp: ShortArray by lazy { ToneSynth.buildStartChirp() }
    private val endChirp: ShortArray by lazy { ToneSynth.buildEndChirp() }
    private val ackChirp: ShortArray by lazy { ToneSynth.buildAckChirp() }

    fun playAckChirpAsync() {
        scope.launch(Dispatchers.IO) {
            ToneSynth.playOneShot(ackChirp, AudioAttributes.USAGE_MEDIA)
        }
    }

    @SuppressLint("MissingPermission")
    fun startTransmit(
        channelId: Int,
        senderId: Int,
        localUuidHash: Int,
        codec: VoiceCodec = VoiceCodec.ADPCM4,
    ) {
        synchronized(txLock) {
            if (transmitting.get()) return
            transmitting.set(true)
            // Stop any active RX cue/playback immediately so mic never picks it up
            stopRxSessionLocked()
            onTxStateChanged(true)

            txJob = scope.launch(Dispatchers.IO) {
                var localRecord: AudioRecord? = null
                try {
                    ToneSynth.playOneShot(startChirp, AudioAttributes.USAGE_MEDIA)
                    if (!transmitting.get() || !currentCoroutineContext().isActive) return@launch

                    val minBuf = AudioRecord.getMinBufferSize(
                        RadProtocol.VOICE_SAMPLE_RATE_HZ,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                    )
                    if (minBuf <= 0) return@launch

                    val bufferSize = maxOf(minBuf, RadProtocol.VOICE_FRAME_PCM_BYTES * 4)
                    localRecord = AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        RadProtocol.VOICE_SAMPLE_RATE_HZ,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufferSize,
                    )
                    if (localRecord.state != AudioRecord.STATE_INITIALIZED) {
                        localRecord.release()
                        return@launch
                    }

                    synchronized(txLock) {
                        audioRecord = localRecord
                    }

                    localRecord.startRecording()
                    val shortBuffer = ShortArray(RadProtocol.VOICE_FRAME_SAMPLES)

                    while (transmitting.get() && currentCoroutineContext().isActive) {
                        val readSamples = localRecord.read(shortBuffer, 0, shortBuffer.size)
                        if (readSamples <= 0) {
                            if (readSamples == AudioRecord.ERROR_INVALID_OPERATION ||
                                readSamples == AudioRecord.ERROR_BAD_VALUE ||
                                readSamples == AudioRecord.ERROR_DEAD_OBJECT
                            ) {
                                break
                            }
                            continue
                        }

                        val payloadBytes = when (codec) {
                            VoiceCodec.ADPCM4 -> ImaAdpcmCodec.encodeFrame(shortBuffer, readSamples)
                            VoiceCodec.PCM8K -> ImaAdpcmCodec.shortsToPcmBytes(shortBuffer, readSamples)
                        }
                        val packet = VoicePacket(
                            channelId = channelId,
                            senderId = senderId,
                            senderUuidHash = localUuidHash,
                            sequenceNumber = sequence.getAndIncrement() and 0xFFFF,
                            codec = codec,
                            payload = payloadBytes,
                        )
                        onSendVoicePacket(packet)
                    }
                } catch (_: SecurityException) {
                    // Permission revoked while transmitting
                } catch (_: Exception) {
                } finally {
                    val rec = synchronized(txLock) {
                        val r = audioRecord ?: localRecord
                        audioRecord = null
                        r
                    }
                    try {
                        if (rec?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            rec.stop()
                        }
                    } catch (_: Exception) {
                    }
                    try {
                        rec?.release()
                    } catch (_: Exception) {
                    }
                    ToneSynth.playOneShot(endChirp, AudioAttributes.USAGE_MEDIA)
                    transmitting.set(false)
                    onTxStateChanged(false)
                }
            }
        }
    }

    fun stopTransmit() {
        synchronized(txLock) {
            if (!transmitting.get()) return
            transmitting.set(false)
            try {
                audioRecord?.stop()
            } catch (_: Exception) {
            }
        }
    }

    fun playIncomingVoiceFrame(packet: VoicePacket) {
        if (transmitting.get()) return

        val pcmShorts = try {
            when (packet.codec) {
                VoiceCodec.ADPCM4 -> ImaAdpcmCodec.decodeFrame(
                    packet.payload,
                    packet.payloadOffset,
                    packet.payloadLength,
                )
                VoiceCodec.PCM8K -> ImaAdpcmCodec.pcmBytesToShorts(
                    packet.payload,
                    packet.payloadOffset,
                    packet.payloadLength,
                )
            }
        } catch (_: Exception) {
            return
        }
        if (pcmShorts.isEmpty()) return

        val now = System.currentTimeMillis()
        synchronized(rxLock) {
            // Lock onto the active speaker until a brief pause so two ADPCM streams never interleave
            if (activeRxSenderHash != 0 &&
                activeRxSenderHash != packet.senderUuidHash &&
                now - lastRxTimestampMs < SPEAKER_LOCK_TIMEOUT_MS
            ) {
                return
            }

            // Cap buffered frames so memory stays bounded if playback stalls
            if (rxQueuedCount.get() < MAX_QUEUED_FRAMES) {
                rxFrameQueue.add(pcmShorts)
                rxQueuedCount.incrementAndGet()
            }

            val isNewSpeaker = activeRxSenderHash != packet.senderUuidHash
            activeRxSenderHash = packet.senderUuidHash
            activeRxSenderId = packet.senderId
            activeRxChannelId = packet.channelId
            lastRxTimestampMs = now

            if (rxSessionJob?.isActive != true) {
                onRxStateChanged(true, packet.senderId, packet.channelId)
                rxSessionJob = scope.launch(Dispatchers.IO) {
                    runRxSession()
                }
            } else if (isNewSpeaker) {
                onRxStateChanged(true, packet.senderId, packet.channelId)
            }
        }
    }

    private suspend fun runRxSession() {
        val myJob = currentCoroutineContext()[Job]
        try {
            while (currentCoroutineContext().isActive && !transmitting.get()) {
                // 1. Play walkie-talkie "cambio" clip FIRST before playing incoming voice audio
                playCambioCueSuspend()
                if (transmitting.get() || !currentCoroutineContext().isActive) return

                // 2. Drain queued opening frames and stream live incoming voice until silence timeout
                var track: AudioTrack? = synchronized(rxLock) { ensureAudioTrackLocked() }
                try {
                    if (track?.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        track?.play()
                    }
                } catch (_: Exception) {
                    synchronized(rxLock) {
                        releaseAudioTrackLocked()
                        track = ensureAudioTrackLocked()
                    }
                }

                while (currentCoroutineContext().isActive && !transmitting.get()) {
                    val frame = rxFrameQueue.poll()
                    if (frame != null) {
                        rxQueuedCount.decrementAndGet()
                        val t = track ?: synchronized(rxLock) { ensureAudioTrackLocked() }.also { track = it }
                        if (t != null) {
                            try {
                                if (t.playState != AudioTrack.PLAYSTATE_PLAYING) {
                                    t.play()
                                }
                                t.write(frame, 0, frame.size, AudioTrack.WRITE_BLOCKING)
                            } catch (_: Exception) {
                                synchronized(rxLock) {
                                    releaseAudioTrackLocked()
                                    track = null
                                }
                            }
                        }
                        continue
                    }

                    val elapsed = System.currentTimeMillis() - lastRxTimestampMs
                    if (lastRxTimestampMs != 0L && elapsed > RX_IDLE_TIMEOUT_MS) {
                        break
                    }
                    delay(15L)
                }

                // Allow tail audio to finish playing before the closing cue
                if (!transmitting.get() && currentCoroutineContext().isActive) {
                    delay(120L)
                }
                synchronized(rxLock) {
                    try {
                        audioTrack?.pause()
                        audioTrack?.flush()
                    } catch (_: Exception) {
                    }
                }

                // 3. Play walkie-talkie "cambio" clip at the END of incoming voice reception
                if (!transmitting.get() && currentCoroutineContext().isActive) {
                    playCambioCueSuspend()
                }

                // If a new voice burst queued frames while the closing cue played, handle it next
                if (rxFrameQueue.isEmpty()) break
            }
        } finally {
            var cleared = false
            synchronized(rxLock) {
                if (rxSessionJob === myJob) {
                    clearRxQueueLocked()
                    lastRxTimestampMs = 0L
                    activeRxSenderHash = 0
                    activeRxSenderId = null
                    activeRxChannelId = null
                    rxSessionJob = null
                    cleared = true
                }
            }
            stopCuePlayer()
            if (cleared) {
                onRxStateChanged(false, null, null)
            }
        }
    }

    private suspend fun playCambioCueSuspend() {
        withTimeoutOrNull(MAX_CUE_DURATION_MS) {
            suspendCancellableCoroutine { cont ->
                var player: MediaPlayer? = null
                try {
                    val afd = context.resources.openRawResourceFd(R.raw.walkie_talkie_cambio)
                    player = MediaPlayer().apply {
                        setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build()
                        )
                        afd.use { fd ->
                            setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
                        }
                        setVolume(1.0f, 1.0f)
                        setOnCompletionListener { mp ->
                            releasePlayerIfCurrent(mp, stopFirst = false)
                            if (cont.isActive) cont.resume(Unit)
                        }
                        setOnErrorListener { mp, _, _ ->
                            releasePlayerIfCurrent(mp, stopFirst = false)
                            if (cont.isActive) cont.resume(Unit)
                            true
                        }
                        prepare()
                        synchronized(cueLock) {
                            stopCuePlayerLocked()
                            activeCuePlayer = this
                        }
                        start()
                    }
                    cont.invokeOnCancellation {
                        releasePlayerIfCurrent(player, stopFirst = true)
                    }
                } catch (_: Exception) {
                    try {
                        player?.release()
                    } catch (_: Exception) {
                    }
                    if (cont.isActive) cont.resume(Unit)
                }
            }
        }
    }

    private fun releasePlayerIfCurrent(player: MediaPlayer?, stopFirst: Boolean) {
        if (player == null) return
        synchronized(cueLock) {
            if (activeCuePlayer === player) {
                activeCuePlayer = null
            }
        }
        if (stopFirst) {
            try {
                player.stop()
            } catch (_: Exception) {
            }
        }
        try {
            player.release()
        } catch (_: Exception) {
        }
    }

    private fun stopCuePlayer() {
        synchronized(cueLock) {
            stopCuePlayerLocked()
        }
    }

    private fun stopCuePlayerLocked() {
        val player = activeCuePlayer ?: return
        activeCuePlayer = null
        try {
            player.stop()
        } catch (_: Exception) {
        }
        try {
            player.release()
        } catch (_: Exception) {
        }
    }

    private fun stopRxSessionLocked() {
        synchronized(rxLock) {
            rxSessionJob?.cancel()
            rxSessionJob = null
            clearRxQueueLocked()
            lastRxTimestampMs = 0L
            activeRxSenderHash = 0
            activeRxSenderId = null
            activeRxChannelId = null
            try {
                audioTrack?.pause()
                audioTrack?.flush()
            } catch (_: Exception) {
            }
        }
        stopCuePlayer()
        onRxStateChanged(false, null, null)
    }

    private fun clearRxQueueLocked() {
        rxFrameQueue.clear()
        rxQueuedCount.set(0)
    }

    fun releaseAll() {
        stopTransmit()
        synchronized(txLock) {
            txJob?.cancel()
            txJob = null
        }
        stopRxSessionLocked()
        synchronized(rxLock) {
            releaseAudioTrackLocked()
        }
    }

    private fun ensureAudioTrackLocked(): AudioTrack? {
        audioTrack?.let { if (it.state == AudioTrack.STATE_INITIALIZED) return it }
        return try {
            val minBuf = AudioTrack.getMinBufferSize(
                RadProtocol.VOICE_SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuf <= 0) return null
            val bufferSize = maxOf(minBuf, RadProtocol.VOICE_FRAME_PCM_BYTES * 4)
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(RadProtocol.VOICE_SAMPLE_RATE_HZ)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufferSize)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
                .also { track ->
                    if (track.state != AudioTrack.STATE_INITIALIZED) {
                        track.release()
                        return null
                    }
                    audioTrack = track
                }
        } catch (_: Exception) {
            null
        }
    }

    private fun releaseAudioTrackLocked() {
        try {
            audioTrack?.stop()
        } catch (_: Exception) {
        }
        try {
            audioTrack?.release()
        } catch (_: Exception) {
        }
        audioTrack = null
    }

    companion object {
        private const val SPEAKER_LOCK_TIMEOUT_MS = 450L
        private const val RX_IDLE_TIMEOUT_MS = 420L
        private const val MAX_QUEUED_FRAMES = 200
        private const val MAX_CUE_DURATION_MS = 2500L
    }
}
