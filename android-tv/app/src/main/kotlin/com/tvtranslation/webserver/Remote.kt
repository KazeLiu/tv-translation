package com.tvtranslation.webserver

import android.app.Activity
import android.content.ActivityNotFoundException
import android.net.ConnectivityManager
import android.os.Build
import android.widget.Toast
import com.tvtranslation.BuildConfig
import com.tvtranslation.data.*
import com.tvtranslation.system.Journal
import com.tvtranslation.system.install
import com.tvtranslation.translation.backendUrl
import com.tvtranslation.translation.previewTranslation
import com.tvtranslation.translation.probeTranslationBackend
import com.tvtranslation.translation.sourceLanguages
import com.tvtranslation.translation.targetLanguages
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

data class RemoteRouteItem(
    val index: Int,
    val label: String,
    val protocol: String,
    val catchup: Boolean,
    val active: Boolean,
    val preferred: Boolean,
)

data class RemoteAudioTrack(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val selected: Boolean,
)

data class RemoteStatus(
    val channelKey: String = "",
    val channelName: String = "",
    val channelGroup: String = "",
    val channelIndex: Int = 0,
    val channelTotal: Int = 0,
    val logo: String = "",
    val routeIndex: Int = 0,
    val routeTotal: Int = 0,
    val routes: List<RemoteRouteItem> = emptyList(),
    val quality: String = "",
    val programme: String = "",
    val programmeStart: Long = 0L,
    val programmeEnd: Long = 0L,
    val nextProgramme: String = "",
    val isCatchup: Boolean = false,
    val catchupPositionMs: Long = 0L,
    val catchupDurationMs: Long = 0L,
    val playbackSpeed: Float = 1f,
    val isPlaying: Boolean = true,
    val isMuted: Boolean = false,
    val isFavorite: Boolean = false,
    val isRadio: Boolean = false,
    val hasCatchup: Boolean = false,
    val hasPrevious: Boolean = false,
    val aspect: Int = 0,
    val sleepRemainingMin: Int = 0,
    val engineId: String = "",
    val engineLabel: String = "",
    val channelEngine: String = "",
    val audioTracks: List<RemoteAudioTrack> = emptyList(),
    val subtitleEnabled: Boolean = false,
    val subtitleSource: String = "auto",
    val subtitleDetected: String = "",
    val subtitleStatus: String = "",
    val subtitleLang: String = "",
    val subtitleText: String = "",
    val subtitleTranslated: String = "",
    val asrMs: Long = 0L,
    val translateMs: Long = 0L,
    val discoveredEpg: String = "",
    val loadingCatalog: Boolean = false,
    val loadingGuide: Boolean = false,
    val catalogError: String = "",
)

data class RemoteGroupItem(
    val id: String,
    val name: String,
    val count: Int,
)

data class RemoteChannelItem(
    val index: Int,
    val key: String,
    val name: String,
    val group: String,
    val logo: String,
    val routeCount: Int,
    val hasCatchup: Boolean,
    val isRadio: Boolean,
    val isFavorite: Boolean,
    val isPlaying: Boolean,
    val subtitleEnabled: Boolean,
    val currentProgramme: String,
    val programmeStart: Long,
    val programmeEnd: Long,
)

data class RemoteChannelsPage(
    val groups: List<RemoteGroupItem>,
    val total: Int,
    val offset: Int,
    val items: List<RemoteChannelItem>,
)

data class RemoteEpgEntry(
    val start: Long,
    val end: Long,
    val title: String,
    val status: String, // "live" | "replay" | "past" | "upcoming"
)

data class RemoteEpgResponse(
    val stationKey: String,
    val stationName: String,
    val stationIndex: Int,
    val hasCatchup: Boolean,
    val now: Long,
    val programmes: List<RemoteEpgEntry>,
)

object RemoteBridge {
    @Volatile var statusProvider: (suspend () -> RemoteStatus)? = null
    @Volatile var channelsProvider: (suspend (group: String, query: String, offset: Int, limit: Int) -> RemoteChannelsPage)? = null
    @Volatile var epgProvider: (suspend (stationKey: String) -> RemoteEpgResponse?)? = null
    @Volatile var tuneHandler: (suspend (JSONObject) -> String)? = null
    @Volatile var routeProbeHandler: (suspend () -> Map<Int, Long>)? = null
    @Volatile var commandHandler: (suspend (action: String, payload: JSONObject) -> String)? = null
}

private fun JsonObject.str(key: String, default: String = ""): String =
    (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content ?: default

private fun JsonObject.int(key: String, default: Int): Int =
    (this[key] as? JsonPrimitive)?.content?.toIntOrNull() ?: default

private fun JsonObject.bool(key: String, default: Boolean): Boolean =
    (this[key] as? JsonPrimitive)?.content?.lowercase()?.let {
        when (it) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
    } ?: default

internal fun applySettingsPatch(old: Settings, patch: JsonObject, preserveSecret: Boolean = true): Settings {
    val playlist = patch.str("playlist", old.playlist).trim()
    val epg = patch.str("epg", old.epg).trim()
    val ua = patch.str("ua", old.ua).trim()
    val ws = patch.str("ws", old.ws).trim()
    val target = patch.str("target", old.target)
    val incomingToken = patch.str("token").trim()
    val token = when {
        incomingToken.isNotEmpty() -> incomingToken
        preserveSecret && ws == old.ws -> old.token
        else -> ""
    }
    require(token.all { it.code in 33..126 }) { "访问令牌仅支持可见 ASCII 字符" }
    val api = patch.str("releaseApi", old.releaseApi).trim()
    val proxy = patch.str("proxy", old.proxy).trim()
    val network = NetworkSettings(
        globalProxy = patch.str("globalProxy", old.network.globalProxy).trim(),
        githubProxy = patch.str("githubProxy", old.network.githubProxy).trim(),
    )
    require(api.isEmpty() || api.toHttpUrlOrNull()?.let {
        it.isHttps && it.host in setOf("api.github.com", "gitee.com") && it.encodedPath.endsWith("/releases/latest")
    } == true) { "发行版 API 仅支持 GitHub 或 Gitee 的 releases/latest HTTPS 地址" }
    require(proxy.isEmpty() || proxy.toHttpUrlOrNull()?.isHttps == true && proxy.endsWith('/')) {
        "更新专用代理前缀请填写以 / 结尾的 HTTPS 地址"
    }
    require(listOf(playlist, epg).all { it.isEmpty() || it.toHttpUrlOrNull() != null }) {
        "直播源和节目单请填写有效的 http:// 或 https:// 地址"
    }
    require(ua.isNotEmpty() && ua.all { it.code in 32..126 }) { "User-Agent 不能为空且仅支持 ASCII 字符" }
    require(ws.isEmpty() || backendUrl(ws) != null) { "风语服务地址请以 ws:// 或 wss:// 开头" }
    require(target in targetLanguages) { "不支持的目标翻译语言" }

    val requestedEngine = patch.str("liveEngine", old.liveEngine).trim().uppercase()
    val validEngine = availableEngines.firstOrNull { it.name == requestedEngine }?.name ?: old.liveEngine
    val relaySec = patch.int("relayDelaySec", old.relayDelaySec).let { if (it in setOf(0, 10, 15)) it else old.relayDelaySec }

    return old.copy(
        playlist = playlist,
        epg = epg,
        ua = ua,
        ws = ws,
        target = target,
        releaseApi = api,
        proxy = proxy,
        network = network,
        token = token,
        mode = patch.int("mode", old.mode).coerceIn(0, 3),
        size = patch.int("size", old.size).coerceIn(14, 44),
        captionAlign = patch.int("captionAlign", old.captionAlign).coerceIn(0, 1),
        captionBottom = patch.int("captionBottom", old.captionBottom).coerceIn(5, 45),
        captionTop = patch.int("captionTop", old.captionTop).coerceIn(5, 45),
        background = patch.int("background", old.background).coerceIn(0, 100),
        outline = patch.int("outline", old.outline).coerceIn(0, 5),
        cacheHours = patch.int("cacheHours", old.cacheHours).coerceIn(0, 168),
        simplify = patch.bool("simplify", old.simplify),
        reverse = patch.bool("reverse", old.reverse),
        channelLayout = patch.int("channelLayout", old.channelLayout).coerceIn(0, 1),
        bufferTimeoutSec = patch.int("bufferTimeoutSec", old.bufferTimeoutSec).coerceIn(6, 20),
        autoNextRoute = patch.bool("autoNextRoute", old.autoNextRoute),
        relayDelaySec = relaySec,
        liveEngine = validEngine,
        aspect = patch.int("aspect", old.aspect).coerceIn(0, 4),
        clock = patch.int("clock", old.clock).coerceIn(0, 3),
        density = patch.int("density", old.density).coerceIn(80, 120),
        font = patch.int("font", old.font).coerceIn(80, 120),
        boot = patch.bool("boot", old.boot),
        pip = patch.bool("pip", old.pip),
        debug = patch.bool("debug", old.debug),
        strongReminder = patch.bool("strongReminder", old.strongReminder),
    )
}

internal fun exportBackupJson(s: Settings): JsonObject = buildJsonObject {
    put("schemaVersion", 2)
    put("exportedAt", System.currentTimeMillis())
    put("playlist", s.playlist)
    put("epg", s.epg)
    put("ua", s.ua)
    put("ws", s.ws)
    put("target", s.target)
    put("mode", s.mode)
    put("size", s.size)
    put("captionAlign", s.captionAlign)
    put("captionBottom", s.captionBottom)
    put("captionTop", s.captionTop)
    put("background", s.background)
    put("outline", s.outline)
    put("cacheHours", s.cacheHours)
    put("simplify", s.simplify)
    put("reverse", s.reverse)
    put("channelLayout", s.channelLayout)
    put("bufferTimeoutSec", s.bufferTimeoutSec)
    put("autoNextRoute", s.autoNextRoute)
    put("relayDelaySec", s.relayDelaySec)
    put("liveEngine", s.liveEngine)
    put("aspect", s.aspect)
    put("clock", s.clock)
    put("density", s.density)
    put("font", s.font)
    put("boot", s.boot)
    put("pip", s.pip)
    put("debug", s.debug)
    put("releaseApi", s.releaseApi)
    put("proxy", s.proxy)
    put("strongReminder", s.strongReminder)
    put("globalProxy", s.network.globalProxy)
    put("githubProxy", s.network.githubProxy)
    putJsonArray("favorites") { s.favorites.forEach { add(it) } }
}

class Remote(private val activity: Activity) {
    val pin = (10000000 + SecureRandom().nextInt(90000000)).toString()
    private val uploads = Mutex()

    fun address(): String? {
        val cm = activity.getSystemService(Activity.CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeAddresses = if (Build.VERSION.SDK_INT >= 23) {
            cm.getLinkProperties(cm.activeNetwork)?.linkAddresses?.map { it.address }.orEmpty()
        } else emptyList()
        val lanInterfaces = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual && !it.name.startsWith("tun") && !it.name.startsWith("ppp") }
                .sortedBy { iface ->
                    when {
                        iface.name.startsWith("wlan") || iface.name.startsWith("eth") -> 0
                        iface.name.startsWith("en") -> 1
                        else -> 2
                    }
                }
                .flatMap { it.inetAddresses.toList() }
        }.getOrDefault(emptyList())
        val candidates = (lanInterfaces + activeAddresses).filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
        val host = candidates.firstOrNull { it.isSiteLocalAddress } ?: candidates.firstOrNull() ?: return null
        return "http://${host.hostAddress}:10481"
    }

    private suspend fun testTranslation(call: ApplicationCall, preview: Boolean) {
        val length = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (length == null || length !in 1L..16384L) {
            call.respondText("请检查服务配置", status = HttpStatusCode.BadRequest)
            return
        }
        try {
            val saved = activity.settings.first()
            val draft = JSONObject(call.receiveText())
            val ws = draft.optString("ws", saved.ws).trim()
            val token = draft.optString("token").trim().ifEmpty { if (ws == saved.ws) saved.token else "" }
            val target = draft.optString("target", saved.target)
            require(target in targetLanguages)
            val settings = saved.copy(ws = ws, token = token, target = target)
            val result = if (preview) previewTranslation(settings) else probeTranslationBackend(settings)
            call.respondText(result)
        } catch (_: JSONException) {
            call.respondText("配置格式错误", status = HttpStatusCode.BadRequest)
        } catch (_: IllegalArgumentException) {
            call.respondText("请检查地址、令牌和语言", status = HttpStatusCode.BadRequest)
        } catch (e: IOException) {
            call.respondText(e.message ?: "无法连接风语服务", status = HttpStatusCode.BadGateway)
        }
    }

    private suspend fun upload(call: ApplicationCall) {
        val bytes = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (bytes == null || bytes !in 1L..268435456L) {
            call.respondText("请选择 256 MB 以内的 APK", status = HttpStatusCode.BadRequest)
            return
        }
        val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
        val tmp = File.createTempFile("upload", ".part", dir)
        try {
            val input = call.receiveChannel()
            withContext(Dispatchers.IO) {
                tmp.outputStream().buffered().use { out ->
                    val buffer = ByteArray(65536)
                    var mark = 0
                    var done = 0L
                    while (done < bytes) {
                        val count = input.readAvailable(buffer, 0, buffer.size)
                        if (count < 0) throw IOException("上传中断")
                        out.write(buffer, 0, count)
                        done += count
                        val progress = (done * 100 / bytes).toInt()
                        if (progress >= mark + 20) {
                            mark = progress
                            activity.runOnUiThread { Toast.makeText(activity, "接收安装包 $progress%", Toast.LENGTH_SHORT).show() }
                        }
                    }
                }
            }
            val apk = File(dir, "remote.apk")
            if (!tmp.renameTo(apk)) throw IOException("保存失败")
            if (activity.packageManager.getPackageArchiveInfo(apk.path, 0) == null) {
                apk.delete()
                call.respondText("APK 无效", status = HttpStatusCode.BadRequest)
                return
            }
            withContext(Dispatchers.Main) { activity.install(apk) }
            call.respondText("请在电视上确认安装")
        } catch (_: ActivityNotFoundException) {
            call.respondText("电视缺少系统安装器", status = HttpStatusCode.ServiceUnavailable)
        } catch (_: IOException) {
            call.respondText("上传中断或写入失败", status = HttpStatusCode.InternalServerError)
        } finally {
            tmp.delete()
        }
    }

    private suspend fun statusJson(): JSONObject {
        val st = RemoteBridge.statusProvider?.invoke() ?: RemoteStatus()
        val routesArr = JSONArray()
        st.routes.forEach { r ->
            routesArr.put(
                JSONObject()
                    .put("index", r.index)
                    .put("label", r.label)
                    .put("protocol", r.protocol)
                    .put("catchup", r.catchup)
                    .put("active", r.active)
                    .put("preferred", r.preferred)
            )
        }
        val audioArr = JSONArray()
        st.audioTracks.forEach { a ->
            audioArr.put(
                JSONObject()
                    .put("groupIndex", a.groupIndex)
                    .put("trackIndex", a.trackIndex)
                    .put("label", a.label)
                    .put("selected", a.selected)
            )
        }
        return JSONObject()
            .put("channelKey", st.channelKey)
            .put("channelName", st.channelName)
            .put("channelGroup", st.channelGroup)
            .put("channelIndex", st.channelIndex)
            .put("channelTotal", st.channelTotal)
            .put("logo", st.logo)
            .put("routeIndex", st.routeIndex)
            .put("routeTotal", st.routeTotal)
            .put("routes", routesArr)
            .put("quality", st.quality)
            .put("programme", st.programme)
            .put("programmeStart", st.programmeStart)
            .put("programmeEnd", st.programmeEnd)
            .put("nextProgramme", st.nextProgramme)
            .put("isCatchup", st.isCatchup)
            .put("catchupPositionMs", st.catchupPositionMs)
            .put("catchupDurationMs", st.catchupDurationMs)
            .put("playbackSpeed", st.playbackSpeed.toDouble())
            .put("isPlaying", st.isPlaying)
            .put("isMuted", st.isMuted)
            .put("isFavorite", st.isFavorite)
            .put("isRadio", st.isRadio)
            .put("hasCatchup", st.hasCatchup)
            .put("hasPrevious", st.hasPrevious)
            .put("aspect", st.aspect)
            .put("sleepRemainingMin", st.sleepRemainingMin)
            .put("engineId", st.engineId)
            .put("engineLabel", st.engineLabel)
            .put("channelEngine", st.channelEngine)
            .put("audioTracks", audioArr)
            .put("subtitleEnabled", st.subtitleEnabled)
            .put("subtitleSource", st.subtitleSource)
            .put("subtitleDetected", st.subtitleDetected)
            .put("subtitleStatus", st.subtitleStatus)
            .put("subtitleLang", st.subtitleLang)
            .put("subtitleText", st.subtitleText)
            .put("subtitleTranslated", st.subtitleTranslated)
            .put("asrMs", st.asrMs)
            .put("translateMs", st.translateMs)
            .put("discoveredEpg", st.discoveredEpg)
            .put("loadingCatalog", st.loadingCatalog)
            .put("loadingGuide", st.loadingGuide)
            .put("catalogError", st.catalogError)
            .put("now", System.currentTimeMillis())
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("deviceModel", "${Build.BRAND} ${Build.MODEL}".trim())
    }

    val server = embeddedServer(CIO, port = 10481) {
        routing {
            get("/") {
                call.respondText(activity.assets.open("web/index.html").bufferedReader().use { it.readText() }, ContentType.Text.Html)
            }
            route("/api") {
                intercept(ApplicationCallPipeline.Plugins) {
                    call.response.header(HttpHeaders.CacheControl, "no-store")
                    if (call.request.headers["X-TV-Pin"] != pin) {
                        call.respondText("请输入电视显示的配对码", status = HttpStatusCode.Unauthorized)
                        finish()
                    }
                }
                get("/settings") {
                    val s = activity.settings.first()
                    val enginesArr = JSONArray()
                    availableEngines.forEach { e ->
                        enginesArr.put(JSONObject().put("id", e.name).put("label", e.label))
                    }
                    val body = JSONObject()
                        .put("playlist", s.playlist)
                        .put("epg", s.epg)
                        .put("globalProxy", s.network.globalProxy)
                        .put("githubProxy", s.network.githubProxy)
                        .put("releaseApi", s.releaseApi)
                        .put("proxy", s.proxy)
                        .put("strongReminder", s.strongReminder)
                        .put("logs", JSONArray(Journal.entries.value))
                        .put("sources", JSONArray(s.sources))
                        .put("guides", JSONArray(s.guides))
                        .put("ua", s.ua)
                        .put("ws", s.ws)
                        .put("hasToken", s.token.isNotEmpty())
                        .put("target", s.target)
                        .put("mode", s.mode)
                        .put("size", s.size)
                        .put("targets", JSONObject(targetLanguages))
                        .put("sourceLanguages", JSONObject(sourceLanguages))
                        .put("availableEngines", enginesArr)
                        .put("liveEngine", s.defaultEngine().name)
                        .put("relayDelaySec", s.relayDelaySec)
                        .put("captionAlign", s.captionAlign)
                        .put("captionBottom", s.captionBottom)
                        .put("captionTop", s.captionTop)
                        .put("background", s.background)
                        .put("outline", s.outline)
                        .put("cacheHours", s.cacheHours)
                        .put("simplify", s.simplify)
                        .put("reverse", s.reverse)
                        .put("channelLayout", s.channelLayout)
                        .put("bufferTimeoutSec", s.bufferTimeoutSec)
                        .put("autoNextRoute", s.autoNextRoute)
                        .put("aspect", s.aspect)
                        .put("clock", s.clock)
                        .put("density", s.density)
                        .put("font", s.font)
                        .put("boot", s.boot)
                        .put("pip", s.pip)
                        .put("debug", s.debug)
                        .put("status", statusJson())
                    call.respondText(body.toString(), ContentType.Application.Json)
                }
                get("/status") {
                    call.respondText(statusJson().toString(), ContentType.Application.Json)
                }
                get("/logs") {
                    val body = JSONObject().put("logs", JSONArray(Journal.entries.value))
                    call.respondText(body.toString(), ContentType.Application.Json)
                }
                get("/channels") {
                    val group = call.request.queryParameters["group"].orEmpty()
                    val query = call.request.queryParameters["q"].orEmpty()
                    val offset = call.request.queryParameters["offset"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                    val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(10, 200) ?: 80
                    val page = RemoteBridge.channelsProvider?.invoke(group, query, offset, limit)
                        ?: RemoteChannelsPage(emptyList(), 0, 0, emptyList())
                    val groupsArr = JSONArray()
                    page.groups.forEach { g ->
                        groupsArr.put(JSONObject().put("id", g.id).put("name", g.name).put("count", g.count))
                    }
                    val itemsArr = JSONArray()
                    page.items.forEach { ch ->
                        itemsArr.put(
                            JSONObject()
                                .put("index", ch.index)
                                .put("key", ch.key)
                                .put("name", ch.name)
                                .put("group", ch.group)
                                .put("logo", ch.logo)
                                .put("routeCount", ch.routeCount)
                                .put("hasCatchup", ch.hasCatchup)
                                .put("isRadio", ch.isRadio)
                                .put("isFavorite", ch.isFavorite)
                                .put("isPlaying", ch.isPlaying)
                                .put("subtitleEnabled", ch.subtitleEnabled)
                                .put("currentProgramme", ch.currentProgramme)
                                .put("programmeStart", ch.programmeStart)
                                .put("programmeEnd", ch.programmeEnd)
                        )
                    }
                    val resp = JSONObject()
                        .put("groups", groupsArr)
                        .put("total", page.total)
                        .put("offset", page.offset)
                        .put("now", System.currentTimeMillis())
                        .put("items", itemsArr)
                    call.respondText(resp.toString(), ContentType.Application.Json)
                }
                get("/epg") {
                    val stationKey = call.request.queryParameters["key"].orEmpty()
                    val data = RemoteBridge.epgProvider?.invoke(stationKey)
                    if (data == null) {
                        call.respondText("未找到该频道的节目单", status = HttpStatusCode.NotFound)
                        return@get
                    }
                    val arr = JSONArray()
                    data.programmes.forEach { p ->
                        arr.put(
                            JSONObject()
                                .put("start", p.start)
                                .put("end", p.end)
                                .put("title", p.title)
                                .put("status", p.status)
                        )
                    }
                    val resp = JSONObject()
                        .put("stationKey", data.stationKey)
                        .put("stationName", data.stationName)
                        .put("stationIndex", data.stationIndex)
                        .put("hasCatchup", data.hasCatchup)
                        .put("now", data.now)
                        .put("programmes", arr)
                    call.respondText(resp.toString(), ContentType.Application.Json)
                }
                post("/tune") {
                    val length = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    if (length == null || length !in 1L..4096L) {
                        call.respondText("换台参数无效", status = HttpStatusCode.BadRequest)
                        return@post
                    }
                    try {
                        val payload = JSONObject(call.receiveText())
                        val msg = RemoteBridge.tuneHandler?.invoke(payload) ?: "电视播放器未就绪"
                        call.respondText(msg)
                    } catch (_: JSONException) {
                        call.respondText("参数格式错误", status = HttpStatusCode.BadRequest)
                    }
                }
                post("/routes/probe") {
                    val map = RemoteBridge.routeProbeHandler?.invoke() ?: emptyMap()
                    val arr = JSONArray()
                    map.entries.sortedBy { it.key }.forEach { (idx, ms) ->
                        arr.put(JSONObject().put("index", idx).put("latencyMs", ms))
                    }
                    call.respondText(JSONObject().put("results", arr).toString(), ContentType.Application.Json)
                }
                post("/control") {
                    val length = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    if (length == null || length !in 1L..2048L) {
                        call.respondText("无效指令", status = HttpStatusCode.BadRequest)
                        return@post
                    }
                    try {
                        val payload = JSONObject(call.receiveText())
                        val action = payload.optString("action")
                        val allowed = setOf(
                            "prev", "next", "previous_channel", "route_prev", "route",
                            "play_pause", "mute", "live", "refresh", "favorite", "subtitle",
                            "seek", "speed", "aspect", "sleep", "audio_track",
                            "source_lang", "channel_engine", "clear_cache", "clear_recent",
                            "reload_catalog", "panel",
                        )
                        if (action !in allowed) {
                            call.respondText("不支持的遥控指令", status = HttpStatusCode.BadRequest)
                            return@post
                        }
                        val msg = RemoteBridge.commandHandler?.invoke(action, payload) ?: "已发送指令"
                        call.respondText(msg)
                    } catch (_: JSONException) {
                        call.respondText("指令格式错误", status = HttpStatusCode.BadRequest)
                    }
                }
                post("/history/delete") {
                    val length = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    if (length == null || length !in 1L..4096L) {
                        call.respondText("参数无效", status = HttpStatusCode.BadRequest)
                        return@post
                    }
                    try {
                        val body = JSONObject(call.receiveText())
                        val kind = body.optString("kind")
                        val url = body.optString("url")
                        if (kind !in setOf("sources", "guides") || url.isBlank()) {
                            call.respondText("参数无效", status = HttpStatusCode.BadRequest)
                            return@post
                        }
                        activity.save { cfg ->
                            if (kind == "sources") cfg.copy(sources = cfg.sources - url)
                            else cfg.copy(guides = cfg.guides - url)
                        }
                        call.respondText("已移除历史记录")
                    } catch (_: JSONException) {
                        call.respondText("参数格式错误", status = HttpStatusCode.BadRequest)
                    }
                }
                get("/backup") {
                    val s = activity.settings.first()
                    val pretty = Json { prettyPrint = true }
                    call.response.header(
                        HttpHeaders.ContentDisposition,
                        "attachment; filename=\"tv-translation-backup.json\"",
                    )
                    call.respondText(pretty.encodeToString(JsonObject.serializer(), exportBackupJson(s)), ContentType.Application.Json)
                }
                post("/restore") {
                    val length = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    if (length == null || length !in 2L..65536L) {
                        call.respondText("备份文件大小无效", status = HttpStatusCode.BadRequest)
                        return@post
                    }
                    try {
                        val patch = json.parseToJsonElement(call.receiveText()).jsonObject
                        val importedFavs = (patch["favorites"] as? JsonArray)
                            ?.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
                            ?.toSet()
                        activity.save { old ->
                            val updated = applySettingsPatch(old, patch, preserveSecret = true)
                            if (importedFavs != null) updated.copy(favorites = importedFavs) else updated
                        }
                        Journal.record("已从网页端恢复配置备份")
                        call.respondText("配置已恢复并同步到电视")
                    } catch (e: IllegalArgumentException) {
                        call.respondText(e.message ?: "备份内容校验失败", status = HttpStatusCode.BadRequest)
                    } catch (_: Exception) {
                        call.respondText("备份文件 JSON 格式错误", status = HttpStatusCode.BadRequest)
                    }
                }
                post("/settings") {
                    val length = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    if (length == null || length !in 1L..32768L) {
                        call.respondText("配置大小无效", status = HttpStatusCode.BadRequest)
                        return@post
                    }
                    try {
                        val patch = json.parseToJsonElement(call.receiveText()).jsonObject
                        activity.save { applySettingsPatch(it, patch, preserveSecret = true) }
                        Journal.record("已接收网页端配置")
                        call.respondText("已同步到电视")
                    } catch (e: IllegalArgumentException) {
                        call.respondText(e.message ?: "请检查地址、代理、语言和 UA", status = HttpStatusCode.BadRequest)
                    } catch (_: Exception) {
                        call.respondText("配置格式错误", status = HttpStatusCode.BadRequest)
                    }
                }
                post("/translation/preview") { testTranslation(call, preview = true) }
                post("/translation/test") { testTranslation(call, preview = false) }
                post("/upload/apk") { uploads.withLock { upload(call) } }
            }
        }
    }
}
