package com.personal.mirror.data.telemetry

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TelemetryTest {
    @Test
    fun sendsOnlyAHashAndVersions() {
        val raw = Telemetry.payload("abc", "android-tv", "Android 14 <x>", "0.5.4")
        val json = JSONObject(raw)
        assertEquals(setOf("device", "platform", "os", "version"), json.keys().asSequence().toSet())
        // Same hash as mirror-core's Ping for the same ID.
        assertEquals(64, json.getString("device").length)
        assertEquals("Android 14 x", json.getString("os"))
        assertFalse(raw.contains("abc\""))
    }
}
