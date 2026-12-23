package com.calendaralarm

import android.app.ActivityOptions
import com.calendaralarm.engine.sourceOpenStartMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** 「通知元を開く」の背景からの起動の指定を、端末の API ごとに固定する (#395) */
class SourceOpenStartModeTest {
    @Suppress("DEPRECATION")
    @Test
    fun `API 34 と 35 は今までの定数を返す`() {
        assertEquals(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED, sourceOpenStartMode(34))
        assertEquals(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED, sourceOpenStartMode(35))
    }

    @Test
    fun `API 36 以上は後継の定数を返す`() {
        assertEquals(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS, sourceOpenStartMode(36))
        assertEquals(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS, sourceOpenStartMode(37))
        assertNotEquals(sourceOpenStartMode(35), sourceOpenStartMode(36))
    }
}
