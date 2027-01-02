package com.rad.app.transport

import android.content.Context
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import com.rad.app.RadioChecks
import com.rad.core.ControlPacket
import com.rad.core.RadProtocol
import com.rad.core.TransportId
import com.rad.core.TransportLayer
import com.rad.core.TransportListener
import com.rad.core.VoicePacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Routerless offline voice + control transport backed by Google Nearby Connections
 * (`Strategy.P2P_CLUSTER`, service ID `com.rad.app.mesh`).
 *
 * Strictly uses `Payload.fromBytes(...)` ONLY — zero file transfers.
 */
class NearbyP2pTransport(
    private val context: Context,
    private val scope: CoroutineScope,
    private val localUuidHash: Int,
    private val psk: String = "",
) : TransportLayer {

    override val id: TransportId = TransportId.NEARBY
    override val supportsVoice: Boolean = true

    override val isAvailable: Boolean
        get() = RadioChecks.canRunNearby(context)

    private val _peerCountFlow = MutableStateFlow(0)
    override val peerCountFlow: StateFlow<Int> = _peerCountFlow.asStateFlow()

    private val client: ConnectionsClient by lazy {
        Nearby.getConnectionsClient(context.applicationContext)
    }

    private val running = AtomicBoolean(false)
    private val connectedEndpoints = ConcurrentHashMap.newKeySet<String>()
    private val pendingEndpoints = ConcurrentHashMap.newKeySet<String>()

    private var advertiseRetryJob: Job? = null
    private var discoverRetryJob: Job? = null
    private var advertiseBackoffMs = INITIAL_BACKOFF_MS
    private var discoverBackoffMs = INITIAL_BACKOFF_MS

    @Volatile
    private var listener: TransportListener? = null

    private val endpointName: String
        get() = "$HANDSHAKE_PREFIX${localUuidHash.toUInt().toString(16)}"

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (payload.type != Payload.Type.BYTES) return
            val bytes = payload.asBytes() ?: return
            if (bytes.isEmpty()) return

            when (bytes[0]) {
                RadProtocol.CONTROL_MAGIC_V1,
                RadProtocol.CONTROL_MAGIC_V2,
                -> {
                    val decoded = RadProtocol.decodeControl(bytes, bytes.size, psk = psk) ?: return
                    listener?.onControlReceived(decoded, TransportId.NEARBY)
                }

                RadProtocol.VOICE_TYPE_CODE -> {
                    val decoded = RadProtocol.decodeVoice(bytes, bytes.size) ?: return
                    listener?.onVoiceReceived(decoded, TransportId.NEARBY)
                }
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            // Byte payloads arrive atomically in a single callback.
        }
    }

    private val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            if (!running.get()) {
                client.rejectConnection(endpointId)
                return
            }
            // Auto-accept only matching RAD handshake token (no PIN dialog during events)
            if (info.endpointName.startsWith(HANDSHAKE_PREFIX)) {
                try {
                    client.acceptConnection(endpointId, payloadCallback)
                } catch (_: Exception) {
                }
            } else {
                try {
                    client.rejectConnection(endpointId)
                } catch (_: Exception) {
                }
            }
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            pendingEndpoints.remove(endpointId)
            if (result.status.isSuccess) {
                connectedEndpoints.add(endpointId)
                _peerCountFlow.value = connectedEndpoints.size
            } else {
                connectedEndpoints.remove(endpointId)
                _peerCountFlow.value = connectedEndpoints.size
            }
        }

        override fun onDisconnected(endpointId: String) {
            pendingEndpoints.remove(endpointId)
            connectedEndpoints.remove(endpointId)
            _peerCountFlow.value = connectedEndpoints.size
        }
    }

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (!running.get()) return
            if (info.serviceId != SERVICE_ID) return
            if (!info.endpointName.startsWith(HANDSHAKE_PREFIX)) return
            if (info.endpointName == endpointName) return
            if (connectedEndpoints.contains(endpointId) || !pendingEndpoints.add(endpointId)) return

            // Deterministic tie-breaker to avoid dual simultaneous connection requests
            if (endpointName > info.endpointName) {
                pendingEndpoints.remove(endpointId)
                return
            }

            try {
                client.requestConnection(endpointName, endpointId, connectionLifecycleCallback)
                    .addOnFailureListener {
                        pendingEndpoints.remove(endpointId)
                    }
            } catch (_: Exception) {
                pendingEndpoints.remove(endpointId)
            }
        }

        override fun onEndpointLost(endpointId: String) {
            pendingEndpoints.remove(endpointId)
        }
    }

    override fun start(listener: TransportListener) {
        this.listener = listener
        if (!isAvailable) {
            stop()
            return
        }
        if (!running.compareAndSet(false, true)) return
        advertiseBackoffMs = INITIAL_BACKOFF_MS
        discoverBackoffMs = INITIAL_BACKOFF_MS
        startAdvertising()
        startDiscovery()
    }

    override fun stop() {
        running.set(false)
        advertiseRetryJob?.cancel()
        advertiseRetryJob = null
        discoverRetryJob?.cancel()
        discoverRetryJob = null
        pendingEndpoints.clear()
        connectedEndpoints.clear()
        _peerCountFlow.value = 0
        try {
            client.stopAdvertising()
        } catch (_: Exception) {
        }
        try {
            client.stopDiscovery()
        } catch (_: Exception) {
        }
        try {
            client.stopAllEndpoints()
        } catch (_: Exception) {
        }
        listener = null
    }

    override fun sendControl(packet: ControlPacket) {
        if (!running.get() || connectedEndpoints.isEmpty()) return
        val bytes = RadProtocol.encodeControl(packet, psk = psk)
        sendBytesToAll(bytes)
    }

    override fun sendVoice(packet: VoicePacket) {
        if (!running.get() || connectedEndpoints.isEmpty()) return
        val bytes = RadProtocol.encodeVoice(packet)
        sendBytesToAll(bytes)
    }

    private fun sendBytesToAll(bytes: ByteArray) {
        val targets = connectedEndpoints.toList()
        if (targets.isEmpty()) return
        try {
            client.sendPayload(targets, Payload.fromBytes(bytes))
        } catch (_: Exception) {
        }
    }

    private fun startAdvertising() {
        if (!running.get() || !isAvailable) return
        val options = AdvertisingOptions.Builder()
            .setStrategy(Strategy.P2P_CLUSTER)
            .build()
        try {
            client.startAdvertising(endpointName, SERVICE_ID, connectionLifecycleCallback, options)
                .addOnSuccessListener {
                    advertiseBackoffMs = INITIAL_BACKOFF_MS
                }
                .addOnFailureListener {
                    scheduleAdvertiseRetry()
                }
        } catch (_: Exception) {
            scheduleAdvertiseRetry()
        }
    }

    private fun startDiscovery() {
        if (!running.get() || !isAvailable) return
        val options = DiscoveryOptions.Builder()
            .setStrategy(Strategy.P2P_CLUSTER)
            .build()
        try {
            client.startDiscovery(SERVICE_ID, discoveryCallback, options)
                .addOnSuccessListener {
                    discoverBackoffMs = INITIAL_BACKOFF_MS
                }
                .addOnFailureListener {
                    scheduleDiscoverRetry()
                }
        } catch (_: Exception) {
            scheduleDiscoverRetry()
        }
    }

    private fun scheduleAdvertiseRetry() {
        if (!running.get()) return
        advertiseRetryJob?.cancel()
        val delayMs = advertiseBackoffMs
        advertiseBackoffMs = (advertiseBackoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
        advertiseRetryJob = scope.launch(Dispatchers.IO) {
            delay(delayMs)
            startAdvertising()
        }
    }

    private fun scheduleDiscoverRetry() {
        if (!running.get()) return
        discoverRetryJob?.cancel()
        val delayMs = discoverBackoffMs
        discoverBackoffMs = (discoverBackoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
        discoverRetryJob = scope.launch(Dispatchers.IO) {
            delay(delayMs)
            startDiscovery()
        }
    }

    companion object {
        const val SERVICE_ID = "com.rad.app.mesh"
        private const val HANDSHAKE_PREFIX = "SP1|"
        private const val INITIAL_BACKOFF_MS = 1500L
        private const val MAX_BACKOFF_MS = 30_000L
    }
}
