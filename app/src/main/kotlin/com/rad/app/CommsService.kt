package com.rad.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.rad.app.transport.BleBeaconTransport
import com.rad.app.transport.InternetRelayTransport
import com.rad.app.transport.NearbyP2pTransport
import com.rad.app.transport.WifiUdpTransport
import com.rad.app.widget.RadWidgets
import com.rad.core.ControlMessageType
import com.rad.core.ControlPacket
import com.rad.core.LinkMode
import com.rad.core.MeshRouter
import com.rad.core.SlotEntry
import com.rad.core.SlotKind
import com.rad.core.SlotPresets
import com.rad.core.RadProtocol
import com.rad.core.TransportId
import com.rad.core.TransportListener
import com.rad.core.VoiceCodec
import com.rad.core.VoicePacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class CommsService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var prefs: Prefs
    private lateinit var notificationManager: NotificationManager
    private lateinit var alarmPlayer: AlarmPlayer
    private lateinit var audioEngine: AudioEngine
    private lateinit var meshRouter: MeshRouter

    private var peerObserverJob: Job? = null
    private var badgeObserverJob: Job? = null
    private var pingFlashJob: Job? = null

    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val armedRunning = AtomicBoolean(false)

    @Volatile
    private var currentChannelId: Int = SlotPresets.ALL_CHANNEL_ID
    @Volatile
    private var currentSenderId: Int = Prefs.DEFAULT_ANDROID_SENDER_ID
    @Volatile
    private var currentChannels: List<SlotEntry> = SlotPresets.defaultChannels()
    @Volatile
    private var currentSenders: List<SlotEntry> = SlotPresets.defaultSenders()
    @Volatile
    private var currentLinkMode: LinkMode = LinkMode.AUTO
    @Volatile
    private var localUuidHash: Int = 1
    @Volatile
    private var activeAlarmSenderHash: Int = 0

    override fun onCreate() {
        super.onCreate()
        instanceRef = WeakReference(this)
        prefs = Prefs(this)
        localUuidHash = prefs.deviceUuidHash
        currentChannels = prefs.channels
        currentSenders = prefs.senders
        currentChannelId = prefs.channelId
        currentSenderId = prefs.senderId
        currentLinkMode = prefs.linkMode

        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createNotificationChannels()

        alarmPlayer = AlarmPlayer(
            context = this,
            scope = serviceScope,
            onAutoStopped = {
                activeAlarmSenderHash = 0
                cancelAlarmNotification()
                CommsStateHolder.update {
                    it.copy(
                        isAlarmActive = false,
                        alarmSenderId = null,
                        alarmChannelId = null,
                        alarmHopCount = 0,
                    )
                }
                RadWidgets.updateAll(this)
            },
        )

        audioEngine = AudioEngine(
            context = this,
            scope = serviceScope,
            onSendVoicePacket = { packet -> meshRouter.sendLocalVoice(packet) },
            onTxStateChanged = { tx ->
                CommsStateHolder.update { it.copy(isTransmittingPtt = tx) }
            },
            onRxStateChanged = { rx, senderId, channelId ->
                CommsStateHolder.update {
                    it.copy(
                        isReceivingVoice = rx,
                        receivingVoiceSenderId = senderId,
                        receivingVoiceChannelId = channelId,
                    )
                }
            },
        )

        val eventPsk = BuildConfig.EVENT_PSK
        val transports = listOf(
            WifiUdpTransport(this, serviceScope, localUuidHash, psk = eventPsk),
            NearbyP2pTransport(this, serviceScope, localUuidHash, psk = eventPsk),
            BleBeaconTransport(this, serviceScope, localUuidHash, psk = eventPsk),
            InternetRelayTransport(),
        )

        meshRouter = MeshRouter(
            localUuidHash = localUuidHash,
            scope = serviceScope,
            transports = transports,
            onLocalControl = { packet, _ -> handleLocalControl(packet) },
            onLocalVoice = { packet, _ ->
                if (armedRunning.get()) {
                    audioEngine.playIncomingVoiceFrame(packet)
                }
            },
            psk = eventPsk,
            mqttEnabled = InternetRelayTransport.ENABLE_INTERNET_RELAY && BuildConfig.MQTT_HOST.isNotBlank(),
        )
        meshRouter.configure(currentChannelId, currentSenderId, currentLinkMode)

        CommsStateHolder.update {
            it.copy(
                channels = currentChannels,
                senders = currentSenders,
                channelId = currentChannelId,
                senderId = currentSenderId,
                linkMode = currentLinkMode,
                micGranted = RadioChecks.hasMicPermission(this),
                radioIssue = RadioChecks.detectIssue(this, currentLinkMode),
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_ARM -> startArmedMode()
            ACTION_DISARM -> {
                stopArmedMode()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP_ACK -> stopAndAck()
            ACTION_REFRESH_RADIOS -> refreshRadioState()
            null -> {
                if (prefs.isArmed) {
                    startArmedMode()
                } else {
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
        }
        return if (armedRunning.get()) START_STICKY else START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopArmedMode()
        audioEngine.releaseAll()
        serviceScope.cancel()
        if (instanceRef?.get() === this) {
            instanceRef = null
        }
        super.onDestroy()
    }

    fun setChannelId(channelId: Int) {
        currentChannelId = channelId and 0xFF
        prefs.channelId = currentChannelId
        meshRouter.configure(currentChannelId, currentSenderId, currentLinkMode)
        CommsStateHolder.update { it.copy(channelId = currentChannelId) }
        if (armedRunning.get()) updateForegroundNotification()
    }

    fun setSenderId(senderId: Int) {
        currentSenderId = senderId and 0xFF
        prefs.senderId = currentSenderId
        meshRouter.configure(currentChannelId, currentSenderId, currentLinkMode)
        CommsStateHolder.update { it.copy(senderId = currentSenderId) }
        if (armedRunning.get()) updateForegroundNotification()
    }

    fun syncPresets(channels: List<SlotEntry>, senders: List<SlotEntry>, chId: Int, sid: Int) {
        currentChannels = channels
        currentSenders = senders
        currentChannelId = chId and 0xFF
        currentSenderId = sid and 0xFF
        meshRouter.configure(currentChannelId, currentSenderId, currentLinkMode)
        if (armedRunning.get()) updateForegroundNotification()
    }

    fun setLinkMode(mode: LinkMode) {
        currentLinkMode = mode
        prefs.linkMode = mode
        meshRouter.configure(currentChannelId, currentSenderId, currentLinkMode)
        CommsStateHolder.update {
            it.copy(
                linkMode = mode,
                radioIssue = RadioChecks.detectIssue(this, mode),
            )
        }
        if (armedRunning.get()) updateForegroundNotification()
    }

    fun refreshRadioState() {
        val issue = RadioChecks.detectIssue(this, currentLinkMode)
        CommsStateHolder.update {
            it.copy(
                micGranted = RadioChecks.hasMicPermission(this),
                radioIssue = issue,
            )
        }
        if (armedRunning.get()) {
            meshRouter.configure(currentChannelId, currentSenderId, currentLinkMode)
            meshRouter.start()
            updateForegroundNotification()
        }
    }

    fun startPtt() {
        if (!currentLinkMode.allowsVoice) return
        if (!RadioChecks.hasMicPermission(this)) return
        audioEngine.startTransmit(
            channelId = currentChannelId,
            senderId = currentSenderId,
            localUuidHash = localUuidHash,
            codec = VoiceCodec.ADPCM4,
        )
    }

    fun stopPtt() {
        audioEngine.stopTransmit()
    }

    fun sendPing() {
        pingFlashJob?.cancel()
        CommsStateHolder.update {
            it.copy(
                isSendingPing = true,
                pingFlashEventId = eventCounter.incrementAndGet(),
            )
        }
        meshRouter.sendLocalPing(currentChannelId, currentSenderId)
        pingFlashJob = serviceScope.launch(Dispatchers.IO) {
            delay(500L)
            CommsStateHolder.update { it.copy(isSendingPing = false) }
        }
    }

    fun stopAndAck() {
        val wasRinging = alarmPlayer.isActive()
        alarmPlayer.stop()
        activeAlarmSenderHash = 0
        cancelAlarmNotification()
        CommsStateHolder.update {
            it.copy(
                isAlarmActive = false,
                alarmSenderId = null,
                alarmChannelId = null,
                alarmHopCount = 0,
                localStopFlashEventId = eventCounter.incrementAndGet(),
            )
        }
        meshRouter.sendLocalAck(currentChannelId, currentSenderId)
        if (!wasRinging) {
            meshRouter.sendLocalStop(currentChannelId, currentSenderId)
        }
        audioEngine.playAckChirpAsync()
    }

    private fun handleLocalControl(packet: ControlPacket) {
        if (!armedRunning.get()) return
        when (packet.type) {
            ControlMessageType.PING -> {
                activeAlarmSenderHash = packet.senderUuidHash
                alarmPlayer.start()
                postAlarmNotification(packet.senderId, packet.channelId, packet.hopCount)
                CommsStateHolder.update {
                    it.copy(
                        isAlarmActive = true,
                        alarmSenderId = packet.senderId,
                        alarmChannelId = packet.channelId,
                        alarmHopCount = packet.hopCount,
                    )
                }
                RadWidgets.updateAll(this)
            }

            ControlMessageType.ACK -> {
                CommsStateHolder.update {
                    it.copy(
                        ackFlashSenderId = packet.senderId,
                        ackFlashEventId = eventCounter.incrementAndGet(),
                    )
                }
                audioEngine.playAckChirpAsync()
            }

            ControlMessageType.STOP -> {
                if (activeAlarmSenderHash == 0 || activeAlarmSenderHash == packet.senderUuidHash) {
                    alarmPlayer.stop()
                    activeAlarmSenderHash = 0
                    cancelAlarmNotification()
                    CommsStateHolder.update {
                        it.copy(
                            isAlarmActive = false,
                            alarmSenderId = null,
                            alarmChannelId = null,
                            alarmHopCount = 0,
                        )
                    }
                    RadWidgets.updateAll(this)
                }
            }
        }
    }

    /**
     * Android 14+ safe foreground start: dynamically passes ONLY the
     * FOREGROUND_SERVICE_TYPE_* flags whose runtime permissions are currently granted.
     */
    private fun computeAllowedForegroundTypes(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && RadioChecks.hasMicPermission(this)) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val hasBtOrNearby = RadioChecks.hasBluetoothPermissions(this) ||
                RadioChecks.hasNearbyWifiPermission(this)
            if (hasBtOrNearby) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
        }
        return type
    }

    private fun startArmedMode() {
        prefs.isArmed = true
        val notification = buildServiceNotification()
        val fgTypes = computeAllowedForegroundTypes()

        val started = try {
            ServiceCompat.startForeground(this, SERVICE_NOTIFICATION_ID, notification, fgTypes)
            true
        } catch (_: SecurityException) {
            // Fall back safely to mediaPlayback-only so Wi-Fi/BLE alerts stay active
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceCompat.startForeground(
                        this,
                        SERVICE_NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                    )
                } else {
                    startForeground(SERVICE_NOTIFICATION_ID, notification)
                }
                true
            } catch (_: Exception) {
                false
            }
        } catch (_: Exception) {
            false
        }

        if (!started) {
            stopSelf()
            return
        }

        if (armedRunning.compareAndSet(false, true)) {
            acquireLocks()
            meshRouter.configure(currentChannelId, currentSenderId, currentLinkMode)
            meshRouter.start()
            observeRouterFlows()
        } else {
            meshRouter.configure(currentChannelId, currentSenderId, currentLinkMode)
            meshRouter.start()
            updateForegroundNotification()
        }

        CommsStateHolder.update {
            it.copy(
                isArmed = true,
                micGranted = RadioChecks.hasMicPermission(this),
                radioIssue = RadioChecks.detectIssue(this, currentLinkMode),
            )
        }
        RadWidgets.updateAll(this)

        if (pendingPttOnStart) {
            pendingPttOnStart = false
            startPtt()
        }
    }

    private fun stopArmedMode() {
        prefs.isArmed = false
        armedRunning.set(false)
        alarmPlayer.stop()
        activeAlarmSenderHash = 0
        cancelAlarmNotification()
        audioEngine.stopTransmit()

        peerObserverJob?.cancel()
        peerObserverJob = null
        badgeObserverJob?.cancel()
        badgeObserverJob = null
        pingFlashJob?.cancel()
        pingFlashJob = null

        meshRouter.stop()
        releaseLocks()

        CommsStateHolder.update {
            it.copy(
                isArmed = false,
                peerCount = 0,
                activeTransports = emptySet(),
                isAlarmActive = false,
                alarmSenderId = null,
                alarmChannelId = null,
                alarmHopCount = 0,
                isReceivingVoice = false,
                receivingVoiceSenderId = null,
                receivingVoiceChannelId = null,
                isSendingPing = false,
            )
        }
        RadWidgets.updateAll(this)

        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
    }

    private fun observeRouterFlows() {
        peerObserverJob?.cancel()
        peerObserverJob = serviceScope.launch {
            meshRouter.totalPeerCount.collect { count ->
                CommsStateHolder.update { it.copy(peerCount = count) }
                if (armedRunning.get()) updateForegroundNotification()
                RadWidgets.updateAll(this@CommsService)
            }
        }
        badgeObserverJob?.cancel()
        badgeObserverJob = serviceScope.launch {
            meshRouter.activeTransportBadges.collect { badges ->
                CommsStateHolder.update { it.copy(activeTransports = badges) }
            }
        }
    }

    private fun acquireLocks() {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                if (multicastLock == null) {
                    multicastLock = wm.createMulticastLock("RAD:Multicast").apply {
                        setReferenceCounted(false)
                    }
                }
                if (multicastLock?.isHeld != true) multicastLock?.acquire()

                if (wifiLock == null) {
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        @Suppress("DEPRECATION")
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    wifiLock = wm.createWifiLock(mode, "RAD:WifiLock").apply {
                        setReferenceCounted(false)
                    }
                }
                if (wifiLock?.isHeld != true) wifiLock?.acquire()
            }
        } catch (_: Exception) {
        }

        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null) {
                if (wakeLock == null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RAD:WakeLock").apply {
                        setReferenceCounted(false)
                    }
                }
                if (wakeLock?.isHeld != true) wakeLock?.acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseLocks() {
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (_: Exception) {
        }
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannels() {
        val serviceChannel = NotificationChannel(
            CHANNEL_ID_SERVICE,
            "RAD Armed Status",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps RAD listening across active offline radios"
            setSound(null, null)
            enableVibration(false)
        }

        val alarmChannel = NotificationChannel(
            CHANNEL_ID_ALARM,
            "RAD Incoming Alert",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "High-priority full-screen alarm notifications for incoming pings"
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setBypassDnd(true)
            setSound(null, null)
            enableVibration(false)
        }

        notificationManager.createNotificationChannel(serviceChannel)
        notificationManager.createNotificationChannel(alarmChannel)
    }

    private fun buildServiceNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val muteIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, CommsService::class.java).setAction(ACTION_DISARM),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val peers = CommsStateHolder.state.value.peerCount
        val senderLbl = SlotPresets.resolveLabel(currentSenders, SlotKind.SENDER, currentSenderId)
        val chLbl = SlotPresets.resolveLabel(currentChannels, SlotKind.CHANNEL, currentChannelId)
        return NotificationCompat.Builder(this, CHANNEL_ID_SERVICE)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle("RAD ARMED · ${currentLinkMode.label}")
            .setContentText("$senderLbl · CH $chLbl · PEERS $peers")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openIntent)
            .addAction(0, "MUTE", muteIntent)
            .build()
    }

    private fun updateForegroundNotification() {
        try {
            notificationManager.notify(SERVICE_NOTIFICATION_ID, buildServiceNotification())
        } catch (_: Exception) {
        }
    }

    private fun postAlarmNotification(senderId: Int, channelId: Int, hopCount: Int) {
        val fullScreenIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopAckIntent = PendingIntent.getService(
            this,
            11,
            Intent(this, CommsService::class.java).setAction(ACTION_STOP_ACK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val hopSuffix = if (hopCount > 0) " · H$hopCount" else ""
        val senderLbl = SlotPresets.resolveLabel(currentSenders, SlotKind.SENDER, senderId)
        val chLbl = SlotPresets.resolveLabel(currentChannels, SlotKind.CHANNEL, channelId)
        val notification = NotificationCompat.Builder(this, CHANNEL_ID_ALARM)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("PING: $senderLbl [$chLbl$hopSuffix]")
            .setContentText("Tap STOP / ACK to silence and confirm")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(fullScreenIntent)
            .setFullScreenIntent(fullScreenIntent, true)
            .addAction(0, "STOP / ACK", stopAckIntent)
            .build()

        try {
            notificationManager.notify(ALARM_NOTIFICATION_ID, notification)
        } catch (_: Exception) {
        }
    }

    private fun cancelAlarmNotification() {
        try {
            notificationManager.cancel(ALARM_NOTIFICATION_ID)
        } catch (_: Exception) {
        }
    }

    companion object {
        const val ACTION_START_ARM = "com.rad.app.ACTION_START_ARM"
        const val ACTION_DISARM = "com.rad.app.ACTION_DISARM"
        const val ACTION_STOP_ACK = "com.rad.app.ACTION_STOP_ACK"
        const val ACTION_REFRESH_RADIOS = "com.rad.app.ACTION_REFRESH_RADIOS"

        private const val CHANNEL_ID_SERVICE = "rad_service"
        private const val CHANNEL_ID_ALARM = "rad_alarm"
        private const val SERVICE_NOTIFICATION_ID = 1001
        private const val ALARM_NOTIFICATION_ID = 1002

        private val eventCounter = AtomicLong(0L)
        private val transientScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        private var instanceRef: WeakReference<CommsService>? = null
        @Volatile
        private var pendingPttOnStart = false

        fun current(): CommsService? = instanceRef?.get()

        fun startArm(context: Context) {
            val intent = Intent(context, CommsService::class.java).setAction(ACTION_START_ARM)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
            }
        }

        fun disarm(context: Context) {
            pendingPttOnStart = false
            val svc = current()
            if (svc != null) {
                svc.stopArmedMode()
                svc.stopSelf()
                return
            }
            Prefs(context).isArmed = false
            CommsStateHolder.update { it.copy(isArmed = false) }
            RadWidgets.updateAll(context)
        }

        fun setChannelId(context: Context, channelId: Int) {
            Prefs(context).channelId = channelId
            CommsStateHolder.update { it.copy(channelId = channelId and 0xFF) }
            current()?.setChannelId(channelId)
            RadWidgets.updateAll(context)
        }

        fun setSenderId(context: Context, senderId: Int) {
            Prefs(context).senderId = senderId
            CommsStateHolder.update { it.copy(senderId = senderId and 0xFF) }
            current()?.setSenderId(senderId)
            RadWidgets.updateAll(context)
        }

        fun addChannel(context: Context, alias: String?) {
            val prefs = Prefs(context)
            val (updated, added) = SlotPresets.addNext(prefs.channels, SlotKind.CHANNEL, alias)
            if (added != null) {
                prefs.channels = updated
                prefs.channelId = added.id
                CommsStateHolder.update { it.copy(channels = updated, channelId = added.id) }
                current()?.syncPresets(updated, prefs.senders, added.id, prefs.senderId)
                RadWidgets.updateAll(context)
            }
        }

        fun deleteChannel(context: Context, id: Int) {
            val prefs = Prefs(context)
            val (updated, nextActive) = SlotPresets.delete(prefs.channels, SlotKind.CHANNEL, id, prefs.channelId)
            prefs.channels = updated
            prefs.channelId = nextActive
            CommsStateHolder.update { it.copy(channels = updated, channelId = nextActive) }
            current()?.syncPresets(updated, prefs.senders, nextActive, prefs.senderId)
            RadWidgets.updateAll(context)
        }

        fun addSender(context: Context, alias: String?) {
            val prefs = Prefs(context)
            val (updated, added) = SlotPresets.addNext(prefs.senders, SlotKind.SENDER, alias)
            if (added != null) {
                prefs.senders = updated
                prefs.senderId = added.id
                CommsStateHolder.update { it.copy(senders = updated, senderId = added.id) }
                current()?.syncPresets(prefs.channels, updated, prefs.channelId, added.id)
                RadWidgets.updateAll(context)
            }
        }

        fun deleteSender(context: Context, id: Int) {
            val prefs = Prefs(context)
            val (updated, nextActive) = SlotPresets.delete(prefs.senders, SlotKind.SENDER, id, prefs.senderId)
            prefs.senders = updated
            prefs.senderId = nextActive
            CommsStateHolder.update { it.copy(senders = updated, senderId = nextActive) }
            current()?.syncPresets(prefs.channels, updated, prefs.channelId, nextActive)
            RadWidgets.updateAll(context)
        }

        fun setLinkMode(context: Context, mode: LinkMode) {
            Prefs(context).linkMode = mode
            CommsStateHolder.update {
                it.copy(
                    linkMode = mode,
                    radioIssue = RadioChecks.detectIssue(context, mode),
                )
            }
            current()?.setLinkMode(mode)
            RadWidgets.updateAll(context)
        }

        fun refreshRadios(context: Context) {
            val svc = current()
            if (svc != null) {
                svc.refreshRadioState()
            } else {
                val mode = CommsStateHolder.state.value.linkMode
                CommsStateHolder.update {
                    it.copy(
                        micGranted = RadioChecks.hasMicPermission(context),
                        radioIssue = RadioChecks.detectIssue(context, mode),
                    )
                }
            }
        }

        fun sendPing(context: Context) {
            val svc = current()
            if (svc != null) {
                svc.sendPing()
                return
            }
            // Fallback when MUTED: direct UDP burst on Dispatchers.IO without foreground start
            val appCtx = context.applicationContext
            val prefs = Prefs(appCtx)
            val state = CommsStateHolder.state.value
            val psk = BuildConfig.EVENT_PSK
            val useV2 = psk.isNotBlank()
            val packet = ControlPacket(
                type = ControlMessageType.PING,
                ttl = RadProtocol.DEFAULT_TTL,
                channelId = state.channelId,
                senderId = state.senderId,
                packetId = RadProtocol.nextPacketId(),
                senderUuidHash = prefs.deviceUuidHash,
                version = if (useV2) RadProtocol.PROTOCOL_V2 else RadProtocol.PROTOCOL_V1,
                timestampEpochSec = if (useV2) System.currentTimeMillis() / 1000L else 0L,
            )
            CommsStateHolder.update {
                it.copy(
                    isSendingPing = true,
                    pingFlashEventId = eventCounter.incrementAndGet(),
                )
            }
            transientScope.launch {
                val udp = WifiUdpTransport(appCtx, transientScope, prefs.deviceUuidHash, psk = psk)
                try {
                    udp.start(object : TransportListener {
                        override fun onControlReceived(packet: ControlPacket, source: TransportId) {}
                        override fun onVoiceReceived(packet: VoicePacket, source: TransportId) {}
                    })
                    repeat(RadProtocol.PING_BURST_COUNT) { idx ->
                        udp.sendControl(packet)
                        if (idx < RadProtocol.PING_BURST_COUNT - 1) {
                            delay(RadProtocol.PING_BURST_INTERVAL_MS)
                        }
                    }
                } finally {
                    delay(120L)
                    udp.stop()
                    CommsStateHolder.update { it.copy(isSendingPing = false) }
                }
            }
        }

        fun stopAck(context: Context) {
            val svc = current()
            if (svc != null) {
                svc.stopAndAck()
                return
            }
            CommsStateHolder.update {
                it.copy(
                    isAlarmActive = false,
                    alarmSenderId = null,
                    alarmChannelId = null,
                    alarmHopCount = 0,
                    localStopFlashEventId = eventCounter.incrementAndGet(),
                )
            }
            val appCtx = context.applicationContext
            val prefs = Prefs(appCtx)
            val state = CommsStateHolder.state.value
            val psk = BuildConfig.EVENT_PSK
            val useV2 = psk.isNotBlank()
            val ack = ControlPacket(
                type = ControlMessageType.ACK,
                ttl = RadProtocol.DEFAULT_TTL,
                channelId = state.channelId,
                senderId = state.senderId,
                packetId = RadProtocol.nextPacketId(),
                senderUuidHash = prefs.deviceUuidHash,
                version = if (useV2) RadProtocol.PROTOCOL_V2 else RadProtocol.PROTOCOL_V1,
                timestampEpochSec = if (useV2) System.currentTimeMillis() / 1000L else 0L,
            )
            val stop = ack.copy(type = ControlMessageType.STOP, packetId = RadProtocol.nextPacketId())
            transientScope.launch {
                val udp = WifiUdpTransport(appCtx, transientScope, prefs.deviceUuidHash, psk = psk)
                try {
                    udp.start(object : TransportListener {
                        override fun onControlReceived(packet: ControlPacket, source: TransportId) {}
                        override fun onVoiceReceived(packet: VoicePacket, source: TransportId) {}
                    })
                    udp.sendControl(ack)
                    udp.sendControl(stop)
                } finally {
                    delay(100L)
                    udp.stop()
                }
                ToneSynth.playOneShot(ToneSynth.buildAckChirp())
            }
        }

        fun startPtt(context: Context) {
            val svc = current()
            if (svc != null) {
                pendingPttOnStart = false
                svc.startPtt()
            } else {
                pendingPttOnStart = true
                startArm(context)
            }
        }

        fun stopPtt() {
            pendingPttOnStart = false
            current()?.stopPtt()
        }
    }
}
