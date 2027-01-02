package com.tvtranslation.translation

import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import com.tvtranslation.data.Settings
import com.tvtranslation.player.PcmTap
import com.tvtranslation.system.Journal
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class SubtitleCue(
    val segment: Long,
    val text: String = "",
    val translated: String = "",
    val committed: Boolean = false,
    val updatedAt: Long = 0L,
)

data class Subtitle(
    val status: String = "连接中",
    val lang: String = "",
    val segment: Long = 0,
    val text: String = "",
    val translated: String = "",
    val committed: Boolean = false,
    val asr: Long = 0,
    val latency: Long = 0,
    val audioAge: Long = 0,
    val cues: List<SubtitleCue> = emptyList(),
)

@UnstableApi
data class Broadcast(
    val tap: PcmTap,
    val name: String,
    val title: String,
    val source: String,
    val target: String,
    val originalOnly: Boolean,
    val relay: LiveRelay? = null,
)

val sourceLanguages: LinkedHashMap<String, String> = linkedMapOf(
    "auto" to "自动",
    "ja" to "日语",
    "en" to "英语",
    "ko" to "韩语",
    "yue" to "粤语",
    "zh" to "中文",
    "fr" to "法语",
    "de" to "德语",
    "es" to "西班牙语",
    "it" to "意大利语",
    "pt" to "葡萄牙语",
)

val targetLanguages: LinkedHashMap<String, String> = linkedMapOf(
    "zh-CN" to "简体中文",
    "zh-TW" to "繁體中文",
    "en" to "英语",
    "ja" to "日语",
    "ko" to "韩语",
    "yue" to "粤语",
    "fr" to "法语",
    "de" to "德语",
    "es" to "西班牙语",
    "it" to "意大利语",
    "pt" to "葡萄牙语",
)

fun languageLabel(code: String): String =
    sourceLanguages[code] ?: targetLanguages[code] ?: code

// TinyLID returns the best installed candidate even on ambiguous speech.
// A weak guess may be used for this stream, but must not pin later visits to it.
internal fun shouldRememberLanguage(source: String, lang: String, confidence: Double): Boolean =
    source == "auto" && lang != "auto" && lang in sourceLanguages && confidence in 0.5..1.0

fun backendUrl(ws: String): HttpUrl? {
    val trimmed = ws.trim()
    if (!trimmed.startsWith("ws://") && !trimmed.startsWith("wss://")) return null
    val url = ("http" + trimmed.drop(2)).toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return null
    val path = url.encodedPath.trimEnd('/')
    val live = when {
        path.isEmpty() -> "/ws/translate"
        path.endsWith("/ws/vod") -> path.removeSuffix("/ws/vod") + "/ws/translate"
        else -> path
    }
    return url.newBuilder().encodedPath(live).build()
}

private const val MAX_RETAINED_CUES = 6

fun upsertCue(
    cues: List<SubtitleCue>,
    segment: Long,
    text: String,
    incomingTranslated: String,
    committed: Boolean,
    now: Long,
): List<SubtitleCue> {
    val idx = cues.indexOfFirst { it.segment == segment }
    if (idx >= 0) {
        val existing = cues[idx]
        if (existing.committed && !committed) return cues
        val mergedTranslated = incomingTranslated.ifEmpty { existing.translated }
        val updated = existing.copy(
            text = text.ifEmpty { existing.text },
            translated = mergedTranslated,
            committed = existing.committed || committed,
            updatedAt = now,
        )
        return cues.toMutableList().apply { set(idx, updated) }
    }
    if (cues.isNotEmpty() && segment < cues.last().segment) return cues
    val created = SubtitleCue(
        segment = segment,
        text = text,
        translated = incomingTranslated,
        committed = committed,
        updatedAt = now,
    )
    return (cues + created).takeLast(MAX_RETAINED_CUES)
}

fun applyCueTranslation(
    cues: List<SubtitleCue>,
    segment: Long,
    translated: String,
    now: Long,
): List<SubtitleCue> {
    if (translated.isEmpty()) return cues
    val idx = cues.indexOfFirst { it.segment == segment }
    if (idx < 0) return cues
    val updated = cues[idx].copy(translated = translated, updatedAt = now)
    return cues.toMutableList().apply { set(idx, updated) }
}

fun activeRollingCues(
    cues: List<SubtitleCue>,
    now: Long,
    mode: Int,
): List<SubtitleCue> {
    val displayable = cues.filter { cue ->
        when (mode) {
            2 -> cue.translated.isNotEmpty()
            3 -> cue.text.isNotEmpty()
            else -> cue.text.isNotEmpty() || cue.translated.isNotEmpty()
        }
    }
    if (displayable.isEmpty()) return emptyList()
    val newestSegment = displayable.last().segment
    return displayable.filter { cue ->
        val age = (now - cue.updatedAt).coerceAtLeast(0L)
        val ttl = when {
            cue.segment != newestSegment -> 5000L
            cue.committed -> 6500L
            else -> 5500L
        }
        age <= ttl
    }
}

private fun friendlyServerCode(code: String): String = when (code) {
    "model_pool_busy" -> "服务模型池繁忙"
    "translation_queue_full" -> "翻译队列繁忙"
    "translation_timeout" -> "翻译超时"
    "translation_request_failed", "index_unreachable" -> "Index 翻译服务未连接"
    "index_loading" -> "Index 正在加载"
    "index_model_mismatch" -> "请检查 Index 模型名称"
    "index_unauthorized" -> "请检查服务端 Index 密钥"
    "language_unavailable" -> "未安装当前识别语言"
    "unauthorized" -> "请检查服务访问令牌"
    "translation_language_unsupported" -> "翻译引擎不支持该语种"
    "unsupported_language", "missing_model", "model_not_found" -> "服务端缺少该语种模型"
    "lid_unavailable" -> "服务端未安装语种识别"
    else -> code
}

private suspend fun translationApi(s: Settings, api: String, body: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
    val url = backendUrl(s.ws) ?: throw IOException("请填写有效的风语服务地址")
    if (s.token.isBlank() || s.token.any { it.code !in 33..126 }) throw IOException("请填写 AUTH_TOKEN")
    val prefix = url.encodedPath.substringBeforeLast("/ws/translate", "")
    val request = Request.Builder()
        .url(url.newBuilder().encodedPath("$prefix/api/translation/$api").build())
        .header("Authorization", "Bearer ${s.token}")
    if (body != null) request.post(body.toString().toRequestBody("application/json".toMediaType()))
    s.network.transport.newBuilder().followRedirects(false).build().newCall(request.build()).execute().use { response ->
        if (response.code == 401 || response.code == 403) throw IOException("访问令牌无效，请检查 AUTH_TOKEN")
        if (response.code == 404) throw IOException("请检查风语地址或升级服务")
        val result = try { JSONObject(response.body?.string().orEmpty()) }
            catch (_: JSONException) { throw IOException("服务响应无效") }
        if (!response.isSuccessful) throw IOException(friendlyServerCode(result.optString("error", "HTTP ${response.code}")))
        result
    }
}

suspend fun probeTranslationBackend(s: Settings): String {
    val start = SystemClock.elapsedRealtime()
    val data = translationApi(s, "status")
    val time = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1)
    if (data.optString("model") != "Index-Translate-2B" || !data.has("ready")) {
        throw IOException("请升级风语服务至 Index 版")
    }
    val languages = data.optJSONArray("asr_languages")
    val count = languages?.length() ?: 0
    val engine = if (data.optBoolean("ready")) "Index 已连接"
        else friendlyServerCode(data.optString("error")) + "，可用仅原文"
    return "$engine · $time ms · $count 种识别语言"
}

suspend fun previewTranslation(s: Settings): String {
    val english = s.target != "en"
    val body = JSONObject().put("source_lang", if (english) "en" else "zh")
        .put("target_lang", s.target)
        .put("text", if (english) "The next train arrives at noon." else "下一班火车中午到站。")
    val result = translationApi(s, "test", body)
    val translated = result.optString("translated").takeIf { it.isNotBlank() } ?: throw IOException("未收到译文")
    return "$translated · ${result.optLong("translate_ms")} ms"
}

@UnstableApi
class SubtitleClient(transport: OkHttpClient) {
    private val client = transport.newBuilder()
        .pingInterval(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
    val broadcast = MutableStateFlow<Broadcast?>(null)
    val subtitle = MutableStateFlow(Subtitle())
    private var generation = 0L

    suspend fun connect(url: String, token: String, detected: (Broadcast, String) -> Unit) {
        val backend = backendUrl(url)
        if (backend == null || token.isBlank() || token.any { it.code !in 33..126 }) {
            subtitle.value = Subtitle("请配置翻译服务")
            return
        }
        val request = Request.Builder()
            .url(backend)
            .header("Authorization", "Bearer $token")
            .build()
        var retry = 1000L
        var lastFailureStatus: String? = null
        while (currentCoroutineContext().isActive) {
            var disconnectStatus = "离线重连"
            var nextDelay = retry
            coroutineScope {
                val connected = CompletableDeferred<Boolean>()
                val closed = CompletableDeferred<Unit>()
                val messages = kotlinx.coroutines.channels.Channel<String>(64)
                val socket = client.newWebSocket(request, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        lastFailureStatus = null
                        connected.complete(true)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (!messages.trySend(text).isSuccess) webSocket.cancel()
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        disconnectStatus = when (response?.code) {
                            401, 403 -> {
                                nextDelay = 10000L
                                "令牌无效 (${response.code})"
                            }
                            503 -> {
                                nextDelay = 5000L
                                "服务繁忙 (503)"
                            }
                            else -> "离线重连"
                        }
                        if (lastFailureStatus != disconnectStatus) {
                            lastFailureStatus = disconnectStatus
                            Journal.record("翻译服务连接失败：$disconnectStatus${t.message?.let { " ($it)" }.orEmpty()}")
                        }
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
                                subtitle.value = Subtitle(
                                    status = when {
                                        channel.relay != null -> "后台取流"
                                        channel.source == "auto" -> "检测中"
                                        else -> "识别中"
                                    },
                                    lang = channel.source,
                                )
                                val command = JSONObject()
                                    .put("type", "channel.switch")
                                    .put("generation", id)
                                    .put("channel_name", channel.name.take(64))
                                    .put("epg_title", channel.title.take(256))
                                    .put("source_lang", channel.source)
                                    .put("target_lang", channel.target)
                                    .put("transcribe_only", channel.originalOnly)
                                    .put("translate_partial", false)
                                val relay = channel.relay
                                if (relay != null) command.put("relay", relay.request())
                                if (!socket.send(command.toString())) return@collectLatest
                                coroutineScope {
                                    val timed = relay?.let { kotlinx.coroutines.channels.Channel<String>(64) }
                                    val audio = if (relay == null || timed == null) {
                                        launch(Dispatchers.Default) { channel.tap.pump(socket, id) }
                                    } else launch { relay.receive(backend, id, messages, timed) }
                                    for (raw in timed ?: messages) {
                                        val event = try { JSONObject(raw) } catch (_: JSONException) { continue }
                                        if (event.optLong("generation") != id || broadcast.value !== channel) continue
                                        val prev = subtitle.value
                                        val segment = event.optLong("segment_id")
                                        val now = SystemClock.elapsedRealtime()
                                        subtitle.value = when (event.optString("type")) {
                                            "relay.ready" -> if (relay != null) prev.copy(status = "识别中") else prev
                                            "lang.detected" -> {
                                                val lang = event.optString("lang")
                                                if (shouldRememberLanguage(channel.source, lang, event.optDouble("confidence"))) {
                                                    detected(channel, lang)
                                                }
                                                prev.copy(status = "识别中", lang = lang)
                                            }
                                            "subtitle.partial", "subtitle.commit" -> {
                                                val isCommit = event.optString("type") == "subtitle.commit"
                                                val rawErr = event.optString("translation_error")
                                                    .takeIf { it.isNotEmpty() && it != "null" }
                                                val status = rawErr?.let(::friendlyServerCode) ?: "识别中"
                                                val incomingText = event.optString("text")
                                                    .takeUnless { it == "null" }
                                                    .orEmpty()
                                                val incomingTranslated = event.optString("translated")
                                                    .takeUnless { it == "null" }
                                                    .orEmpty()
                                                val nextCues = upsertCue(
                                                    cues = prev.cues,
                                                    segment = segment,
                                                    text = incomingText,
                                                    incomingTranslated = incomingTranslated,
                                                    committed = isCommit,
                                                    now = now,
                                                )
                                                val latestCue = nextCues.lastOrNull()
                                                prev.copy(
                                                    text = latestCue?.text.orEmpty(),
                                                    segment = latestCue?.segment ?: prev.segment,
                                                    committed = latestCue?.committed ?: isCommit,
                                                    translated = latestCue?.translated.orEmpty(),
                                                    status = status,
                                                    asr = event.optLong("asr_ms").takeIf { it > 0 } ?: prev.asr,
                                                    latency = event.optLong("translate_ms").takeIf { it > 0 }
                                                        ?: if (prev.segment == segment) prev.latency else 0L,
                                                    audioAge = if (relay != null) 0L else (now - event.optLong("pts_ms", now)).coerceAtLeast(0),
                                                    cues = nextCues,
                                                )
                                            }
                                            "subtitle.translated" -> {
                                                if (channel.originalOnly) continue
                                                val translated = event.optString("translated")
                                                    .takeUnless { it == "null" }
                                                    .orEmpty()
                                                val nextCues = applyCueTranslation(prev.cues, segment, translated, now)
                                                if (nextCues === prev.cues) continue
                                                val latestCue = nextCues.lastOrNull()
                                                prev.copy(
                                                    text = latestCue?.text ?: prev.text,
                                                    translated = latestCue?.translated ?: translated,
                                                    latency = event.optLong("translate_ms").takeIf { it > 0 } ?: prev.latency,
                                                    status = "识别中",
                                                    cues = nextCues,
                                                )
                                            }
                                            "error" -> {
                                                if (!event.has("segment_id")) {
                                                    audio.cancel()
                                                }
                                                prev.copy(status = friendlyServerCode(event.optString("code")))
                                            }
                                            else -> continue
                                        }
                                    }
                                }
                            }
                        }
                        closed.await()
                        broadcast.value?.relay?.fail("中转连接断开")
                        session.cancelAndJoin()
                    }
                } finally {
                    socket.cancel()
                    messages.cancel()
                }
            }
            subtitle.value = Subtitle(disconnectStatus)
            delay(nextDelay)
            retry = minOf(10000L, retry * 2)
        }
    }
}
