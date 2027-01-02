package com.tvtranslation.translation

import com.tvtranslation.data.Settings
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import org.json.JSONException
import org.json.JSONObject

fun Settings.canRelay(url: String, catchup: Boolean): Boolean =
    (relayDelaySec == 10 || relayDelaySec == 15) && !catchup && (url.startsWith("http://", true) || url.startsWith("https://", true)) &&
        backendUrl(ws)?.encodedPath?.endsWith("/ws/translate") == true

// Media time, not wall clock. A translation belongs to the earliest observation of
// its segment. A late update must not jump in front of a different, future segment.
internal class CueClock<T>(private val capacity: Int = 128) {
    private class Entry<T>(val start: Long, var end: Long, var text: T? = null, var translation: T? = null)
    private val entries = linkedMapOf<Long, Entry<T>>()

    fun observe(segment: Long, pts: Long, translated: Boolean, value: T) {
        if (translated) {
            entries[segment]?.translation = value
            return
        }
        if (pts < 0) return
        val entry = entries.getOrPut(segment) { Entry((pts - 400).coerceAtLeast(0), pts) }
        entry.text = value
        entry.end = maxOf(entry.end, pts)
        while (entries.size > capacity) entries.remove(entries.keys.first())
    }

    fun due(position: Long): List<T> = buildList {
        if (position < 0) return@buildList
        val it = entries.values.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (position > entry.end + 6500) {
                it.remove()
            } else if (position >= entry.start) {
                entry.text?.let { add(it) }
                entry.translation?.let { add(it) }
                entry.text = null
                entry.translation = null
            }
        }
    }
}

class LiveRelay(
    val url: String, val line: Int, val delayMs: Int, private val clock: () -> Long,
) {
    class Endpoint(val url: String, val startupMs: Int)
    val endpoint = MutableStateFlow<Endpoint?>(null)
    val failure = MutableStateFlow<String?>(null)

    fun fail(message: String = "中转中断") {
        failure.compareAndSet(null, message)
    }

    fun request(): JSONObject = JSONObject()
        .put("url", url).put("line", line).put("delay_ms", delayMs)

    // This runs in the subtitle client's main scope alongside the playback clock.
    // Keep draining WS messages even during pause and startup; stage captions by media time.
    internal suspend fun receive(
        backend: HttpUrl, id: Long, source: ReceiveChannel<String>, output: SendChannel<String>,
    ) = coroutineScope {
        val timeline = CueClock<String>()
        val tick = launch {
            while (true) {
                delay(80)
                val position = clock()
                val due = timeline.due(position)
                if (due.isNotEmpty() && com.tvtranslation.BuildConfig.DEBUG) {
                    android.util.Log.d("RelayClock", "position=$position events=${due.size}")
                }
                for (event in due) output.send(event)
            }
        }
        try {
            for (raw in source) {
                val event = try { JSONObject(raw) } catch (_: JSONException) { continue }
                if (event.optLong("generation") != id) continue
                val type = event.optString("type")
                when (type) {
                    "relay.ready" -> {
                        val key = event.optString("handle")
                        if (endpoint.value != null || !Regex("[0-9a-f]{32}").matches(key)) {
                            fail()
                            break
                        }
                        val prefix = backend.encodedPath.removeSuffix("/ws/translate")
                        val address = backend.newBuilder().encodedPath("$prefix/live/$key/stream.ts").build()
                        val startup = event.optInt("startup_ms", delayMs).coerceIn(0, delayMs)
                        endpoint.value = Endpoint(address.toString(), startup)
                        output.send(raw)
                    }
                    "relay.error" -> {
                        fail(when (event.optString("code")) {
                            "relay_disabled" -> "后台未启用中转"
                            "relay_not_allowed" -> "线路不在后台订阅内"
                            "relay_unsupported" -> "此线路不支持中转"
                            else -> "中转取流失败"
                        })
                        break
                    }
                    "subtitle.partial", "subtitle.commit", "subtitle.translated" -> {
                        timeline.observe(event.optLong("segment_id"), event.optLong("pts_ms", -1),
                            type == "subtitle.translated", raw)
                    }
                    else -> output.send(raw)
                }
            }
        } finally {
            tick.cancel()
            output.close()
        }
    }
}
