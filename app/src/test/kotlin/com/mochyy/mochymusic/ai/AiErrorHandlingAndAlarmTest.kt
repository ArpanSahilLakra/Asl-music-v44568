package com.mochyy.mochymusic.ai

import com.mochyy.mochymusic.alarm.MusicAlarmScheduler
import com.mochyy.mochymusic.constants.LegacyChannelsCleanedKey
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class AiErrorHandlingAndAlarmTest {

    @Test
    fun errorMapper_returnsFriendlyOfflineMessage() {
        assertEquals(
            AiErrorMapper.MSG_OFFLINE,
            AiErrorMapper.toFriendlyMessage(UnknownHostException("Unable to resolve host")),
        )
        assertEquals(
            AiErrorMapper.MSG_OFFLINE,
            AiErrorMapper.toFriendlyMessage(ConnectException("Failed to connect to /127.0.0.1")),
        )
    }

    @Test
    fun errorMapper_returnsFriendlyTimeoutMessage() {
        assertEquals(
            AiErrorMapper.MSG_TIMEOUT,
            AiErrorMapper.toFriendlyMessage(SocketTimeoutException("timeout")),
        )
    }

    @Test
    fun errorMapper_returnsFriendlyQuotaMessage() {
        assertEquals(
            AiErrorMapper.MSG_QUOTA,
            AiErrorMapper.toFriendlyMessage(RuntimeException("RESOURCE_EXHAUSTED: Quota exceeded (429)")),
        )
    }

    @Test
    fun errorMapper_returnsFriendlyBadJsonMessage() {
        assertEquals(
            AiErrorMapper.MSG_BAD_RESPONSE,
            AiErrorMapper.toFriendlyMessage(JSONException("Value invalid of type java.lang.String cannot be converted to JSONObject")),
        )
    }

    @Test
    fun alarmScheduler_computesFutureTriggerTime() {
        val now = 1_700_000_000_000L
        val next = MusicAlarmScheduler.computeNextTriggerMillis(
            hour = 7,
            minute = 30,
            repeatDaysMask = 0,
            nowMillis = now,
        )
        assertTrue(next > now)
    }

    @Test
    fun legacyChannelsCleanedKey_hasExpectedName() {
        assertEquals("legacyChannelsCleaned", LegacyChannelsCleanedKey.name)
    }
}
