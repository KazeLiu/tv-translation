package com.tvtranslation.ui

import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import com.tvtranslation.data.*
import com.tvtranslation.player.LiveVideo
import com.tvtranslation.player.PcmTap
import com.tvtranslation.player.PlaybackController
import com.tvtranslation.player.probeRouteLatency
import com.tvtranslation.system.Journal
import com.tvtranslation.translation.*
import com.tvtranslation.webserver.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import kotlin.math.abs

enum class Panel { None, Channels, Quick, Settings }

data class CatchupSession(
    val station: Station,
    val programme: Programme,
    val routeIndex: Int,
    val url: String,
)

@UnstableApi
class Tv(val context: Context, private val scope: CoroutineScope) {
    var panel by mutableStateOf(Panel.None)
    var settingsCategory by mutableIntStateOf(0)
    var channelsInitialColumn by mutableIntStateOf(1)
    var stations by mutableStateOf(emptyList<Station>())
    var discoveredEpgUrl by mutableStateOf("")
    var guide by mutableStateOf<Guide>(emptyMap())
    var index by mutableIntStateOf(0)
    var line by mutableIntStateOf(0)
    var zapIndex by mutableStateOf<Int?>(null)
    var previousStationKey by mutableStateOf("")
    var catchup by mutableStateOf<CatchupSession?>(null)
    var replayHudVisible by mutableStateOf(false)
    var replayHudTick by mutableIntStateOf(0)
    var attempt by mutableIntStateOf(0)
    var refresh by mutableIntStateOf(0)
    var checkUpdate by mutableIntStateOf(0)
    var loadingCatalog by mutableStateOf(false)
    var loadingGuide by mutableStateOf(false)
    var catalogError by mutableStateOf("")
    var buffering by mutableStateOf(false)
    var bufferingSince by mutableLongStateOf(0L)
    var relayStartsAt by mutableLongStateOf(0L)
    var playbackError by mutableStateOf("")
    var autoFailCount by mutableIntStateOf(0)
    var banner by mutableStateOf(false)
    var bannerTick by mutableIntStateOf(0)
    var digits by mutableStateOf("")
    var quality by mutableStateOf("")
    var now by mutableLongStateOf(System.currentTimeMillis())
    var toastMessage by mutableStateOf("")
    var toastTick by mutableIntStateOf(0)
    var showSearch by mutableStateOf(false)
    var showRoutePicker by mutableStateOf(false)
    var showAudioTrackPicker by mutableStateOf(false)
    var activeInput by mutableStateOf<InputDialogRequest?>(null)
    var subtitlePreviewTick by mutableIntStateOf(0)
    var subtitleSnapshot by mutableStateOf<Subtitle?>(null)
    var sleepEndAt by mutableLongStateOf(0L)
    var sleepWarned by mutableStateOf(false)

    val controller = PlaybackController()

    val station get() = stations.getOrNull(index)
    val route get() = station?.routes?.getOrNull(line)
    val displayIndex get() = zapIndex ?: index
    val displayStation get() = stations.getOrNull(displayIndex)

    fun edit(change: (Settings) -> Settings) {
        scope.launch { context.save(change) }
    }

    fun toast(message: String) {
        toastMessage = message
        toastTick++
    }

    fun showBanner() {
        banner = true
        bannerTick++
    }

    fun showReplayHud() {
        replayHudVisible = true
        replayHudTick++
    }

    fun openSettings(category: Int = 0) {
        settingsCategory = category
        panel = Panel.Settings
    }

    fun openChannels(focusEpg: Boolean = false) {
        channelsInitialColumn = if (focusEpg) 2 else 1
        panel = Panel.Channels
    }

    fun toggleFavorite(target: Station, s: Settings) {
        val existed = target.key in s.favorites
        edit {
            it.copy(favorites = if (existed) it.favorites - target.key else it.favorites + target.key)
        }
        toast(if (existed) "已取消收藏 · ${target.name}" else "已收藏 · ${target.name}")
    }

    fun select(
        position: Int,
        s: Settings,
        manual: Int? = null,
        resetFailures: Boolean = true,
        recordPrevious: Boolean = true,
    ) {
        if (stations.isEmpty()) return
        val nextIndex = (position + stations.size) % stations.size
        val selected = stations[nextIndex]
        val prevKey = station?.key
        if (recordPrevious && prevKey != null && prevKey != selected.key) {
            previousStationKey = prevKey
        }
        val size = selected.routes.size
        val nextLine = if (manual != null) {
            (manual + size) % size
        } else {
            val savedUrl = s.preferredRoutes[selected.key]
            val bySaved = if (savedUrl != null) selected.routes.indexOfFirst { it.url == savedUrl } else -1
            if (bySaved >= 0) bySaved
            else selected.routes.indexOfFirst { it.host in s.hosts }.coerceAtLeast(0)
        }
        zapIndex = null
        catchup = null
        replayHudVisible = false
        index = nextIndex
        line = nextLine
        if (resetFailures) autoFailCount = 0
        attempt++
        quality = ""
        playbackError = ""
        buffering = true
        bufferingSince = System.currentTimeMillis()
        digits = ""
        showBanner()
        if (manual != null) {
            val chosenUrl = selected.routes.getOrNull(nextLine)?.url
            if (!chosenUrl.isNullOrEmpty()) {
                edit {
                    val updated = (it.preferredRoutes + (selected.key to chosenUrl)).entries.toList().takeLast(200)
                        .associate { e -> e.key to e.value }
                    it.copy(last = selected.key, preferredRoutes = updated)
                }
                return
            }
        }
        if (s.last != selected.key) {
            edit { it.copy(last = selected.key) }
        }
    }

    fun switchToPrevious(s: Settings): Boolean {
        val prevKey = previousStationKey
        if (prevKey.isEmpty()) return false
        val idx = stations.indexOfFirst { it.key == prevKey }
        if (idx < 0 || idx == index) return false
        select(idx, s)
        return true
    }

    fun startCatchup(targetStation: Station, stationIndex: Int, programme: Programme, s: Settings): Boolean {
        val preferredRouteIdx = if (targetStation.key == station?.key) line else 0
        val candidateOrder = buildList {
            if (preferredRouteIdx in targetStation.routes.indices) add(preferredRouteIdx)
            targetStation.routes.indices.forEach { if (it != preferredRouteIdx) add(it) }
        }
        var chosenIdx = -1
        var replayUrl: String? = null
        for (rIdx in candidateOrder) {
            val built = buildCatchupUrl(targetStation.routes[rIdx], programme.start, programme.end)
            if (built != null) {
                chosenIdx = rIdx
                replayUrl = built
                break
            }
        }
        if (chosenIdx < 0 || replayUrl == null) {
            toast("该频道暂无可用的回看线路")
            return false
        }
        val prevKey = station?.key
        if (prevKey != null && prevKey != targetStation.key) {
            previousStationKey = prevKey
        }
        zapIndex = null
        index = stationIndex
        line = chosenIdx
        catchup = CatchupSession(targetStation, programme, chosenIdx, replayUrl)
        autoFailCount = 0
        quality = ""
        playbackError = ""
        buffering = true
        bufferingSince = System.currentTimeMillis()
        attempt++
        showReplayHud()
        Journal.record("开始回看：${targetStation.name} · ${programme.title}")
        toast("开始回看 · ${programme.title}")
        if (s.last != targetStation.key) {
            edit { it.copy(last = targetStation.key) }
        }
        return true
    }

    fun exitCatchup() {
        val cur = catchup ?: return
        catchup = null
        replayHudVisible = false
        autoFailCount = 0
        playbackError = ""
        buffering = true
        bufferingSince = System.currentTimeMillis()
        attempt++
        showBanner()
        toast("已返回直播 · ${cur.station.name}")
    }

    fun stepCatchupProgramme(delta: Int, s: Settings): Boolean {
        val session = catchup ?: return false
        val entries = guide[session.station.key].orEmpty()
        val curIdx = entries.indexOf(session.programme)
        if (curIdx < 0) return false
        val next = entries.getOrNull(curIdx + delta) ?: return false
        return when {
            next.end <= now -> startCatchup(session.station, index, next, s)
            now in next.start until next.end -> {
                exitCatchup()
                true
            }
            else -> false
        }
    }

    fun setSleepTimerMinutes(minutes: Int) {
        if (minutes <= 0) {
            sleepEndAt = 0L
            sleepWarned = false
            toast("已关闭定时关闭")
        } else {
            sleepEndAt = System.currentTimeMillis() + minutes * 60_000L
            sleepWarned = false
            toast("已设定 ${minutes} 分钟后自动退出")
        }
    }

    fun sleepRemainingMinutes(): Int {
        if (sleepEndAt <= 0L) return 0
        val left = sleepEndAt - now
        return if (left <= 0L) 0 else ((left + 59_999L) / 60_000L).toInt()
    }

    fun retryPlayback() {
        autoFailCount = 0
        playbackError = ""
        buffering = true
        bufferingSince = System.currentTimeMillis()
        attempt++
    }

    fun clear() {
        edit { it.copy(hosts = emptySet(), preferredRoutes = emptyMap()) }
        scope.launch {
            withContext(Dispatchers.IO) {
                for (dir in listOf("playlist", "epg")) {
                    File(context.cacheDir, dir).listFiles()
                        ?.filter { it.name.matches(Regex("[0-9a-f]{64}")) }
                        ?.forEach { it.delete() }
                }
            }
            refresh++
            toast("已清除缓存与线路记忆，正在重新加载")
        }
    }
}

private fun List<String>.history(url: String, success: Boolean) =
    if (success) (listOf(url) + this).distinct().take(12) else this - url

@UnstableApi
@Composable
private fun LoadCatalog(tv: Tv, s: Settings) {
    val current by rememberUpdatedState(s)
    LaunchedEffect(s.playlist, s.ua, s.network, s.simplify, tv.refresh) {
        tv.catalogError = ""
        if (s.playlist.isBlank()) {
            tv.stations = emptyList()
            tv.discoveredEpgUrl = ""
            tv.loadingCatalog = false
            return@LaunchedEffect
        }
        val previousKey = tv.station?.key
        tv.loadingCatalog = true
        try {
            val parsed = withContext(Dispatchers.IO) {
                tv.context.catalog(s.playlist, s, "playlist") { parsePlaylist(it, s.simplify) }
            }
            tv.stations = parsed.stations
            tv.discoveredEpgUrl = parsed.epgUrl
            tv.loadingCatalog = false
            val epgNote = if (parsed.epgUrl.isNotEmpty()) "（自动发现节目单）" else ""
            Journal.record("直播源载入完成，共 ${parsed.stations.size} 个频道$epgNote")
            val targetKey = previousKey ?: current.last
            val targetIdx = parsed.stations.indexOfFirst { it.key == targetKey }.coerceAtLeast(0)
            tv.select(targetIdx, current, recordPrevious = false)
            tv.edit { it.copy(sources = it.sources.history(s.playlist, true)) }
        } catch (e: IOException) {
            tv.loadingCatalog = false
            tv.stations = emptyList()
            tv.discoveredEpgUrl = ""
            val detail = e.message?.takeIf(String::isNotBlank)?.let { "（$it）" }.orEmpty()
            tv.catalogError = "直播源加载失败$detail，请检查地址、网络代理或精简设置"
            Journal.record(tv.catalogError)
            tv.edit { it.copy(sources = it.sources.history(s.playlist, false)) }
        }
    }

    val effectiveEpg = s.epg.ifBlank { tv.discoveredEpgUrl }
    LaunchedEffect(tv.stations, effectiveEpg, s.ua, s.network, tv.refresh) {
        val list = tv.stations
        tv.guide = emptyMap()
        if (effectiveEpg.isBlank() || list.isEmpty()) {
            tv.loadingGuide = false
            return@LaunchedEffect
        }
        while (isActive) {
            tv.loadingGuide = true
            try {
                val loaded = withContext(Dispatchers.IO) {
                    tv.context.catalog(effectiveEpg, current, "epg") { guide(it, list) }
                }
                tv.guide = loaded
                tv.loadingGuide = false
                val matchedCount = loaded.values.count { it.isNotEmpty() }
                Journal.record("节目单载入完成，匹配 $matchedCount 个频道")
                if (current.epg.isNotBlank()) {
                    tv.edit { it.copy(guides = it.guides.history(effectiveEpg, true)) }
                }
            } catch (e: IOException) {
                tv.loadingGuide = false
                val msg = "节目单加载失败${e.message?.let { "（$it）" }.orEmpty()}"
                Journal.record(msg)
                if (current.epg.isNotBlank()) {
                    tv.toast(msg)
                    tv.edit { it.copy(guides = it.guides.history(effectiveEpg, false)) }
                }
                break
            }
            delay(current.cacheHours.coerceAtLeast(1) * 3600000L)
        }
    }
}

@UnstableApi
@Composable
private fun Playback(tv: Tv, s: Settings, station: Station, route: Route, pref: Translation) {
    val tap = remember { PcmTap() }
    val client = remember(s.ws, s.token, s.network.globalProxy) { SubtitleClient(s.network.transport) }
    val subtitle by client.subtitle.collectAsState()
    val currentSettings by rememberUpdatedState(s)
    val activeCatchup = tv.catchup
    val currentTitle by rememberUpdatedState(
        activeCatchup?.programme?.title
            ?: tv.guide.currentProgramme(station.key, tv.now)?.title.orEmpty()
    )

    SideEffect {
        tv.subtitleSnapshot = if (pref.enabled) subtitle else null
    }

    if (pref.enabled) {
        LaunchedEffect(client) {
            client.connect(s.ws, s.token) { channel, lang ->
                val key = tv.station?.key
                if (key != null && client.broadcast.value === channel) {
                    tv.edit {
                        val setting = it.translation[key] ?: return@edit it
                        if (setting.source != "auto" || !setting.enabled) return@edit it
                        it.copy(translation = it.translation + (key to setting.copy(detected = lang)))
                    }
                }
            }
        }
    }

    // Record channel into Recent list only after user stays on it for 3 seconds
    LaunchedEffect(station.key) {
        delay(3000)
        val key = station.key
        tv.edit { cfg ->
            if (cfg.recent.firstOrNull() == key) cfg
            else cfg.copy(recent = (listOf(key) + cfg.recent.filterNot { it == key }).take(30))
        }
    }

    val source = remember(station.key, pref.source) {
        if (pref.source == "auto") pref.detected.ifEmpty { "auto" } else pref.source
    }
    val originalOnly = s.mode == 3
    val preferred = s.engineFor(station.key)
    val useRelay = pref.enabled && s.canRelay(route.url, activeCatchup != null)
    val request = remember(client, station.key, route, tv.attempt, preferred, useRelay, source,
        s.target, originalOnly, s.relayDelaySec, s.network) {
        if (useRelay) LiveRelay(route.url, tv.line + 1, s.relayDelaySec * 1000) {
            if (tv.buffering || !tv.controller.isPlaying || tv.quality.isEmpty()) -1L
            else tv.controller.mediaClock()
        } else null
    }
    val failed = request?.failure?.collectAsState()?.value
    val relay = request?.takeIf { failed == null }
    val endpoint = relay?.endpoint?.collectAsState()?.value
    LaunchedEffect(request, failed) {
        if (failed != null) tv.toast("$failed，改用电视直连")
    }
    LaunchedEffect(relay, endpoint) {
        tv.relayStartsAt = if (relay != null && endpoint != null) System.currentTimeMillis() + endpoint.startupMs else 0L
        if (relay != null && endpoint == null) {
            tv.quality = ""
            tv.playbackError = ""
            tv.buffering = true
            tv.bufferingSince = System.currentTimeMillis()
            delay(20000)
            relay.fail("后台取流超时")
        }
    }
    val playbackRoute = if (endpoint != null) Route(endpoint.url) else route
    val engine = preferred.forStream(activeCatchup != null, pref.enabled && relay == null, s.network, playbackRoute.url)
    LaunchedEffect(engine, relay) {
        tv.quality = ""
        tv.playbackError = ""
    }
    if (relay == null || endpoint != null) LiveVideo(
        engine = engine,
        onFallback = { reason ->
            tv.quality = ""
            if (relay != null) relay.fail("中转播放失败") else tv.toast(reason)
        },
        route = playbackRoute,
        playbackUrl = activeCatchup?.url ?: playbackRoute.url,
        isCatchup = activeCatchup != null,
        attempt = tv.attempt,
        ua = if (relay == null) s.ua else "TVTranslation/1.0",
        network = s.network,
        tap = tap,
        aspect = s.aspect,
        timeoutMs = s.bufferTimeoutSec.coerceIn(6, 20) * 1000L + (relay?.delayMs ?: 0),
        controller = tv.controller,
        onBuffering = { isBuf ->
            if (isBuf && !tv.buffering) tv.bufferingSince = System.currentTimeMillis()
            tv.buffering = isBuf
        },
        ready = { media ->
            val info = if (relay == null) media else "中转听译 ${relay.delayMs / 1000}s · $media"
            if (tv.quality.isEmpty()) {
                val modeTag = if (tv.catchup != null) "回看" else "播放"
                Journal.record("$modeTag ${station.name}（线路 ${tv.line + 1}/${station.routes.size}） $info")
            }
            tv.quality = info
            tv.playbackError = ""
            tv.autoFailCount = 0
            if (tv.catchup == null) {
                val needHost = route.host.isNotEmpty() && route.host !in currentSettings.hosts
                val needRoute = currentSettings.preferredRoutes[station.key] != route.url
                if (needHost || needRoute) {
                    tv.edit { cfg ->
                        val nextHosts = if (needHost) cfg.hosts + route.host else cfg.hosts
                        val nextRoutes = if (needRoute) {
                            (cfg.preferredRoutes + (station.key to route.url)).entries.toList().takeLast(200)
                                .associate { it.key to it.value }
                        } else cfg.preferredRoutes
                        cfg.copy(hosts = nextHosts, preferredRoutes = nextRoutes)
                    }
                }
            }
        },
        fail = { reason ->
            if (relay != null) {
                relay.fail("中转播放中断")
                return@LiveVideo
            }
            if (tv.catchup != null) {
                Journal.record("${station.name} 回看中断：$reason")
                tv.buffering = false
                tv.playbackError = reason
                return@LiveVideo
            }
            Journal.record("${station.name} 线路 ${tv.line + 1} 失败：$reason")
            tv.autoFailCount++
            val capRoutes = minOf(station.routes.size, 8)
            val maxAuto = if (currentSettings.autoNextRoute && station.routes.size > 1) capRoutes else 2
            if (tv.autoFailCount < maxAuto) {
                if (currentSettings.autoNextRoute && station.routes.size > 1) {
                    val nextLine = (tv.line + 1) % station.routes.size
                    tv.toast("$reason，自动切换至线路 ${nextLine + 1}/${station.routes.size}")
                    tv.select(tv.index, currentSettings, nextLine, resetFailures = false, recordPrevious = false)
                } else {
                    tv.toast("$reason，正在重试 (${tv.autoFailCount}/$maxAuto)")
                    tv.attempt++
                }
            } else {
                tv.buffering = false
                tv.playbackError = if (currentSettings.autoNextRoute && station.routes.size > 1) {
                    "$reason（已自动尝试 $capRoutes 条线路）"
                } else {
                    reason
                }
            }
        },
    )

    // A route or engine switch owns a fresh one-use relay handle and ASR generation.
    DisposableEffect(pref.enabled, client, station.key, source, s.target, originalOnly, engine, tv.attempt, relay) {
        if (pref.enabled) {
            client.subtitle.value = Subtitle()
            client.broadcast.value = Broadcast(tap, station.name, currentTitle, source, s.target, originalOnly, relay)
        } else {
            client.broadcast.value = null
            client.subtitle.value = Subtitle()
        }
        onDispose {
            client.broadcast.value = null
        }
    }

    Overlay(tv, s, station, if (pref.enabled) subtitle else null)
}

@UnstableApi
@Composable
fun LiveScreen(s: Settings, visible: Boolean, address: String?, pin: String, onExit: () -> Unit) {
    CompositionLocalProvider(LocalLogoLoader provides rememberLogoLoader(s.network)) {
        LiveContent(s, visible, address, pin, onExit)
    }
}

@UnstableApi
@Composable
private fun LiveContent(s: Settings, visible: Boolean, address: String?, pin: String, onExit: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tv = remember { Tv(context, scope) }
    val focus = remember { FocusRequester() }
    val currentSettings by rememberUpdatedState(s)

    val pressedKeys = remember { mutableSetOf<Int>() }
    val longHandledKeys = remember { mutableSetOf<Int>() }
    var longPressJob by remember { mutableStateOf<Job?>(null) }
    var zapJob by remember { mutableStateOf<Job?>(null) }
    var lastBackAt by remember { mutableLongStateOf(0L) }

    LoadCatalog(tv, s)
    UpdatePrompt(tv, s)

    // Register remote companion bridge so web console can inspect live state, browse channels/EPG, probe routes & control TV
    DisposableEffect(tv) {
        RemoteBridge.statusProvider = {
            withContext(Dispatchers.Main.immediate) {
                val st = tv.station
                val cfg = currentSettings
                val entries = st?.let { tv.guide[it.key].orEmpty() }.orEmpty()
                val curIdx = entries.currentIndexAt(tv.now)
                val curProg = if (curIdx >= 0) entries[curIdx] else null
                val nextProg = if (curIdx >= 0) entries.getOrNull(curIdx + 1) else null
                val pref = st?.let { cfg.translation[it.key] } ?: Translation()
                val sub = tv.subtitleSnapshot
                val activeCatchup = tv.catchup
                val preferredUrl = st?.let { cfg.preferredRoutes[it.key] }
                val routeItems = st?.routes?.mapIndexed { idx, r ->
                    RemoteRouteItem(
                        index = idx,
                        label = r.displayLabel,
                        protocol = r.protocolTag,
                        catchup = r.supportsCatchup,
                        active = idx == tv.line,
                        preferred = r.url == preferredUrl,
                    )
                }.orEmpty()
                val selectedEngine = st?.let { cfg.engineFor(it.key) } ?: cfg.defaultEngine()
                val effectiveEngine = st?.let { s0 ->
                    tv.route?.let { r0 ->
                        selectedEngine.forStream(activeCatchup != null, pref.enabled, cfg.network, activeCatchup?.url ?: r0.url)
                    }
                } ?: selectedEngine
                val audioItems = tv.controller.audioTracks.map {
                    RemoteAudioTrack(it.groupIndex, it.trackIndex, it.label, it.selected)
                }
                RemoteStatus(
                    channelKey = st?.key.orEmpty(),
                    channelName = st?.name.orEmpty(),
                    channelGroup = st?.group.orEmpty(),
                    channelIndex = if (st != null) tv.index + 1 else 0,
                    channelTotal = tv.stations.size,
                    logo = st?.logo.orEmpty(),
                    routeIndex = if (st != null) tv.line + 1 else 0,
                    routeTotal = st?.routes?.size ?: 0,
                    routes = routeItems,
                    quality = tv.quality,
                    programme = activeCatchup?.programme?.title ?: curProg?.title.orEmpty(),
                    programmeStart = activeCatchup?.programme?.start ?: curProg?.start ?: 0L,
                    programmeEnd = activeCatchup?.programme?.end ?: curProg?.end ?: 0L,
                    nextProgramme = if (activeCatchup == null) nextProg?.title.orEmpty() else "",
                    isCatchup = activeCatchup != null,
                    catchupPositionMs = tv.controller.positionMs,
                    catchupDurationMs = tv.controller.durationMs.takeIf { it > 0L }
                        ?: activeCatchup?.let { (it.programme.end - it.programme.start).coerceAtLeast(0L) }
                        ?: 0L,
                    playbackSpeed = tv.controller.playbackSpeed,
                    isPlaying = tv.controller.isPlaying,
                    isMuted = tv.controller.isMuted,
                    isFavorite = st != null && st.key in cfg.favorites,
                    isRadio = st?.isRadio == true || tv.controller.isAudioOnly,
                    hasCatchup = st != null && st.hasCatchup && entries.isNotEmpty(),
                    hasPrevious = tv.previousStationKey.isNotEmpty() && tv.previousStationKey != st?.key,
                    aspect = cfg.aspect,
                    sleepRemainingMin = tv.sleepRemainingMinutes(),
                    engineId = effectiveEngine.name,
                    engineLabel = effectiveEngine.label,
                    channelEngine = st?.let { cfg.channelEngines[it.key] }.orEmpty(),
                    audioTracks = audioItems,
                    subtitleEnabled = pref.enabled,
                    subtitleSource = pref.source,
                    subtitleDetected = pref.detected,
                    subtitleStatus = sub?.status.orEmpty(),
                    subtitleLang = sub?.lang.orEmpty(),
                    subtitleText = sub?.text.orEmpty(),
                    subtitleTranslated = sub?.translated.orEmpty(),
                    asrMs = sub?.asr ?: 0L,
                    translateMs = sub?.latency ?: 0L,
                    discoveredEpg = tv.discoveredEpgUrl,
                    loadingCatalog = tv.loadingCatalog,
                    loadingGuide = tv.loadingGuide,
                    catalogError = tv.catalogError,
                )
            }
        }
        RemoteBridge.channelsProvider = { group, query, offset, limit ->
            val snapshot = withContext(Dispatchers.Main.immediate) {
                Triple(tv.stations, tv.guide, Triple(currentSettings, tv.index, tv.now))
            }
            val stationsList = snapshot.first
            val guideMap = snapshot.second
            val (cfg, playingIdx, nowMs) = snapshot.third
            val indexByKey = stationsList.withIndex().associate { it.value.key to it.index }
            val recentList = cfg.recent.mapNotNull { key -> indexByKey[key]?.let { IndexedValue(it, stationsList[it]) } }
            val favCount = stationsList.count { it.key in cfg.favorites }
            val groups = buildList {
                add(RemoteGroupItem("__favorites__", "★ 收藏", favCount))
                add(RemoteGroupItem("__recent__", "⏱ 最近观看", recentList.size))
                add(RemoteGroupItem("", "全部频道", stationsList.size))
                stationsList.groupingBy { it.group }.eachCount().forEach { (g, c) ->
                    add(RemoteGroupItem(g, g, c))
                }
            }
            val base: List<IndexedValue<Station>> = when (group) {
                "__favorites__" -> stationsList.withIndex().filter { it.value.key in cfg.favorites }
                "__recent__" -> recentList
                "" -> stationsList.withIndex().toList()
                else -> stationsList.withIndex().filter { it.value.group == group }
            }
            val q = query.trim().lowercase()
            val filtered = if (q.isEmpty()) base else base.filter { (idx, st) ->
                when (q) {
                    "回看" -> st.hasCatchup && guideMap[st.key].orEmpty().isNotEmpty()
                    "广播" -> st.isRadio
                    "收藏" -> st.key in cfg.favorites
                    else -> st.name.lowercase().contains(q) ||
                        st.group.lowercase().contains(q) ||
                        st.alias.lowercase().contains(q) ||
                        (idx + 1).toString() == q
                }
            }
            val slice = filtered.drop(offset).take(limit).map { (idx, st) ->
                val entries = guideMap[st.key].orEmpty()
                val cur = entries.currentIndexAt(nowMs).let { if (it >= 0) entries[it] else null }
                RemoteChannelItem(
                    index = idx,
                    key = st.key,
                    name = st.name,
                    group = st.group,
                    logo = st.logo,
                    routeCount = st.routes.size,
                    hasCatchup = st.hasCatchup && entries.isNotEmpty(),
                    isRadio = st.isRadio,
                    isFavorite = st.key in cfg.favorites,
                    isPlaying = idx == playingIdx,
                    subtitleEnabled = cfg.translation[st.key]?.enabled == true,
                    currentProgramme = cur?.title.orEmpty(),
                    programmeStart = cur?.start ?: 0L,
                    programmeEnd = cur?.end ?: 0L,
                )
            }
            RemoteChannelsPage(groups = groups, total = filtered.size, offset = offset, items = slice)
        }
        RemoteBridge.epgProvider = { stationKey ->
            withContext(Dispatchers.Main.immediate) {
                val targetIdx = if (stationKey.isBlank()) tv.index
                else tv.stations.indexOfFirst { it.key == stationKey }
                val target = tv.stations.getOrNull(targetIdx) ?: return@withContext null
                val list = tv.guide[target.key].orEmpty()
                val now = tv.now
                val items = list.map { p ->
                    val status = when {
                        now in p.start until p.end -> "live"
                        p.end <= now && target.hasCatchup -> "replay"
                        p.end <= now -> "past"
                        else -> "upcoming"
                    }
                    RemoteEpgEntry(p.start, p.end, p.title, status)
                }
                RemoteEpgResponse(
                    stationKey = target.key,
                    stationName = target.name,
                    stationIndex = targetIdx,
                    hasCatchup = target.hasCatchup,
                    now = now,
                    programmes = items,
                )
            }
        }
        RemoteBridge.tuneHandler = { payload ->
            withContext(Dispatchers.Main.immediate) {
                val cfg = currentSettings
                val targetIdx = when {
                    payload.has("index") -> payload.optInt("index", -1)
                    payload.has("key") -> tv.stations.indexOfFirst { it.key == payload.optString("key") }
                    else -> tv.index
                }
                val target = tv.stations.getOrNull(targetIdx)
                if (target == null) {
                    "未找到指定频道"
                } else if (payload.has("catchupStart") && payload.has("catchupEnd")) {
                    val startMs = payload.optLong("catchupStart")
                    val endMs = payload.optLong("catchupEnd")
                    val title = payload.optString("catchupTitle").ifBlank { "节目回看" }
                    val prog = tv.guide[target.key]?.firstOrNull { it.start == startMs && it.end == endMs }
                        ?: Programme(startMs, endMs, title)
                    tv.panel = Panel.None
                    if (tv.startCatchup(target, targetIdx, prog, cfg)) {
                        "已开始回看：${target.name} · ${prog.title}"
                    } else {
                        "该频道暂无可用回看线路"
                    }
                } else {
                    val routeIdx = if (payload.has("route") && !payload.isNull("route")) payload.optInt("route") else null
                    tv.panel = Panel.None
                    tv.select(targetIdx, cfg, manual = routeIdx)
                    if (routeIdx != null) "已切换至 ${target.name}（线路 ${routeIdx + 1}/${target.routes.size}）"
                    else "已切换至 ${target.name}"
                }
            }
        }
        RemoteBridge.routeProbeHandler = {
            val (st, cfg) = withContext(Dispatchers.Main.immediate) { tv.station to currentSettings }
            if (st == null) emptyMap() else coroutineScope {
                val sem = Semaphore(6)
                st.routes.indices.take(24).map { idx ->
                    async {
                        sem.withPermit {
                            idx to (probeRouteLatency(st.routes[idx], cfg.ua, cfg.network) ?: -1L)
                        }
                    }
                }.awaitAll().toMap()
            }
        }
        RemoteBridge.commandHandler = { action, payload ->
            withContext(Dispatchers.Main.immediate) {
                val cfg = currentSettings
                when (action) {
                    "prev" -> {
                        if (tv.stations.isNotEmpty()) tv.select(tv.index + if (cfg.reverse) 1 else -1, cfg)
                        "已切换至上一频道"
                    }
                    "next" -> {
                        if (tv.stations.isNotEmpty()) tv.select(tv.index + if (cfg.reverse) -1 else 1, cfg)
                        "已切换至下一频道"
                    }
                    "previous_channel" -> {
                        if (tv.switchToPrevious(cfg)) "已切回上一个观看频道" else "暂无上一个观看频道"
                    }
                    "route_prev" -> {
                        val st = tv.station
                        if (st != null && st.routes.size > 1) {
                            val next = (tv.line - 1 + st.routes.size) % st.routes.size
                            tv.select(tv.index, cfg, next)
                            "已切换至线路 ${next + 1}/${st.routes.size}"
                        } else "当前频道仅有一条线路"
                    }
                    "route" -> {
                        val st = tv.station
                        if (st != null && st.routes.size > 1) {
                            val next = (tv.line + 1) % st.routes.size
                            tv.select(tv.index, cfg, next)
                            "已切换至线路 ${next + 1}/${st.routes.size}"
                        } else "当前频道仅有一条线路"
                    }
                    "play_pause" -> {
                        val playing = tv.controller.togglePlayPause()
                        tv.toast(if (playing) "已继续播放" else "已暂停播放")
                        if (playing) "已继续播放" else "已暂停播放"
                    }
                    "subtitle" -> {
                        val st = tv.station
                        if (st == null) "当前未播放频道" else {
                            val pref = cfg.translation[st.key] ?: Translation()
                            if (!pref.enabled && (cfg.ws.isBlank() || cfg.token.isBlank())) {
                                "请先配置风语服务地址与令牌"
                            } else {
                                toggleChannelTranslation(tv, cfg, st) {}
                                if (!pref.enabled) "已开启实时字幕" else "已关闭实时字幕"
                            }
                        }
                    }
                    "mute" -> {
                        val m = tv.controller.toggleMute()
                        tv.toast(if (m) "已静音" else "已取消静音")
                        if (m) "已静音" else "已取消静音"
                    }
                    "favorite" -> {
                        val targetKey = payload.optString("key")
                        val target = if (targetKey.isNotEmpty()) {
                            tv.stations.firstOrNull { it.key == targetKey }
                        } else tv.station
                        if (target == null) "未找到频道" else {
                            val existed = target.key in cfg.favorites
                            tv.toggleFavorite(target, cfg)
                            if (existed) "已取消收藏 · ${target.name}" else "已收藏 · ${target.name}"
                        }
                    }
                    "live" -> {
                        tv.exitCatchup()
                        "已返回直播"
                    }
                    "refresh" -> {
                        tv.retryPlayback()
                        "已刷新当前播放"
                    }
                    "seek" -> {
                        if (tv.catchup == null) "当前不是回看模式" else {
                            val delta = payload.optLong("deltaMs", 0L).coerceIn(-300_000L, 300_000L)
                            tv.controller.seekBy(delta)
                            tv.showReplayHud()
                            if (delta >= 0) "已快进 ${delta / 1000} 秒" else "已快退 ${-delta / 1000} 秒"
                        }
                    }
                    "speed" -> {
                        val speed = payload.optDouble("speed", 1.0).toFloat().coerceIn(0.5f, 2.0f)
                        tv.controller.setSpeed(speed)
                        tv.toast("播放倍速：${speed}x")
                        "播放倍速已设为 ${speed}x"
                    }
                    "aspect" -> {
                        val next = payload.optInt("value", (cfg.aspect + 1) % 5).coerceIn(0, 4)
                        val labels = listOf("原始", "16:9", "4:3", "拉伸", "裁剪铺满")
                        tv.edit { it.copy(aspect = next) }
                        tv.toast("画面比例：${labels[next]}")
                        "画面比例已切换为 ${labels[next]}"
                    }
                    "sleep" -> {
                        val mins = payload.optInt("minutes", 0).coerceIn(0, 240)
                        tv.setSleepTimerMinutes(mins)
                        if (mins <= 0) "已关闭定时关闭" else "已设定 ${mins} 分钟后退出"
                    }
                    "audio_track" -> {
                        val gIdx = payload.optInt("groupIndex", -1)
                        val tIdx = payload.optInt("trackIndex", -1)
                        val opt = tv.controller.audioTracks.firstOrNull { it.groupIndex == gIdx && it.trackIndex == tIdx }
                        if (opt != null) {
                            tv.controller.selectAudioTrack(opt)
                            tv.toast("已切换音轨：${opt.label}")
                            "已切换音轨：${opt.label}"
                        } else "未找到该音轨"
                    }
                    "source_lang" -> {
                        val st = tv.station
                        val lang = payload.optString("lang", "auto")
                        if (st == null || lang !in sourceLanguages) "无效语种" else {
                            val pref = cfg.translation[st.key] ?: Translation()
                            tv.edit { it.copy(translation = it.translation + (st.key to pref.copy(source = lang, detected = ""))) }
                            tv.toast("源语言：${languageLabel(lang)}")
                            "当前频道源语言已设为 ${languageLabel(lang)}"
                        }
                    }
                    "channel_engine" -> {
                        val st = tv.station
                        val eng = payload.optString("engine", "").uppercase()
                        if (st == null) "当前未播放频道" else if (eng.isEmpty()) {
                            tv.edit { it.copy(channelEngines = it.channelEngines - st.key) }
                            tv.toast("本频道已恢复跟随默认内核")
                            "本频道已恢复跟随默认内核"
                        } else {
                            val found = availableEngines.firstOrNull { it.name == eng }
                            if (found == null) "不支持该内核" else {
                                tv.edit { it.copy(channelEngines = it.channelEngines + (st.key to found.name)) }
                                tv.toast("本频道已切换至 ${found.label}")
                                "本频道内核已设为 ${found.label}"
                            }
                        }
                    }
                    "clear_cache" -> {
                        tv.clear()
                        "已清除缓存与线路记忆，正在重载"
                    }
                    "clear_recent" -> {
                        tv.edit { it.copy(recent = emptyList()) }
                        tv.toast("已清空最近观看历史")
                        "已清空最近观看历史"
                    }
                    "reload_catalog" -> {
                        tv.refresh++
                        tv.toast("正在重新拉取直播源与节目单")
                        "正在重新拉取直播源与节目单"
                    }
                    "panel" -> {
                        when (payload.optString("target")) {
                            "channels" -> tv.openChannels(focusEpg = false)
                            "epg" -> tv.openChannels(focusEpg = true)
                            "quick" -> tv.panel = Panel.Quick
                            "settings" -> tv.openSettings(0)
                            else -> tv.panel = Panel.None
                        }
                        "已切换电视浮层"
                    }
                    else -> "已执行"
                }
            }
        }
        onDispose {
            RemoteBridge.statusProvider = null
            RemoteBridge.channelsProvider = null
            RemoteBridge.epgProvider = null
            RemoteBridge.tuneHandler = null
            RemoteBridge.routeProbeHandler = null
            RemoteBridge.commandHandler = null
        }
    }

    LaunchedEffect(visible) {
        while (visible && isActive) {
            val currentMs = System.currentTimeMillis()
            tv.now = currentMs
            if (tv.sleepEndAt > 0L) {
                val left = tv.sleepEndAt - currentMs
                if (left <= 0L) {
                    tv.sleepEndAt = 0L
                    tv.toast("定时关闭已到，正在退出…")
                    delay(800)
                    onExit()
                } else if (left <= 60_000L && !tv.sleepWarned) {
                    tv.sleepWarned = true
                    tv.toast("将在 1 分钟后自动退出应用")
                }
            }
            delay(1000)
        }
    }

    val hasModalOverlay = tv.panel != Panel.None ||
        tv.showSearch ||
        tv.showRoutePicker ||
        tv.showAudioTrackPicker ||
        tv.activeInput != null ||
        (tv.catchup != null && tv.replayHudVisible)

    val needsVideoFocus = visible && !hasModalOverlay && tv.station != null && tv.playbackError.isEmpty()

    LaunchedEffect(hasModalOverlay) {
        if (hasModalOverlay) {
            longPressJob?.cancel()
            longPressJob = null
            pressedKeys.clear()
            longHandledKeys.clear()
        }
    }

    LaunchedEffect(needsVideoFocus) {
        if (needsVideoFocus) {
            delay(50)
            runCatching { focus.requestFocus() }
        }
    }

    LaunchedEffect(tv.bannerTick) {
        if (!tv.banner) return@LaunchedEffect
        delay(4500)
        tv.banner = false
    }

    LaunchedEffect(tv.replayHudTick) {
        if (!tv.replayHudVisible) return@LaunchedEffect
        delay(7000)
        tv.replayHudVisible = false
    }

    LaunchedEffect(tv.digits) {
        if (tv.digits.isEmpty()) return@LaunchedEffect
        delay(1200)
        val idx = tv.digits.toIntOrNull()?.minus(1) ?: -1
        if (idx in tv.stations.indices) {
            tv.select(idx, currentSettings)
        } else {
            tv.toast("未找到频道 ${tv.digits}")
        }
        tv.digits = ""
    }

    BackHandler(enabled = true) {
        when {
            tv.activeInput != null -> tv.activeInput = null
            tv.showAudioTrackPicker -> tv.showAudioTrackPicker = false
            tv.showRoutePicker -> tv.showRoutePicker = false
            tv.showSearch -> tv.showSearch = false
            tv.panel != Panel.None -> tv.panel = Panel.None
            tv.replayHudVisible -> tv.replayHudVisible = false
            tv.digits.isNotEmpty() -> tv.digits = ""
            tv.catchup != null -> {
                val now = SystemClock.elapsedRealtime()
                if (now - lastBackAt <= 2200L) {
                    lastBackAt = 0L
                    tv.exitCatchup()
                } else {
                    lastBackAt = now
                    tv.toast("再按一次返回键回到直播")
                }
            }
            else -> {
                val now = SystemClock.elapsedRealtime()
                if (now - lastBackAt <= 2000L) {
                    onExit()
                } else {
                    lastBackAt = now
                    tv.toast("再按一次返回键退出应用")
                }
            }
        }
    }

    fun stepFastZap(n: Int) {
        val cfg = currentSettings
        if (tv.stations.isEmpty()) return
        val base = tv.zapIndex ?: tv.index
        val delta = if (cfg.reverse) -n else n
        val nextIdx = (base + delta + tv.stations.size) % tv.stations.size
        tv.zapIndex = nextIdx
        tv.showBanner()
        zapJob?.cancel()
        zapJob = scope.launch {
            delay(260)
            tv.select(nextIdx, currentSettings)
        }
    }

    fun switchRoute(n: Int) {
        if (tv.catchup != null) {
            tv.controller.seekBy(n * 15_000L)
            tv.showReplayHud()
            return
        }
        val cfg = currentSettings
        val st = tv.station ?: return
        if (st.routes.size > 1) {
            val next = (tv.line + n + st.routes.size) % st.routes.size
            tv.select(tv.index, cfg, next)
            tv.toast("已切换到线路 ${next + 1}/${st.routes.size}")
        } else {
            tv.toast("当前频道仅有一条线路")
        }
    }

    val station = tv.station
    val route = tv.route

    Box(Modifier.fillMaxSize().background(Night)) {
        if (visible && station != null && route != null) {
            Playback(tv, s, station, route, s.translation[station.key] ?: Translation())
        }

        if (!hasModalOverlay && station != null && tv.playbackError.isEmpty()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .focusRequester(focus)
                    .onPreviewKeyEvent { keyEvent ->
                        val event = keyEvent.nativeKeyEvent
                        val code = event.keyCode
                        val isLongCapable = code in setOf(
                            KeyEvent.KEYCODE_DPAD_CENTER,
                            KeyEvent.KEYCODE_ENTER,
                            KeyEvent.KEYCODE_NUMPAD_ENTER,
                            KeyEvent.KEYCODE_DPAD_DOWN,
                            KeyEvent.KEYCODE_CHANNEL_DOWN,
                        )
                        val isHandledKey = isLongCapable || code in setOf(
                            KeyEvent.KEYCODE_MENU,
                            KeyEvent.KEYCODE_SETTINGS,
                            KeyEvent.KEYCODE_INFO,
                            KeyEvent.KEYCODE_GUIDE,
                            KeyEvent.KEYCODE_SEARCH,
                            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                            KeyEvent.KEYCODE_SPACE,
                            KeyEvent.KEYCODE_LAST_CHANNEL,
                            KeyEvent.KEYCODE_BOOKMARK,
                            KeyEvent.KEYCODE_DPAD_UP,
                            KeyEvent.KEYCODE_CHANNEL_UP,
                            KeyEvent.KEYCODE_DPAD_LEFT,
                            KeyEvent.KEYCODE_DPAD_RIGHT,
                        ) || code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9

                        if (!isHandledKey) return@onPreviewKeyEvent false

                        when (event.action) {
                            KeyEvent.ACTION_DOWN -> {
                                if (event.repeatCount == 0) {
                                    pressedKeys.add(code)
                                    longHandledKeys.remove(code)
                                    if (isLongCapable) {
                                        longPressJob?.cancel()
                                        longPressJob = scope.launch {
                                            delay(450)
                                            if (code in pressedKeys) {
                                                pressedKeys.remove(code)
                                                longHandledKeys.add(code)
                                                tv.panel = Panel.Quick
                                            }
                                        }
                                    }
                                } else if (isLongCapable && code !in longHandledKeys && code in pressedKeys) {
                                    longPressJob?.cancel()
                                    pressedKeys.remove(code)
                                    longHandledKeys.add(code)
                                    tv.panel = Panel.Quick
                                }
                            }
                            KeyEvent.ACTION_UP -> {
                                longPressJob?.cancel()
                                longPressJob = null
                                if (longHandledKeys.remove(code)) return@onPreviewKeyEvent true
                                if (!pressedKeys.remove(code)) return@onPreviewKeyEvent true
                                when (code) {
                                    KeyEvent.KEYCODE_DPAD_CENTER,
                                    KeyEvent.KEYCODE_ENTER,
                                    KeyEvent.KEYCODE_NUMPAD_ENTER,
                                    -> {
                                        if (tv.catchup != null) tv.showReplayHud()
                                        else tv.openChannels(focusEpg = false)
                                    }
                                    KeyEvent.KEYCODE_GUIDE -> tv.openChannels(focusEpg = true)
                                    KeyEvent.KEYCODE_MENU,
                                    KeyEvent.KEYCODE_SETTINGS,
                                    -> tv.panel = Panel.Quick
                                    KeyEvent.KEYCODE_SEARCH -> tv.showSearch = true
                                    KeyEvent.KEYCODE_INFO -> tv.showBanner()
                                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                                    KeyEvent.KEYCODE_SPACE,
                                    -> {
                                        val playing = tv.controller.togglePlayPause()
                                        if (tv.catchup != null) tv.showReplayHud()
                                        else tv.toast(if (playing) "已继续播放" else "已暂停播放")
                                    }
                                    KeyEvent.KEYCODE_LAST_CHANNEL -> {
                                        if (!tv.switchToPrevious(currentSettings)) tv.toast("暂无上一个观看频道")
                                    }
                                    KeyEvent.KEYCODE_BOOKMARK -> {
                                        tv.station?.let { tv.toggleFavorite(it, currentSettings) }
                                    }
                                    KeyEvent.KEYCODE_DPAD_UP,
                                    KeyEvent.KEYCODE_CHANNEL_UP,
                                    -> stepFastZap(-1)
                                    KeyEvent.KEYCODE_DPAD_DOWN,
                                    KeyEvent.KEYCODE_CHANNEL_DOWN,
                                    -> stepFastZap(1)
                                    KeyEvent.KEYCODE_DPAD_LEFT -> switchRoute(-1)
                                    KeyEvent.KEYCODE_DPAD_RIGHT -> switchRoute(1)
                                    in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                                        tv.digits = (tv.digits + (code - KeyEvent.KEYCODE_0)).takeLast(5)
                                    }
                                }
                            }
                        }
                        true
                    }
                    .focusable()
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = {
                                if (tv.catchup != null) tv.showReplayHud()
                                else tv.openChannels(focusEpg = false)
                            },
                            onDoubleTap = { tv.panel = Panel.Quick },
                            onLongPress = { tv.panel = Panel.Quick },
                        )
                    }
                    .pointerInput(Unit) {
                        var dx = 0f
                        var dy = 0f
                        detectDragGestures(
                            onDragStart = { dx = 0f; dy = 0f },
                            onDragEnd = {
                                val threshold = 52.dp.toPx()
                                if (maxOf(abs(dx), abs(dy)) > threshold) {
                                    if (abs(dx) > abs(dy)) {
                                        switchRoute(if (dx < 0) 1 else -1)
                                    } else {
                                        stepFastZap(if (dy < 0) 1 else -1)
                                    }
                                }
                            },
                        ) { _, delta ->
                            dx += delta.x
                            dy += delta.y
                        }
                    }
            )
        }

        val density = LocalDensity.current
        CompositionLocalProvider(
            LocalDensity provides Density(
                density = density.density * s.density / 100f,
                fontScale = density.fontScale * s.font / 100f,
            )
        ) {
            when (tv.panel) {
                Panel.None -> if (station == null) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val heading = when {
                            tv.loadingCatalog -> "正在载入直播源…"
                            tv.catalogError.isNotEmpty() -> "直播源加载失败"
                            s.playlist.isEmpty() -> "扫码或直接输入直播源"
                            else -> "准备载入频道…"
                        }
                        Pairing(
                            address = address,
                            pin = pin,
                            heading = heading,
                            subtitle = tv.catalogError,
                            loading = tv.loadingCatalog,
                        ) {
                            Chip("输入直播源", initial = true, selected = true) {
                                tv.activeInput = InputDialogRequest(
                                    title = "输入直播源地址",
                                    hint = "支持 M3U 或 TVBox 订阅链接，自动识别内置节目单与回看参数。",
                                    placeholder = "https://example.com/live.m3u",
                                    initialValue = s.playlist,
                                ) { url ->
                                    if (url.isNotEmpty() && url.toHttpUrlOrNull() == null) {
                                        "请输入有效的 http:// 或 https:// 地址"
                                    } else {
                                        tv.edit { it.copy(playlist = url) }
                                        tv.toast(if (url.isEmpty()) "已清空直播源" else "已保存直播源，正在加载…")
                                        null
                                    }
                                }
                            }
                            if (s.playlist.isNotEmpty()) {
                                Chip("重新加载") { tv.refresh++ }
                            }
                            Chip("打开设置") { tv.openSettings(if (s.playlist.isEmpty()) 1 else 3) }
                        }
                    }
                }
                Panel.Channels -> if (station != null) Channels(tv, s) else Preferences(tv, s, address, pin)
                Panel.Quick -> Quick(tv, s)
                Panel.Settings -> Preferences(tv, s, address, pin)
            }

            if (tv.digits.isNotEmpty()) {
                val matched = tv.digits.toIntOrNull()?.minus(1)?.let { tv.stations.getOrNull(it) }
                Row(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(24.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(PanelColor)
                        .border(1.dp, Cyan.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (matched != null) Logo(matched, size = 36.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Label(tv.digits, size = 34, color = Cyan, weight = FontWeight.Bold)
                        Label(
                            matched?.let { "${it.name} · ${it.group}" } ?: "无此频道",
                            size = 13,
                            color = if (matched != null) Snow else Muted,
                        )
                    }
                }
            }

            if (tv.showSearch) {
                ChannelSearchDialog(tv, s) { tv.showSearch = false }
            }
            if (tv.showRoutePicker && station != null) {
                RoutePickerDialog(tv, s, station) { tv.showRoutePicker = false }
            }
            if (tv.showAudioTrackPicker) {
                AudioTrackPickerDialog(tv) { tv.showAudioTrackPicker = false }
            }
            tv.activeInput?.let { req ->
                TextInputDialog(req) { tv.activeInput = null }
            }

            ToastOverlay(tv.toastMessage, tv.toastTick)
        }
    }
}
