package com.rad.app.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import com.rad.app.RadioChecks
import com.rad.core.ControlMessageType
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight connectionless BLE advertising/scanning transport for 16-byte control packets
 * (`PING`, `ACK`, `STOP`). Strictly zero GATT connections and zero audio.
 *
 * Gracefully degrades to scan-only if a device lacks BLE peripheral advertising support.
 */
class BleBeaconTransport(
    private val context: Context,
    private val scope: CoroutineScope,
    private val localUuidHash: Int,
    private val psk: String = "",
) : TransportLayer {

    override val id: TransportId = TransportId.BLE
    override val supportsVoice: Boolean = false

    override val isAvailable: Boolean
        get() = RadioChecks.canRunBleScan(context)

    private val _peerCountFlow = MutableStateFlow(0)
    override val peerCountFlow: StateFlow<Int> = _peerCountFlow.asStateFlow()

    private val bluetoothManager: BluetoothManager?
        get() = context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    private val running = AtomicBoolean(false)
    private var scanner: BluetoothLeScanner? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var activeAdvertiseCallback: AdvertiseCallback? = null
    private var advertiseStopJob: Job? = null
    private var pruneJob: Job? = null

    private val seenBlePeers = ConcurrentHashMap<Int, Long>()

    @Volatile
    private var listener: TransportListener? = null

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handleScanResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            for (r in results) handleScanResult(r)
        }

        override fun onScanFailed(errorCode: Int) {
            // Leave running flag intact; service can re-arm when radio state recovers
        }
    }

    private fun handleScanResult(result: ScanResult) {
        val data = result.scanRecord?.getManufacturerSpecificData(RadProtocol.BLE_MANUFACTURER_ID)
            ?: return
        val decoded = RadProtocol.decodeControl(data, data.size, psk = psk) ?: return
        if (decoded.senderUuidHash != localUuidHash) {
            seenBlePeers[decoded.senderUuidHash] = System.currentTimeMillis()
            _peerCountFlow.value = seenBlePeers.size
        }
        listener?.onControlReceived(decoded, TransportId.BLE)
    }

    @SuppressLint("MissingPermission")
    override fun start(listener: TransportListener) {
        this.listener = listener
        if (!RadioChecks.canRunBleScan(context)) {
            stop()
            return
        }
        if (!running.compareAndSet(false, true)) return

        try {
            val adapter = bluetoothManager?.adapter ?: run {
                running.set(false)
                return
            }
            if (!adapter.isEnabled) {
                running.set(false)
                return
            }
            scanner = adapter.bluetoothLeScanner
            advertiser = if (adapter.isMultipleAdvertisementSupported) {
                adapter.bluetoothLeAdvertiser
            } else {
                // Scan-only fallback on devices without BLE peripheral support
                null
            }

            // Explicit ScanFilter on Manufacturer ID + active protocol byte (0x52 with PSK, 0x51 without)
            val filter = ScanFilter.Builder()
                .setManufacturerData(
                    RadProtocol.BLE_MANUFACTURER_ID,
                    byteArrayOf(RadProtocol.activeControlMagic(psk)),
                    byteArrayOf(0xFF.toByte()),
                )
                .build()

            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setReportDelay(0L)
                .build()

            scanner?.startScan(listOf(filter), settings, scanCallback)
        } catch (_: SecurityException) {
            running.set(false)
            return
        } catch (_: Exception) {
            running.set(false)
            return
        }

        pruneJob = scope.launch(Dispatchers.IO) {
            while (running.get() && currentCoroutineContext().isActive) {
                delay(15_000L)
                val now = System.currentTimeMillis()
                var changed = false
                val iter = seenBlePeers.entries.iterator()
                while (iter.hasNext()) {
                    if (now - iter.next().value > RadProtocol.PEER_CACHE_TTL_MS) {
                        iter.remove()
                        changed = true
                    }
                }
                if (changed) _peerCountFlow.value = seenBlePeers.size
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun stop() {
        running.set(false)
        pruneJob?.cancel()
        pruneJob = null
        advertiseStopJob?.cancel()
        advertiseStopJob = null
        stopAdvertisingQuietly()
        try {
            scanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
        scanner = null
        advertiser = null
        seenBlePeers.clear()
        _peerCountFlow.value = 0
        listener = null
    }

    @SuppressLint("MissingPermission")
    override fun sendControl(packet: ControlPacket) {
        if (!running.get()) return
        if (!RadioChecks.canRunBleAdvertise(context)) return
        val adv = advertiser ?: return

        val bytes = RadProtocol.encodeControl(packet, psk = psk)
        if (bytes.size > RadProtocol.BLE_MAX_MANUFACTURER_PAYLOAD) return

        val burstDurationMs = if (packet.type == ControlMessageType.PING) {
            PING_AD_DURATION_MS
        } else {
            SIGNAL_AD_DURATION_MS
        }

        scope.launch(Dispatchers.IO) {
            stopAdvertisingQuietly()
            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(false)
                .setTimeout(burstDurationMs.toInt())
                .build()

            val data = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addManufacturerData(RadProtocol.BLE_MANUFACTURER_ID, bytes)
                .build()

            val callback = object : AdvertiseCallback() {
                override fun onStartFailure(errorCode: Int) {
                    activeAdvertiseCallback = null
                }
            }
            activeAdvertiseCallback = callback

            try {
                adv.startAdvertising(settings, data, callback)
            } catch (_: SecurityException) {
                activeAdvertiseCallback = null
                return@launch
            } catch (_: Exception) {
                activeAdvertiseCallback = null
                return@launch
            }

            advertiseStopJob?.cancel()
            advertiseStopJob = scope.launch(Dispatchers.IO) {
                delay(burstDurationMs + 100L)
                stopAdvertisingQuietly()
            }
        }
    }

    override fun sendVoice(packet: VoicePacket) {
        // Strictly prohibited: zero audio over BLE.
    }

    @SuppressLint("MissingPermission")
    private fun stopAdvertisingQuietly() {
        val cb = activeAdvertiseCallback ?: return
        activeAdvertiseCallback = null
        try {
            advertiser?.stopAdvertising(cb)
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val PING_AD_DURATION_MS = 3000L
        private const val SIGNAL_AD_DURATION_MS = 1800L
    }
}
