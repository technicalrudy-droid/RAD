package com.rad.app

import com.rad.core.LinkMode
import com.rad.core.SlotEntry
import com.rad.core.SlotKind
import com.rad.core.SlotPresets
import com.rad.core.TransportId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class CommsUiState(
    val channels: List<SlotEntry> = SlotPresets.defaultChannels(),
    val senders: List<SlotEntry> = SlotPresets.defaultSenders(),
    val channelId: Int = SlotPresets.ALL_CHANNEL_ID,
    val senderId: Int = Prefs.DEFAULT_ANDROID_SENDER_ID,
    val linkMode: LinkMode = LinkMode.AUTO,
    val peerCount: Int = 0,
    val activeTransports: Set<TransportId> = emptySet(),
    val isArmed: Boolean = false,
    val isTransmittingPtt: Boolean = false,
    val isSendingPing: Boolean = false,
    val isReceivingVoice: Boolean = false,
    val receivingVoiceSenderId: Int? = null,
    val receivingVoiceChannelId: Int? = null,
    val isAlarmActive: Boolean = false,
    val alarmSenderId: Int? = null,
    val alarmChannelId: Int? = null,
    val alarmHopCount: Int = 0,
    val ackFlashSenderId: Int? = null,
    val ackFlashEventId: Long = 0L,
    val localStopFlashEventId: Long = 0L,
    val pingFlashEventId: Long = 0L,
    val micGranted: Boolean = true,
    val radioIssue: RadioIssue = RadioIssue.NONE,
) {
    val channelLabel: String
        get() = resolveChannel(channelId)

    val senderLabel: String
        get() = resolveSender(senderId)

    fun resolveChannel(id: Int): String = SlotPresets.resolveLabel(channels, SlotKind.CHANNEL, id)
    fun resolveSender(id: Int): String = SlotPresets.resolveLabel(senders, SlotKind.SENDER, id)
}

object CommsStateHolder {
    private val _state = MutableStateFlow(CommsUiState())
    val state: StateFlow<CommsUiState> = _state.asStateFlow()

    fun update(transform: (CommsUiState) -> CommsUiState) {
        _state.update(transform)
    }
}
