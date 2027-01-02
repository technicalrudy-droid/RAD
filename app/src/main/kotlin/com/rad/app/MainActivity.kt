package com.rad.app

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rad.app.ui.theme.BgVoid
import com.rad.app.ui.theme.RadTheme
import com.rad.core.SlotPresets

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(BgVoid.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(BgVoid.toArgb()),
        )
        configureLockScreenFlags()

        val prefs = Prefs(this)
        CommsStateHolder.update {
            it.copy(
                channels = prefs.channels,
                senders = prefs.senders,
                channelId = prefs.channelId,
                senderId = prefs.senderId,
                linkMode = prefs.linkMode,
                isArmed = prefs.isArmed && CommsService.current() != null,
                micGranted = RadioChecks.hasMicPermission(this),
                radioIssue = RadioChecks.detectIssue(this, prefs.linkMode),
            )
        }

        setContent {
            RadTheme {
                val context = LocalContext.current
                val lifecycleOwner = LocalLifecycleOwner.current
                val state by CommsStateHolder.state.collectAsState()
                var askedOnce by remember { mutableStateOf(false) }

                fun syncAndMaybeArm() {
                    CommsService.refreshRadios(context)
                    if (prefs.isArmed && CommsService.current() == null) {
                        CommsService.startArm(context)
                    } else if (prefs.isArmed) {
                        // Refresh foreground service type in case new permissions were just granted
                        CommsService.startArm(context)
                    }
                }

                val multiPermLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) {
                    askedOnce = true
                    syncAndMaybeArm()
                }

                val singleMicLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) {
                    askedOnce = true
                    syncAndMaybeArm()
                }

                val singleNotifLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) {
                    askedOnce = true
                    syncAndMaybeArm()
                }

                val radioIntentLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) {
                    syncAndMaybeArm()
                }

                LaunchedEffect(Unit) {
                    val missing = RadioChecks.requiredRuntimePermissions()
                        .filter { !RadioChecks.hasPermission(context, it) }
                    if (missing.isNotEmpty()) {
                        multiPermLauncher.launch(missing.toTypedArray())
                    } else {
                        syncAndMaybeArm()
                    }
                }

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            CommsService.refreshRadios(context)
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                val callbacks = remember(state.linkMode, state.channelId, state.senderId, state.channels, state.senders, askedOnce) {
                    RadCallbacks(
                        onCycleChannel = {
                            CommsService.setChannelId(context, SlotPresets.nextInCycle(state.channels, state.channelId))
                        },
                        onSelectChannel = { id ->
                            CommsService.setChannelId(context, id)
                        },
                        onAddChannel = { alias ->
                            CommsService.addChannel(context, alias)
                        },
                        onDeleteChannel = { id ->
                            CommsService.deleteChannel(context, id)
                        },
                        onCycleSenderId = {
                            CommsService.setSenderId(context, SlotPresets.nextInCycle(state.senders, state.senderId))
                        },
                        onSelectSenderId = { id ->
                            CommsService.setSenderId(context, id)
                        },
                        onAddSender = { alias ->
                            CommsService.addSender(context, alias)
                        },
                        onDeleteSender = { id ->
                            CommsService.deleteSender(context, id)
                        },
                        onCycleLinkMode = {
                            CommsService.setLinkMode(context, state.linkMode.next())
                        },
                        onPttDown = {
                            CommsService.startPtt(context)
                        },
                        onPttUp = {
                            CommsService.stopPtt()
                        },
                        onRequestMicPermission = {
                            val canAsk = !askedOnce ||
                                ActivityCompat.shouldShowRequestPermissionRationale(
                                    this@MainActivity,
                                    Manifest.permission.RECORD_AUDIO,
                                )
                            if (canAsk) {
                                singleMicLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            } else {
                                openAppSettings()
                            }
                        },
                        onSendPing = {
                            CommsService.sendPing(context)
                        },
                        onStopAck = {
                            CommsService.stopAck(context)
                        },
                        onToggleArm = {
                            if (state.isArmed) {
                                CommsService.disarm(context)
                            } else {
                                CommsService.startArm(context)
                            }
                        },
                        onFixRadioIssue = { issue ->
                            when (issue) {
                                RadioIssue.BLUETOOTH_OFF -> try {
                                    radioIntentLauncher.launch(RadioChecks.buildEnableBluetoothIntent())
                                } catch (_: Exception) {
                                    openAppSettings()
                                }
                                RadioIssue.WIFI_OFF -> try {
                                    radioIntentLauncher.launch(RadioChecks.buildWifiSettingsIntent())
                                } catch (_: Exception) {
                                    openAppSettings()
                                }
                                RadioIssue.LOCATION_OFF -> try {
                                    radioIntentLauncher.launch(RadioChecks.buildLocationSettingsIntent())
                                } catch (_: Exception) {
                                    openAppSettings()
                                }
                                RadioIssue.MISSING_NOTIF_PERM -> {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        val canAsk = !askedOnce ||
                                            ActivityCompat.shouldShowRequestPermissionRationale(
                                                this@MainActivity,
                                                Manifest.permission.POST_NOTIFICATIONS,
                                            )
                                        if (canAsk) {
                                            singleNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        } else {
                                            openAppSettings()
                                        }
                                    }
                                }
                                RadioIssue.MISSING_RADIO_PERMS -> {
                                    val missing = RadioChecks.requiredRuntimePermissions()
                                        .filter { !RadioChecks.hasPermission(context, it) }
                                    val canAskAny = !askedOnce || missing.any { perm ->
                                        ActivityCompat.shouldShowRequestPermissionRationale(
                                            this@MainActivity,
                                            perm,
                                        )
                                    }
                                    if (missing.isNotEmpty() && canAskAny) {
                                        multiPermLauncher.launch(missing.toTypedArray())
                                    } else {
                                        openAppSettings()
                                    }
                                }
                                RadioIssue.NONE -> Unit
                            }
                        },
                    )
                }

                RadScreen(state = state, callbacks = callbacks)
            }
        }
    }

    private fun configureLockScreenFlags() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun openAppSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }
}
