package com.tvtranslation.data

import android.content.Context
import android.util.Xml
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.zip.GZIPInputStream

private fun extractScheme(url: String): String? =
    runCatching { URI(url).scheme?.lowercase() }.getOrNull()
        ?: url.substringBefore("://", "").takeIf { "://" in url }?.lowercase()

private fun extractHost(url: String): String =
    runCatching { URI(url).host.orEmpty() }.getOrDefault("")
        .ifBlank { url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore(':') }

data class Route(val url: String, val headers: Map<String, String> = emptyMap()) {
    val host: String = extractHost(url)
}

data class Station(
    val group: String, val name: String, val id: String, val alias: String,
    val logo: String, val routes: List<Route>
) {
    val key = "$group/$name"
}

data class Programme(val start: Long, val end: Long, val title: String)
typealias Guide = Map<String, List<Programme>>

private val attribute = Regex("""([\w-]+)="([^"]*)"""", RegexOption.IGNORE_CASE)

fun playlist(stream: InputStream, simplify: Boolean): List<Station> {
    val channels = linkedMapOf<String, Station>()
    val routes = mutableMapOf<String, MutableList<Route>>()
    var group = "其他"
    var pending = ""
    var tags = emptyMap<String, String>()
    val headers = mutableMapOf<String, String>()
    stream.bufferedReader().forEachLine { raw ->
        val line = raw.removePrefix("\uFEFF").trim()
        when {
            line.startsWith("#EXTINF:", true) -> {
                pending = line.substringAfterLast(',').trim()
                tags = attribute.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                headers.clear()
            }
            line.startsWith("#EXTVLCOPT:", true) -> {
                val header = when (line.substringAfter(':').substringBefore('=').lowercase()) {
                    "http-user-agent" -> "User-Agent"
                    "http-referrer", "http-referer" -> "Referer"
                    "http-origin" -> "Origin"
                    else -> return@forEachLine
                }
                val value = line.substringAfter('=', "").trim()
                if (value.isNotBlank() && value.all { it.code in 32..126 }) headers[header] = value
            }
            line.startsWith('#') || line.isBlank() -> return@forEachLine
            line.contains("#genre#") -> {
                val candidate = line.replace('，', ',').substringBefore(',').trim()
                if (candidate.isNotEmpty()) group = candidate
            }
            else -> {
                val tvBox = pending.isBlank()
                val entry = if (tvBox) line.replace('，', ',') else line
                val name = if (tvBox) entry.substringBefore(',').trim() else pending
                val urls = if (tvBox) entry.substringAfter(',', "").split('#') else listOf(entry)
                val category = tags["group-title"]?.takeIf(String::isNotBlank) ?: group
                val key = "$category/$name"
                if (name.isNotBlank() && (!simplify || name.startsWith("CCTV", true) || name.endsWith("卫视"))) {
                    for (url in urls.map(String::trim)) {
                        if (extractScheme(url) !in listOf("http", "https", "rtsp")) continue
                        val list = routes.getOrPut(key) { mutableListOf() }
                        val route = Route(url, headers.toMap())
                        if (route.host.isBlank() || route in list) continue
                        list.add(route)
                        channels.getOrPut(key) {
                            Station(category, name, tags["tvg-id"].orEmpty(), tags["tvg-name"] ?: name,
                                tags["tvg-logo"].orEmpty(), list)
                        }
                    }
                }
                pending = ""
                tags = emptyMap()
                headers.clear()
            }
        }
    }
    if (channels.isEmpty()) throw IOException("未解析到可播放频道")
    return channels.values.toList()
}

private val xmlTime = DateTimeFormatter.ofPattern("yyyyMMddHHmmssxx")
private fun timestamp(value: String?): Long? {
    val input = value?.replace(" ", "") ?: return null
    val raw = if (input.length == 14) input + "+0000" else input
    return try {
        OffsetDateTime.parse(raw, xmlTime).toInstant().toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }
}

fun guide(input: InputStream, stations: List<Station>): Guide {
    val aliases = stations.flatMap { listOf(it.id, it.name, it.alias) }.filter(String::isNotBlank).toSet()
    val names = mutableMapOf<String, String>()
    val result = mutableMapOf<String, MutableList<Programme>>()
    val now = System.currentTimeMillis()
    val reader = Xml.newPullParser()
    var channel = ""
    var current = ""
    var start: Long? = null
    var end: Long? = null
    try {
        reader.setInput(input, null)
        while (reader.next() != XmlPullParser.END_DOCUMENT) {
            if (reader.eventType != XmlPullParser.START_TAG) continue
            when (reader.name) {
                "channel" -> channel = reader.getAttributeValue(null, "id").orEmpty()
                "display-name" -> {
                    val name = reader.nextText().trim()
                    if (name in aliases) names[channel] = name
                }
                "programme" -> {
                    val id = reader.getAttributeValue(null, "channel").orEmpty()
                    current = if (id in aliases) id else names[id].orEmpty()
                    if (current.isNotEmpty()) {
                        start = timestamp(reader.getAttributeValue(null, "start"))
                        end = timestamp(reader.getAttributeValue(null, "stop"))
                    }
                }
                "title" -> {
                    if (current.isEmpty()) continue
                    val from = start ?: continue
                    val to = end ?: continue
                    if (from < to && to > now - 86400000L && from < now + 7 * 86400000L) {
                        result.getOrPut(current) { mutableListOf() }.add(Programme(from, to, reader.nextText()))
                    }
                    current = ""
                }
            }
        }
    } catch (e: XmlPullParserException) {
        throw IOException("节目单格式错误", e)
    }
    result.values.forEach { it.sortBy(Programme::start) }
    return stations.associate { it.key to (result[it.id] ?: result[it.alias] ?: result[it.name]).orEmpty() }
}

// Write to a temporary file and only publish a complete, parsable download.
fun <T> Context.catalog(url: String, settings: Settings, kind: String, parse: (InputStream) -> T): T {
    val cacheKey = listOf(url, settings.ua, settings.network.globalProxy, settings.network.githubProxy)
        .joinToString("\n")
    val hash = MessageDigest.getInstance("SHA-256").digest(cacheKey.toByteArray())
        .joinToString("") { "%02x".format(it) }
    val folder = File(cacheDir, kind).apply { mkdirs() }
    val file = File(folder, hash)
    fun read(source: File): T = source.inputStream().buffered().use {
        it.mark(2)
        val gz = it.read() == 31 && it.read() == 139
        it.reset()
        if (gz) GZIPInputStream(it).use(parse) else parse(it)
    }
    if (file.isFile && settings.cacheHours > 0 &&
        System.currentTimeMillis() - file.lastModified() in 0L until settings.cacheHours * 3600000L) {
        runCatching { return read(file) }.onFailure { file.delete() }
    }
    val tmp = File.createTempFile("new", ".part", folder)
    try {
        val original = url.toHttpUrlOrNull() ?: throw IOException("地址格式无效")
        val fileUrl = if (original.host == "github.com" && original.pathSegments.size >= 5 &&
            original.pathSegments[2] in listOf("blob", "raw")) {
            original.newBuilder().host("raw.githubusercontent.com").removePathSegment(2).build()
        } else original
        val request = Request.Builder().url(fileUrl).header("User-Agent", settings.ua).build()
        settings.network.content.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("空响应")
            tmp.outputStream().use { body.byteStream().copyTo(it) }
        }
        val value = read(tmp)
        if (!tmp.renameTo(file)) throw IOException("缓存写入失败")
        folder.listFiles()?.filter { it != file && it.name.matches(Regex("[0-9a-f]{64}")) }?.forEach { it.delete() }
        return value
    } finally {
        tmp.delete()
    }
}
