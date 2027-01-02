package com.tvtranslation

import com.tvtranslation.data.Settings
import com.tvtranslation.translation.CueClock
import com.tvtranslation.translation.canRelay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayClockTest {
    @Test fun captionsWaitForPlaybackAndCoalesceBeforeDisplay() {
        val clock = CueClock<String>()
        clock.observe(1, 1100, false, "draft")
        clock.observe(1, 3200, false, "final")
        clock.observe(1, -1, true, "译文")
        clock.observe(2, 5000, false, "next")
        assertTrue(clock.due(-1).isEmpty())
        assertTrue(clock.due(699).isEmpty())
        assertEquals(listOf("final", "译文"), clock.due(700))
        assertTrue(clock.due(700).isEmpty())
        assertEquals(listOf("next"), clock.due(4600))
        clock.observe(2, -1, true, "晚到的翻译")
        assertEquals(listOf("晚到的翻译"), clock.due(5000))
    }

    @Test fun boundPausedQueueAndDropExpiredCues() {
        val clock = CueClock<Int>(2)
        repeat(100) { clock.observe(it.toLong(), it * 1000L, false, it) }
        assertEquals(listOf(98, 99), clock.due(99000))
        clock.observe(99, -1, true, 3)
        assertTrue(clock.due(109000).isEmpty())
    }

    @Test fun requiresExplicitOptInAndLiveHttp() {
        val cfg = Settings(ws = "ws://example.test/ws/translate")
        val url = "http://iptv.test/live.m3u8"
        assertFalse(cfg.canRelay(url, false))
        val opted = cfg.copy(relayDelaySec = 10)
        assertTrue(cfg.copy(relayDelaySec = 15).canRelay(url, false))
        assertFalse(cfg.copy(relayDelaySec = 2).canRelay(url, false))
        assertTrue(opted.canRelay(url, false))
        assertFalse(opted.canRelay(url, true))
        assertFalse(opted.canRelay("rtsp://example.test/live", false))
        assertFalse(opted.copy(ws = "").canRelay(url, false))
    }
}
