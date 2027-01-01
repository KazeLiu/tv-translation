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
import java.net.URLDecoder
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.zip.GZIPInputStream

private fun extractScheme(url: String): String? =
    runCatching { URI(url).scheme?.lowercase() }.getOrNull()
        ?: url.substringBefore("://", "").takeIf { "://" in url }?.lowercase()

private fun extractHost(url: String): String =
    runCatching { URI(url).host.orEmpty() }.getOrDefault("")
        .ifBlank { url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore(':') }

private fun extractProtocolTag(url: String): String {
    val lower = url.lowercase()
    return when {
        lower.startsWith("rtsp://") -> "RTSP"
        ".m3u8" in lower || ".m3u" in lower -> "HLS"
        ".flv" in lower -> "FLV"
        ".mpd" in lower -> "DASH"
        ".ts" in lower -> "TS"
        else -> "LIVE"
    }
}

private fun extractRouteDisplay(url: String, host: String): String {
    val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        .trim('/')
    val cleanPath = if (path.isNotBlank()) {
        runCatching { URLDecoder.decode(path, "UTF-8") }.getOrDefault(path)
    } else ""
    val segments = cleanPath.split('/').filter { it.isNotBlank() }
    val tail = when {
        segments.size >= 2 -> segments.takeLast(2).joinToString("/")
        segments.size == 1 -> segments.first()
        else -> ""
    }.removeSuffix(".m3u8").removeSuffix(".flv").removeSuffix(".ts")
    return when {
        tail.isNotBlank() && host.isNotBlank() -> "$tail · $host"
        tail.isNotBlank() -> tail
        host.isNotBlank() -> host
        else -> url.take(40)
    }
}

data class CatchupSpec(
    val mode: String = "",
    val source: String = "",
    val days: Int = 7,
) {
    val enabled: Boolean
        get() {
            val m = mode.lowercase()
            if (m.isBlank() || m == "none" || m == "false" || m == "0") return false
            return when (m) {
                "append", "default", "fs" -> source.isNotBlank()
                "shift", "flussonic", "flussonic-hls", "flussonic-ts" -> true
                else -> source.isNotBlank()
            }
        }
}

data class Route(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val catchup: CatchupSpec = CatchupSpec(),
) {
    val host: String = extractHost(url)
    val protocolTag: String = extractProtocolTag(url)
    val displayLabel: String = extractRouteDisplay(url, host)
    val supportsCatchup: Boolean get() = catchup.enabled
}

data class Station(
    val group: String,
    val name: String,
    val id: String,
    val alias: String,
    val logo: String,
    val routes: List<Route>,
    val isRadio: Boolean = false,
) {
    val key = "$group/$name"
    val hasCatchup: Boolean get() = routes.any { it.supportsCatchup }
}

data class PlaylistResult(
    val stations: List<Station>,
    val epgUrl: String = "",
)

data class Programme(val start: Long, val end: Long, val title: String)
typealias Guide = Map<String, List<Programme>>

private val attribute = Regex("""([\w-]+)="([^"]*)"""", RegexOption.IGNORE_CASE)
private val catchupPlaceholder = Regex("""\$\{([^}]+)\}""")

fun buildCatchupUrl(
    route: Route,
    startMs: Long,
    endMs: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): String? {
    val spec = route.catchup
    if (!spec.enabled || startMs >= endMs) return null
    val startInstant = Instant.ofEpochMilli(startMs)
    val endInstant = Instant.ofEpochMilli(endMs)
    val startSec = startMs / 1000L
    val endSec = endMs / 1000L
    val durationSec = ((endMs - startMs) / 1000L).coerceAtLeast(1L)

    fun formatToken(rawToken: String): String {
        val token = rawToken.trim()
        val lower = token.lowercase()
        return when (lower) {
            "start", "utc", "(b)timestamp" -> startSec.toString()
            "end", "utcend", "(e)timestamp" -> endSec.toString()
            "duration", "dur" -> durationSec.toString()
            "lutc", "now" -> (System.currentTimeMillis() / 1000L).toString()
            "offset" -> ((System.currentTimeMillis() - startMs) / 1000L).coerceAtLeast(0L).toString()
            else -> {
                val (targetInstant, patternPart) = when {
                    token.startsWith("(b)", ignoreCase = true) -> startInstant to token.drop(3)
                    token.startsWith("(e)", ignoreCase = true) -> endInstant to token.drop(3)
                    else -> startInstant to token
                }
                val isUtc = patternPart.endsWith("|utc", ignoreCase = true) ||
                    patternPart.startsWith("utc:", ignoreCase = true)
                val pattern = patternPart
                    .removeSuffix("|utc").removeSuffix("|UTC")
                    .removePrefix("utc:").removePrefix("UTC:")
                val targetZone = if (isUtc) ZoneOffset.UTC else zone
                when (pattern.lowercase()) {
                    "timestamp", "s" -> targetInstant.epochSecond.toString()
                    "ms" -> targetInstant.toEpochMilli().toString()
                    else -> runCatching {
                        DateTimeFormatter.ofPattern(pattern).withZone(targetZone).format(targetInstant)
                    }.getOrDefault(startSec.toString())
                }
            }
        }
    }

    val renderedSource = catchupPlaceholder.replace(spec.source) { m -> formatToken(m.groupValues[1]) }
    return when (spec.mode.lowercase()) {
        "default", "fs" -> renderedSource.takeIf { extractScheme(it) in listOf("http", "https", "rtsp") }
        "append" -> {
            if (renderedSource.startsWith("http://", true) || renderedSource.startsWith("https://", true)) {
                renderedSource
            } else if (renderedSource.startsWith("?") && '?' in route.url) {
                route.url + "&" + renderedSource.removePrefix("?")
            } else {
                route.url + renderedSource
            }
        }
        "shift" -> {
            if (renderedSource.isNotBlank()) {
                if (renderedSource.startsWith("?") && '?' in route.url) {
                    route.url + "&" + renderedSource.removePrefix("?")
                } else route.url + renderedSource
            } else {
                val sep = if ('?' in route.url) "&" else "?"
                "${route.url}${sep}utc=$startSec&lutc=${System.currentTimeMillis() / 1000L}"
            }
        }
        "flussonic", "flussonic-hls", "flussonic-ts" -> {
            if (renderedSource.isNotBlank()) {
                if (extractScheme(renderedSource) in listOf("http", "https", "rtsp")) renderedSource
                else route.url + renderedSource
            } else {
                val base = route.url.substringBefore('?')
                val query = route.url.substringAfter('?', "")
                val replaced = when {
                    base.endsWith("/index.m3u8", true) -> base.removeSuffix("/index.m3u8") + "/index-$startSec-$durationSec.m3u8"
                    base.endsWith("/mpegts", true) -> base.removeSuffix("/mpegts") + "/timeshift_abs-$startSec.ts"
                    else -> base.substringBeforeLast('/') + "/archive-$startSec-$durationSec.m3u8"
                }
                if (query.isNotEmpty()) "$replaced?$query" else replaced
            }
        }
        else -> {
            if (renderedSource.isBlank()) null
            else if (extractScheme(renderedSource) in listOf("http", "https", "rtsp")) renderedSource
            else if (renderedSource.startsWith("?") && '?' in route.url) {
                route.url + "&" + renderedSource.removePrefix("?")
            } else route.url + renderedSource
        }
    }
}

private fun parseHeaderEpgUrl(tags: Map<String, String>): String {
    val raw = tags["x-tvg-url"] ?: tags["url-tvg"] ?: tags["tvg-url"] ?: return ""
    return raw.split(',', ' ')
        .map { it.trim() }
        .firstOrNull { it.startsWith("http://", true) || it.startsWith("https://", true) }
        .orEmpty()
}

fun parsePlaylist(stream: InputStream, simplify: Boolean): PlaylistResult {
    val channels = linkedMapOf<String, Station>()
    val routes = mutableMapOf<String, MutableList<Route>>()
    var group = "其他"
    var pending = ""
    var tags = emptyMap<String, String>()
    val headers = mutableMapOf<String, String>()
    var discoveredEpg = ""
    var defaultCatchup = CatchupSpec()

    stream.bufferedReader().forEachLine { raw ->
        val line = raw.removePrefix("\uFEFF").trim()
        when {
            line.startsWith("#EXTM3U", true) -> {
                val headerTags = attribute.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                if (discoveredEpg.isEmpty()) discoveredEpg = parseHeaderEpgUrl(headerTags)
                val cMode = headerTags["catchup"].orEmpty().trim()
                val cSource = headerTags["catchup-source"].orEmpty().trim()
                val cDays = headerTags["catchup-days"]?.toIntOrNull()?.coerceIn(1, 30) ?: 7
                if (cMode.isNotEmpty() || cSource.isNotEmpty()) {
                    defaultCatchup = CatchupSpec(cMode, cSource, cDays)
                }
            }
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
                val isRadio = tags["radio"].equals("true", true) ||
                    category.contains("广播") || category.contains("电台")
                val entryCatchupMode = tags["catchup"]?.trim()
                val routeCatchup = when {
                    entryCatchupMode == null -> defaultCatchup
                    entryCatchupMode.equals("none", true) || entryCatchupMode == "0" -> CatchupSpec()
                    else -> CatchupSpec(
                        mode = entryCatchupMode.ifEmpty { defaultCatchup.mode },
                        source = tags["catchup-source"]?.trim().orEmpty().ifEmpty { defaultCatchup.source },
                        days = tags["catchup-days"]?.toIntOrNull()?.coerceIn(1, 30) ?: defaultCatchup.days,
                    )
                }
                if (name.isNotBlank() && (!simplify || name.startsWith("CCTV", true) || name.endsWith("卫视"))) {
                    for (url in urls.map(String::trim)) {
                        if (extractScheme(url) !in listOf("http", "https", "rtsp")) continue
                        val list = routes.getOrPut(key) { mutableListOf() }
                        val route = Route(url, headers.toMap(), routeCatchup)
                        if (route.host.isBlank() || list.any { it.url == route.url && it.headers == route.headers }) continue
                        list.add(route)
                        channels.getOrPut(key) {
                            Station(
                                group = category,
                                name = name,
                                id = tags["tvg-id"].orEmpty(),
                                alias = tags["tvg-name"] ?: name,
                                logo = tags["tvg-logo"].orEmpty(),
                                routes = list,
                                isRadio = isRadio,
                            )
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
    return PlaylistResult(channels.values.toList(), discoveredEpg)
}

fun playlist(stream: InputStream, simplify: Boolean): List<Station> =
    parsePlaylist(stream, simplify).stations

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

private val normNoise = Regex("""[\s\-_·•()（）\[\]【】]+""")
internal fun normalizeChannelName(raw: String): String =
    raw.trim()
        .lowercase()
        .replace(normNoise, "")
        .removeSuffix("超高清")
        .removeSuffix("高清")
        .removeSuffix("超清")
        .removeSuffix("hd")
        .removeSuffix("4k")

fun List<Programme>.currentIndexAt(now: Long): Int {
    if (isEmpty()) return -1
    var lo = 0
    var hi = size - 1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val item = this[mid]
        when {
            now < item.start -> hi = mid - 1
            now >= item.end -> lo = mid + 1
            else -> return mid
        }
    }
    return -1
}

fun Guide.currentProgramme(stationKey: String, now: Long): Programme? {
    val list = this[stationKey] ?: return null
    val idx = list.currentIndexAt(now)
    return if (idx >= 0) list[idx] else null
}

fun guide(input: InputStream, stations: List<Station>): Guide {
    val exactAliases = HashSet<String>(stations.size * 2)
    val normAliases = HashMap<String, MutableList<String>>(stations.size)
    for (st in stations) {
        for (candidate in listOf(st.id, st.name, st.alias)) {
            if (candidate.isBlank()) continue
            exactAliases.add(candidate)
            val norm = normalizeChannelName(candidate)
            if (norm.length >= 2) {
                normAliases.getOrPut(norm) { mutableListOf() }.add(candidate)
            }
        }
    }
    val channelMap = HashMap<String, String>()
    val result = HashMap<String, MutableList<Programme>>()
    val now = System.currentTimeMillis()
    val minKeep = now - 8L * 86400000L
    val maxKeep = now + 7L * 86400000L
    val reader = Xml.newPullParser()
    var channel = ""
    var current = ""
    var start: Long? = null
    var end: Long? = null

    fun matchAlias(raw: String): String {
        if (raw.isEmpty()) return ""
        if (raw in exactAliases) return raw
        val norm = normalizeChannelName(raw)
        return normAliases[norm]?.firstOrNull().orEmpty()
    }

    try {
        reader.setInput(input, null)
        while (reader.next() != XmlPullParser.END_DOCUMENT) {
            if (reader.eventType != XmlPullParser.START_TAG) continue
            when (reader.name) {
                "channel" -> {
                    channel = reader.getAttributeValue(null, "id").orEmpty()
                    val matched = matchAlias(channel)
                    if (matched.isNotEmpty()) channelMap[channel] = matched
                }
                "display-name" -> {
                    if (channel.isNotEmpty() && channel !in channelMap) {
                        val name = reader.nextText().trim()
                        val matched = matchAlias(name)
                        if (matched.isNotEmpty()) channelMap[channel] = matched
                    }
                }
                "programme" -> {
                    val id = reader.getAttributeValue(null, "channel").orEmpty()
                    current = channelMap[id] ?: matchAlias(id).also { if (it.isNotEmpty()) channelMap[id] = it }
                    if (current.isNotEmpty()) {
                        start = timestamp(reader.getAttributeValue(null, "start"))
                        end = timestamp(reader.getAttributeValue(null, "stop"))
                    }
                }
                "title" -> {
                    if (current.isEmpty()) continue
                    val from = start ?: continue
                    val to = end ?: continue
                    if (from < to && to > minKeep && from < maxKeep) {
                        result.getOrPut(current) { mutableListOf() }.add(Programme(from, to, reader.nextText().trim()))
                    }
                    current = ""
                }
            }
        }
    } catch (e: XmlPullParserException) {
        throw IOException("节目单格式错误", e)
    }
    result.values.forEach { it.sortBy(Programme::start) }
    return stations.associate { st ->
        val exact = result[st.id] ?: result[st.alias] ?: result[st.name]
        val matched = exact ?: listOf(st.id, st.alias, st.name)
            .filter(String::isNotBlank)
            .firstNotNullOfOrNull { cand ->
                normAliases[normalizeChannelName(cand)]?.firstNotNullOfOrNull { result[it] }
            }
        st.key to matched.orEmpty()
    }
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
