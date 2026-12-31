package com.tvtranslation.translation

import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import com.tvtranslation.data.NetworkSettings
import com.tvtranslation.player.PcmTap
import com.tvtranslation.system.Journal
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.tvtranslation.data.Settings
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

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
)

@UnstableApi
data class Broadcast(
    val tap: PcmTap,
    val name: String,
    val title: String,
    val source: String,
    val target: String,
    val originalOnly: Boolean,
    val translationModel: String,
)

data class BackendHealth(
    val latencyMs: Long,
    val languages: List<String>,
    val loadedModels: List<String>,
    val translationStatus: String,
)

val translationModels = linkedMapOf("auto" to "自动优先小模型", "opus" to "英译中专项", "m2m100" to "通用 M2M100")

fun nextTranslationModel(current: String): String {
    val keys = translationModels.keys.toList()
    return keys[(keys.indexOf(current) + 1) % keys.size]
}

val sourceLanguages: LinkedHashMap<String, String> = linkedMapOf(
    "auto" to "自动",
    "ja" to "日语",
    "en" to "英语",
    "ko" to "韩语",
    "yue" to "粤语",
    "zh" to "中文",
    "fr" to "法语",
    "de" to "德语",
)

val targetLanguages: LinkedHashMap<String, String> = linkedMapOf(
    "zh-CN" to "简体中文",
    "zh-TW" to "繁體中文",
    "en" to "英语",
    "ja" to "日语",
    "ko" to "韩语",
)

fun languageLabel(code: String): String =
    sourceLanguages[code] ?: targetLanguages[code] ?: code

fun backendUrl(ws: String): HttpUrl? {
    val trimmed = ws.trim()
    if (!trimmed.startsWith("ws://") && !trimmed.startsWith("wss://")) return null
    return ("http" + trimmed.drop(2)).toHttpUrlOrNull()
}

private fun friendlyServerCode(code: String): String = when (code) {
    "model_pool_busy" -> "服务模型池繁忙"
    "translation_queue_full" -> "翻译队列繁忙"
    "translation_timeout" -> "翻译超时"
    "translation_model_missing" -> "服务器未安装所选翻译包"
    "translation_model_load_failed" -> "翻译包加载失败，请检查服务器文件"
    "unauthorized" -> "请检查服务访问令牌"
    "translation_language_unsupported" -> "翻译引擎不支持该语种"
    "unsupported_language", "missing_model", "model_not_found" -> "服务端缺少该语种模型"
    "lid_unavailable" -> "服务端未安装语种识别"
    else -> code
}

suspend fun probeTranslationBackend(ws: String, network: NetworkSettings): BackendHealth {
    val url = backendUrl(ws) ?: throw IOException("请填写有效的 ws:// 或 wss:// 服务地址")
    val request = Request.Builder()
        .url(url.newBuilder().encodedPath("/healthz").query(null).build())
        .build()
    val start = SystemClock.elapsedRealtime()
    return withContext(Dispatchers.IO) {
        network.transport.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body?.string() ?: throw IOException("空响应")
            val json = try {
                JSONObject(body)
            } catch (_: JSONException) {
                throw IOException("服务响应格式无效")
            }
            val languages = json.optJSONArray("languages")?.let { arr ->
                List(arr.length()) { arr.optString(it) }.filter(String::isNotBlank)
            }.orEmpty()
            val loaded = json.optJSONArray("loaded_models")?.let { arr ->
                List(arr.length()) { arr.optString(it) }.filter(String::isNotBlank)
            }.orEmpty()
            BackendHealth(
                translationStatus = json.optJSONObject("translation")?.optJSONObject("models")?.let { models ->
                    listOf("opus" to "英译中", "m2m100" to "通用").joinToString(" · ") { (key, name) ->
                        val state = when (models.optString(key)) {
                            "installed" -> "待加载"
                            "loaded" -> "已加载"
                            "translation_model_load_failed" -> "加载失败"
                            else -> "未安装"
                        }
                        "$name$state"
                    }
                }.orEmpty(),
                latencyMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1),
                languages = languages,
                loadedModels = loaded,
            )
        }
    }
}

suspend fun previewEnglish(s: Settings): String = withContext(Dispatchers.IO) {
    val url = backendUrl(s.ws) ?: throw IOException("请先配置翻译服务地址")
    if (s.token.isBlank() || s.token.any { it.code !in 32..126 }) throw IOException("请检查服务访问令牌")
    val body = JSONObject().put("source_lang", "en").put("target_lang", "zh-CN")
        .put("translation_model", s.translationModel).put("text", "The next train arrives at noon.")
    val request = Request.Builder()
        .url(url.newBuilder().encodedPath("/api/translation/test").query(null).build())
        .header("Authorization", "Bearer ${s.token}")
        .post(body.toString().toRequestBody("application/json".toMediaType()))
        .build()
    s.network.transport.newBuilder().followRedirects(false).build().newCall(request).execute().use { response ->
        val json = try { JSONObject(response.body?.string().orEmpty()) }
            catch (_: JSONException) { throw IOException("服务未支持试译或返回无效响应") }
        if (!response.isSuccessful) throw IOException(friendlyServerCode(json.optString("error", "HTTP ${response.code}")))
        val translated = json.optString("translated").takeIf { it.isNotBlank() } ?: throw IOException("未收到译文")
        "$translated · ${json.optLong("translate_ms")} ms"
    }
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
        if (backend == null || token.isBlank()) {
            subtitle.value = Subtitle("请配置翻译服务")
            return
        }
        val request = Request.Builder()
            .url(backend.newBuilder().setQueryParameter("token", token).build())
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
                                    status = if (channel.source == "auto") "检测中" else "识别中",
                                    lang = channel.source,
                                )
                                val command = JSONObject()
                                    .put("type", "channel.switch")
                                    .put("generation", id)
                                    .put("channel_name", channel.name.take(64))
                                    .put("epg_title", channel.title.take(256))
                                    .put("source_lang", channel.source)
                                    .put("target_lang", channel.target)
                                    .put("translation_model", channel.translationModel)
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
                                                val rawErr = event.optString("translation_error")
                                                    .takeIf { it.isNotEmpty() && it != "null" }
                                                val status = rawErr?.let(::friendlyServerCode) ?: "识别中"
                                                val incomingTranslated = event.optString("translated")
                                                    .takeUnless { it == "null" }
                                                    .orEmpty()
                                                val translatedText = when {
                                                    incomingTranslated.isNotEmpty() -> incomingTranslated
                                                    prev.segment == segment -> prev.translated
                                                    else -> ""
                                                }
                                                val line = prev.copy(
                                                    text = event.optString("text"),
                                                    segment = segment,
                                                    committed = isCommit,
                                                    translated = translatedText,
                                                    status = status,
                                                    asr = event.optLong("asr_ms"),
                                                    latency = event.optLong("translate_ms").takeIf { it > 0 } ?: if (prev.segment == segment) prev.latency else 0L,
                                                    audioAge = (now - event.optLong("pts_ms", now)).coerceAtLeast(0),
                                                )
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
                                                val translated = event.optString("translated").takeUnless { it == "null" }.orEmpty()
                                                if (translated == original.text) {
                                                    if (prev.segment > segment) continue
                                                } else {
                                                    // Keep the newest draft during the reading interval, even if speech stops.
                                                    pending = prev.takeIf { it.segment > segment }
                                                    hold = launch {
                                                        delay(1400)
                                                        pending?.let { subtitle.value = it }
                                                        pending = null
                                                    }
                                                }
                                                original.copy(
                                                    translated = translated,
                                                    latency = event.optLong("translate_ms"),
                                                    status = "识别中",
                                                )
                                            }
                                            "error" -> {
                                                if (!event.has("segment_id")) {
                                                    hold?.cancel()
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
