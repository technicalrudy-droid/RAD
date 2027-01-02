package com.rad.app.transport

import com.rad.core.ControlPacket
import com.rad.core.TransportId
import com.rad.core.TransportLayer
import com.rad.core.TransportListener
import com.rad.core.VoicePacket
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Optional extension stub for bridging RAD control packets over an external
 * TLS MQTT broker (EMQX port 8883). Disabled by default so the app remains 100%
 * offline with zero cloud dependencies when `local.properties` MQTT keys are blank.
 */
class InternetRelayTransport : TransportLayer {

    override val id: TransportId = TransportId.MQTT
    override val isAvailable: Boolean = ENABLE_INTERNET_RELAY
    override val supportsVoice: Boolean = false

    private val _peerCountFlow = MutableStateFlow(0)
    override val peerCountFlow: StateFlow<Int> = _peerCountFlow.asStateFlow()

    override fun start(listener: TransportListener) {
        if (!ENABLE_INTERNET_RELAY) return
        // Connect TLS MQTT client using BuildConfig.MQTT_* and pass decoded
        // ControlPackets (v2 when EVENT_PSK is set) to listener.onControlReceived(..., TransportId.MQTT).
    }

    override fun stop() {
        if (!ENABLE_INTERNET_RELAY) return
        // Disconnect TLS MQTT client and reset peer count.
    }

    override fun sendControl(packet: ControlPacket) {
        if (!ENABLE_INTERNET_RELAY) return
        // Publish RadProtocol.encodeControl(packet, psk = BuildConfig.EVENT_PSK) with QoS 0.
    }

    override fun sendVoice(packet: VoicePacket) {
        // Control relay only; use VoiceChunker (5 x 40 ms -> 200 ms) if enabling MQTT voice.
    }

    companion object {
        const val ENABLE_INTERNET_RELAY = false
    }
}
