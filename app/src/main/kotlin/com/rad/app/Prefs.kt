package com.rad.app

import android.content.Context
import android.content.SharedPreferences
import com.rad.core.LinkMode
import com.rad.core.SlotEntry
import com.rad.core.SlotKind
import com.rad.core.SlotPresets
import com.rad.core.RadProtocol
import java.util.UUID

class Prefs(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val deviceUuid: String
        get() {
            val existing = prefs.getString(KEY_DEVICE_UUID, null)
            if (!existing.isNullOrBlank()) return existing
            val generated = UUID.randomUUID().toString()
            prefs.edit().putString(KEY_DEVICE_UUID, generated).apply()
            return generated
        }

    val deviceUuidHash: Int
        get() = RadProtocol.hashUuid(deviceUuid)

    var channels: List<SlotEntry>
        get() = SlotPresets.deserialize(prefs.getString(KEY_CHANNELS, null), SlotKind.CHANNEL)
        set(value) {
            prefs.edit().putString(KEY_CHANNELS, SlotPresets.serialize(value, SlotKind.CHANNEL)).apply()
        }

    var senders: List<SlotEntry>
        get() = SlotPresets.deserialize(prefs.getString(KEY_SENDERS, null), SlotKind.SENDER)
        set(value) {
            prefs.edit().putString(KEY_SENDERS, SlotPresets.serialize(value, SlotKind.SENDER)).apply()
        }

    var channelId: Int
        get() {
            val saved = prefs.getInt(KEY_CHANNEL_ID, SlotPresets.ALL_CHANNEL_ID)
            val list = channels
            return if (list.any { it.id == saved }) saved else SlotPresets.ALL_CHANNEL_ID
        }
        set(value) {
            prefs.edit().putInt(KEY_CHANNEL_ID, value and 0xFF).apply()
        }

    var senderId: Int
        get() {
            val saved = prefs.getInt(KEY_SENDER_ID, DEFAULT_ANDROID_SENDER_ID)
            val list = senders
            return if (list.any { it.id == saved }) saved else list.first().id
        }
        set(value) {
            prefs.edit().putInt(KEY_SENDER_ID, value and 0xFF).apply()
        }

    var linkMode: LinkMode
        get() = LinkMode.fromLabel(prefs.getString(KEY_LINK_MODE, LinkMode.AUTO.label))
        set(value) {
            prefs.edit().putString(KEY_LINK_MODE, value.label).apply()
        }

    var isArmed: Boolean
        get() = prefs.getBoolean(KEY_ARMED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_ARMED, value).apply()
        }

    companion object {
        private const val PREFS_NAME = "rad_presets"
        private const val KEY_DEVICE_UUID = "device_uuid"
        private const val KEY_CHANNELS = "channels"
        private const val KEY_SENDERS = "senders"
        private const val KEY_CHANNEL_ID = "channel_id"
        private const val KEY_SENDER_ID = "sender_id"
        private const val KEY_LINK_MODE = "link_mode"
        private const val KEY_ARMED = "armed"
        const val DEFAULT_ANDROID_SENDER_ID = 1 // ID1
    }
}
