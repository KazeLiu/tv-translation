package com.tvtranslation.translation

import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import com.tvtranslation.data.http
import com.tvtranslation.player.PcmTap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class Subtitle(
    val status: String = "连接中", val lang: String = "",
    val segment: Long = 0, val text: String = "", val translated: String = "",
    val committed: Boolean = false, val asr: Long = 0, val latency: Long = 0, val audioAge: Long = 0,
)

@UnstableApi
data class Broadcast(
    val tap: PcmTap, val name: String, val title: String, val source: String, val target: String,
    val originalOnly: Boolean,
)

fun backendUrl(ws: String): HttpUrl? {
    if (!ws.startsWith("ws://") && !ws.startsWith("wss://")) return null
    return ("http" + ws.drop(2)).toHttpUrlOrNull()
}

private val client = http.newBuilder().pingInterval(15, TimeUnit.SECONDS).followRedirects(false).build()

@UnstableApi
class SubtitleClient {
    val broadcast = MutableStateFlow<Broadcast?>(null)
    val subtitle = MutableStateFlow(Subtitle())
    private var generation = 0L

    suspend fun connect(url: String, token: String, detected: (Broadcast, String) -> Unit) {
        val backend = backendUrl(url)
        if (backend == null || token.isBlank()) {
            subtitle.value = Subtitle("请配置翻译服务")
            return
        }
        val request = Request.Builder().url(backend.newBuilder().setQueryParameter("token", token).build()).build()
        var retry = 1000L
        while (currentCoroutineContext().isActive) {
            coroutineScope {
                val connected = CompletableDeferred<Boolean>()
                val closed = CompletableDeferred<Unit>()
                val messages = kotlinx.coroutines.channels.Channel<String>(64)
                val socket = client.newWebSocket(request, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        connected.complete(true)
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (!messages.trySend(text).isSuccess) webSocket.cancel()
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        connected.complete(false)
                        closed.complete(Unit)
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                        closed.complete(Unit)
                    }
                })
                try {
                    if (connected.await()) {
                        retry = 1000L
                        val session = launch {
                            broadcast.collectLatest { channel ->
                                if (channel == null) return@collectLatest
                                val id = ++generation
                                subtitle.value = Subtitle(if (channel.source == "auto") "检测中" else "识别中", channel.source)
                                val command = JSONObject().put("type", "channel.switch").put("generation", id)
                                    .put("channel_name", channel.name.take(64)).put("epg_title", channel.title.take(256))
                                    .put("source_lang", channel.source).put("target_lang", channel.target)
                                    .put("transcribe_only", channel.originalOnly)
                                    .put("translate_partial", false)
                                if (!socket.send(command.toString())) return@collectLatest
                                coroutineScope {
                                    val audio = launch(Dispatchers.Default) { channel.tap.pump(socket, id) }
                                    var committed: Subtitle? = null
                                    var hold: Job? = null
                                    var pending: Subtitle? = null
                                    for (raw in messages) {
                                        val event = try { JSONObject(raw) } catch (_: JSONException) { continue }
                                        if (event.optLong("generation") != id || broadcast.value !== channel) continue
                                        val prev = subtitle.value
                                        val segment = event.optLong("segment_id")
                                        val now = SystemClock.elapsedRealtime()
                                        subtitle.value = when (event.optString("type")) {
                                            "lang.detected" -> {
                                                val lang = event.optString("lang")
                                                detected(channel, lang)
                                                prev.copy(status = "识别中", lang = lang)
                                            }
                                            "subtitle.partial", "subtitle.commit" -> {
                                                val isCommit = event.optString("type") == "subtitle.commit"
                                                if (segment < prev.segment || (!isCommit && segment == committed?.segment)) continue
                                                val line = prev.copy(text = event.optString("text"), segment = segment,
                                                    committed = isCommit, translated = event.optString("translated"),
                                                    status = event.optString("translation_error", "识别中"),
                                                    asr = event.optLong("asr_ms"), latency = event.optLong("translate_ms"),
                                                    audioAge = (now - event.optLong("pts_ms", now)).coerceAtLeast(0))
                                                if (isCommit) {
                                                    hold?.cancel()
                                                    pending = null
                                                    committed = line
                                                } else if (hold?.isActive == true) {
                                                    pending = line
                                                    continue
                                                }
                                                line
                                            }
                                            "subtitle.translated" -> {
                                                if (channel.originalOnly) continue
                                                val original = committed?.takeIf { it.segment == segment } ?: continue
                                                val translated = event.optString("translated")
                                                if (translated == original.text) {
                                                    if (prev.segment > segment) continue
                                                } else {
                                                    // Keep the newest draft during the reading interval, even if speech stops.
                                                    pending = prev.takeIf { it.segment > segment }
                                                    hold = launch {
                                                        delay(1200)
                                                        pending?.let { subtitle.value = it }
                                                        pending = null
                                                    }
                                                }
                                                original.copy(translated = translated, latency = event.optLong("translate_ms"))
                                            }
                                            "error" -> {
                                                if (!event.has("segment_id")) {
                                                    hold?.cancel()
                                                    audio.cancel()
                                                }
                                                prev.copy(status = event.optString("code"))
                                            }
                                            else -> continue
                                        }
                                    }
                                }
                            }
                        }
                        closed.await()
                        session.cancelAndJoin()
                    }
                } finally {
                    socket.cancel()
                    messages.cancel()
                }
            }
            subtitle.value = Subtitle("离线重连")
            delay(retry)
            retry = minOf(10000L, retry * 2)
        }
    }
}
