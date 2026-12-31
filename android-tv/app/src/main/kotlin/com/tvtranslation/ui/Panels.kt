package com.tvtranslation.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tvtranslation.data.*
import com.tvtranslation.system.Journal
import com.tvtranslation.translation.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val modes = listOf("上译下原", "上原下译", "仅译文", "仅原文")
private val aspects = listOf("原始", "16:9", "4:3", "拉伸")
private val clocks = listOf("隐藏", "常显", "整点", "半点")
private val cacheOptions = listOf(0, 6, 12, 24, 48, 72)
private val spacing = Arrangement.spacedBy(10.dp)
private val dateFormat = DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(ZoneId.systemDefault())
private val shortTimeFormat = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

@Composable
private fun PanelBackdrop(
    autoClose: Boolean,
    paused: Boolean = false,
    onDismiss: () -> Unit,
    contentAlignment: Alignment = Alignment.BottomStart,
    content: @Composable BoxScope.(onActivity: () -> Unit) -> Unit,
) {
    var activityTick by remember { mutableIntStateOf(0) }
    val ping: () -> Unit = { activityTick++ }

    if (autoClose) {
        LaunchedEffect(activityTick, paused) {
            if (paused) return@LaunchedEffect
            delay(15000)
            onDismiss()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent {
                ping()
                false
            }
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onDismiss() })
            },
        contentAlignment = contentAlignment,
    ) {
        content(ping)
    }
}

private fun Modifier.absorbPanelTaps(onActivity: () -> Unit): Modifier =
    pointerInput(Unit) {
        detectTapGestures(onTap = { onActivity() })
    }

@Composable
fun Channels(tv: Tv, s: Settings) {
    val active = tv.station ?: return
    val groups = remember(tv.stations) { listOf("★ 收藏") + tv.stations.map { it.group }.distinct() }
    val groupCounts = remember(tv.stations, s.favorites) {
        buildMap {
            put("★ 收藏", tv.stations.count { it.key in s.favorites })
            tv.stations.groupingBy { it.group }.eachCount().forEach { (k, v) -> put(k, v) }
        }
    }
    var group by remember { mutableStateOf(active.group) }
    var preview by remember { mutableStateOf(active) }
    var initialFocusDone by remember { mutableStateOf(false) }

    val rows = remember(group, s.favorites, tv.stations) {
        tv.stations.withIndex().filter { (_, ch) ->
            if (group == groups.first()) ch.key in s.favorites else ch.group == group
        }
    }
    val selected = rows.indexOfFirst { it.index == tv.index }.coerceAtLeast(0)
    val groupPos = groups.indexOf(group).coerceAtLeast(0)
    val activeProg = tv.guide[active.key]?.firstOrNull { tv.now in it.start until it.end }

    PanelBackdrop(
        autoClose = true,
        paused = tv.showSearch || tv.showRoutePicker,
        onDismiss = { tv.panel = Panel.None },
        contentAlignment = Alignment.BottomStart,
    ) { onActivity ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val compact = maxWidth < 640.dp
            val useClassic = s.classic && !compact

            @Composable
            fun categoryChip(name: String, switchOnFocus: Boolean) {
                val count = groupCounts[name] ?: 0
                val isFavoriteGroup = name == groups.first()
                fun selectGroup() {
                    onActivity()
                    if (group != name) {
                        group = name
                        preview = if (isFavoriteGroup) {
                            tv.stations.firstOrNull { it.key in s.favorites } ?: active
                        } else {
                            tv.stations.firstOrNull { it.group == name } ?: active
                        }
                    }
                }
                Chip(
                    text = "$name ($count)",
                    selected = group == name,
                    accentColor = if (isFavoriteGroup) Gold else Cyan,
                    modifier = if (useClassic) Modifier.fillMaxWidth() else Modifier,
                    onFocus = if (switchOnFocus) ({ selectGroup() }) else null,
                    click = { selectGroup() },
                )
            }

            @Composable
            fun channelCard(item: IndexedValue<Station>, fillWidth: Boolean) {
                val station = item.value
                val favorite = station.key in s.favorites
                val translated = s.translation[station.key]?.enabled == true
                val programme = tv.guide[station.key]?.firstOrNull { tv.now in it.start until it.end }
                val shouldInitialFocus = !initialFocusDone && station == active && group == active.group

                Tile(
                    modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier.width(236.dp),
                    selected = station == active,
                    initial = shouldInitialFocus,
                    accentColor = if (favorite) Gold else Cyan,
                    onFocus = {
                        onActivity()
                        initialFocusDone = true
                        preview = station
                    },
                    onLong = {
                        onActivity()
                        tv.toggleFavorite(station, s)
                    },
                    click = {
                        onActivity()
                        if (tv.index != item.index) tv.select(item.index, s)
                        tv.panel = Panel.None
                    },
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = spacing,
                    ) {
                        Logo(station, size = 38.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Label(
                                    "${item.index + 1}",
                                    size = 12,
                                    color = if (station == active) Cyan else Muted,
                                    weight = FontWeight.SemiBold,
                                )
                                Label(
                                    station.name,
                                    modifier = Modifier.weight(1f, fill = false),
                                    size = 14,
                                    color = if (favorite) Gold else Snow,
                                    weight = if (station == active) FontWeight.SemiBold else FontWeight.Medium,
                                )
                                if (favorite) Label("★", size = 12, color = Gold)
                                if (translated) Badge("译", color = Gold)
                            }
                            Label(programme?.title ?: "${station.routes.size} 条线路", size = 12, color = Muted)
                            if (programme != null) Timeline(programme, tv.now)
                        }
                    }
                }
            }

            if (useClassic) {
                Column(
                    Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxHeight(0.92f)
                        .padding(horizontal = 20.dp)
                        .absorbPanelTaps(onActivity)
                        .clip(RoundedCornerShape(18.dp))
                        .background(PanelColor)
                        .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Label("频道列表", size = 17, weight = FontWeight.SemiBold)
                        Badge("${tv.stations.size} 台", color = Subtle)
                        Spacer(Modifier.width(8.dp))
                        Chip("搜索") { tv.showSearch = true }
                        Chip("快捷") { tv.panel = Panel.Quick }
                        Chip("设置") { tv.openSettings(0) }
                        Chip("关闭") { tv.panel = Panel.None }
                    }

                    Row(Modifier.weight(1f), horizontalArrangement = spacing) {
                        LazyColumn(
                            Modifier.width(158.dp).fillMaxHeight(),
                            state = rememberLazyListState(groupPos),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(groups, key = { it }) { categoryChip(it, switchOnFocus = true) }
                        }

                        key(group) {
                            LazyColumn(
                                Modifier.width(248.dp).fillMaxHeight(),
                                state = rememberLazyListState(selected),
                                contentPadding = PaddingValues(horizontal = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (rows.isEmpty()) {
                                    item {
                                        Box(Modifier.fillMaxWidth().padding(16.dp)) {
                                            Label("长按频道或在快捷菜单中收藏", size = 13, color = Muted, maxLines = 2)
                                        }
                                    }
                                }
                                items(rows, key = { it.value.key }) { channelCard(it, fillWidth = true) }
                            }
                        }

                        val guide = tv.guide[preview.key].orEmpty()
                        if (guide.isNotEmpty()) {
                            key(preview.key) {
                                val start = guide.indexOfFirst { it.end > tv.now }.coerceAtLeast(0)
                                Column(Modifier.width(248.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Label("${preview.name} · 节目单", size = 13, color = Cyan, weight = FontWeight.SemiBold)
                                    LazyColumn(
                                        Modifier.weight(1f),
                                        state = rememberLazyListState(start),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        items(guide) { entry ->
                                            val live = tv.now in entry.start until entry.end
                                            Tile(
                                                modifier = Modifier.fillMaxWidth(),
                                                selected = live,
                                                accentColor = if (live) Emerald else Cyan,
                                                onFocus = onActivity,
                                                click = onActivity,
                                            ) {
                                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    Row(
                                                        Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        Label(
                                                            "${dateFormat.format(Instant.ofEpochMilli(entry.start))} - ${shortTimeFormat.format(Instant.ofEpochMilli(entry.end))}",
                                                            size = 11,
                                                            color = if (live) Emerald else Cyan,
                                                        )
                                                        if (live) Badge("直播中", color = Emerald)
                                                    }
                                                    Label(entry.title, size = 13, color = Snow, maxLines = 2)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // Modern bottom panel (landscape TV) / responsive vertical channel drawer (portrait phone)
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .then(if (compact) Modifier.fillMaxHeight(0.68f) else Modifier)
                        .absorbPanelTaps(onActivity)
                        .background(Shade)
                        .padding(top = if (compact) 20.dp else 36.dp, bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = if (compact) 16.dp else 32.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Logo(active, size = 40.dp)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Badge((tv.index + 1).toString().padStart(2, '0'), color = Cyan)
                                    Label(active.name, size = 18, weight = FontWeight.SemiBold)
                                    if (tv.quality.isNotEmpty() && !compact) Badge(tv.quality, color = Subtle)
                                }
                                Label(
                                    activeProg?.title?.let { "正在播出：$it" }
                                        ?: "线路 ${tv.line + 1}/${active.routes.size} · 长按频道可收藏",
                                    size = 12,
                                    color = Subtle,
                                )
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Chip("搜索") { tv.showSearch = true }
                            Chip("快捷") { tv.panel = Panel.Quick }
                            if (!compact) Chip("设置") { tv.openSettings(0) }
                            Chip("关闭") { tv.panel = Panel.None }
                        }
                    }

                    LazyRow(
                        state = rememberLazyListState(groupPos),
                        horizontalArrangement = spacing,
                        contentPadding = PaddingValues(horizontal = if (compact) 16.dp else 32.dp, vertical = 2.dp),
                    ) {
                        items(groups, key = { it }) { categoryChip(it, switchOnFocus = false) }
                    }

                    key(group) {
                        if (compact) {
                            LazyColumn(
                                Modifier.weight(1f).fillMaxWidth(),
                                state = rememberLazyListState(selected),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (rows.isEmpty()) {
                                    item {
                                        Label("长按频道或在快捷菜单中收藏", Modifier.padding(12.dp), color = Muted)
                                    }
                                }
                                items(rows, key = { it.value.key }) { channelCard(it, fillWidth = true) }
                            }
                        } else {
                            LazyRow(
                                state = rememberLazyListState(selected),
                                horizontalArrangement = spacing,
                                contentPadding = PaddingValues(horizontal = 32.dp, vertical = 6.dp),
                            ) {
                                if (rows.isEmpty()) {
                                    item {
                                        Label("长按频道或在快捷菜单中收藏", Modifier.padding(vertical = 12.dp), color = Muted)
                                    }
                                }
                                items(rows, key = { it.value.key }) { channelCard(it, fillWidth = false) }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun toggleChannelTranslation(tv: Tv, s: Settings, station: Station, onRequireConfig: () -> Unit) {
    val pref = s.translation[station.key] ?: Translation()
    if (!pref.enabled && (s.ws.isBlank() || s.token.isBlank())) {
        tv.toast("请先配置翻译服务地址和访问令牌")
        onRequireConfig()
    } else {
        val next = !pref.enabled
        tv.edit { it.copy(translation = it.translation + (station.key to pref.copy(enabled = next))) }
        tv.toast(if (next) "已开启实时翻译 · ${station.name}" else "已关闭实时翻译")
    }
}

@Composable
fun Quick(tv: Tv, s: Settings) {
    val station = tv.station
    val pref = station?.let { s.translation[it.key] } ?: Translation()
    val sub = tv.subtitleSnapshot
    val sourceKeys = remember { sourceLanguages.keys.toList() }
    val targetKeys = remember { targetLanguages.keys.toList() }

    PanelBackdrop(
        autoClose = true,
        paused = tv.showRoutePicker,
        onDismiss = { tv.panel = Panel.None },
        contentAlignment = Alignment.BottomStart,
    ) { onActivity ->
        Column(
            Modifier
                .fillMaxWidth()
                .absorbPanelTaps(onActivity)
                .background(Shade)
                .padding(top = 42.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (station != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 28.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Logo(station, size = 34.dp)
                        Label(station.name, size = 17, weight = FontWeight.SemiBold)
                        Badge("线路 ${tv.line + 1}/${station.routes.size}", color = Subtle)
                        if (tv.quality.isNotEmpty()) Badge(tv.quality, color = Cyan)
                    }
                    if (pref.enabled && sub != null) {
                        val color = when (sub.status) {
                            "识别中" -> Emerald
                            "检测中", "连接中", "离线重连" -> Gold
                            else -> Coral
                        }
                        val detail = buildString {
                            append(sub.status)
                            if (sub.lang.isNotEmpty()) append(" · ${languageLabel(sub.lang)}")
                            if (sub.asr > 0) append(" · ${sub.asr}ms")
                        }
                        Badge(detail, color = color)
                    }
                }
            }

            LazyRow(
                horizontalArrangement = spacing,
                contentPadding = PaddingValues(horizontal = 28.dp, vertical = 4.dp),
            ) {
                if (station != null) {
                    item {
                        Chip(
                            text = "译  实时翻译 · ${if (pref.enabled) "开" else "关"}",
                            initial = true,
                            selected = pref.enabled,
                            accentColor = if (pref.enabled) Emerald else Cyan,
                            onFocus = onActivity,
                        ) {
                            onActivity()
                            toggleChannelTranslation(tv, s, station) { tv.openSettings(0) }
                        }
                    }
                    item {
                        val detected = if (pref.source == "auto" && pref.detected.isNotEmpty()) {
                            "(${languageLabel(pref.detected)})"
                        } else ""
                        Chip("源语言 · ${languageLabel(pref.source)}$detected", onFocus = onActivity) {
                            onActivity()
                            val next = sourceKeys[(sourceKeys.indexOf(pref.source) + 1) % sourceKeys.size]
                            tv.edit {
                                it.copy(translation = it.translation + (station.key to pref.copy(source = next, detected = "")))
                            }
                            tv.toast("源语言已切换为 ${languageLabel(next)}")
                        }
                    }
                    item {
                        Chip("目标 · ${languageLabel(s.target)}", onFocus = onActivity) {
                            onActivity()
                            val next = targetKeys[(targetKeys.indexOf(s.target) + 1) % targetKeys.size]
                            tv.edit { it.copy(target = next) }
                            tv.toast("目标语言已切换为 ${languageLabel(next)}")
                        }
                    }
                    item {
                        Chip("模型 · ${translationModels[s.translationModel]}", onFocus = onActivity) {
                            onActivity()
                            tv.edit { it.copy(translationModel = nextTranslationModel(it.translationModel)) }
                        }
                    }
                    item {
                        val isFav = station.key in s.favorites
                        Chip(
                            text = if (isFav) "★ 已收藏" else "☆ 收藏频道",
                            selected = isFav,
                            accentColor = Gold,
                            onFocus = onActivity,
                        ) {
                            onActivity()
                            tv.toggleFavorite(station, s)
                        }
                    }
                    item {
                        val routeLabel = if (station.routes.size > 1) {
                            "切换线路 (${tv.line + 1}/${station.routes.size})"
                        } else {
                            "刷新播放"
                        }
                        Chip(routeLabel, onFocus = onActivity) {
                            onActivity()
                            if (station.routes.size > 1) {
                                tv.showRoutePicker = true
                            } else {
                                tv.retryPlayback()
                                tv.panel = Panel.None
                            }
                        }
                    }
                }
                item {
                    Chip("画面 · ${aspects[s.aspect]}", onFocus = onActivity) {
                        onActivity()
                        val next = (s.aspect + 1) % aspects.size
                        tv.edit { it.copy(aspect = next) }
                        tv.toast("画面比例：${aspects[next]}")
                    }
                }
                item {
                    Chip("字幕 · ${modes[s.mode]}", onFocus = onActivity) {
                        onActivity()
                        val next = (s.mode + 1) % modes.size
                        tv.edit { it.copy(mode = next) }
                        tv.subtitlePreviewTick++
                    }
                }
                item {
                    val isTop = s.captionAlign == 1
                    Chip("对齐 · ${if (isTop) "顶部" else "底部"}", onFocus = onActivity) {
                        onActivity()
                        val next = if (isTop) 0 else 1
                        tv.edit { it.copy(captionAlign = next) }
                        tv.toast(if (next == 1) "字幕已切换为顶部对齐" else "字幕已切换为底部对齐")
                        tv.subtitlePreviewTick++
                    }
                }
                item {
                    val isTop = s.captionAlign == 1
                    val pct = if (isTop) s.captionTop else s.captionBottom
                    Chip("${if (isTop) "字幕距顶部" else "字幕距底部"} · $pct%", onFocus = onActivity) {
                        onActivity()
                        val next = if (pct >= 45) 5 else (pct / 5 + 1) * 5
                        tv.edit {
                            if (isTop) it.copy(captionTop = next) else it.copy(captionBottom = next)
                        }
                        tv.subtitlePreviewTick++
                    }
                }
                if (station != null && station.routes.size > 1) {
                    item {
                        Chip("刷新播放", onFocus = onActivity) {
                            onActivity()
                            tv.retryPlayback()
                            tv.panel = Panel.None
                        }
                    }
                }
                item {
                    Chip("搜索频道", onFocus = onActivity) {
                        onActivity()
                        tv.showSearch = true
                    }
                }
                item {
                    Chip("更多设置", initial = station == null, onFocus = onActivity) {
                        onActivity()
                        tv.openSettings(0)
                    }
                }
                item {
                    Chip("关闭", onFocus = onActivity) { tv.panel = Panel.None }
                }
            }
        }
    }
}

@Composable
fun Preferences(tv: Tv, s: Settings, address: String?, pin: String) {
    val categories = listOf(
        "翻译与字幕",
        "直播与节目单",
        "画面与操作",
        "网络与代理",
        "应用与调试",
        "手机扫码配置",
    )
    var category by remember(tv.settingsCategory) {
        mutableIntStateOf(tv.settingsCategory.coerceIn(0, categories.lastIndex))
    }
    val scope = rememberCoroutineScope()
    var probeBusy by remember { mutableStateOf(false) }
    var probeStatus by remember { mutableStateOf("") }
    var previewStatus by remember(s.ws, s.translationModel, s.token) { mutableStateOf("") }
    var previewBusy by remember { mutableStateOf(false) }
    val sourceKeys = remember { sourceLanguages.keys.toList() }
    val targetKeys = remember { targetLanguages.keys.toList() }

    PanelBackdrop(
        autoClose = false,
        onDismiss = { tv.panel = Panel.None },
        contentAlignment = Alignment.Center,
    ) { onActivity ->
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val compact = maxWidth < 640.dp

            @Composable
            fun categoryDetail(modifier: Modifier) {
                key(category) {
                    Column(
                        modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        when (category) {
                            0 -> {
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(CardShape)
                                        .background(Night)
                                        .border(1.dp, Color.White.copy(alpha = 0.08f), CardShape)
                                        .padding(14.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Label("滚动字幕实时预览", size = 12, color = Muted)
                                        Badge(
                                            if (s.captionAlign == 1) "顶部对齐 · 距顶 ${s.captionTop}%"
                                            else "底部对齐 · 距底 ${s.captionBottom}%",
                                            color = Cyan,
                                        )
                                    }
                                    Caption(
                                        s = s,
                                        cues = listOf(
                                            SubtitleCue(
                                                segment = 1L,
                                                text = "Good evening, welcome to the live broadcast.",
                                                translated = "晚上好，欢迎收看实时双语直播。",
                                                committed = true,
                                            ),
                                            SubtitleCue(
                                                segment = 2L,
                                                text = "Captions update live and roll upward smoothly…",
                                                translated = "新字幕会动态变化，并推动旧字幕向上滚动消失…",
                                                committed = false,
                                            ),
                                        ),
                                        resetKey = "settings-preview",
                                    )
                                }

                                tv.station?.let { st ->
                                    val pref = s.translation[st.key] ?: Translation()
                                    SettingRow(
                                        title = "当前频道实时翻译",
                                        subtitle = "当前频道：${st.name}（开关即时生效，无需重新缓冲）",
                                        checked = pref.enabled,
                                    ) {
                                        toggleChannelTranslation(tv, s, st) { category = 0 }
                                    }
                                    val detected = if (pref.source == "auto" && pref.detected.isNotEmpty()) {
                                        "（已识别：${languageLabel(pref.detected)}）"
                                    } else ""
                                    SettingRow(
                                        title = "当前频道源语言",
                                        subtitle = "选择节目原始语种，自动模式会采样约 2 秒人声判别$detected",
                                        value = languageLabel(pref.source),
                                    ) {
                                        val next = sourceKeys[(sourceKeys.indexOf(pref.source) + 1) % sourceKeys.size]
                                        tv.edit {
                                            it.copy(translation = it.translation + (st.key to pref.copy(source = next, detected = "")))
                                        }
                                    }
                                }

                                SettingRow(
                                    title = "翻译服务地址 (WebSocket)",
                                    subtitle = s.ws.ifBlank { "未配置，点击直接在设备上输入（或去“手机扫码配置”）" },
                                    value = if (s.ws.isBlank()) "未设置" else "编辑",
                                ) {
                                    tv.activeInput = InputDialogRequest(
                                        title = "翻译服务地址",
                                        hint = "填入后端 WebSocket 地址，例如 ws://192.168.1.2:18080/ws/translate",
                                        placeholder = "ws://192.168.1.2:18080/ws/translate",
                                        initialValue = s.ws,
                                    ) { value ->
                                        if (value.isNotEmpty() && backendUrl(value) == null) {
                                            "地址需以 ws:// 或 wss:// 开头且格式正确"
                                        } else {
                                            tv.edit { it.copy(ws = value) }
                                            tv.toast("已保存翻译服务地址")
                                            null
                                        }
                                    }
                                }

                                SettingRow(
                                    title = "服务访问令牌 (AUTH_TOKEN)",
                                    subtitle = if (s.token.isNotEmpty()) "已配置令牌，点击修改或清空" else "未配置，开启实时翻译前需填写",
                                    value = if (s.token.isNotEmpty()) "已设置" else "未设置",
                                ) {
                                    tv.activeInput = InputDialogRequest(
                                        title = "服务访问令牌",
                                        hint = "对应服务端 docker/.env 中的 AUTH_TOKEN",
                                        placeholder = "输入 AUTH_TOKEN",
                                        initialValue = s.token,
                                        isSecret = true,
                                    ) { value ->
                                        tv.edit { it.copy(token = value) }
                                        tv.toast(if (value.isEmpty()) "已清空访问令牌" else "已保存访问令牌")
                                        null
                                    }
                                }

                                SettingRow(
                                    title = if (probeBusy) "正在检测翻译服务…" else "测试翻译服务连通性",
                                    subtitle = probeStatus.ifEmpty { "向后端 /healthz 发起探测，查看延迟与已安装的语言模型" },
                                    value = if (probeBusy) "检测中" else "测试",
                                ) {
                                    if (probeBusy) return@SettingRow
                                    if (s.ws.isBlank()) {
                                        tv.toast("请先填写翻译服务地址")
                                        return@SettingRow
                                    }
                                    probeBusy = true
                                    probeStatus = "正在连接 ${s.ws}…"
                                    scope.launch {
                                        try {
                                            val health = probeTranslationBackend(s.ws, s.network)
                                            val langs = health.languages.joinToString(" / ").ifEmpty { "无" }
                                            val loaded = health.loadedModels.joinToString(" / ").ifEmpty { "按需加载" }
                                            probeStatus = "连接成功 · ${health.latencyMs}ms · 识别 $langs · 已加载 $loaded" +
                                                health.translationStatus.takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty()
                                            tv.toast("服务连通 · ${health.latencyMs}ms")
                                        } catch (e: IOException) {
                                            probeStatus = "连接失败：${e.message ?: "无法到达服务端"}"
                                            tv.toast(probeStatus)
                                        } finally {
                                            probeBusy = false
                                        }
                                    }
                                }

                                SettingRow(
                                    title = "默认目标语言",
                                    subtitle = "译文输出语言（仅原文听写模式不请求翻译）",
                                    value = languageLabel(s.target),
                                ) {
                                    val next = targetKeys[(targetKeys.indexOf(s.target) + 1) % targetKeys.size]
                                    tv.edit { it.copy(target = next) }
                                }

                                SettingRow(
                                    title = "翻译模型",
                                    subtitle = "自动模式优先使用英译中专项包。选定模型需已在服务器下载",
                                    value = translationModels[s.translationModel] ?: "自动",
                                ) {
                                    tv.edit { it.copy(translationModel = nextTranslationModel(it.translationModel)) }
                                }

                                SettingRow(
                                    title = "加载并试译英语",
                                    subtitle = previewStatus.ifEmpty { "The next train arrives at noon." },
                                    value = if (previewBusy) "加载中" else "试译",
                                ) {
                                    if (previewBusy) return@SettingRow
                                    previewBusy = true
                                    scope.launch {
                                        try {
                                            previewStatus = previewEnglish(s)
                                        } catch (e: IOException) {
                                            previewStatus = e.message ?: "试译失败"
                                        } finally {
                                            previewBusy = false
                                        }
                                    }
                                }

                                SettingRow(
                                    title = "双语显示顺序",
                                    subtitle = "中文节目推荐选“仅原文”，外语节目推荐“上译下原”",
                                    value = modes[s.mode],
                                ) {
                                    tv.edit { it.copy(mode = (it.mode + 1) % modes.size) }
                                }

                                SettingRow(
                                    title = "主字幕字号",
                                    subtitle = "独立于界面字体缩放，步进 2sp",
                                    value = "${s.size}sp",
                                ) {
                                    tv.edit { it.copy(size = if (it.size >= 42) 14 else it.size + 2) }
                                }

                                SettingRow(
                                    title = "字幕对齐位置",
                                    subtitle = "支持顶部对齐或底部对齐，均采用动态向上滚动消失效果",
                                    value = if (s.captionAlign == 1) "顶部对齐" else "底部对齐",
                                ) {
                                    tv.edit { it.copy(captionAlign = if (it.captionAlign == 1) 0 else 1) }
                                }

                                val isTopAlign = s.captionAlign == 1
                                val edgePct = if (isTopAlign) s.captionTop else s.captionBottom
                                SettingRow(
                                    title = if (isTopAlign) "字幕距屏幕顶部" else "字幕距屏幕底部",
                                    subtitle = if (isTopAlign) {
                                        "默认 8%，可微调以避开台标或顶部信息栏，范围 5% ~ 45%"
                                    } else {
                                        "默认 25% 以避开新闻底部滚动条，范围 5% ~ 45%"
                                    },
                                    value = "$edgePct%",
                                ) {
                                    val next = if (edgePct >= 45) 5 else (edgePct / 5 + 1) * 5
                                    tv.edit {
                                        if (isTopAlign) it.copy(captionTop = next) else it.copy(captionBottom = next)
                                    }
                                }

                                SettingRow(
                                    title = "字幕背景不透明度",
                                    subtitle = "调高可增强亮画面下的字幕可读性",
                                    value = "${s.background}%",
                                ) {
                                    tv.edit { it.copy(background = if (it.background >= 90) 0 else it.background + 10) }
                                }

                                SettingRow(
                                    title = "字幕描边粗细",
                                    subtitle = "0 为无描边，推荐 2",
                                    value = "${s.outline}",
                                ) {
                                    tv.edit { it.copy(outline = (it.outline + 1) % 6) }
                                }
                            }

                            1 -> {
                                SettingRow(
                                    title = "直播源地址 (M3U / TVBox)",
                                    subtitle = s.playlist.ifBlank { "未配置，点击输入订阅链接" },
                                    value = if (s.playlist.isBlank()) "未设置" else "编辑",
                                ) {
                                    tv.activeInput = InputDialogRequest(
                                        title = "直播源订阅地址",
                                        hint = "支持标准 M3U 和 TVBox 文本源，GitHub blob 链接会自动转为 Raw 地址。",
                                        placeholder = "https://example.com/live.m3u",
                                        initialValue = s.playlist,
                                    ) { value ->
                                        if (value.isNotEmpty() && value.toHttpUrlOrNull() == null) {
                                            "请输入有效的 http:// 或 https:// 地址"
                                        } else {
                                            tv.edit { it.copy(playlist = value) }
                                            tv.toast("已更新直播源地址")
                                            null
                                        }
                                    }
                                }

                                SettingRow(
                                    title = "节目单地址 (EPG)",
                                    subtitle = s.epg.ifBlank { "可选，支持 XMLTV (.xml / .xml.gz)" },
                                    value = if (s.epg.isBlank()) "未设置" else "编辑",
                                ) {
                                    tv.activeInput = InputDialogRequest(
                                        title = "节目单地址 (EPG)",
                                        hint = "留空则不请求节目单，支持 .xml 与 .xml.gz。",
                                        placeholder = "https://example.com/epg.xml.gz",
                                        initialValue = s.epg,
                                    ) { value ->
                                        if (value.isNotEmpty() && value.toHttpUrlOrNull() == null) {
                                            "请输入有效的 http:// 或 https:// 地址"
                                        } else {
                                            tv.edit { it.copy(epg = value) }
                                            tv.toast("已更新节目单地址")
                                            null
                                        }
                                    }
                                }

                                SettingRow(
                                    title = "精简频道列表",
                                    subtitle = "开启后仅保留名称以 CCTV 开头或以“卫视”结尾的频道",
                                    checked = s.simplify,
                                ) {
                                    tv.edit { it.copy(simplify = !it.simplify) }
                                }

                                SettingRow(
                                    title = "订阅缓存时长",
                                    subtitle = "0 小时表示每次启动均拉取最新订阅",
                                    value = "${s.cacheHours} 小时",
                                ) {
                                    val idx = cacheOptions.indexOfFirst { it > s.cacheHours }.takeIf { it >= 0 } ?: 0
                                    tv.edit { it.copy(cacheHours = cacheOptions[idx]) }
                                }

                                SettingRow(
                                    title = "立即刷新直播源和节目单",
                                    subtitle = "清除本地订阅缓存并重新拉取",
                                    value = "刷新",
                                ) {
                                    tv.clear()
                                }

                                if (s.sources.isNotEmpty()) {
                                    Label("历史直播源（点击切换 · 长按删除）", size = 13, color = Cyan, weight = FontWeight.SemiBold)
                                    s.sources.forEach { url ->
                                        SettingRow(
                                            title = url,
                                            selected = s.playlist == url,
                                            value = if (s.playlist == url) "使用中" else "切换",
                                            onLong = {
                                                tv.edit { it.copy(sources = it.sources - url) }
                                                tv.toast("已从历史中移除")
                                            },
                                        ) {
                                            tv.edit { it.copy(playlist = url) }
                                            tv.toast("已切换直播源")
                                        }
                                    }
                                }

                                if (s.guides.isNotEmpty()) {
                                    Label("历史节目单（点击切换 · 长按删除）", size = 13, color = Cyan, weight = FontWeight.SemiBold)
                                    s.guides.forEach { url ->
                                        SettingRow(
                                            title = url,
                                            selected = s.epg == url,
                                            value = if (s.epg == url) "使用中" else "切换",
                                            onLong = {
                                                tv.edit { it.copy(guides = it.guides - url) }
                                                tv.toast("已从历史中移除")
                                            },
                                        ) {
                                            tv.edit { it.copy(epg = url) }
                                            tv.toast("已切换节目单")
                                        }
                                    }
                                }
                            }

                            2 -> {
                                SettingRow(
                                    title = "经典三栏选台界面",
                                    subtitle = "大屏左侧三栏展示分组、频道与多天节目单（竖屏自动切为紧凑列表）",
                                    checked = s.classic,
                                ) {
                                    tv.edit { it.copy(classic = !it.classic) }
                                }

                                SettingRow(
                                    title = "上下键换台反转",
                                    subtitle = if (s.reverse) "上键：下一个频道 · 下键：上一个频道" else "上键：上一个频道 · 下键：下一个频道",
                                    checked = s.reverse,
                                ) {
                                    tv.edit { it.copy(reverse = !it.reverse) }
                                }

                                SettingRow(
                                    title = "画面比例",
                                    subtitle = "全屏拉伸会铺满整个屏幕，原始比例按视频实际尺寸自适应",
                                    value = aspects[s.aspect],
                                ) {
                                    tv.edit { it.copy(aspect = (it.aspect + 1) % aspects.size) }
                                }

                                SettingRow(
                                    title = "屏显时钟",
                                    subtitle = "在右上角显示当前时间",
                                    value = clocks[s.clock],
                                ) {
                                    tv.edit { it.copy(clock = (it.clock + 1) % clocks.size) }
                                }

                                SettingRow(
                                    title = "界面缩放密度",
                                    subtitle = "调整菜单与卡片的整体大小，不影响视频与字幕",
                                    value = "${s.density}%",
                                ) {
                                    tv.edit { it.copy(density = if (it.density >= 120) 80 else it.density + 10) }
                                }

                                SettingRow(
                                    title = "界面字体缩放",
                                    subtitle = "独立于字幕字号，适配不同客厅观看距离",
                                    value = "${s.font}%",
                                ) {
                                    tv.edit { it.copy(font = if (it.font >= 120) 80 else it.font + 10) }
                                }
                            }

                            3 -> {
                                SettingRow(
                                    title = "总代理 (HTTP / SOCKS5)",
                                    subtitle = s.network.globalProxy.ifBlank { "未启用；填写后用于订阅、台标、HTTP/HLS 播放与外网服务，局域网 IP 直连" },
                                    value = if (s.network.globalProxy.isBlank()) "直连" else "编辑",
                                ) {
                                    tv.activeInput = InputDialogRequest(
                                        title = "总代理地址",
                                        hint = "格式：http://192.168.1.10:7890 或 socks5://192.168.1.10:1080，留空关闭。",
                                        placeholder = "http://192.168.1.10:7890",
                                        initialValue = s.network.globalProxy,
                                    ) { value ->
                                        try {
                                            val updated = s.network.copy(globalProxy = value)
                                            tv.edit { it.copy(network = updated) }
                                            tv.toast(if (value.isEmpty()) "已关闭总代理" else "已保存总代理")
                                            null
                                        } catch (e: IllegalArgumentException) {
                                            e.message ?: "代理格式错误"
                                        }
                                    }
                                }

                                SettingRow(
                                    title = "GitHub 加速前缀",
                                    subtitle = s.network.githubProxy.ifBlank { "未启用；仅拼接到 GitHub 内容请求前，需以 / 结尾的 HTTPS 地址" },
                                    value = if (s.network.githubProxy.isBlank()) "关闭" else "编辑",
                                ) {
                                    tv.activeInput = InputDialogRequest(
                                        title = "GitHub 加速前缀",
                                        hint = "以 / 结尾的 HTTPS 地址，例如 https://ghproxy.example.com/，留空关闭。",
                                        placeholder = "https://proxy.example.com/",
                                        initialValue = s.network.githubProxy,
                                    ) { value ->
                                        try {
                                            val updated = s.network.copy(githubProxy = value)
                                            tv.edit { it.copy(network = updated) }
                                            tv.toast(if (value.isEmpty()) "已关闭 GitHub 加速" else "已保存 GitHub 加速前缀")
                                            null
                                        } catch (e: IllegalArgumentException) {
                                            e.message ?: "前缀格式错误"
                                        }
                                    }
                                }

                                SettingRow(
                                    title = "全局 User-Agent",
                                    subtitle = s.ua,
                                    value = "编辑",
                                ) {
                                    tv.activeInput = InputDialogRequest(
                                        title = "自定义 User-Agent",
                                        hint = "当订阅线路未指定独立 UA 时使用此请求头。",
                                        placeholder = "TVTranslation/1.0",
                                        initialValue = s.ua,
                                    ) { value ->
                                        if (value.isEmpty() || !value.all { it.code in 32..126 }) {
                                            "User-Agent 不能为空且仅支持 ASCII 可见字符"
                                        } else {
                                            tv.edit { it.copy(ua = value) }
                                            tv.toast("已更新 User-Agent")
                                            null
                                        }
                                    }
                                }
                            }

                            4 -> {
                                val log by Journal.entries.collectAsState()
                                SettingRow(
                                    title = "检查应用更新",
                                    subtitle = s.releaseApi.ifBlank { "尚未设置发行版 API 地址，点击下方进行配置" },
                                    value = "检查",
                                ) {
                                    if (s.releaseApi.isEmpty()) {
                                        tv.toast("请先填写发行版 API 地址")
                                    } else {
                                        tv.checkUpdate++
                                        tv.toast("正在检查更新…")
                                    }
                                }

                                SettingRow(
                                    title = "发行版检查地址 (GitHub / Gitee)",
                                    subtitle = s.releaseApi.ifBlank { "可选，以 /releases/latest 结尾的 HTTPS 地址" },
                                    value = if (s.releaseApi.isBlank()) "未设置" else "编辑",
                                ) {
                                    tv.activeInput = InputDialogRequest(
                                        title = "发行版 API 地址",
                                        hint = "例如 https://api.github.com/repos/所有者/仓库/releases/latest",
                                        placeholder = "https://api.github.com/repos/.../releases/latest",
                                        initialValue = s.releaseApi,
                                    ) { value ->
                                        val ok = value.isEmpty() || value.toHttpUrlOrNull()?.let {
                                            it.isHttps && it.host in setOf("api.github.com", "gitee.com") &&
                                                it.encodedPath.endsWith("/releases/latest")
                                        } == true
                                        if (!ok) {
                                            "请输入有效的 GitHub 或 Gitee releases/latest HTTPS 地址"
                                        } else {
                                            tv.edit { it.copy(releaseApi = value) }
                                            tv.toast("已保存更新地址")
                                            null
                                        }
                                    }
                                }

                                SettingRow(
                                    title = "更新专用代理前缀",
                                    subtitle = s.proxy.ifBlank { "可选，仅检查版本与下载 APK 时优先使用" },
                                    value = if (s.proxy.isBlank()) "关闭" else "编辑",
                                ) {
                                    tv.activeInput = InputDialogRequest(
                                        title = "更新专用代理前缀",
                                        hint = "以 / 结尾的 HTTPS 地址，留空则沿用网络设置。",
                                        placeholder = "https://proxy.example.com/",
                                        initialValue = s.proxy,
                                    ) { value ->
                                        val ok = value.isEmpty() || (value.toHttpUrlOrNull()?.isHttps == true && value.endsWith('/'))
                                        if (!ok) "请填写以 / 结尾的 HTTPS 地址"
                                        else {
                                            tv.edit { it.copy(proxy = value) }
                                            tv.toast("已保存更新代理")
                                            null
                                        }
                                    }
                                }

                                SettingRow(
                                    title = "新版本弹窗强提醒",
                                    subtitle = "开启后检测到新版本会直接弹出更新窗口",
                                    checked = s.strongReminder,
                                ) {
                                    tv.edit { it.copy(strongReminder = !it.strongReminder) }
                                }

                                SettingRow(
                                    title = "开机自动启动",
                                    subtitle = "电视或盒子开机后自动打开视译直播",
                                    checked = s.boot,
                                ) {
                                    tv.edit { it.copy(boot = !it.boot) }
                                }

                                SettingRow(
                                    title = "后台画中画 (PiP)",
                                    subtitle = "返回桌面时以小窗继续播放（需系统支持）",
                                    checked = s.pip,
                                ) {
                                    tv.edit { it.copy(pip = !it.pip) }
                                }

                                SettingRow(
                                    title = "帧率与调试浮层",
                                    subtitle = "左上角实时显示 UI 帧率、视频编码、音频取音及翻译延迟",
                                    checked = s.debug,
                                ) {
                                    tv.edit { it.copy(debug = !it.debug) }
                                }

                                SettingRow(
                                    title = "清除缓存与优选线路记录",
                                    subtitle = "删除本地订阅/节目单缓存并重置可播放域名记忆",
                                    value = "清除",
                                ) {
                                    tv.clear()
                                }

                                Label("最近运行日志", size = 13, color = Cyan, weight = FontWeight.SemiBold)
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(CardShape)
                                        .background(Night)
                                        .border(1.dp, Color.White.copy(alpha = 0.08f), CardShape)
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    if (log.isEmpty()) {
                                        Label("暂无运行日志", size = 12, color = Muted)
                                    } else {
                                        log.take(30).forEach { entry ->
                                            Label(entry, size = 12, color = Subtle, maxLines = 2)
                                        }
                                    }
                                }
                            }

                            5 -> {
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    Pairing(
                                        address = address,
                                        pin = pin,
                                        heading = "局域网手机配置与推包",
                                        subtitle = "同一 Wi-Fi 下扫码即可批量编辑订阅、代理、翻译参数或上传安装 APK",
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (compact) {
                Column(
                    Modifier
                        .fillMaxSize(0.95f)
                        .absorbPanelTaps(onActivity)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Night.copy(alpha = 0.96f))
                        .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Label("视译直播 · 设置", size = 19, weight = FontWeight.Bold)
                        Chip("关闭") { tv.panel = Panel.None }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(categories) { index, name ->
                            Chip(
                                text = name,
                                initial = index == category,
                                selected = index == category,
                            ) { category = index }
                        }
                    }
                    categoryDetail(Modifier.weight(1f).fillMaxWidth())
                }
            } else {
                Row(
                    Modifier
                        .fillMaxSize(0.9f)
                        .absorbPanelTaps(onActivity)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Night.copy(alpha = 0.94f))
                        .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(20.dp))
                        .padding(22.dp),
                    horizontalArrangement = Arrangement.spacedBy(22.dp),
                ) {
                    Column(
                        Modifier
                            .weight(0.28f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Label("视译直播", size = 21, weight = FontWeight.Bold)
                                Label("系统设置", size = 12, color = Muted)
                            }
                        }
                        categories.forEachIndexed { index, name ->
                            Tile(
                                modifier = Modifier.fillMaxWidth(),
                                initial = index == category,
                                selected = index == category,
                                onFocus = { category = index },
                                click = { category = index },
                            ) {
                                Label(
                                    name,
                                    size = 15,
                                    color = if (index == category) Cyan else Snow,
                                    weight = if (index == category) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Chip("返回播放", modifier = Modifier.fillMaxWidth()) { tv.panel = Panel.None }
                    }

                    Column(Modifier.weight(0.72f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Label(categories[category], size = 19, weight = FontWeight.SemiBold, color = Cyan)
                            if (category == 0) {
                                Badge(
                                    if (s.ws.isNotBlank() && s.token.isNotBlank()) "翻译已配置" else "待配置翻译服务",
                                    color = if (s.ws.isNotBlank() && s.token.isNotBlank()) Emerald else Gold,
                                )
                            }
                        }
                        categoryDetail(Modifier.weight(1f).fillMaxWidth())
                    }
                }
            }
        }
    }
}
