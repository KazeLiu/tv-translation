package com.tvtranslation.ui

import android.content.Context
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import com.tvtranslation.data.*
import com.tvtranslation.player.LiveVideo
import com.tvtranslation.player.PcmTap
import com.tvtranslation.system.Journal
import com.tvtranslation.translation.*
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import kotlin.math.abs

enum class Panel { None, Channels, Quick, Settings }

class Tv(val context: Context, private val scope: CoroutineScope) {
    var panel by mutableStateOf(Panel.None)
    var stations by mutableStateOf(emptyList<Station>())
    var guide by mutableStateOf<Guide>(emptyMap())
    var index by mutableIntStateOf(0)
    var line by mutableIntStateOf(0)
    var attempt by mutableIntStateOf(0)
    var refresh by mutableIntStateOf(0)
    var checkUpdate by mutableIntStateOf(0)
    var banner by mutableStateOf(false)
    var digits by mutableStateOf("")
    var quality by mutableStateOf("")
    var issue by mutableStateOf("")
    var now by mutableLongStateOf(System.currentTimeMillis())
    val station get() = stations.getOrNull(index)
    val route get() = station?.routes?.getOrNull(line)
    fun edit(change: (Settings) -> Settings) {
        scope.launch { context.save(change) }
    }
    fun select(position: Int, s: Settings, manual: Int? = null) {
        if (stations.isEmpty()) return
        index = (position + stations.size) % stations.size
        val selected = stations[index]
        val size = selected.routes.size
        line = if (manual != null) (manual + size) % size
            else selected.routes.indexOfFirst { it.host in s.hosts }.coerceAtLeast(0)
        attempt++
        quality = ""
        banner = true
        digits = ""
        issue = ""
        edit { it.copy(last = selected.key) }
    }
    fun clear() {
        edit { it.copy(hosts = emptySet()) }
        scope.launch {
            withContext(Dispatchers.IO) {
                for (dir in listOf("playlist", "epg")) {
                    File(context.cacheDir, dir).listFiles()?.filter { it.name.matches(Regex("[0-9a-f]{64}")) }
                        ?.forEach { it.delete() }
                }
            }
            refresh++
        }
    }
}

private fun List<String>.history(url: String, success: Boolean) =
    if (success) (listOf(url) + this).distinct() else this - url

@Composable
private fun LoadCatalog(tv: Tv, s: Settings) {
    val current by rememberUpdatedState(s)
    LaunchedEffect(s.playlist, s.ua, s.network, s.simplify, s.cacheHours, tv.refresh) {
        tv.stations = emptyList()
        tv.issue = ""
        if (s.playlist.isEmpty()) return@LaunchedEffect
        try {
            val result = withContext(Dispatchers.IO) {
                tv.context.catalog(s.playlist, s, "playlist") { playlist(it, s.simplify) }
            }
            tv.stations = result
            Journal.record("直播源载入完成，${result.size} 个频道")
            tv.select(result.indexOfFirst { it.key == current.last }.coerceAtLeast(0), current)
            tv.edit { it.copy(sources = it.sources.history(s.playlist, true)) }
        } catch (_: IOException) {
            tv.issue = "直播源加载失败，请检查地址或精简设置"
            Journal.record(tv.issue)
            tv.edit { it.copy(sources = it.sources.history(s.playlist, false)) }
        }
    }
    LaunchedEffect(tv.stations, s.epg, s.ua, s.network, s.cacheHours, tv.refresh) {
        val list = tv.stations
        tv.guide = emptyMap()
        if (s.epg.isBlank() || list.isEmpty()) return@LaunchedEffect
        while (isActive) {
            try {
                tv.guide = withContext(Dispatchers.IO) {
                    tv.context.catalog(s.epg, s, "epg") { guide(it, list) }
                }
                tv.edit { it.copy(guides = it.guides.history(s.epg, true)) }
            } catch (_: IOException) {
                tv.issue = "节目单加载失败"
                Journal.record(tv.issue)
                tv.edit { it.copy(guides = it.guides.history(s.epg, false)) }
                break
            }
            delay(s.cacheHours.coerceAtLeast(1) * 3600000L)
        }
    }
}

@UnstableApi
@Composable
private fun Playback(tv: Tv, s: Settings, station: Station, route: Route, pref: Translation) {
    val client = remember(s.ws, s.token, s.network.globalProxy) { SubtitleClient(s.network.transport) }
    val subtitle by client.subtitle.collectAsState()
    val title = tv.guide[station.key]?.firstOrNull { tv.now in it.start until it.end }?.title.orEmpty()
    if (pref.enabled) {
        LaunchedEffect(client) {
            client.connect(s.ws, s.token) { channel, lang ->
                val key = tv.station?.key
                if (key != null && client.broadcast.value == channel) {
                    tv.edit {
                        val setting = it.translation[key] ?: return@edit it
                        it.copy(translation = it.translation + (key to setting.copy(detected = lang)))
                    }
                }
            }
        }
    }
    key(tv.attempt, pref.enabled, s.ua, s.network) {
        val tap = remember { if (pref.enabled) PcmTap() else null }
        LiveVideo(route, s.ua, s.network, tap, s.aspect, ready = { info ->
            if (tv.quality.isEmpty()) Journal.record("播放频道 ${tv.index + 1}，线路 ${tv.line + 1}  $info")
            tv.quality = info
            tv.issue = ""
            if (route.host !in s.hosts) tv.edit { it.copy(hosts = it.hosts + route.host) }
        }, fail = {
            Journal.record("线路 ${tv.line + 1} 连接失败")
            tv.edit { it.copy(hosts = it.hosts - route.host) }
            tv.select(tv.index, s, tv.line + 1)
            tv.issue = if (station.routes.size == 1) "正在重新连接" else "正在切换线路"
        })
        if (tap != null) {
            // A newly detected language is reused on the next tune, never mid-sentence.
            val source = remember(pref.source) {
                if (pref.source == "auto") pref.detected.ifEmpty { "auto" } else pref.source
            }
            val originalOnly = s.mode == 3
            DisposableEffect(client, title, source, s.target, originalOnly) {
                client.subtitle.value = Subtitle()
                client.broadcast.value = Broadcast(tap, station.name, title, source, s.target, originalOnly)
                onDispose { client.broadcast.value = null }
            }
        }
    }
    Overlay(tv, s, station, if (pref.enabled) subtitle else null)
}

@UnstableApi
@Composable
fun LiveScreen(s: Settings, visible: Boolean, address: String?, pin: String) {
    CompositionLocalProvider(LocalLogoLoader provides rememberLogoLoader(s.network)) {
        LiveContent(s, visible, address, pin)
    }
}

@UnstableApi
@Composable
private fun LiveContent(s: Settings, visible: Boolean, address: String?, pin: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tv = remember { Tv(context, scope) }
    val focus = remember { FocusRequester() }
    LoadCatalog(tv, s)
    UpdatePrompt(tv, s)
    LaunchedEffect(visible) {
        while (visible && isActive) { tv.now = System.currentTimeMillis(); delay(1000) }
    }
    LaunchedEffect(tv.panel, visible) {
        if (tv.panel == Panel.None && visible) focus.requestFocus()
    }
    LaunchedEffect(tv.attempt) {
        delay(4000)
        tv.banner = false
    }
    LaunchedEffect(tv.digits) {
        if (tv.digits.isEmpty()) return@LaunchedEffect
        delay(1100)
        val index = tv.digits.toInt() - 1
        if (index in tv.stations.indices) tv.select(index, s)
        tv.digits = ""
    }
    BackHandler(tv.panel != Panel.None) { tv.panel = Panel.None }
    fun step(n: Int) = tv.select(tv.index + if (s.reverse) -n else n, s)
    fun switch(n: Int) {
        if ((tv.station?.routes?.size ?: 0) > 1) tv.select(tv.index, s, tv.line + n)
    }
    val station = tv.station
    val route = tv.route
    Box(Modifier.fillMaxSize().background(Night)) {
        if (visible && station != null && route != null) {
            Playback(tv, s, station, route, s.translation[station.key] ?: Translation())
        }
        if (tv.panel == Panel.None) {
            Box(Modifier.fillMaxSize().focusRequester(focus).onPreviewKeyEvent {
                val event = it.nativeKeyEvent
                val down = event.action == KeyEvent.ACTION_DOWN
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        if (!down) tv.panel = if (event.eventTime - event.downTime >= 500) Panel.Quick else Panel.Channels
                    }
                    KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS -> if (!down) tv.panel = Panel.Quick
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> if (!down) step(-1)
                    KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> if (!down) {
                        if (event.eventTime - event.downTime >= 500) tv.panel = Panel.Quick else step(1)
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (!down) switch(-1)
                    KeyEvent.KEYCODE_DPAD_RIGHT -> if (!down) switch(1)
                    in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> if (!down) {
                        tv.digits = (tv.digits + (event.keyCode - KeyEvent.KEYCODE_0)).takeLast(5)
                    }
                    else -> return@onPreviewKeyEvent false
                }
                true
            }.focusable().pointerInput(Unit) {
                detectTapGestures(onTap = { tv.panel = Panel.Channels }, onLongPress = { tv.panel = Panel.Quick })
            }.pointerInput(s, tv.index) {
                var x = 0f
                var y = 0f
                detectDragGestures(onDragStart = { x = 0f; y = 0f }, onDragEnd = {
                    if (maxOf(abs(x), abs(y)) > 48.dp.toPx()) {
                        if (abs(x) > abs(y)) switch(if (x < 0) 1 else -1) else step(if (y < 0) 1 else -1)
                    }
                }) { _, delta -> x += delta.x; y += delta.y }
            })
        }
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density * s.density / 100, s.font / 100f)) {
            when (tv.panel) {
                Panel.None -> if (station == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Pairing(address, pin, tv.issue.ifEmpty {
                            if (s.playlist.isEmpty()) "扫码添加直播源" else "正在载入频道…"
                        })
                    }
                }
                Panel.Channels -> if (station != null) Channels(tv, s) else Preferences(tv, s, address, pin)
                Panel.Quick -> Quick(tv, s)
                Panel.Settings -> Preferences(tv, s, address, pin)
            }
            if (tv.digits.isNotEmpty()) Label(tv.digits, Modifier.align(Alignment.TopStart).padding(32.dp), 36)
        }
    }
}
