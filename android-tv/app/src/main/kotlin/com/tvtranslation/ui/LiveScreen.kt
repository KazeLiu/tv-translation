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
import androidx.compose.ui.graphics.Color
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
import com.tvtranslation.system.Journal
import com.tvtranslation.translation.*
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import kotlin.math.abs

enum class Panel { None, Channels, Quick, Settings }

class Tv(val context: Context, private val scope: CoroutineScope) {
    var panel by mutableStateOf(Panel.None)
    var settingsCategory by mutableIntStateOf(0)
    var stations by mutableStateOf(emptyList<Station>())
    var guide by mutableStateOf<Guide>(emptyMap())
    var index by mutableIntStateOf(0)
    var line by mutableIntStateOf(0)
    var attempt by mutableIntStateOf(0)
    var refresh by mutableIntStateOf(0)
    var checkUpdate by mutableIntStateOf(0)
    var loadingCatalog by mutableStateOf(false)
    var catalogError by mutableStateOf("")
    var buffering by mutableStateOf(false)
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
    var activeInput by mutableStateOf<InputDialogRequest?>(null)
    var subtitlePreviewTick by mutableIntStateOf(0)
    var subtitleSnapshot by mutableStateOf<Subtitle?>(null)

    val station get() = stations.getOrNull(index)
    val route get() = station?.routes?.getOrNull(line)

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

    fun openSettings(category: Int = 0) {
        settingsCategory = category
        panel = Panel.Settings
    }

    fun toggleFavorite(target: Station, s: Settings) {
        val existed = target.key in s.favorites
        edit {
            it.copy(favorites = if (existed) it.favorites - target.key else it.favorites + target.key)
        }
        toast(if (existed) "已取消收藏 · ${target.name}" else "已收藏 · ${target.name}")
    }

    fun select(position: Int, s: Settings, manual: Int? = null, resetFailures: Boolean = true) {
        if (stations.isEmpty()) return
        val nextIndex = (position + stations.size) % stations.size
        val selected = stations[nextIndex]
        val size = selected.routes.size
        val nextLine = if (manual != null) (manual + size) % size
        else selected.routes.indexOfFirst { it.host in s.hosts }.coerceAtLeast(0)
        index = nextIndex
        line = nextLine
        if (resetFailures) autoFailCount = 0
        attempt++
        quality = ""
        playbackError = ""
        buffering = true
        digits = ""
        showBanner()
        if (s.last != selected.key) {
            edit { it.copy(last = selected.key) }
        }
    }

    fun retryPlayback() {
        autoFailCount = 0
        playbackError = ""
        buffering = true
        attempt++
    }

    fun clear() {
        edit { it.copy(hosts = emptySet()) }
        scope.launch {
            withContext(Dispatchers.IO) {
                for (dir in listOf("playlist", "epg")) {
                    File(context.cacheDir, dir).listFiles()
                        ?.filter { it.name.matches(Regex("[0-9a-f]{64}")) }
                        ?.forEach { it.delete() }
                }
            }
            refresh++
            toast("已清除缓存，正在重新加载")
        }
    }
}

private fun List<String>.history(url: String, success: Boolean) =
    if (success) (listOf(url) + this).distinct().take(12) else this - url

@Composable
private fun LoadCatalog(tv: Tv, s: Settings) {
    val current by rememberUpdatedState(s)
    LaunchedEffect(s.playlist, s.ua, s.network, s.simplify, tv.refresh) {
        tv.catalogError = ""
        if (s.playlist.isBlank()) {
            tv.stations = emptyList()
            tv.loadingCatalog = false
            return@LaunchedEffect
        }
        val previousKey = tv.station?.key
        tv.loadingCatalog = true
        try {
            val result = withContext(Dispatchers.IO) {
                tv.context.catalog(s.playlist, s, "playlist") { playlist(it, s.simplify) }
            }
            tv.stations = result
            tv.loadingCatalog = false
            Journal.record("直播源载入完成，共 ${result.size} 个频道")
            val targetKey = previousKey ?: current.last
            val targetIdx = result.indexOfFirst { it.key == targetKey }.coerceAtLeast(0)
            tv.select(targetIdx, current)
            tv.edit { it.copy(sources = it.sources.history(s.playlist, true)) }
        } catch (e: IOException) {
            tv.loadingCatalog = false
            tv.stations = emptyList()
            val detail = e.message?.takeIf(String::isNotBlank)?.let { "（$it）" }.orEmpty()
            tv.catalogError = "直播源加载失败$detail，请检查地址、网络代理或精简设置"
            Journal.record(tv.catalogError)
            tv.edit { it.copy(sources = it.sources.history(s.playlist, false)) }
        }
    }
    LaunchedEffect(tv.stations, s.epg, s.ua, s.network, tv.refresh) {
        val list = tv.stations
        tv.guide = emptyMap()
        if (s.epg.isBlank() || list.isEmpty()) return@LaunchedEffect
        while (isActive) {
            try {
                tv.guide = withContext(Dispatchers.IO) {
                    tv.context.catalog(s.epg, current, "epg") { guide(it, list) }
                }
                tv.edit { it.copy(guides = it.guides.history(s.epg, true)) }
            } catch (e: IOException) {
                val msg = "节目单加载失败${e.message?.let { "（$it）" }.orEmpty()}"
                Journal.record(msg)
                tv.toast(msg)
                tv.edit { it.copy(guides = it.guides.history(s.epg, false)) }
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
    val currentTitle by rememberUpdatedState(
        tv.guide[station.key]?.firstOrNull { tv.now in it.start until it.end }?.title.orEmpty()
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

    // Persistent ExoPlayer + PcmTap: switching channels or toggling translation never tears down the player.
    LiveVideo(
        route = route,
        attempt = tv.attempt,
        ua = s.ua,
        network = s.network,
        tap = tap,
        aspect = s.aspect,
        onBuffering = { tv.buffering = it },
        ready = { info ->
            if (tv.quality.isEmpty()) {
                Journal.record("播放 ${station.name}（线路 ${tv.line + 1}/${station.routes.size}） $info")
            }
            tv.quality = info
            tv.playbackError = ""
            tv.autoFailCount = 0
            if (route.host.isNotEmpty() && route.host !in currentSettings.hosts) {
                tv.edit { it.copy(hosts = it.hosts + route.host) }
            }
        },
        fail = { reason ->
            Journal.record("${station.name} 线路 ${tv.line + 1} 失败：$reason")
            if (route.host in currentSettings.hosts) {
                tv.edit { it.copy(hosts = it.hosts - route.host) }
            }
            tv.autoFailCount++
            val maxAuto = if (station.routes.size > 1) station.routes.size else 2
            if (tv.autoFailCount < maxAuto) {
                if (station.routes.size > 1) {
                    val nextLine = (tv.line + 1) % station.routes.size
                    tv.toast("$reason，自动切换至线路 ${nextLine + 1}/${station.routes.size}")
                    tv.select(tv.index, currentSettings, nextLine, resetFailures = false)
                } else {
                    tv.toast("$reason，正在重试 (${tv.autoFailCount}/$maxAuto)")
                    tv.attempt++
                }
            } else {
                tv.buffering = false
                tv.playbackError = if (station.routes.size > 1) {
                    "$reason（已自动尝试全部 ${station.routes.size} 条线路）"
                } else {
                    reason
                }
            }
        },
    )

    // Reuse detected language on next tune; never reset an active ASR session just because EPG title refreshed.
    val source = remember(station.key, pref.source) {
        if (pref.source == "auto") pref.detected.ifEmpty { "auto" } else pref.source
    }
    val originalOnly = s.mode == 3
    DisposableEffect(pref.enabled, client, station.key, source, s.target, originalOnly) {
        if (pref.enabled) {
            client.subtitle.value = Subtitle()
            client.broadcast.value = Broadcast(tap, station.name, currentTitle, source, s.target, originalOnly)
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
    var lastBackAt by remember { mutableLongStateOf(0L) }

    LoadCatalog(tv, s)
    UpdatePrompt(tv, s)

    LaunchedEffect(visible) {
        while (visible && isActive) {
            tv.now = System.currentTimeMillis()
            delay(1000)
        }
    }

    val hasModalOverlay = tv.panel != Panel.None || tv.showSearch || tv.showRoutePicker || tv.activeInput != null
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
            tv.showRoutePicker -> tv.showRoutePicker = false
            tv.showSearch -> tv.showSearch = false
            tv.panel != Panel.None -> tv.panel = Panel.None
            tv.digits.isNotEmpty() -> tv.digits = ""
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

    fun step(n: Int) {
        val cfg = currentSettings
        if (tv.stations.isEmpty()) return
        tv.select(tv.index + if (cfg.reverse) -n else n, cfg)
    }

    fun switchRoute(n: Int) {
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
                                    KeyEvent.KEYCODE_GUIDE,
                                    -> tv.panel = Panel.Channels
                                    KeyEvent.KEYCODE_MENU,
                                    KeyEvent.KEYCODE_SETTINGS,
                                    -> tv.panel = Panel.Quick
                                    KeyEvent.KEYCODE_INFO -> tv.showBanner()
                                    KeyEvent.KEYCODE_DPAD_UP,
                                    KeyEvent.KEYCODE_CHANNEL_UP,
                                    -> step(-1)
                                    KeyEvent.KEYCODE_DPAD_DOWN,
                                    KeyEvent.KEYCODE_CHANNEL_DOWN,
                                    -> step(1)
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
                            onTap = { tv.panel = Panel.Channels },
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
                                        step(if (dy < 0) 1 else -1)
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
                                    hint = "支持 M3U 或 TVBox 订阅链接（http:// 或 https://），GitHub 链接会自动转为 Raw 地址。",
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
                Column(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(28.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(PanelColor)
                        .border(1.dp, Cyan.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Label(tv.digits, size = 36, color = Cyan, weight = FontWeight.Bold)
                    Label(matched?.name ?: "无此频道", size = 13, color = if (matched != null) Snow else Muted)
                }
            }

            if (tv.showSearch) {
                ChannelSearchDialog(tv, s) { tv.showSearch = false }
            }
            if (tv.showRoutePicker && station != null) {
                RoutePickerDialog(tv, s, station) { tv.showRoutePicker = false }
            }
            tv.activeInput?.let { req ->
                TextInputDialog(req) { tv.activeInput = null }
            }

            ToastOverlay(tv.toastMessage, tv.toastTick)
        }
    }
}
