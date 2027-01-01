package com.tvtranslation

import androidx.media3.common.C
import com.tvtranslation.data.NetworkSettings
import com.tvtranslation.data.Settings
import com.tvtranslation.data.playlist
import com.tvtranslation.player.PcmResampler
import com.tvtranslation.translation.SubtitleCue
import com.tvtranslation.ui.latestTranslation
import com.tvtranslation.translation.activeRollingCues
import com.tvtranslation.translation.applyCueTranslation
import com.tvtranslation.translation.backendUrl
import com.tvtranslation.translation.languageLabel
import com.tvtranslation.translation.shouldRememberLanguage
import com.tvtranslation.translation.upsertCue
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AndroidClientTest {
    @Test
    fun translationRemainsReadableUntilReplacedOrCleared() {
        val old = SubtitleCue(1, "Hello", "你好")
        val draft = SubtitleCue(2, "Goodbye")
        assertTrue(latestTranslation(listOf(old, draft)) == 1L)
        assertTrue(latestTranslation(listOf(old, draft.copy(translated = "再见"))) == 2L)
        assertTrue(latestTranslation(emptyList()) == null)
    }

    @Test
    fun ambiguousDetectionIsNotPinnedToTheChannel() {
        for (lang in listOf("en", "ja", "ko")) {
            assertTrue(shouldRememberLanguage("auto", lang, 0.65))
            assertTrue(!shouldRememberLanguage("auto", lang, 0.10))
            assertTrue(!shouldRememberLanguage("auto", lang, Double.NaN))
            assertTrue(!shouldRememberLanguage("ja", lang, 0.90))
        }
        assertTrue(!shouldRememberLanguage("auto", "unknown", 0.95))
    }

    @Test
    fun parseM3uAndTvBoxPlaylist() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="cctv1" tvg-name="CCTV1" tvg-logo="https://example.com/1.png" group-title="央视",CCTV-1 综合
            #EXTVLCOPT:http-user-agent=CustomUA/2.0
            #EXTVLCOPT:http-referrer=https://ref.example.com
            https://stream1.example.com/cctv1.m3u8
            #EXTINF:-1 group-title="央视",CCTV-1 综合
            https://stream2.example.com/cctv1.m3u8
            体育频道,#genre#
            体育台,https://sport.example.com/live.m3u8#rtsp://rtsp.example.com/live
        """.trimIndent()

        val stations = playlist(m3u.byteInputStream(), simplify = false)
        assertEquals(2, stations.size)
        assertEquals("CCTV-1 综合", stations[0].name)
        assertEquals("央视", stations[0].group)
        assertEquals(2, stations[0].routes.size)
        assertEquals("CustomUA/2.0", stations[0].routes[0].headers["User-Agent"])
        assertEquals("https://ref.example.com", stations[0].routes[0].headers["Referer"])
        assertEquals("stream1.example.com", stations[0].routes[0].host)
        assertEquals("体育频道", stations[1].group)
        assertEquals(2, stations[1].routes.size)
        assertEquals("rtsp.example.com", stations[1].routes[1].host)

        val simplified = playlist(m3u.byteInputStream(), simplify = true)
        assertEquals(1, simplified.size)
        assertEquals("CCTV-1 综合", simplified[0].name)
    }

    @Test
    fun pcmResamplerProducesValidProtocolPacketsFor16BitAndFloat() {
        // 48 kHz stereo PCM 16-bit for 40 ms -> 1920 frames -> 1 packet of 1296 bytes (640 mono 16kHz samples)
        val samples48k = 1920
        val pcm16 = ByteBuffer.allocate(samples48k * 2 * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(samples48k) {
            pcm16.putShort(10000)
            pcm16.putShort(20000)
        }
        val packets16 = mutableListOf<ByteArray>()
        val resampler16 = PcmResampler(generation = 7L)
        assertTrue(
            resampler16.push(pcm16.array(), 48000, 2, C.ENCODING_PCM_16BIT, 123456L) {
                packets16.add(it)
                true
            }
        )
        assertEquals(1, packets16.size)
        val p0 = ByteBuffer.wrap(packets16[0])
        assertEquals(1296, packets16[0].size)
        assertEquals(0x54560101, p0.order(ByteOrder.BIG_ENDIAN).int)
        assertEquals(7, p0.int)
        assertEquals(123456L, p0.long)
        assertEquals(15000.toShort(), p0.order(ByteOrder.LITTLE_ENDIAN).short)

        // 16 kHz mono PCM float for 40 ms -> 640 float samples -> 1 packet
        val pcmFloat = ByteBuffer.allocate(640 * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(640) { pcmFloat.putFloat(0.5f) }
        val packetsFloat = mutableListOf<ByteArray>()
        val resamplerFloat = PcmResampler(generation = 9L)
        assertTrue(
            resamplerFloat.push(pcmFloat.array(), 16000, 1, C.ENCODING_PCM_FLOAT, 555L) {
                packetsFloat.add(it)
                true
            }
        )
        assertEquals(1, packetsFloat.size)
        val pf = ByteBuffer.wrap(packetsFloat[0])
        assertEquals(0x54560101, pf.order(ByteOrder.BIG_ENDIAN).int)
        assertEquals(9, pf.int)
        assertEquals(555L, pf.long)
        val sample = pf.order(ByteOrder.LITTLE_ENDIAN).short.toInt()
        assertTrue("Expected ~16383, got $sample", sample in 16380..16385)
    }

    @Test
    fun networkSettingsAndBackendUrlValidation() {
        val valid = NetworkSettings(
            globalProxy = "socks5://192.168.1.10:1080",
            githubProxy = "https://gh.example.com/",
        )
        assertEquals("socks5://192.168.1.10:1080", valid.globalProxy)
        assertNotNull(backendUrl("ws://192.168.1.2:18080/ws/translate"))
        assertNotNull(backendUrl("wss://sub.example.com/ws/translate"))
        assertNull(backendUrl("http://192.168.1.2:18080/ws/translate"))
        assertEquals("/ws/translate", backendUrl("ws://192.168.1.2:18080/")?.encodedPath)
        assertEquals("/kaze/ws/translate", backendUrl("wss://sub.example.com/kaze/ws/vod")?.encodedPath)
        assertNull(backendUrl("wss://sub.example.com/ws/translate?token=x"))
        assertNull(backendUrl("wss://u:p@sub.example.com/ws/translate"))
        assertEquals("西班牙语", languageLabel("es"))
        assertEquals("日语", languageLabel("ja"))
        assertEquals("简体中文", languageLabel("zh-CN"))
    }

    @Test
    fun rollingCueQueueMutatesBackfillsAndExpiresInOrder() {
        var cues = emptyList<SubtitleCue>()
        // Partial mutates in-place without losing draft translation
        cues = upsertCue(cues, segment = 1, text = "Hello", incomingTranslated = "", committed = false, now = 1000)
        cues = upsertCue(cues, segment = 1, text = "Hello world", incomingTranslated = "你好世界", committed = false, now = 1500)
        cues = upsertCue(cues, segment = 1, text = "Hello world today", incomingTranslated = "", committed = false, now = 2000)
        assertEquals(1, cues.size)
        assertEquals("Hello world today", cues[0].text)
        assertEquals("你好世界", cues[0].translated)

        // Commit finalizes cue 1, then cue 2 starts streaming below it
        cues = upsertCue(cues, segment = 1, text = "Hello world today.", incomingTranslated = "", committed = true, now = 2500)
        cues = upsertCue(cues, segment = 2, text = "Next sentence", incomingTranslated = "", committed = false, now = 3000)
        assertEquals(2, cues.size)

        // Stale partial for already committed segment 1 must not downgrade it
        cues = upsertCue(cues, segment = 1, text = "Hello", incomingTranslated = "", committed = false, now = 3100)
        assertTrue(cues[0].committed)
        assertEquals("Hello world today.", cues[0].text)

        // Late final translation for segment 1 updates in place without disrupting segment 2
        cues = applyCueTranslation(cues, segment = 1, translated = "今天的你好世界。", now = 3500)
        assertEquals("今天的你好世界。", cues[0].translated)
        assertEquals("Next sentence", cues[1].text)

        // Mode 2 (translated only) filters out cue 2 until it has a translation
        val translatedOnly = activeRollingCues(cues, now = 4000, mode = 2)
        assertEquals(1, translatedOnly.size)
        assertEquals(1L, translatedOnly[0].segment)

        // Bilingual mode keeps both cues while fresh; older cue expires before newer cue
        assertEquals(2, activeRollingCues(cues, now = 7000, mode = 0).size)
        val afterOlderExpires = activeRollingCues(cues, now = 8600, mode = 0)
        // Cue 1 updated at 3500 (age 5100 > 5000) expires; Cue 2 updated at 3000 (age 5600 > 5500 draft TTL) also expires
        assertEquals(0, afterOlderExpires.size)

        // Verify alignment settings round-trip cleanly with defaults
        val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val saved = Settings(captionAlign = 1, captionTop = 10, captionBottom = 30)
        val decoded = codec.decodeFromString<Settings>(codec.encodeToString(saved))
        assertEquals(1, decoded.captionAlign)
        assertEquals(10, decoded.captionTop)
        assertEquals(30, decoded.captionBottom)
    }
}
