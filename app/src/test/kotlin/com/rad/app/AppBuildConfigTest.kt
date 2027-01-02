package com.rad.app

import com.rad.core.RadProtocol
import org.junit.Assert.assertEquals
import org.junit.Test

class AppBuildConfigTest {

    @Test
    fun defaultMqttPortAndTopicPrefixAreValid() {
        assertEquals(8883, BuildConfig.MQTT_PORT)
        assertEquals("rad", BuildConfig.MQTT_TOPIC_PREFIX)
        // Ensures activeControlMagic matches configured BuildConfig.EVENT_PSK
        val expectedMagic = if (BuildConfig.EVENT_PSK.isNotBlank()) {
            RadProtocol.CONTROL_MAGIC_V2
        } else {
            RadProtocol.CONTROL_MAGIC_V1
        }
        assertEquals(expectedMagic, RadProtocol.activeControlMagic(BuildConfig.EVENT_PSK))
    }
}
