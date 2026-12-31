package com.tvtranslation.webserver

import android.app.Activity
import android.content.ActivityNotFoundException
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import com.tvtranslation.system.Journal
import com.tvtranslation.system.install
import org.json.JSONArray
import com.tvtranslation.data.*
import com.tvtranslation.translation.backendUrl
import com.tvtranslation.translation.translationModels
import com.tvtranslation.translation.previewEnglish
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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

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

    private fun JSONObject.update(old: Settings): Settings {
        val playlist = optString("playlist", old.playlist).trim()
        val epg = optString("epg", old.epg).trim()
        val ua = optString("ua", old.ua).trim()
        val ws = optString("ws", old.ws).trim()
        val target = optString("target", old.target)
        val model = optString("translationModel", old.translationModel)
        require(model in translationModels)
        val api = optString("releaseApi", old.releaseApi).trim()
        val proxy = optString("proxy", old.proxy).trim()
        val network = NetworkSettings(
            globalProxy = optString("globalProxy", old.network.globalProxy).trim(),
            githubProxy = optString("githubProxy", old.network.githubProxy).trim(),
        )
        require(api.isEmpty() || api.toHttpUrlOrNull()?.let {
            it.isHttps && it.host in setOf("api.github.com", "gitee.com") && it.encodedPath.endsWith("/releases/latest")
        } == true)
        require(proxy.isEmpty() || proxy.toHttpUrlOrNull()?.isHttps == true && proxy.endsWith('/'))
        require(listOf(playlist, epg).all { it.isEmpty() || it.toHttpUrlOrNull() != null })
        require(ua.isNotEmpty() && ua.all { it.code in 32..126 })
        require(ws.isEmpty() || backendUrl(ws) != null)
        require(target in listOf("zh-CN", "zh-TW", "en", "ja", "ko"))
        return old.copy(playlist = playlist, epg = epg, ua = ua, ws = ws, target = target,
            translationModel = model,
            releaseApi = api, proxy = proxy, network = network,
            token = optString("token").ifEmpty { if (ws == old.ws) old.token else "" },
            mode = optInt("mode", old.mode).coerceIn(0, 3),
            size = optInt("size", old.size).coerceIn(14, 44),
            captionAlign = optInt("captionAlign", old.captionAlign).coerceIn(0, 1),
            captionBottom = optInt("captionBottom", old.captionBottom).coerceIn(5, 45),
            captionTop = optInt("captionTop", old.captionTop).coerceIn(5, 45),
            background = optInt("background", old.background).coerceIn(0, 100),
            outline = optInt("outline", old.outline).coerceIn(0, 5),
            cacheHours = optInt("cacheHours", old.cacheHours).coerceIn(0, 168))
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
                    val body = JSONObject().put("playlist", s.playlist).put("epg", s.epg)
                        .put("globalProxy", s.network.globalProxy).put("githubProxy", s.network.githubProxy)
                        .put("releaseApi", s.releaseApi).put("proxy", s.proxy).put("logs", JSONArray(Journal.entries.value))
                        .put("ua", s.ua).put("ws", s.ws).put("hasToken", s.token.isNotEmpty())
                        .put("target", s.target).put("mode", s.mode).put("size", s.size)
                        .put("translationModel", s.translationModel)
                        .put("captionAlign", s.captionAlign)
                        .put("captionBottom", s.captionBottom).put("captionTop", s.captionTop)
                        .put("background", s.background).put("outline", s.outline).put("cacheHours", s.cacheHours)
                    call.respondText(body.toString(), ContentType.Application.Json)
                }
                post("/settings") {
                    val length = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    if (length == null || length !in 1L..16384L) {
                        call.respondText("配置大小无效", status = HttpStatusCode.BadRequest)
                        return@post
                    }
                    try {
                        val patch = JSONObject(call.receiveText())
                        activity.save { patch.update(it) }
                        Journal.record("已接收手机配置")
                        call.respondText("已同步到电视")
                    } catch (_: JSONException) {
                        call.respondText("配置格式错误", status = HttpStatusCode.BadRequest)
                    } catch (e: IllegalArgumentException) {
                        val message = e.message?.takeIf { it.startsWith("总代理") || it.startsWith("GitHub 加速") }
                        call.respondText(message ?: "请检查地址、代理、语言和 UA", status = HttpStatusCode.BadRequest)
                    }
                }
                post("/translation/preview") {
                    // Never send the stored token to an unsaved address from the browser.
                    try {
                        call.respondText(previewEnglish(activity.settings.first()))
                    } catch (e: IOException) {
                        call.respondText(e.message ?: "试译失败", status = HttpStatusCode.BadGateway)
                    }
                }
                post("/translation/test") {
                    val settings = activity.settings.first()
                    val bodyText = call.receiveText()
                    val override = runCatching { if (bodyText.isBlank()) null else JSONObject(bodyText) }.getOrNull()
                    val ws = override?.optString("ws")?.trim()?.takeIf { it.isNotEmpty() } ?: settings.ws
                    val globalProxy = override?.optString("globalProxy")?.trim()
                    val network = try {
                        if (globalProxy != null) NetworkSettings(globalProxy = globalProxy, githubProxy = settings.network.githubProxy)
                        else settings.network
                    } catch (e: IllegalArgumentException) {
                        call.respondText(e.message ?: "代理地址格式错误", status = HttpStatusCode.BadRequest)
                        return@post
                    }
                    val url = backendUrl(ws)
                    if (url == null) {
                        call.respondText("请先填写有效的 ws:// 或 wss:// 服务地址", status = HttpStatusCode.BadRequest)
                        return@post
                    }
                    val request = Request.Builder().url(url.newBuilder().encodedPath("/healthz").query(null).build()).build()
                    val start = SystemClock.elapsedRealtime()
                    try {
                        val result = withContext(Dispatchers.IO) {
                            network.transport.newCall(request).execute().use {
                                if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
                                JSONObject(it.body!!.string()).put("latency_ms", SystemClock.elapsedRealtime() - start)
                            }
                        }
                        call.respondText(result.toString(), ContentType.Application.Json)
                    } catch (e: IOException) {
                        call.respondText("无法连接服务：${e.message ?: "网络异常"}", status = HttpStatusCode.BadGateway)
                    } catch (_: JSONException) {
                        call.respondText("服务响应无效", status = HttpStatusCode.BadGateway)
                    }
                }
                post("/upload/apk") { uploads.withLock { upload(call) } }
            }
        }
    }
}
