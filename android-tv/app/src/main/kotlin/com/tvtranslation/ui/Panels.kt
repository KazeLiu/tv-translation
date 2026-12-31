package com.tvtranslation.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import com.tvtranslation.data.*
import com.tvtranslation.translation.Subtitle
import com.tvtranslation.system.Journal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val modes = listOf("上译下原", "上原下译", "仅译文", "仅原文")
private val languages = linkedMapOf("auto" to "自动", "ja" to "日语", "en" to "英语", "ko" to "韩语", "yue" to "粤语", "zh" to "中文", "fr" to "法语", "de" to "德语")
private val targets = listOf("zh-CN", "zh-TW", "en", "ja", "ko")
private val aspects = listOf("原始", "16:9", "4:3", "拉伸")
private val spacing = Arrangement.spacedBy(10.dp)
private val dateFormat = DateTimeFormatter.ofPattern("MM/dd  HH:mm").withZone(ZoneId.systemDefault())
private fun Boolean.label() = if (this) "开" else "关"

@Composable
fun Channels(tv: Tv, s: Settings) {
    val active = tv.station ?: return
    val groups = remember(tv.stations) { listOf("★ 收藏") + tv.stations.map { it.group }.distinct() }
    var group by remember { mutableStateOf(active.group) }
    var preview by remember { mutableStateOf(active) }
    val rows = remember(group, s.favorites, tv.stations) {
        tv.stations.withIndex().filter { (_, ch) ->
            if (group == groups.first()) ch.key in s.favorites else ch.group == group
        }
    }
    val selected = rows.indexOfFirst { it.index == tv.index }.coerceAtLeast(0)
    val groupPos = groups.indexOf(group).coerceAtLeast(0)

    @Composable fun category(name: String) {
        Chip(name, selected = group == name) {
            group = name
            preview = if (name == groups.first()) tv.stations.firstOrNull { it.key in s.favorites } ?: active
                else tv.stations.first { it.group == name }
        }
    }
    @Composable fun channel(item: IndexedValue<Station>) {
        val station = item.value
        val favorite = station.key in s.favorites
        val programme = tv.guide[station.key]?.firstOrNull { tv.now in it.start until it.end }
        Tile(Modifier.width(214.dp).onFocusChanged { if (it.isFocused) preview = station },
            selected = station == active, initial = station == active && group == active.group,
            onLong = {
                tv.edit {
                    it.copy(favorites = if (favorite) it.favorites - station.key else it.favorites + station.key)
                }
            }, click = {
                if (tv.index != item.index) tv.select(item.index, s)
                tv.panel = Panel.None
            }) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = spacing) {
                Logo(station)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val badge = (if (favorite) "★ " else "") + (if (s.translation[station.key]?.enabled == true) "译 " else "")
                    Label("${item.index + 1}   $badge${station.name}", color = if (favorite) Gold else Snow)
                    Label(programme?.title ?: "暂无节目单", size = 12, color = Muted)
                    if (programme != null) Timeline(programme, tv.now)
                }
            }
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = if (s.classic) Alignment.CenterStart else Alignment.BottomStart) {
        if (s.classic) {
            Row(Modifier.fillMaxHeight(.91f).padding(horizontal = 20.dp).background(PanelColor, CardShape)
                .padding(12.dp), horizontalArrangement = spacing) {
                LazyColumn(Modifier.width(138.dp), state = rememberLazyListState(groupPos),
                    verticalArrangement = spacing) { items(groups) { category(it) } }
                key(group) {
                    LazyColumn(Modifier.width(226.dp), state = rememberLazyListState(selected),
                        contentPadding = PaddingValues(6.dp), verticalArrangement = spacing) {
                        if (rows.isEmpty()) item { Label("长按频道即可收藏") }
                        items(rows) { channel(it) }
                    }
                }
                val guide = tv.guide[preview.key].orEmpty()
                if (guide.isNotEmpty()) key(preview.key) {
                    val start = guide.indexOfFirst { it.end > tv.now }.coerceAtLeast(0)
                    LazyColumn(Modifier.width(235.dp), state = rememberLazyListState(start), verticalArrangement = spacing) {
                        items(guide) { entry ->
                            Column(Modifier.fillMaxWidth().background(
                                if (tv.now in entry.start until entry.end) PanelColor else Night, CardShape
                            ).focusable().padding(12.dp)) {
                                Label(dateFormat.format(Instant.ofEpochMilli(entry.start)), size = 12, color = Cyan)
                                Label(entry.title)
                            }
                        }
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().background(Shade).padding(top = 46.dp, bottom = 22.dp),
                verticalArrangement = spacing) {
                LazyRow(state = rememberLazyListState(groupPos), horizontalArrangement = spacing,
                    contentPadding = PaddingValues(horizontal = 32.dp, vertical = 4.dp)) {
                    items(groups) { category(it) }
                }
                key(group) {
                    LazyRow(state = rememberLazyListState(selected), horizontalArrangement = spacing,
                        contentPadding = PaddingValues(horizontal = 32.dp, vertical = 6.dp)) {
                        if (rows.isEmpty()) item { Label("长按频道即可收藏") }
                        items(rows) { channel(it) }
                    }
                }
            }
        }
    }
}

@Composable
private fun TranslationControls(tv: Tv, s: Settings, initial: Boolean) {
    val station = tv.station ?: return
    val pref = s.translation[station.key] ?: Translation()
    fun change(value: Translation) {
        tv.edit { it.copy(translation = it.translation + (station.key to value)) }
    }
    Chip("译  实时翻译 · ${pref.enabled.label()}", initial, pref.enabled) {
        if (!pref.enabled && (s.ws.isBlank() || s.token.isBlank())) tv.panel = Panel.Settings
        else change(pref.copy(enabled = !pref.enabled))
    }
    val options = languages.keys.toList()
    val detected = if (pref.source == "auto" && pref.detected.isNotEmpty()) " (${pref.detected})" else ""
    Chip("源语言 · ${languages[pref.source]}$detected") {
        change(pref.copy(source = options[(options.indexOf(pref.source) + 1) % options.size], detected = ""))
    }
    Chip("目标 · ${s.target}") { tv.edit { it.copy(target = targets[(targets.indexOf(it.target) + 1) % targets.size]) } }
}

@Composable
fun Quick(tv: Tv, s: Settings) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
        Row(Modifier.fillMaxWidth().background(Shade).horizontalScroll(rememberScrollState())
            .padding(start = 30.dp, end = 30.dp, top = 60.dp, bottom = 32.dp), horizontalArrangement = spacing) {
            TranslationControls(tv, s, true)
            tv.station?.let { station ->
                Chip("线路 ${tv.line + 1}/${station.routes.size}") { tv.select(tv.index, s, tv.line + 1) }
            }
            Chip("画面 · ${aspects[s.aspect]}") { tv.edit { it.copy(aspect = (it.aspect + 1) % 4) } }
            Chip("字幕 · ${modes[s.mode]}") { tv.edit { it.copy(mode = (it.mode + 1) % 4) } }
            CaptionPosition(tv, s)
            Chip("清除缓存") { tv.clear(); tv.panel = Panel.None }
            Chip("⚙  更多设置", initial = tv.station == null) { tv.panel = Panel.Settings }
        }
    }
}

@Composable
private fun CaptionPosition(tv: Tv, s: Settings) {
    Chip("字幕距底部 · ${s.captionBottom}%") {
        tv.edit { it.copy(captionBottom = if (it.captionBottom >= 45) 5 else (it.captionBottom / 5 + 1) * 5) }
    }
}

@Composable
fun Preferences(tv: Tv, s: Settings, address: String?, pin: String) {
    val categories = listOf("翻译与字幕", "直播与节目单", "画面与操作", "应用与调试", "手机配置")
    var category by remember { mutableIntStateOf(if (s.playlist.isEmpty() || s.ws.isEmpty()) 4 else 0) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Row(Modifier.fillMaxSize(.88f).background(Night.copy(alpha = .92f), CardShape).padding(22.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.weight(.32f).verticalScroll(rememberScrollState()), verticalArrangement = spacing) {
                Label("视译直播", size = 23)
                categories.forEachIndexed { index, name ->
                    Tile(Modifier.fillMaxWidth(), initial = index == category, selected = index == category,
                        click = { category = index }) { Label(name, color = if (index == category) Cyan else Snow) }
                }
            }
            key(category) {
                Column(Modifier.weight(.68f).verticalScroll(rememberScrollState()), verticalArrangement = spacing) {
                    when (category) {
                        0 -> {
                            Box(Modifier.fillMaxWidth().background(PanelColor, CardShape).padding(12.dp),
                                contentAlignment = Alignment.Center) {
                                Caption(s, Subtitle(text = "Good evening.", translated = "晚上好。", committed = true))
                            }
                            TranslationControls(tv, s, false)
                            Chip("双语顺序 · ${modes[s.mode]}") { tv.edit { it.copy(mode = (it.mode + 1) % 4) } }
                            Chip("字幕字号 · ${s.size}") { tv.edit { it.copy(size = if (it.size >= 42) 14 else it.size + 2) } }
                            CaptionPosition(tv, s)
                            Chip("背景 · ${s.background}%") { tv.edit { it.copy(background = if (it.background > 90) 0 else it.background + 10) } }
                            Chip("描边 · ${s.outline}") { tv.edit { it.copy(outline = (it.outline + 1) % 6) } }
                            Chip("连接翻译服务") { category = 4 }
                        }
                        1 -> {
                            Chip("精简频道 · ${s.simplify.label()}") { tv.edit { it.copy(simplify = !it.simplify) } }
                            Chip("刷新直播源和节目单") { tv.clear() }
                            Label("直播源 · 长按删除历史", color = Cyan)
                            s.sources.forEach { url ->
                                Chip(url, selected = s.playlist == url, onLong = {
                                    tv.edit { it.copy(sources = it.sources - url) }
                                }) { tv.edit { it.copy(playlist = url) } }
                            }
                            Label("节目单 · 长按删除历史", color = Cyan)
                            s.guides.forEach { url ->
                                Chip(url, selected = s.epg == url, onLong = {
                                    tv.edit { it.copy(guides = it.guides - url) }
                                }) { tv.edit { it.copy(epg = url) } }
                            }
                            Chip("扫码添加地址") { category = 4 }
                        }
                        2 -> {
                            Chip("经典三栏 · ${s.classic.label()}") { tv.edit { it.copy(classic = !it.classic) } }
                            Chip("换台反转 · ${s.reverse.label()}") { tv.edit { it.copy(reverse = !it.reverse) } }
                            Chip("画面比例 · ${aspects[s.aspect]}") { tv.edit { it.copy(aspect = (it.aspect + 1) % 4) } }
                            val clocks = listOf("隐藏", "常显", "整点", "半点")
                            Chip("时钟 · ${clocks[s.clock]}") { tv.edit { it.copy(clock = (it.clock + 1) % 4) } }
                            Chip("界面密度 · ${s.density}%") { tv.edit { it.copy(density = if (it.density == 120) 80 else it.density + 10) } }
                            Chip("字体缩放 · ${s.font}%") { tv.edit { it.copy(font = if (it.font == 120) 80 else it.font + 10) } }
                        }
                        3 -> {
                            val log by Journal.entries.collectAsState()
                            Chip(if (s.releaseApi.isEmpty()) "扫码设置更新地址" else "检查更新") {
                                if (s.releaseApi.isEmpty()) category = 4 else tv.checkUpdate++
                            }
                            Chip("新版本强提醒 · ${s.strongReminder.label()}") {
                                tv.edit { it.copy(strongReminder = !it.strongReminder) }
                            }
                            Chip("开机启动 · ${s.boot.label()}") { tv.edit { it.copy(boot = !it.boot) } }
                            Chip("后台画中画 · ${s.pip.label()}") { tv.edit { it.copy(pip = !it.pip) } }
                            Chip("帧率与播放器信息 · ${s.debug.label()}") { tv.edit { it.copy(debug = !it.debug) } }
                            Chip("清除缓存") { tv.clear() }
                            Label("运行日志", color = Cyan)
                            log.forEach { Label(it, Modifier.focusable(), 13, Muted) }
                        }
                        4 -> Pairing(address, pin, "扫码配置直播源和翻译服务")
                    }
                }
            }
        }
    }
}
