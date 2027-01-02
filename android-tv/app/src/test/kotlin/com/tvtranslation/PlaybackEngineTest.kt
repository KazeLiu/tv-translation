package com.tvtranslation

import com.tvtranslation.data.NetworkSettings
import com.tvtranslation.data.PlaybackEngine
import com.tvtranslation.data.Settings
import com.tvtranslation.data.availableEngines
import com.tvtranslation.data.defaultEngine
import com.tvtranslation.data.engineFor
import com.tvtranslation.data.forStream
import com.tvtranslation.data.nextChannelEngine
import com.tvtranslation.player.FrameWatchdog
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackEngineTest {
    private val direct = NetworkSettings()
    private val stream = "http://example.org/live.m3u8"

    @Test
    fun upgradesAndUnknownNamesKeepOldSettingsAndUseAvailableEngines() {
        val old = Json.decodeFromString<Settings>("""{"last":"news"}""")
        assertEquals("news", old.last)
        assertEquals(PlaybackEngine.IJK, old.engineFor("news"))
        assertEquals(PlaybackEngine.IJK, old.copy(liveEngine = "UNKNOWN").defaultEngine())
        val cfg = old.copy(liveEngine = "MEDIA3", channelEngines = mapOf("news" to "MPV", "other" to "X"))
        assertEquals(PlaybackEngine.MEDIA3, cfg.engineFor("other"))
        assertEquals(if (BuildConfig.WITH_MPV) PlaybackEngine.MPV else PlaybackEngine.MEDIA3, cfg.engineFor("news"))
    }

    @Test
    fun aChannelCanOverrideAnyDefaultAndReturnToFollowingIt() {
        for (base in availableEngines) {
            var cfg = Settings(liveEngine = base.name)
            for (expected in availableEngines - base) {
                cfg = Json.decodeFromString(Json.encodeToString(cfg.nextChannelEngine("news")))
                assertEquals(expected, cfg.engineFor("news"))
                assertEquals(base, cfg.engineFor("other"))
            }
            cfg = cfg.nextChannelEngine("news")
            assertFalse("news" in cfg.channelEngines)
            assertEquals(base, cfg.engineFor("news"))
            assertEquals(PlaybackEngine.IJK, cfg.copy(liveEngine = "IJK").engineFor("news"))
        }
    }

    @Test
    fun nativeSelectionIsOnlyTemporarilyOverriddenForPcmReplayOrNetwork() {
        val proxy = NetworkSettings(globalProxy = "http://127.0.0.1:8080")
        val github = NetworkSettings(githubProxy = "https://example.org/")
        for (engine in listOf(PlaybackEngine.IJK, PlaybackEngine.MPV)) {
            assertEquals(PlaybackEngine.SOFTWARE, engine.forStream(false, true, direct, stream))
            assertEquals(PlaybackEngine.MEDIA3, engine.forStream(true, true, direct, stream))
            assertEquals(PlaybackEngine.MEDIA3, engine.forStream(false, false, proxy, stream))
            assertEquals(PlaybackEngine.MEDIA3, engine.forStream(false, false, github, stream))
            for (scheme in listOf("https", "rtsp", "file", "content")) {
                assertEquals(PlaybackEngine.MEDIA3, engine.forStream(false, false, direct, "$scheme://example.org/live"))
            }
            assertEquals(engine, engine.forStream(false, false, direct, stream))
        }
        assertEquals(PlaybackEngine.MEDIA3, PlaybackEngine.MEDIA3.forStream(false, true, direct, stream))
        assertEquals(PlaybackEngine.SOFTWARE, PlaybackEngine.SOFTWARE.forStream(false, true, direct, stream))
    }

    @Test
    fun watchdogUsesConsecutiveRenderedCountsAndIgnoresPausedOrAudioOnlyTime() {
        val watch = FrameWatchdog(6000)
        assertFalse(watch.stalled(0, 0))
        assertFalse(watch.stalled(4000, 1))
        assertFalse(watch.stalled(9999, 1))
        assertTrue(watch.stalled(10000, 1))
        assertFalse(watch.stalled(10500, 2))
        assertFalse(watch.stalled(11000, null))
        assertFalse(watch.stalled(60000, null))
        assertFalse(watch.stalled(61000, 2))
        assertFalse(watch.stalled(66999, 2))
        assertFalse(watch.stalled(67000, 3))
    }
}
