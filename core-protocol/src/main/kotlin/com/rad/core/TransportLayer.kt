package com.rad.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface TransportListener {
    fun onControlReceived(packet: ControlPacket, source: TransportId)
    fun onVoiceReceived(packet: VoicePacket, source: TransportId)
}

interface TransportLayer {
    val id: TransportId
    val isAvailable: Boolean
    val supportsVoice: Boolean
    val peerCountFlow: StateFlow<Int>

    fun start(listener: TransportListener)
    fun stop()
    fun sendControl(packet: ControlPacket)
    fun sendVoice(packet: VoicePacket)
}

/**
 * In-memory transport layer used by pure-JVM unit tests and Compose @Preview functions.
 */
class FakeTransportLayer(
    override val id: TransportId = TransportId.FAKE,
    override val isAvailable: Boolean = true,
    override val supportsVoice: Boolean = true,
    initialPeers: Int = 0,
) : TransportLayer {

    private val _peerCountFlow = MutableStateFlow(initialPeers)
    override val peerCountFlow: StateFlow<Int> = _peerCountFlow.asStateFlow()

    val sentControls = mutableListOf<ControlPacket>()
    val sentVoices = mutableListOf<VoicePacket>()
    var started: Boolean = false
        private set

    private var listener: TransportListener? = null

    override fun start(listener: TransportListener) {
        this.listener = listener
        started = true
    }

    override fun stop() {
        started = false
        listener = null
    }

    override fun sendControl(packet: ControlPacket) {
        synchronized(sentControls) { sentControls.add(packet) }
    }

    override fun sendVoice(packet: VoicePacket) {
        synchronized(sentVoices) { sentVoices.add(packet) }
    }

    fun setPeers(count: Int) {
        _peerCountFlow.value = count
    }

    fun injectControl(packet: ControlPacket, source: TransportId = id) {
        listener?.onControlReceived(packet, source)
    }

    fun injectVoice(packet: VoicePacket, source: TransportId = id) {
        listener?.onVoiceReceived(packet, source)
    }
}
