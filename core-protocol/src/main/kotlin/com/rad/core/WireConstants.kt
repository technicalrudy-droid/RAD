package com.rad.core

enum class LinkMode(
    val label: String,
    val usesWifi: Boolean,
    val usesNearby: Boolean,
    val usesBle: Boolean,
    val allowsVoice: Boolean,
    val allowsRelay: Boolean,
) {
    AUTO(label = "AUTO", usesWifi = true, usesNearby = true, usesBle = true, allowsVoice = true, allowsRelay = true),
    WIFI(label = "WIFI", usesWifi = true, usesNearby = false, usesBle = false, allowsVoice = true, allowsRelay = false),
    MESH(label = "MESH", usesWifi = false, usesNearby = true, usesBle = true, allowsVoice = true, allowsRelay = true),
    BLE(label = "BLE", usesWifi = false, usesNearby = false, usesBle = true, allowsVoice = false, allowsRelay = true);

    fun next(): LinkMode {
        val list = entries
        return list[(ordinal + 1) % list.size]
    }

    companion object {
        fun fromLabel(label: String?): LinkMode =
            entries.firstOrNull { it.label.equals(label?.trim(), ignoreCase = true) } ?: AUTO
    }
}

enum class ControlMessageType(val code: Int) {
    PING(1),
    ACK(2),
    STOP(3);

    companion object {
        fun fromCode(code: Int): ControlMessageType? = entries.firstOrNull { it.code == code }
    }
}

enum class VoiceCodec(val code: Int) {
    PCM8K(0),
    ADPCM4(1);

    companion object {
        fun fromCode(code: Int): VoiceCodec? = entries.firstOrNull { it.code == code }
    }
}

enum class TransportId {
    UDP,
    NEARBY,
    BLE,
    MQTT,
    FAKE,
}
