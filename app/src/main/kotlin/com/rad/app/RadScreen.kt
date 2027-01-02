package com.rad.app

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rad.app.ui.theme.BgCanvas
import com.rad.app.ui.theme.BorderActive
import com.rad.app.ui.theme.BorderIdle
import com.rad.app.ui.theme.BorderMuted
import com.rad.app.ui.theme.LinkAutoColor
import com.rad.app.ui.theme.LinkBleColor
import com.rad.app.ui.theme.LinkMeshColor
import com.rad.app.ui.theme.LinkWifiColor
import com.rad.app.ui.theme.PixelFontFamily
import com.rad.app.ui.theme.PrimaryBlue
import com.rad.app.ui.theme.PrimaryGreen
import com.rad.app.ui.theme.PrimaryRed
import com.rad.app.ui.theme.PrimaryYellow
import com.rad.app.ui.theme.RadTheme
import com.rad.app.ui.theme.SurfaceIdle
import com.rad.app.ui.theme.SurfaceMuted
import com.rad.app.ui.theme.SurfacePressed
import com.rad.app.ui.theme.TextDark
import com.rad.app.ui.theme.TextDarkSub
import com.rad.app.ui.theme.TextMuted
import com.rad.app.ui.theme.TextMutedSub
import com.rad.app.ui.theme.TextPrimary
import com.rad.app.ui.theme.TextWhite
import com.rad.core.LinkMode
import com.rad.core.PixelGlyphs
import com.rad.core.SlotEntry
import com.rad.core.SlotKind
import com.rad.core.SlotPresets
import com.rad.core.TransportId
import kotlinx.coroutines.delay

data class RadCallbacks(
    val onCycleChannel: () -> Unit = {},
    val onSelectChannel: (Int) -> Unit = {},
    val onAddChannel: (String?) -> Unit = {},
    val onDeleteChannel: (Int) -> Unit = {},
    val onCycleSenderId: () -> Unit = {},
    val onSelectSenderId: (Int) -> Unit = {},
    val onAddSender: (String?) -> Unit = {},
    val onDeleteSender: (Int) -> Unit = {},
    val onCycleLinkMode: () -> Unit = {},
    val onPttDown: () -> Unit = {},
    val onPttUp: () -> Unit = {},
    val onRequestMicPermission: () -> Unit = {},
    val onSendPing: () -> Unit = {},
    val onStopAck: () -> Unit = {},
    val onToggleArm: () -> Unit = {},
    val onFixRadioIssue: (RadioIssue) -> Unit = {},
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RadScreen(
    state: CommsUiState,
    callbacks: RadCallbacks,
    modifier: Modifier = Modifier,
    previewAckFlash: Boolean = false,
    previewMqttConnected: Boolean = false,
    previewRxNetBadge: Boolean = false,
    initialOverlayKind: SlotKind? = null,
) {
    val haptic = LocalHapticFeedback.current
    var activeOverlay by remember(initialOverlayKind) { mutableStateOf(initialOverlayKind) }

    BackHandler(enabled = activeOverlay != null) {
        activeOverlay = null
    }

    var ackFlashLive by remember { mutableStateOf(false) }
    LaunchedEffect(state.ackFlashEventId) {
        if (state.ackFlashEventId > 0L) {
            ackFlashLive = true
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            delay(1400L)
            ackFlashLive = false
        }
    }
    val showAckFlash = ackFlashLive || previewAckFlash

    var showPingFlash by remember { mutableStateOf(false) }
    LaunchedEffect(state.pingFlashEventId) {
        if (state.pingFlashEventId > 0L) {
            showPingFlash = true
            delay(450L)
            showPingFlash = false
        }
    }

    var showLocalStopFlash by remember { mutableStateOf(false) }
    LaunchedEffect(state.localStopFlashEventId) {
        if (state.localStopFlashEventId > 0L) {
            showLocalStopFlash = true
            delay(420L)
            showLocalStopFlash = false
        }
    }

    var alarmStrobeOn by remember { mutableStateOf(false) }
    LaunchedEffect(state.isAlarmActive) {
        if (state.isAlarmActive) {
            alarmStrobeOn = true
            while (true) {
                delay(220L)
                alarmStrobeOn = !alarmStrobeOn
            }
        } else {
            alarmStrobeOn = false
        }
    }

    var waveAnimTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.isTransmittingPtt, state.isReceivingVoice) {
        if (state.isTransmittingPtt || state.isReceivingVoice) {
            while (true) {
                delay(110L)
                waveAnimTick = (waveAnimTick + 1) % 4
            }
        } else {
            waveAnimTick = 0
        }
    }

    val topShape = RoundedCornerShape(0.dp)
    val mainShape = RoundedCornerShape(0.dp)
    val borderWidth = 1.dp
    val mqConnected = previewMqttConnected || (TransportId.MQTT in state.activeTransports)
    val isMutedIdle = !state.isArmed && !state.isAlarmActive && state.radioIssue == RadioIssue.NONE

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(BgCanvas)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 480.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            // 1. TOP ROW (15% height): CH (tap cycle, hold/pen edit) | ID | LINK
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.15f),
                horizontalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                val topBg = if (isMutedIdle) SurfaceMuted else SurfaceIdle
                val topBorder = if (isMutedIdle) BorderMuted else BorderIdle
                val topText = if (isMutedIdle) TextMuted else TextPrimary
                val topSub = if (isMutedIdle) TextMutedSub else TextMuted

                SlotSelectorButton(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    topLabel = "CH",
                    valueLabel = state.channelLabel,
                    description = "Channel ${state.channelLabel}. Tap to cycle, hold or tap edit icon to manage.",
                    background = topBg,
                    borderColor = topBorder,
                    textColor = topText,
                    subColor = topSub,
                    shape = topShape,
                    borderWidth = borderWidth,
                    onTap = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        callbacks.onCycleChannel()
                    },
                    onEdit = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        activeOverlay = SlotKind.CHANNEL
                    },
                )

                SlotSelectorButton(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    topLabel = "ID",
                    valueLabel = state.senderLabel,
                    description = "Sender ID ${state.senderLabel}. Tap to cycle, hold or tap edit icon to manage.",
                    background = topBg,
                    borderColor = topBorder,
                    textColor = topText,
                    subColor = topSub,
                    shape = topShape,
                    borderWidth = borderWidth,
                    onTap = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        callbacks.onCycleSenderId()
                    },
                    onEdit = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        activeOverlay = SlotKind.SENDER
                    },
                )

                val linkIconRes = when (state.linkMode) {
                    LinkMode.AUTO -> R.drawable.auto_po
                    LinkMode.WIFI -> R.drawable.wifi_po
                    LinkMode.MESH -> R.drawable.mesh_po
                    LinkMode.BLE -> R.drawable.ble_po
                }
                val linkModeColor = when (state.linkMode) {
                    LinkMode.AUTO -> LinkAutoColor
                    LinkMode.WIFI -> LinkWifiColor
                    LinkMode.MESH -> LinkMeshColor
                    LinkMode.BLE -> LinkBleColor
                }
                val linkBorder = if (isMutedIdle) BorderMuted else linkModeColor
                val linkIconFilter = if (isMutedIdle) ColorFilter.tint(TextMutedSub) else null

                HardwareTapButton(
                    modifier = Modifier
                        .weight(1.18f)
                        .fillMaxHeight()
                        .semantics { contentDescription = "Link mode ${state.linkMode.label}, ${state.peerCount} peers. Tap to cycle." },
                    background = topBg,
                    pressedBackground = SurfacePressed,
                    borderColor = linkBorder,
                    pressedBorderColor = BorderActive,
                    borderWidth = borderWidth,
                    shape = topShape,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        callbacks.onCycleLinkMode()
                    },
                ) {
                    Box(modifier = Modifier.fillMaxSize().padding(6.dp)) {
                        if (mqConnected) {
                            PixelGlyph(
                                grid = PixelGlyphs.PIXEL_DOT,
                                color = PrimaryBlue,
                                modifier = Modifier.size(6.dp).align(Alignment.TopEnd),
                            )
                        }
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            CrispAssetIcon(
                                resId = linkIconRes,
                                contentDescription = state.linkMode.label,
                                colorFilter = linkIconFilter,
                                modifier = Modifier.size(26.dp),
                            )
                            val linkLabel = buildString {
                                append(state.linkMode.label)
                                append(" · P")
                                append(state.peerCount)
                                if (mqConnected) append(" · MQ")
                            }
                            Text(
                                text = linkLabel,
                                color = topText,
                                fontFamily = PixelFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = if (mqConnected) 9.5.sp else 10.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // 2. MAIN CENTER BUTTON (~43.5% height): HOLD TO TALK
            val bleOnly = !state.linkMode.allowsVoice
            val pttActive = state.isTransmittingPtt && !bleOnly
            val rxActive = state.isReceivingVoice && !pttActive && !bleOnly
            var localTouchDown by remember { mutableStateOf(false) }
            val showingTx = (pttActive || localTouchDown) && state.micGranted && !bleOnly

            val pttBg by animateColorAsState(
                targetValue = when {
                    showingTx -> PrimaryRed
                    rxActive -> PrimaryYellow
                    isMutedIdle -> SurfaceMuted
                    else -> SurfaceIdle
                },
                animationSpec = tween(60),
                label = "pttBg",
            )
            val pttBorder by animateColorAsState(
                targetValue = when {
                    showingTx -> TextWhite
                    rxActive -> TextWhite
                    bleOnly || !state.micGranted -> PrimaryYellow
                    isMutedIdle -> BorderMuted
                    else -> BorderIdle
                },
                animationSpec = tween(60),
                label = "pttBorder",
            )
            val wavePattern = remember(waveAnimTick) {
                when (waveAnimTick) {
                    0 -> intArrayOf(2, 5, 7, 4, 3)
                    1 -> intArrayOf(4, 7, 5, 6, 2)
                    2 -> intArrayOf(3, 4, 7, 5, 6)
                    else -> intArrayOf(5, 3, 6, 7, 4)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.44f)
                    .clip(mainShape)
                    .background(pttBg)
                    .border(BorderStroke(borderWidth, pttBorder), mainShape)
                    .semantics {
                        contentDescription = when {
                            bleOnly -> "Push to talk disabled in BLE ping-only mode"
                            !state.micGranted -> "Enable microphone permission"
                            else -> "Hold to talk on channel ${state.channelLabel}"
                        }
                    }
                    .pointerInput(state.micGranted, bleOnly, activeOverlay) {
                        if (activeOverlay != null) return@pointerInput
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            when {
                                bleOnly -> waitForUpOrCancellation()
                                !state.micGranted -> {
                                    waitForUpOrCancellation()
                                    callbacks.onRequestMicPermission()
                                }
                                else -> {
                                    localTouchDown = true
                                    callbacks.onPttDown()
                                    waitForUpOrCancellation()
                                    localTouchDown = false
                                    callbacks.onPttUp()
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(horizontal = 20.dp),
                ) {
                    when {
                        showingTx -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(20.dp),
                            ) {
                                CrispAssetIcon(
                                    resId = R.drawable.recording_sending,
                                    contentDescription = "Transmitting",
                                    modifier = Modifier.height(104.dp),
                                )
                                PixelWaveformBars(
                                    heights = wavePattern,
                                    color = TextDark,
                                    dimColor = TextDark.copy(alpha = 0.30f),
                                    modifier = Modifier.width(68.dp).height(56.dp),
                                )
                            }
                        }
                        rxActive -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(20.dp),
                            ) {
                                CrispAssetIcon(
                                    resId = R.drawable.receiving,
                                    contentDescription = "Receiving voice",
                                    modifier = Modifier.height(104.dp),
                                )
                                PixelWaveformBars(
                                    heights = wavePattern,
                                    color = TextDark,
                                    dimColor = TextDark.copy(alpha = 0.30f),
                                    modifier = Modifier.width(68.dp).height(56.dp),
                                )
                            }
                        }
                        bleOnly -> CrispAssetIcon(
                            resId = R.drawable.warning,
                            contentDescription = "Ping only mode",
                            modifier = Modifier.size(76.dp),
                        )
                        !state.micGranted -> CrispAssetIcon(
                            resId = R.drawable.warning,
                            contentDescription = "Microphone permission required",
                            modifier = Modifier.size(76.dp),
                        )
                        else -> CrispAssetIcon(
                            resId = R.drawable.mic_idle,
                            contentDescription = "Hold to talk",
                            alpha = if (isMutedIdle) 0.45f else 1f,
                            modifier = Modifier.height(114.dp),
                        )
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    val rxSenderLabel = state.receivingVoiceSenderId?.let { state.resolveSender(it) } ?: "ID?"
                    val rxChLabel = state.receivingVoiceChannelId?.let { state.resolveChannel(it) } ?: state.channelLabel

                    val mainText = when {
                        showingTx -> "TX LIVE"
                        rxActive -> "RX: $rxSenderLabel"
                        bleOnly -> "PING ONLY"
                        !state.micGranted -> "ENABLE MIC"
                        else -> "HOLD TO TALK"
                    }
                    val mainColor = when {
                        showingTx -> TextWhite
                        rxActive -> TextDark
                        bleOnly || !state.micGranted -> PrimaryYellow
                        isMutedIdle -> TextMuted
                        else -> TextPrimary
                    }
                    val subText = when {
                        showingTx -> "RELEASE · ${state.channelLabel}"
                        rxActive && previewRxNetBadge -> "[NET] · $rxChLabel"
                        rxActive -> "INCOMING · $rxChLabel"
                        bleOnly -> "BLE MODE · NO VOICE"
                        !state.micGranted -> "TAP TO GRANT MIC"
                        else -> "${state.channelLabel} · ADPCM 8K"
                    }
                    val subColor = when {
                        showingTx -> TextWhite.copy(alpha = 0.90f)
                        rxActive -> TextDarkSub
                        !state.micGranted -> TextPrimary
                        else -> TextMuted
                    }

                    Text(
                        text = mainText,
                        color = mainColor,
                        fontFamily = PixelFontFamily,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 21.sp,
                        letterSpacing = 0.4.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = subText,
                        color = subColor,
                        fontFamily = PixelFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.5.sp,
                        letterSpacing = 0.3.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // 3. MIDDLE BUTTON (~20% height): PING / RING
            val isIncomingPing = state.isAlarmActive
            val isSending = state.isSendingPing || showPingFlash
            val pingBg by animateColorAsState(
                targetValue = when {
                    isIncomingPing && alarmStrobeOn -> PrimaryRed
                    isIncomingPing -> SurfaceIdle
                    isSending -> SurfacePressed
                    isMutedIdle -> SurfaceMuted
                    else -> SurfaceIdle
                },
                animationSpec = tween(60),
                label = "pingBg",
            )
            val pingBorder = when {
                isIncomingPing -> PrimaryRed
                isSending -> TextWhite
                isMutedIdle -> BorderMuted
                else -> BorderIdle
            }
            val pingFg = when {
                isIncomingPing && alarmStrobeOn -> TextWhite
                isIncomingPing -> PrimaryRed
                isSending -> TextWhite
                isMutedIdle -> TextMuted
                else -> TextPrimary
            }
            val pingSub = when {
                isIncomingPing && alarmStrobeOn -> TextWhite.copy(alpha = 0.9f)
                isIncomingPing -> TextPrimary
                else -> TextMuted
            }

            HardwareTapButton(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.20f)
                    .semantics { contentDescription = "Send ping alert on ${state.channelLabel}" },
                background = pingBg,
                pressedBackground = SurfacePressed,
                borderColor = pingBorder,
                pressedBorderColor = TextWhite,
                borderWidth = borderWidth,
                shape = mainShape,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    callbacks.onSendPing()
                },
            ) { isPressed ->
                val fg = if (isPressed) TextWhite else pingFg
                val sub = if (isPressed) TextMuted else pingSub
                val hopLabel = if (state.alarmHopCount > 0) " · H${state.alarmHopCount}" else ""
                val alarmSenderLbl = state.alarmSenderId?.let { state.resolveSender(it) } ?: "ID?"
                val alarmChLbl = state.alarmChannelId?.let { state.resolveChannel(it) } ?: "ALL"

                val pingIconRes = when {
                    isSending || isPressed || (isIncomingPing && alarmStrobeOn) -> R.drawable.ping_sending
                    else -> R.drawable.ping
                }
                val pingIconFilter = when {
                    isPressed || isSending || (isIncomingPing && alarmStrobeOn) -> ColorFilter.tint(TextWhite)
                    else -> null
                }
                val pingIconAlpha = if (isMutedIdle && !isPressed && !isSending && !isIncomingPing) 0.45f else 1f

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CrispAssetIcon(
                            resId = pingIconRes,
                            contentDescription = "Ping",
                            colorFilter = pingIconFilter,
                            alpha = pingIconAlpha,
                            modifier = Modifier.width(34.dp).height(28.dp),
                        )
                        Text(
                            text = when {
                                isIncomingPing -> "PING: $alarmSenderLbl"
                                isSending -> "SENDING"
                                else -> "PING / RING"
                            },
                            color = fg,
                            fontFamily = PixelFontFamily,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 18.sp,
                            letterSpacing = 0.4.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = when {
                            isIncomingPing -> "[$alarmChLbl$hopLabel]"
                            isSending -> "TTL 3 · ${state.linkMode.label}"
                            else -> "${state.channelLabel} · TTL 3"
                        },
                        color = sub,
                        fontFamily = PixelFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp,
                        letterSpacing = 0.3.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // 4. BOTTOM ROW (21% height): STOP / ACK | ARM / MUTE
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.21f),
                horizontalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                val ackActive = showAckFlash || showLocalStopFlash
                val stopBg = when {
                    ackActive -> PrimaryBlue
                    isIncomingPing && alarmStrobeOn -> TextWhite
                    isIncomingPing -> PrimaryRed
                    isMutedIdle -> SurfaceMuted
                    else -> SurfaceIdle
                }
                val stopBorder = when {
                    ackActive -> PrimaryBlue
                    isIncomingPing -> TextWhite
                    isMutedIdle -> BorderMuted
                    else -> BorderIdle
                }
                val stopFg = when {
                    ackActive -> TextWhite
                    isIncomingPing && alarmStrobeOn -> TextDark
                    isIncomingPing -> TextWhite
                    isMutedIdle -> TextMuted
                    else -> TextPrimary
                }
                val stopSub = when {
                    ackActive -> TextWhite.copy(alpha = 0.90f)
                    isIncomingPing && alarmStrobeOn -> TextDarkSub
                    isIncomingPing -> TextWhite.copy(alpha = 0.90f)
                    else -> TextMuted
                }

                HardwareTapButton(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .semantics { contentDescription = "Stop alarm and send ACK on ${state.channelLabel}" },
                    background = stopBg,
                    pressedBackground = PrimaryBlue,
                    borderColor = stopBorder,
                    pressedBorderColor = PrimaryBlue,
                    borderWidth = borderWidth,
                    shape = mainShape,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        callbacks.onStopAck()
                    },
                ) { isPressed ->
                    val fg = if (isPressed) TextWhite else stopFg
                    val sub = if (isPressed) TextWhite.copy(alpha = 0.90f) else stopSub

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier.padding(horizontal = 8.dp),
                    ) {
                        CrispAssetIcon(
                            resId = if (ackActive || isPressed) R.drawable.ack_sent else R.drawable.stop,
                            contentDescription = if (ackActive) "ACK sent" else "Stop alert",
                            colorFilter = if (!isPressed && !ackActive && isIncomingPing && alarmStrobeOn) {
                                ColorFilter.tint(TextDark)
                            } else {
                                null
                            },
                            alpha = if (isMutedIdle && !isPressed && !ackActive && !isIncomingPing) 0.45f else 1f,
                            modifier = Modifier.size(28.dp),
                        )
                        Text(
                            text = if (ackActive) "ACK SENT" else "STOP / ACK",
                            color = fg,
                            fontFamily = PixelFontFamily,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 14.sp,
                            letterSpacing = 0.3.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = when {
                                showAckFlash && state.ackFlashSenderId != null -> "OK · ${state.resolveSender(state.ackFlashSenderId)}"
                                showAckFlash -> "CONFIRMED"
                                showLocalStopFlash -> "SILENCED"
                                isIncomingPing -> "SILENCE"
                                else -> state.channelLabel
                            },
                            color = sub,
                            fontFamily = PixelFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp,
                            letterSpacing = 0.3.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                val hasIssue = state.radioIssue != RadioIssue.NONE
                val armBg = when {
                    hasIssue -> SurfaceIdle
                    state.isArmed -> PrimaryRed
                    else -> SurfaceMuted
                }
                val armBorder = when {
                    hasIssue -> PrimaryYellow
                    state.isArmed -> PrimaryRed
                    else -> BorderMuted
                }
                val armFg = when {
                    hasIssue -> PrimaryYellow
                    state.isArmed -> TextWhite
                    else -> TextMuted
                }
                val armSub = when {
                    hasIssue -> TextPrimary
                    state.isArmed -> TextWhite.copy(alpha = 0.88f)
                    else -> TextMutedSub
                }

                HardwareTapButton(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .semantics {
                            contentDescription = when {
                                hasIssue -> state.radioIssue.buttonLabel
                                state.isArmed -> "Armed. Tap to mute."
                                else -> "Muted. Tap to arm."
                            }
                        },
                    background = armBg,
                    pressedBackground = when {
                        hasIssue -> PrimaryYellow
                        state.isArmed -> Color(0xFFB5141B)
                        else -> SurfacePressed
                    },
                    borderColor = armBorder,
                    pressedBorderColor = if (hasIssue) PrimaryYellow else TextWhite,
                    borderWidth = borderWidth,
                    shape = mainShape,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (hasIssue) callbacks.onFixRadioIssue(state.radioIssue) else callbacks.onToggleArm()
                    },
                ) { isPressed ->
                    val fg = when {
                        isPressed && hasIssue -> TextDark
                        isPressed && !state.isArmed -> TextWhite
                        else -> armFg
                    }
                    val sub = when {
                        isPressed && hasIssue -> TextDarkSub
                        isPressed && !state.isArmed -> TextMuted
                        else -> armSub
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier.padding(horizontal = 8.dp),
                    ) {
                        when {
                            hasIssue -> CrispAssetIcon(
                                resId = R.drawable.warning,
                                contentDescription = state.radioIssue.buttonLabel,
                                modifier = Modifier.size(30.dp),
                            )
                            state.isArmed -> CrispAssetIcon(
                                resId = R.drawable.armed,
                                contentDescription = "Armed",
                                colorFilter = null,
                                modifier = Modifier.size(28.dp),
                            )
                            else -> CrispAssetIcon(
                                resId = R.drawable.armed,
                                contentDescription = "Muted",
                                colorFilter = null,
                                alpha = if (isPressed) 1f else 0.45f,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                        Text(
                            text = when {
                                hasIssue -> state.radioIssue.buttonLabel
                                state.isArmed -> "ARMED"
                                else -> "MUTED"
                            },
                            color = fg,
                            fontFamily = PixelFontFamily,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 14.5.sp,
                            letterSpacing = 0.4.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = when {
                                hasIssue -> state.radioIssue.subLabel
                                state.isArmed -> "ACTIVE"
                                else -> "STANDBY"
                            },
                            color = sub,
                            fontFamily = PixelFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp,
                            letterSpacing = 0.3.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // Compact CHANNELS / IDS modal overlay
        val overlayKind = activeOverlay
        if (overlayKind != null) {
            SlotSelectorModal(
                kind = overlayKind,
                entries = if (overlayKind == SlotKind.CHANNEL) state.channels else state.senders,
                activeId = if (overlayKind == SlotKind.CHANNEL) state.channelId else state.senderId,
                onSelect = { id ->
                    if (overlayKind == SlotKind.CHANNEL) callbacks.onSelectChannel(id)
                    else callbacks.onSelectSenderId(id)
                },
                onAdd = { alias ->
                    if (overlayKind == SlotKind.CHANNEL) callbacks.onAddChannel(alias)
                    else callbacks.onAddSender(alias)
                },
                onDelete = { id ->
                    if (overlayKind == SlotKind.CHANNEL) callbacks.onDeleteChannel(id)
                    else callbacks.onDeleteSender(id)
                },
                onDismiss = { activeOverlay = null },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SlotSelectorButton(
    modifier: Modifier,
    topLabel: String,
    valueLabel: String,
    description: String,
    background: Color,
    borderColor: Color,
    textColor: Color,
    subColor: Color,
    shape: RoundedCornerShape,
    borderWidth: Dp,
    onTap: () -> Unit,
    onEdit: () -> Unit,
) {
    val mainInteraction = remember { MutableInteractionSource() }
    val isPressed by mainInteraction.collectIsPressedAsState()
    val penInteraction = remember { MutableInteractionSource() }
    val isPenPressed by penInteraction.collectIsPressedAsState()

    Box(
        modifier = modifier
            .clip(shape)
            .background(if (isPressed) SurfacePressed else background)
            .border(BorderStroke(borderWidth, if (isPressed) BorderActive else borderColor), shape)
            .semantics { contentDescription = description }
            .combinedClickable(
                interactionSource = mainInteraction,
                indication = null,
                onClick = onTap,
                onLongClick = onEdit,
            ),
    ) {
        Column(
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = topLabel,
                color = subColor,
                fontFamily = PixelFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
                letterSpacing = 0.8.sp,
                maxLines = 1,
            )
            Text(
                text = valueLabel,
                color = textColor,
                fontFamily = PixelFontFamily,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // Subtle corner edit pen with its own unobstructed hit target
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(34.dp)
                .semantics { contentDescription = "Edit $topLabel presets" }
                .clickable(
                    interactionSource = penInteraction,
                    indication = null,
                    onClick = onEdit,
                ),
            contentAlignment = Alignment.TopEnd,
        ) {
            PixelGlyph(
                grid = PixelGlyphs.EDIT_PEN,
                color = if (isPenPressed) TextWhite else TextMuted,
                modifier = Modifier.padding(top = 6.dp, end = 6.dp).size(18.dp),
            )
        }
    }
}

@Composable
private fun SlotSelectorModal(
    kind: SlotKind,
    entries: List<SlotEntry>,
    activeId: Int,
    onSelect: (Int) -> Unit,
    onAdd: (String?) -> Unit,
    onDelete: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var aliasInput by remember(kind) { mutableStateOf("") }
    val nextId = SlotPresets.nextUnusedId(entries)
    val title = if (kind == SlotKind.CHANNEL) "CHANNELS" else "IDS"
    val nextLabel = nextId?.let { SlotPresets.defaultLabel(kind, it) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BgCanvas)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    color = TextPrimary,
                    fontFamily = PixelFontFamily,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 18.sp,
                )
                Text(
                    text = "CLOSE",
                    color = TextMuted,
                    fontFamily = PixelFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.5.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(0.dp))
                        .border(BorderStroke(1.dp, BorderIdle), RoundedCornerShape(0.dp))
                        .clickable { onDismiss() }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }

            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                items(entries, key = { it.id }) { entry ->
                    val isSelected = entry.id == activeId
                    val canDel = SlotPresets.canDelete(entries, kind, entry.id)
                    val label = entry.displayLabel(kind)
                    val defaultTag = SlotPresets.defaultLabel(kind, entry.id)
                    val subTag = if (label != defaultTag) " #$defaultTag" else if (entry.id == 0) " BCAST" else ""

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (isSelected) TextWhite else BgCanvas)
                            .clickable { onSelect(entry.id) }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = label,
                                color = if (isSelected) TextDark else TextPrimary,
                                fontFamily = PixelFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                            )
                            if (subTag.isNotEmpty()) {
                                Text(
                                    text = subTag.trim(),
                                    color = if (isSelected) TextDarkSub else TextMuted,
                                    fontFamily = PixelFontFamily,
                                    fontSize = 9.sp,
                                )
                            }
                        }
                        if (kind != SlotKind.CHANNEL || entry.id != SlotPresets.ALL_CHANNEL_ID) {
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clickable(enabled = canDel) { onDelete(entry.id) },
                                contentAlignment = Alignment.Center,
                            ) {
                                PixelGlyph(
                                    grid = PixelGlyphs.CLOSE_X,
                                    color = when {
                                        !canDel -> BorderIdle
                                        isSelected -> TextDarkSub
                                        else -> TextMuted
                                    },
                                    modifier = Modifier.size(11.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (nextLabel != null) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(0.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(0.dp))
                                .background(BgCanvas)
                                .border(BorderStroke(1.dp, BorderIdle), RoundedCornerShape(0.dp))
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                        ) {
                            if (aliasInput.isEmpty()) {
                                Text(
                                    text = "LABEL (OPT)",
                                    color = TextMutedSub,
                                    fontFamily = PixelFontFamily,
                                    fontSize = 12.sp,
                                )
                            }
                            BasicTextField(
                                value = aliasInput,
                                onValueChange = { raw ->
                                    aliasInput = raw.uppercase()
                                        .filter { it in 'A'..'Z' || it in '0'..'9' || it == '-' }
                                        .take(SlotPresets.MAX_ALIAS_LENGTH)
                                },
                                singleLine = true,
                                textStyle = TextStyle(
                                    color = TextPrimary,
                                    fontFamily = PixelFontFamily,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                cursorBrush = SolidColor(TextWhite),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Text(
                            text = "+ ADD $nextLabel",
                            color = TextDark,
                            fontFamily = PixelFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(0.dp))
                                .background(TextWhite)
                                .clickable {
                                    onAdd(aliasInput.ifBlank { null })
                                    aliasInput = ""
                                }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                        )
                    }
                    Text(
                        text = "LOCAL LABEL · WIRE ID #$nextId",
                        color = TextMuted,
                        fontFamily = PixelFontFamily,
                        fontSize = 8.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun HardwareTapButton(
    modifier: Modifier = Modifier,
    background: Color,
    pressedBackground: Color,
    borderColor: Color,
    pressedBorderColor: Color,
    borderWidth: Dp,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
    content: @Composable (isPressed: Boolean) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val animatedBg by animateColorAsState(
        targetValue = if (isPressed) pressedBackground else background,
        animationSpec = tween(45),
        label = "hwBtnBg",
    )

    Box(
        modifier = modifier
            .clip(shape)
            .background(animatedBg)
            .border(BorderStroke(borderWidth, if (isPressed) pressedBorderColor else borderColor), shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        content(isPressed)
    }
}

@Composable
private fun CrispAssetIcon(
    @DrawableRes resId: Int,
    contentDescription: String,
    modifier: Modifier = Modifier,
    colorFilter: ColorFilter? = null,
    alpha: Float = 1f,
) {
    val context = LocalContext.current
    val bitmap = remember(resId) {
        val opts = BitmapFactory.Options().apply { inScaled = false }
        BitmapFactory.decodeResource(context.resources, resId, opts)?.asImageBitmap()
    } ?: return
    Image(
        bitmap = bitmap,
        contentDescription = contentDescription,
        contentScale = ContentScale.Fit,
        filterQuality = FilterQuality.None,
        colorFilter = colorFilter,
        alpha = alpha,
        modifier = modifier,
    )
}

// Compose previews (360x800 dp and tablet landscape)

@Preview(name = "PreviewArmedAuto", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
fun PreviewArmedAuto() {
    RadTheme {
        RadScreen(
            state = CommsUiState(
                channelId = 0,
                senderId = 1,
                linkMode = LinkMode.AUTO,
                peerCount = 3,
                activeTransports = setOf(TransportId.UDP, TransportId.NEARBY, TransportId.BLE),
                isArmed = true,
            ),
            callbacks = RadCallbacks(),
            previewMqttConnected = true,
        )
    }
}

@Preview(name = "PreviewTalkingTx", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
fun PreviewTalkingTx() {
    RadTheme {
        RadScreen(
            state = CommsUiState(
                channelId = 1,
                senderId = 2,
                linkMode = LinkMode.AUTO,
                peerCount = 4,
                activeTransports = setOf(TransportId.UDP, TransportId.NEARBY, TransportId.BLE),
                isArmed = true,
                isTransmittingPtt = true,
            ),
            callbacks = RadCallbacks(),
        )
    }
}

@Preview(name = "PreviewReceivingRx", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
fun PreviewReceivingRx() {
    RadTheme {
        RadScreen(
            state = CommsUiState(
                channelId = 1,
                senderId = 1,
                linkMode = LinkMode.AUTO,
                peerCount = 3,
                activeTransports = setOf(TransportId.UDP, TransportId.NEARBY, TransportId.BLE),
                isArmed = true,
                isReceivingVoice = true,
                receivingVoiceSenderId = 2,
                receivingVoiceChannelId = 1,
            ),
            callbacks = RadCallbacks(),
            previewMqttConnected = true,
            previewRxNetBadge = true,
        )
    }
}

@Preview(name = "PreviewIncomingPingHop", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
fun PreviewIncomingPingHop() {
    RadTheme {
        RadScreen(
            state = CommsUiState(
                channelId = 1,
                senderId = 1,
                linkMode = LinkMode.MESH,
                peerCount = 2,
                activeTransports = setOf(TransportId.NEARBY, TransportId.BLE),
                isArmed = true,
                isAlarmActive = true,
                alarmSenderId = 2,
                alarmChannelId = 1,
                alarmHopCount = 1,
            ),
            callbacks = RadCallbacks(),
        )
    }
}

@Preview(name = "PreviewAckFlash", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
fun PreviewAckFlash() {
    RadTheme {
        RadScreen(
            state = CommsUiState(
                channelId = 1,
                senderId = 1,
                linkMode = LinkMode.AUTO,
                peerCount = 3,
                activeTransports = setOf(TransportId.UDP, TransportId.NEARBY, TransportId.BLE),
                isArmed = true,
                ackFlashSenderId = 2,
            ),
            callbacks = RadCallbacks(),
            previewAckFlash = true,
        )
    }
}

@Preview(name = "PreviewBlePingOnly", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
fun PreviewBlePingOnly() {
    RadTheme {
        RadScreen(
            state = CommsUiState(
                channelId = 0,
                senderId = 3,
                linkMode = LinkMode.BLE,
                peerCount = 2,
                activeTransports = setOf(TransportId.BLE),
                isArmed = true,
            ),
            callbacks = RadCallbacks(),
        )
    }
}

@Preview(name = "PreviewRadioOffFix", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
fun PreviewRadioOffFix() {
    RadTheme {
        RadScreen(
            state = CommsUiState(
                channelId = 0,
                senderId = 3,
                linkMode = LinkMode.BLE,
                peerCount = 0,
                activeTransports = emptySet(),
                isArmed = false,
                radioIssue = RadioIssue.BLUETOOTH_OFF,
            ),
            callbacks = RadCallbacks(),
        )
    }
}

@Preview(name = "PreviewMuted", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
fun PreviewMuted() {
    RadTheme {
        RadScreen(
            state = CommsUiState(
                channelId = 3,
                senderId = 4,
                linkMode = LinkMode.WIFI,
                peerCount = 0,
                activeTransports = emptySet(),
                isArmed = false,
            ),
            callbacks = RadCallbacks(),
        )
    }
}

@Preview(name = "PreviewChannelListModal", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
fun PreviewChannelListModal() {
    RadTheme {
        RadScreen(
            state = CommsUiState(
                channels = listOf(SlotEntry(0), SlotEntry(1, "BASE"), SlotEntry(2), SlotEntry(3)),
                channelId = 1,
                senderId = 1,
                isArmed = true,
            ),
            callbacks = RadCallbacks(),
            initialOverlayKind = SlotKind.CHANNEL,
        )
    }
}

@Preview(name = "PreviewIdListModal", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
fun PreviewIdListModal() {
    RadTheme {
        RadScreen(
            state = CommsUiState(
                senders = listOf(SlotEntry(1, "UNIT1"), SlotEntry(2), SlotEntry(3), SlotEntry(4)),
                channelId = 0,
                senderId = 1,
                isArmed = true,
            ),
            callbacks = RadCallbacks(),
            initialOverlayKind = SlotKind.SENDER,
        )
    }
}

@Preview(name = "PreviewTabletLandscape", widthDp = 960, heightDp = 600, showBackground = true)
@Composable
fun PreviewTabletLandscape() {
    RadTheme {
        RadScreen(
            state = CommsUiState(
                channelId = 1,
                senderId = 1,
                linkMode = LinkMode.AUTO,
                peerCount = 4,
                activeTransports = setOf(TransportId.UDP, TransportId.NEARBY, TransportId.BLE),
                isArmed = true,
            ),
            callbacks = RadCallbacks(),
            previewMqttConnected = true,
        )
    }
}
