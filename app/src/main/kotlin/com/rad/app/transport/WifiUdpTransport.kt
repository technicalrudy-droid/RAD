package com.rad.app.transport

import android.content.Context
import android.net.ConnectivityManager
import com.rad.core.ControlPacket
import com.rad.core.RadProtocol
import com.rad.core.TransportId
import com.rad.core.TransportLayer
import com.rad.core.TransportListener
import com.rad.core.VoicePacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Primary low-latency local Wi-Fi / hotspot UDP transport.
 * - Control port 45678 (fixed 16-byte packets)
 * - Voice port 45679 (10-byte header + ADPCM4/PCM8k payload)
 * - Uses ConnectivityManager + LinkProperties / NetworkInterface for subnet broadcast
 *   (no reliance on deprecated DhcpInfo).
 * - Maintains a 2-minute peer unicast cache to survive routers that partially filter broadcasts.
 */
class WifiUdpTransport(
    private val context: Context,
    private val scope: CoroutineScope,
    private val localUuidHash: Int,
    private val psk: String = "",
) : TransportLayer {

    override val id: TransportId = TransportId.UDP
    override val supportsVoice: Boolean = true

    override val isAvailable: Boolean
        get() = true

    private val _peerCountFlow = MutableStateFlow(0)
    override val peerCountFlow: StateFlow<Int> = _peerCountFlow.asStateFlow()

    private val running = AtomicBoolean(false)
    private val socketLock = Any()

    private var controlSocket: DatagramSocket? = null
    private var voiceSocket: DatagramSocket? = null
    private var sendSocket: DatagramSocket? = null

    private var controlRxJob: Job? = null
    private var voiceRxJob: Job? = null
    private var cachePruneJob: Job? = null

    @Volatile
    private var listener: TransportListener? = null

    // Recently seen peer IPv4 addresses (ip -> lastSeenMs) for unicast fallback
    private val peerCache = ConcurrentHashMap<InetAddress, Long>()

    override fun start(listener: TransportListener) {
        this.listener = listener
        if (!running.compareAndSet(false, true)) return

        controlRxJob = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(256)
            while (running.get() && currentCoroutineContext().isActive) {
                val socket = openControlSocket()
                if (socket == null) {
                    delay(1000L)
                    continue
                }
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    val decoded = RadProtocol.decodeControl(packet.data, packet.length, psk = psk) ?: continue
                    if (decoded.senderUuidHash != localUuidHash) {
                        recordPeer(packet.address)
                    }
                    this@WifiUdpTransport.listener?.onControlReceived(decoded, TransportId.UDP)
                } catch (_: SocketException) {
                    if (!running.get()) break
                    closeControlSocket()
                    delay(400L)
                } catch (_: Exception) {
                    if (!running.get()) break
                    delay(200L)
                }
            }
        }

        voiceRxJob = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(1500)
            while (running.get() && currentCoroutineContext().isActive) {
                val socket = openVoiceSocket()
                if (socket == null) {
                    delay(1000L)
                    continue
                }
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    val decoded = RadProtocol.decodeVoice(packet.data, packet.length) ?: continue
                    if (decoded.senderUuidHash != localUuidHash) {
                        recordPeer(packet.address)
                    }
                    // Copy payload out of reusable receive buffer before dispatching downstream
                    val safeCopy = VoicePacket(
                        channelId = decoded.channelId,
                        senderId = decoded.senderId,
                        senderUuidHash = decoded.senderUuidHash,
                        sequenceNumber = decoded.sequenceNumber,
                        codec = decoded.codec,
                        payload = decoded.copyPayloadBytes(),
                    )
                    this@WifiUdpTransport.listener?.onVoiceReceived(safeCopy, TransportId.UDP)
                } catch (_: SocketException) {
                    if (!running.get()) break
                    closeVoiceSocket()
                    delay(400L)
                } catch (_: Exception) {
                    if (!running.get()) break
                    delay(200L)
                }
            }
        }

        cachePruneJob = scope.launch(Dispatchers.IO) {
            while (running.get() && currentCoroutineContext().isActive) {
                delay(15_000L)
                prunePeerCache()
            }
        }
    }

    override fun stop() {
        if (!running.compareAndSet(true, false)) return
        controlRxJob?.cancel()
        controlRxJob = null
        voiceRxJob?.cancel()
        voiceRxJob = null
        cachePruneJob?.cancel()
        cachePruneJob = null
        closeAllSockets()
        peerCache.clear()
        _peerCountFlow.value = 0
        listener = null
    }

    override fun sendControl(packet: ControlPacket) {
        if (!running.get()) return
        val bytes = RadProtocol.encodeControl(packet, psk = psk)
        val socket = ensureSendSocket() ?: return
        prunePeerCache()

        val targets = linkedSetOf<InetAddress>()
        targets.addAll(resolveBroadcastAddresses())
        targets.addAll(peerCache.keys)

        for (addr in targets) {
            try {
                socket.send(DatagramPacket(bytes, bytes.size, addr, RadProtocol.CONTROL_PORT))
            } catch (_: Exception) {
                // Ignore transient per-target network errors
            }
        }
    }

    override fun sendVoice(packet: VoicePacket) {
        if (!running.get()) return
        val bytes = RadProtocol.encodeVoice(packet)
        val socket = ensureSendSocket() ?: return

        val targets = linkedSetOf<InetAddress>()
        targets.addAll(resolveBroadcastAddresses())
        targets.addAll(peerCache.keys)

        for (addr in targets) {
            try {
                socket.send(DatagramPacket(bytes, bytes.size, addr, RadProtocol.VOICE_PORT))
            } catch (_: Exception) {
            }
        }
    }

    private fun recordPeer(addr: InetAddress?) {
        if (addr == null || addr.isLoopbackAddress || addr.isAnyLocalAddress) return
        if (isLocalAddress(addr)) return
        peerCache[addr] = System.currentTimeMillis()
        _peerCountFlow.value = peerCache.size
    }

    private fun prunePeerCache() {
        val now = System.currentTimeMillis()
        var changed = false
        val iter = peerCache.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (now - entry.value > RadProtocol.PEER_CACHE_TTL_MS) {
                iter.remove()
                changed = true
            }
        }
        if (changed) {
            _peerCountFlow.value = peerCache.size
        }
    }

    private fun isLocalAddress(addr: InetAddress): Boolean {
        return try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            interfaces.any { iface ->
                Collections.list(iface.inetAddresses).any { it == addr }
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun resolveBroadcastAddresses(): List<InetAddress> {
        val preferred = linkedSetOf<InetAddress>()
        val secondary = linkedSetOf<InetAddress>()

        // 1. ConnectivityManager + LinkProperties (modern non-deprecated path)
        try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val activeNetwork = cm?.activeNetwork
            val linkProps = if (activeNetwork != null) cm.getLinkProperties(activeNetwork) else null
            linkProps?.linkAddresses?.forEach { linkAddr ->
                val ip = linkAddr.address
                val prefix = linkAddr.prefixLength
                if (ip is Inet4Address && !ip.isLoopbackAddress && prefix in 1..30) {
                    computeDirectedBroadcast(ip, prefix)?.let { preferred.add(it) }
                }
            }
        } catch (_: Exception) {
        }

        // 2. NetworkInterface enumeration (also covers mobile hotspot / tethering interfaces)
        try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback || iface.isPointToPoint) continue
                val name = iface.name.lowercase()
                val isLanLike = name.startsWith("wlan") ||
                    name.startsWith("ap") ||
                    name.startsWith("swlan") ||
                    name.startsWith("softap") ||
                    name.startsWith("eth") ||
                    name.startsWith("rndis") ||
                    name.startsWith("tether")
                for (ifaceAddr in iface.interfaceAddresses) {
                    val ip = ifaceAddr.address
                    val bcast = ifaceAddr.broadcast
                    if (ip is Inet4Address && bcast is Inet4Address && !bcast.isLoopbackAddress) {
                        if (isLanLike) preferred.add(bcast) else secondary.add(bcast)
                    }
                }
            }
        } catch (_: Exception) {
        }

        val out = linkedSetOf<InetAddress>()
        out.addAll(preferred)
        if (out.isEmpty()) out.addAll(secondary)
        out.add(GLOBAL_BROADCAST)
        return out.toList()
    }

    private fun computeDirectedBroadcast(address: Inet4Address, prefixLength: Int): InetAddress? {
        return try {
            val raw = address.address
            val ipInt = ((raw[0].toInt() and 0xFF) shl 24) or
                ((raw[1].toInt() and 0xFF) shl 16) or
                ((raw[2].toInt() and 0xFF) shl 8) or
                (raw[3].toInt() and 0xFF)
            val mask = if (prefixLength == 0) 0 else (-1 shl (32 - prefixLength))
            val bcastInt = (ipInt and mask) or mask.inv()
            val out = byteArrayOf(
                ((bcastInt ushr 24) and 0xFF).toByte(),
                ((bcastInt ushr 16) and 0xFF).toByte(),
                ((bcastInt ushr 8) and 0xFF).toByte(),
                (bcastInt and 0xFF).toByte(),
            )
            InetAddress.getByAddress(out)
        } catch (_: Exception) {
            null
        }
    }

    private fun openControlSocket(): DatagramSocket? = synchronized(socketLock) {
        controlSocket?.let { if (!it.isClosed) return it }
        return try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(RadProtocol.CONTROL_PORT))
            }.also { controlSocket = it }
        } catch (_: Exception) {
            null
        }
    }

    private fun openVoiceSocket(): DatagramSocket? = synchronized(socketLock) {
        voiceSocket?.let { if (!it.isClosed) return it }
        return try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                receiveBufferSize = 64 * 1024
                bind(InetSocketAddress(RadProtocol.VOICE_PORT))
            }.also { voiceSocket = it }
        } catch (_: Exception) {
            null
        }
    }

    private fun ensureSendSocket(): DatagramSocket? = synchronized(socketLock) {
        sendSocket?.let { if (!it.isClosed) return it }
        return try {
            DatagramSocket().apply {
                broadcast = true
                reuseAddress = true
            }.also { sendSocket = it }
        } catch (_: Exception) {
            null
        }
    }

    private fun closeControlSocket() = synchronized(socketLock) {
        try {
            controlSocket?.close()
        } catch (_: Exception) {
        }
        controlSocket = null
    }

    private fun closeVoiceSocket() = synchronized(socketLock) {
        try {
            voiceSocket?.close()
        } catch (_: Exception) {
        }
        voiceSocket = null
    }

    private fun closeAllSockets() = synchronized(socketLock) {
        try {
            controlSocket?.close()
        } catch (_: Exception) {
        }
        controlSocket = null
        try {
            voiceSocket?.close()
        } catch (_: Exception) {
        }
        voiceSocket = null
        try {
            sendSocket?.close()
        } catch (_: Exception) {
        }
        sendSocket = null
    }

    companion object {
        private val GLOBAL_BROADCAST: InetAddress by lazy {
            InetAddress.getByName("255.255.255.255")
        }
    }
}
