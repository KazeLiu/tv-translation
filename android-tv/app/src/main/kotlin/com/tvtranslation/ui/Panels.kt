package com.tvtranslation.ui

import android.view.KeyEvent
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import com.tvtranslation.data.*
import com.tvtranslation.system.Journal
import com.tvtranslation.translation.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val modes = listOf("上译下原", "上原下译", "仅译文", "仅原文")
private val aspects = listOf("原始", "16:9", "4:3", "拉伸", "裁剪铺满")
private val clocks = listOf("隐藏", "常显", "整点", "半点")
private val channelLayouts = listOf("侧边三栏（推荐）", "底部精简横栏")
private val cacheOptions = listOf(0, 6, 12, 24, 48, 72)
private val timeoutOptions = listOf(6, 8, 10, 12, 15, 20)
private val sleepOptions = listOf(0, 15, 30, 45, 60, 90, 120)
private val spacing = Arrangement.spacedBy(8.dp)
private val dayBadgeFormat = DateTimeFormatter.ofPattern("MM-dd")
private val shortTimeFormat = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

private const val GROUP_FAVORITES = "★ 收藏"
private const val GROUP_RECENT = "⏱ 最近"

private fun formatDayLabel(date: LocalDate, today: LocalDate): String = when (date) {
    today -> "今天"
    today.minusDays(1) -> "昨天"
    today.minusDays(2) -> "前天"
    today.plusDays(1) -> "明天"
    else -> dayBadgeFormat.format(date)
}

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
            delay(18000)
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

@UnstableApi
@Composable
fun Channels(tv: Tv, s: Settings) {
    val active = tv.station ?: return
    val stationIndexByKey = remember(tv.stations) {
        tv.stations.withIndex().associate { it.value.key to it.index }
    }
    val groups = remember(tv.stations) {
        listOf(GROUP_FAVORITES, GROUP_RECENT) + tv.stations.map { it.group }.distinct()
    }
    val recentItems = remember(s.recent, tv.stations) {
        s.recent.mapNotNull { key ->
            stationIndexByKey[key]?.let { IndexedValue(it, tv.stations[it]) }
        }
    }
    val groupCounts = remember(tv.stations, s.favorites, recentItems) {
        buildMap {
            put(GROUP_FAVORITES, tv.stations.count { it.key in s.favorites })
            put(GROUP_RECENT, recentItems.size)
            tv.stations.groupingBy { it.group }.eachCount().forEach { (k, v) -> put(k, v) }
        }
    }

    var group by remember { mutableStateOf(active.group) }
    var pendingGroup by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf(active) }
    var initialFocusDone by remember { mutableStateOf(false) }

    // Smooth debounce when scrolling rapidly through groups with D-pad
    LaunchedEffect(pendingGroup) {
        val target = pendingGroup ?: return@LaunchedEffect
        delay(65)
        if (group != target) {
            group = target
            preview = when (target) {
                GROUP_FAVORITES -> tv.stations.firstOrNull { it.key in s.favorites } ?: active
                GROUP_RECENT -> recentItems.firstOrNull()?.value ?: active
                else -> tv.stations.firstOrNull { it.group == target } ?: active
            }
        }
    }

    val rows = remember(group, s.favorites, recentItems, tv.stations) {
        when (group) {
            GROUP_FAVORITES -> tv.stations.withIndex().filter { it.value.key in s.favorites }
            GROUP_RECENT -> recentItems
            else -> tv.stations.withIndex().filter { it.value.group == group }
        }
    }
    val selected = rows.indexOfFirst { it.index == tv.index }.coerceAtLeast(0)
    val groupPos = groups.indexOf(group).coerceAtLeast(0)
    val epgBucket = tv.now / 30_000L
    val activeProg = remember(tv.guide, active.key, epgBucket) {
        tv.guide.currentProgramme(active.key, tv.now)
    }

    // Focus requesters for clean left/right column traversal without losing current selection
    val activeGroupFocus = remember { FocusRequester() }
    val activeChannelFocus = remember { FocusRequester() }
    val epgFirstFocus = remember { FocusRequester() }
    val zone = remember { ZoneId.systemDefault() }
    val today = remember(tv.now / 60_000L) { Instant.ofEpochMilli(tv.now).atZone(zone).toLocalDate() }

    PanelBackdrop(
        autoClose = true,
        paused = tv.showSearch || tv.showRoutePicker || tv.showAudioTrackPicker,
        onDismiss = { tv.panel = Panel.None },
        contentAlignment = Alignment.CenterStart,
    ) { onActivity ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val compact = maxWidth < 680.dp
            val useThreeColumn = s.channelLayout == 0 && !compact

            @Composable
            fun categoryChip(name: String, switchOnFocus: Boolean) {
                val count = groupCounts[name] ?: 0
                val isFav = name == GROUP_FAVORITES
                val isRec = name == GROUP_RECENT
                val isSelected = group == name
                val accent = when {
                    isFav -> Gold
                    isRec -> Emerald
                    else -> Cyan
                }
                fun applyImmediate() {
                    onActivity()
                    pendingGroup = null
                    if (group != name) {
                        group = name
                        preview = when (name) {
                            GROUP_FAVORITES -> tv.stations.firstOrNull { it.key in s.favorites } ?: active
                            GROUP_RECENT -> recentItems.firstOrNull()?.value ?: active
                            else -> tv.stations.firstOrNull { it.group == name } ?: active
                        }
                    }
                }
                Tile(
                    modifier = if (useThreeColumn) Modifier.fillMaxWidth() else Modifier,
                    selected = isSelected,
                    showSelectedBar = useThreeColumn,
                    accentColor = accent,
                    horizontalPadding = 11.dp,
                    verticalPadding = 8.dp,
                    focusRequester = if (useThreeColumn && isSelected) activeGroupFocus else null,
                    onFocus = if (switchOnFocus) ({
                        onActivity()
                        pendingGroup = name
                    }) else ({ onActivity() }),
                    onRight = if (useThreeColumn && rows.isNotEmpty()) ({
                        applyImmediate()
                        runCatching { activeChannelFocus.requestFocus() }
                    }) else null,
                    click = {
                        applyImmediate()
                        if (useThreeColumn && rows.isNotEmpty()) {
                            runCatching { activeChannelFocus.requestFocus() }
                        }
                    },
                ) {
                    Row(
                        modifier = if (useThreeColumn) Modifier.fillMaxWidth() else Modifier,
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Label(
                            name,
                            size = 13,
                            color = if (isSelected) accent else Snow,
                            weight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        )
                        if (useThreeColumn) {
                            Label("$count", size = 11, color = if (isSelected) accent else Muted)
                        } else {
                            Spacer(Modifier.width(5.dp))
                            Label("$count", size = 11, color = Muted)
                        }
                    }
                }
            }

            @Composable
            fun channelCard(item: IndexedValue<Station>, fillWidth: Boolean) {
                val station = item.value
                val isPlaying = station.key == active.key
                val isPreview = station.key == preview.key
                val favorite = station.key in s.favorites
                val translated = s.translation[station.key]?.enabled == true
                val hasReplayableEpg = station.hasCatchup && tv.guide[station.key].orEmpty().isNotEmpty()
                val programme = remember(tv.guide, station.key, epgBucket) {
                    tv.guide.currentProgramme(station.key, tv.now)
                }
                val shouldInitialFocus = !initialFocusDone && tv.channelsInitialColumn != 2 &&
                    ((isPlaying && group == active.group) || (rows.firstOrNull()?.index == item.index && group != active.group))

                Tile(
                    modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier.width(244.dp),
                    selected = isPlaying,
                    initial = shouldInitialFocus,
                    showSelectedBar = fillWidth,
                    accentColor = if (favorite) Gold else Cyan,
                    horizontalPadding = 10.dp,
                    verticalPadding = 8.dp,
                    focusRequester = if (useThreeColumn && (isPreview || (isPlaying && preview.key !in rows.map { it.value.key }))) activeChannelFocus else null,
                    onFocus = {
                        onActivity()
                        initialFocusDone = true
                        preview = station
                    },
                    onLeft = if (useThreeColumn) ({
                        onActivity()
                        runCatching { activeGroupFocus.requestFocus() }
                    }) else null,
                    onRight = if (useThreeColumn) ({
                        onActivity()
                        preview = station
                        runCatching { epgFirstFocus.requestFocus() }
                    }) else null,
                    onLong = {
                        onActivity()
                        tv.toggleFavorite(station, s)
                    },
                    click = {
                        onActivity()
                        if (tv.index != item.index || tv.catchup != null) tv.select(item.index, s)
                        tv.panel = Panel.None
                    },
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Logo(station, size = 34.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Label(
                                    "${item.index + 1}",
                                    size = 11,
                                    color = if (isPlaying) Cyan else Muted,
                                    weight = FontWeight.SemiBold,
                                )
                                Label(
                                    station.name,
                                    modifier = Modifier.weight(1f, fill = false),
                                    size = 13,
                                    color = if (favorite) Gold else Snow,
                                    weight = if (isPlaying) FontWeight.Bold else FontWeight.Medium,
                                )
                                if (favorite) Label("★", size = 11, color = Gold)
                                if (translated) Badge("译", color = Gold)
                                if (hasReplayableEpg) Badge("回", color = Emerald)
                            }
                            Label(
                                programme?.title ?: "${station.routes.size} 条线路${if (station.isRadio) " · 广播" else ""}",
                                size = 11,
                                color = Muted,
                            )
                            if (programme != null) Timeline(programme, tv.now, height = 2.5.dp)
                        }
                    }
                }
            }

            if (useThreeColumn) {
                Column(
                    Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxWidth(0.92f)
                        .fillMaxHeight(0.92f)
                        .padding(start = 18.dp, end = 12.dp)
                        .absorbPanelTaps(onActivity)
                        .clip(RoundedCornerShape(18.dp))
                        .background(PanelColor)
                        .border(1.dp, Hairline, RoundedCornerShape(18.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Compact header strip
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Label("频道与节目单", size = 16, weight = FontWeight.Bold)
                            Badge("${tv.stations.size} 台", color = Cyan)
                            if (tv.loadingGuide) {
                                Badge("节目单加载中…", color = Gold)
                            } else if (tv.guide.values.any { it.isNotEmpty() }) {
                                Badge("支持 7 天回看", color = Emerald)
                            }
                            Label(
                                "当前：${active.name}" + (activeProg?.title?.let { " · $it" } ?: ""),
                                modifier = Modifier.weight(1f),
                                size = 12,
                                color = Muted,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Chip("搜索") { tv.showSearch = true }
                            Chip("快捷") { tv.panel = Panel.Quick }
                            Chip("设置") { tv.openSettings(0) }
                            Chip("关闭") { tv.panel = Panel.None }
                        }
                    }

                    // Three-column browser
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        // Col 1: Groups
                        LazyColumn(
                            Modifier.width(152.dp).fillMaxHeight(),
                            state = rememberLazyListState(groupPos),
                            contentPadding = PaddingValues(horizontal = 3.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(groups, key = { it }) { categoryChip(it, switchOnFocus = true) }
                        }

                        // Divider
                        Box(Modifier.width(1.dp).fillMaxHeight().background(Hairline))

                        // Col 2: Channels
                        key(group) {
                            LazyColumn(
                                Modifier.width(264.dp).fillMaxHeight(),
                                state = rememberLazyListState(selected),
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (rows.isEmpty()) {
                                    item {
                                        Column(
                                            Modifier.fillMaxWidth().padding(16.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Label(
                                                if (group == GROUP_FAVORITES) "暂无收藏频道" else "暂无最近观看记录",
                                                size = 14,
                                                weight = FontWeight.Medium,
                                                color = Subtle,
                                            )
                                            Label(
                                                if (group == GROUP_FAVORITES) "在频道列表长按 OK 键或在快捷菜单中收藏"
                                                else "观看频道超过 3 秒后会自动出现在这里",
                                                size = 12,
                                                color = Muted,
                                                maxLines = 3,
                                            )
                                        }
                                    }
                                }
                                items(rows, key = { it.value.key }) { channelCard(it, fillWidth = true) }
                            }
                        }

                        // Divider
                        Box(Modifier.width(1.dp).fillMaxHeight().background(Hairline))

                        // Col 3: Always-present EPG & 7-Day Catchup OR Channel Detail & Route Quick-Launch
                        val previewIdx = stationIndexByKey[preview.key] ?: tv.index
                        val allGuide = tv.guide[preview.key].orEmpty()
                        Column(
                            Modifier.weight(1f).fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            // Preview channel header
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(CardShape)
                                    .background(Night.copy(alpha = 0.7f))
                                    .border(1.dp, Hairline, CardShape)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Logo(preview, size = 32.dp)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Label(preview.name, size = 14, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false))
                                        if (preview.hasCatchup && allGuide.isNotEmpty()) Badge("可回看", color = Emerald)
                                    }
                                    Label(
                                        "${preview.group} · ${preview.routes.size} 条线路" +
                                            if (allGuide.isNotEmpty()) " · ${allGuide.size} 条节目" else "",
                                        size = 11,
                                        color = Muted,
                                    )
                                }
                            }

                            if (allGuide.isNotEmpty()) {
                                key(preview.key) {
                                    val byDay = remember(allGuide, zone) {
                                        allGuide.groupBy { Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() }
                                            .toSortedMap()
                                    }
                                    val days = remember(byDay) { byDay.keys.toList() }
                                    val defaultDay = remember(days, today) {
                                        if (today in days) today else days.last()
                                    }
                                    var selectedDay by remember(preview.key) { mutableStateOf(defaultDay) }
                                    val dayProgrammes = byDay[selectedDay].orEmpty()
                                    val startIdx = remember(selectedDay, dayProgrammes, tv.now) {
                                        val liveIdx = dayProgrammes.currentIndexAt(tv.now)
                                        when {
                                            liveIdx >= 0 -> liveIdx
                                            selectedDay == today -> dayProgrammes.indexOfFirst { it.end > tv.now }.coerceAtLeast(0)
                                            else -> (dayProgrammes.size - 1).coerceAtLeast(0)
                                        }
                                    }

                                    // Date selector pills (Yesterday / Today / etc.) — switches live on focus!
                                    LazyRow(
                                        state = rememberLazyListState(days.indexOf(selectedDay).coerceAtLeast(0)),
                                        contentPadding = PaddingValues(horizontal = 3.dp, vertical = 3.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        items(days) { d ->
                                            val isCurDay = d == selectedDay
                                            Tile(
                                                selected = isCurDay,
                                                accentColor = if (d == today) Emerald else Cyan,
                                                horizontalPadding = 10.dp,
                                                verticalPadding = 5.dp,
                                                onFocus = {
                                                    onActivity()
                                                    selectedDay = d
                                                },
                                                onLeft = if (d == days.first()) ({
                                                    runCatching { activeChannelFocus.requestFocus() }
                                                }) else null,
                                                click = {
                                                    onActivity()
                                                    selectedDay = d
                                                },
                                            ) {
                                                Label(
                                                    formatDayLabel(d, today),
                                                    size = 12,
                                                    color = if (isCurDay) (if (d == today) Emerald else Cyan) else Subtle,
                                                    weight = if (isCurDay) FontWeight.SemiBold else FontWeight.Medium,
                                                )
                                            }
                                        }
                                    }

                                    key(selectedDay) {
                                        val epgListState = rememberLazyListState(startIdx)
                                        LazyColumn(
                                            Modifier.weight(1f).fillMaxWidth(),
                                            state = epgListState,
                                            contentPadding = PaddingValues(horizontal = 3.dp, vertical = 4.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            itemsIndexed(dayProgrammes) { idx, entry ->
                                                val live = tv.now in entry.start until entry.end
                                                val past = entry.end <= tv.now
                                                val canReplay = past && preview.hasCatchup
                                                val isPlayingThisReplay = tv.catchup?.let {
                                                    it.station.key == preview.key && it.programme == entry
                                                } == true
                                                val isFocusTarget = idx == startIdx
                                                val shouldInitEpg = !initialFocusDone && tv.channelsInitialColumn == 2 &&
                                                    preview.key == active.key && isFocusTarget

                                                Tile(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    selected = live || isPlayingThisReplay,
                                                    initial = shouldInitEpg,
                                                    showSelectedBar = true,
                                                    accentColor = when {
                                                        isPlayingThisReplay -> Gold
                                                        live -> Emerald
                                                        canReplay -> Cyan
                                                        else -> Muted
                                                    },
                                                    horizontalPadding = 10.dp,
                                                    verticalPadding = 7.dp,
                                                    focusRequester = if (isFocusTarget) epgFirstFocus else null,
                                                    onFocus = {
                                                        onActivity()
                                                        initialFocusDone = true
                                                    },
                                                    onLeft = {
                                                        onActivity()
                                                        runCatching { activeChannelFocus.requestFocus() }
                                                    },
                                                    click = {
                                                        onActivity()
                                                        when {
                                                            live -> {
                                                                tv.select(previewIdx, s)
                                                                tv.panel = Panel.None
                                                            }
                                                            canReplay -> {
                                                                if (tv.startCatchup(preview, previewIdx, entry, s)) {
                                                                    tv.panel = Panel.None
                                                                }
                                                            }
                                                            past -> tv.toast("当前频道暂不支持回看")
                                                            else -> tv.toast("该节目尚未开播")
                                                        }
                                                    },
                                                ) {
                                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                        Row(
                                                            Modifier.fillMaxWidth(),
                                                            horizontalArrangement = Arrangement.SpaceBetween,
                                                            verticalAlignment = Alignment.CenterVertically,
                                                        ) {
                                                            Label(
                                                                "${shortTimeFormat.format(Instant.ofEpochMilli(entry.start))} - ${shortTimeFormat.format(Instant.ofEpochMilli(entry.end))}",
                                                                size = 11,
                                                                color = when {
                                                                    isPlayingThisReplay -> Gold
                                                                    live -> Emerald
                                                                    canReplay -> Cyan
                                                                    else -> Muted
                                                                },
                                                                weight = FontWeight.Medium,
                                                            )
                                                            when {
                                                                isPlayingThisReplay -> Badge("回看中", color = Gold)
                                                                live -> Badge("直播中", color = Emerald)
                                                                canReplay -> Badge("回看", color = Cyan)
                                                                past -> Label("已结束", size = 10, color = Muted)
                                                                else -> Label("未开播", size = 10, color = Muted)
                                                            }
                                                        }
                                                        Label(
                                                            entry.title,
                                                            size = 13,
                                                            color = if (live || canReplay || isPlayingThisReplay) Snow else Subtle,
                                                            maxLines = 2,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                                // No EPG available: show useful quick route launcher instead of empty void
                                Label("暂无节目单 · 快捷线路直达", size = 12, color = Muted, weight = FontWeight.Medium)
                                LazyColumn(
                                    Modifier.weight(1f).fillMaxWidth(),
                                    contentPadding = PaddingValues(horizontal = 3.dp, vertical = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    itemsIndexed(preview.routes.take(16)) { rIdx, route ->
                                        val isCurrentRoute = preview.key == active.key && rIdx == tv.line
                                        Tile(
                                            modifier = Modifier.fillMaxWidth(),
                                            selected = isCurrentRoute,
                                            accentColor = Cyan,
                                            horizontalPadding = 10.dp,
                                            verticalPadding = 7.dp,
                                            focusRequester = if (rIdx == 0) epgFirstFocus else null,
                                            onFocus = onActivity,
                                            onLeft = {
                                                onActivity()
                                                runCatching { activeChannelFocus.requestFocus() }
                                            },
                                            click = {
                                                onActivity()
                                                tv.select(previewIdx, s, rIdx)
                                                tv.panel = Panel.None
                                            },
                                        ) {
                                            Row(
                                                Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        Label("线路 ${rIdx + 1}", size = 13, weight = FontWeight.SemiBold)
                                                        Badge(route.protocolTag, color = Subtle, background = Color.White.copy(alpha = 0.08f))
                                                        if (route.supportsCatchup) Badge("回看", color = Emerald)
                                                    }
                                                    Label(route.displayLabel, size = 11, color = Muted)
                                                }
                                                if (isCurrentRoute) Badge("当前", color = Cyan)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Bottom key hint strip
                    KeyHintBar(
                        hints = listOf(
                            "OK" to "播放 / 回看",
                            "长按 OK" to "收藏",
                            "← →" to "切换分栏",
                            "菜单" to "快捷控制",
                            "返回" to "关闭",
                        ),
                    )
                }
            } else {
                // Bottom strip / compact phone drawer
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .then(if (compact) Modifier.fillMaxHeight(0.72f) else Modifier)
                        .absorbPanelTaps(onActivity)
                        .background(Shade)
                        .padding(top = if (compact) 18.dp else 32.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = if (compact) 16.dp else 28.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Logo(active, size = 38.dp)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Badge((tv.index + 1).toString().padStart(2, '0'), color = Cyan)
                                    Label(active.name, size = 17, weight = FontWeight.Bold)
                                    if (tv.quality.isNotEmpty() && !compact) Badge(tv.quality, color = Cyan)
                                    if (active.hasCatchup && !compact) Badge("支持回看", color = Emerald)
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
                        contentPadding = PaddingValues(horizontal = if (compact) 16.dp else 28.dp, vertical = 2.dp),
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
                                        Label("暂无频道", Modifier.padding(12.dp), color = Muted)
                                    }
                                }
                                items(rows, key = { it.value.key }) { channelCard(it, fillWidth = true) }
                            }
                        } else {
                            LazyRow(
                                state = rememberLazyListState(selected),
                                horizontalArrangement = spacing,
                                contentPadding = PaddingValues(horizontal = 28.dp, vertical = 4.dp),
                            ) {
                                if (rows.isEmpty()) {
                                    item {
                                        Label("暂无频道", Modifier.padding(vertical = 12.dp), color = Muted)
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

@UnstableApi
internal fun toggleChannelTranslation(tv: Tv, s: Settings, station: Station, onRequireConfig: () -> Unit) {
    val pref = s.translation[station.key] ?: Translation()
    if (!pref.enabled && (s.ws.isBlank() || s.token.isBlank())) {
        tv.toast("请先配置翻译服务地址和访问令牌")
        onRequireConfig()
    } else {
        val next = !pref.enabled
        tv.edit { it.copy(translation = it.translation + (station.key to pref.copy(enabled = next))) }
        val preferred = s.engineFor(station.key)
        val actual = preferred.forStream(tv.catchup != null, next, s.network, tv.route?.url.orEmpty())
        tv.toast(when {
            next && s.canRelay(tv.route?.url.orEmpty(), tv.catchup != null) -> "正在连接中转听译"
            next -> "已开启实时翻译 · ${actual.label}"
            else -> "已关闭实时翻译 · ${actual.label}"
        })
    }
}

@UnstableApi
@Composable
fun Quick(tv: Tv, s: Settings) {
    val station = tv.station
    val pref = station?.let { s.translation[it.key] } ?: Translation()
    val sub = tv.subtitleSnapshot
    val sourceKeys = remember { sourceLanguages.keys.toList() }
    val targetKeys = remember { targetLanguages.keys.toList() }
    val sleepMin = tv.sleepRemainingMinutes()

    PanelBackdrop(
        autoClose = true,
        paused = tv.showRoutePicker || tv.showAudioTrackPicker || tv.showSearch,
        onDismiss = { tv.panel = Panel.None },
        contentAlignment = Alignment.BottomCenter,
    ) { onActivity ->
        Column(
            Modifier
                .fillMaxWidth()
                .absorbPanelTaps(onActivity)
                .background(Shade)
                .padding(top = 28.dp, bottom = 18.dp, start = 24.dp, end = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Structured glass dock container
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(PanelColor)
                    .border(1.dp, Hairline, RoundedCornerShape(18.dp))
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Header info bar
                if (station != null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            Logo(station, size = 32.dp)
                            Label(station.name, size = 16, weight = FontWeight.Bold)
                            Badge("线路 ${tv.line + 1}/${station.routes.size}", color = Subtle, background = Color.White.copy(alpha = 0.08f))
                            if (tv.quality.isNotEmpty()) Badge(tv.quality, color = Cyan)
                            if (tv.catchup != null) Badge("回看中", color = Gold)
                            if (sleepMin > 0) Badge("定时 ${sleepMin}分", color = Violet)
                        }
                        if (pref.enabled && sub != null) {
                            val color = when (sub.status) {
                                "识别中" -> Emerald
                                "检测中", "连接中", "离线重连", "后台取流" -> Gold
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

                // Row 1: Playback & Channel Controls
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Label("播放", size = 12, color = Muted, weight = FontWeight.SemiBold, modifier = Modifier.width(34.dp))
                    LazyRow(
                        Modifier.weight(1f),
                        horizontalArrangement = spacing,
                    ) {
                        if (tv.catchup != null) {
                            item {
                                Chip("● 返回直播", selected = true, accentColor = Emerald, onFocus = onActivity) {
                                    onActivity()
                                    tv.exitCatchup()
                                    tv.panel = Panel.None
                                }
                            }
                            item {
                                Chip("回看控制条", onFocus = onActivity) {
                                    onActivity()
                                    tv.panel = Panel.None
                                    tv.showReplayHud()
                                }
                            }
                        }
                        if (station != null) {
                            item {
                                Chip(
                                    text = if (station.hasCatchup) "节目单 / 回看" else "节目单",
                                    accentColor = Emerald,
                                    onFocus = onActivity,
                                ) {
                                    onActivity()
                                    tv.openChannels(focusEpg = true)
                                }
                            }
                            item {
                                val routeLabel = if (station.routes.size > 1) {
                                    "线路 ${tv.line + 1}/${station.routes.size}"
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
                            if (tv.catchup == null) {
                                item {
                                    val preferred = s.engineFor(station.key)
                                    val manual = preferred != s.defaultEngine()
                                    Chip("内核 · ${preferred.label}", selected = manual, onFocus = onActivity) {
                                        onActivity()
                                        val next = s.nextChannelEngine(station.key)
                                        val choice = next.engineFor(station.key)
                                        val actual = choice.forStream(false, pref.enabled, s.network, tv.route?.url.orEmpty())
                                        tv.autoFailCount = 0
                                        tv.edit { it.nextChannelEngine(station.key) }
                                        tv.toast(when {
                                            pref.enabled && s.canRelay(tv.route?.url.orEmpty(), false) -> "中转首选 · ${choice.label}"
                                            actual != choice && pref.enabled -> "字幕开启中，暂用 ${actual.label}"
                                            actual != choice -> "当前协议或代理使用 ${actual.label}"
                                            station.key !in next.channelEngines -> "跟随默认内核 · ${choice.label}"
                                            else -> "本频道使用 ${choice.label}"
                                        })
                                    }
                                }
                            }
                            item {
                                val isFav = station.key in s.favorites
                                Chip(
                                    text = if (isFav) "★ 已收藏" else "☆ 收藏",
                                    selected = isFav,
                                    accentColor = Gold,
                                    onFocus = onActivity,
                                ) {
                                    onActivity()
                                    tv.toggleFavorite(station, s)
                                }
                            }
                            if (tv.previousStationKey.isNotEmpty() && tv.previousStationKey != station.key) {
                                item {
                                    Chip("上一频道", onFocus = onActivity) {
                                        onActivity()
                                        if (tv.switchToPrevious(s)) tv.panel = Panel.None
                                    }
                                }
                            }
                        }
                        item {
                            Chip("画面 · ${aspects[s.aspect.coerceIn(0, aspects.lastIndex)]}", onFocus = onActivity) {
                                onActivity()
                                val next = (s.aspect + 1) % aspects.size
                                tv.edit { it.copy(aspect = next) }
                                tv.toast("画面比例：${aspects[next]}")
                            }
                        }
                        if (tv.controller.audioTracks.size > 1) {
                            item {
                                Chip("音轨 (${tv.controller.audioTracks.size})", accentColor = Emerald, onFocus = onActivity) {
                                    onActivity()
                                    tv.showAudioTrackPicker = true
                                }
                            }
                        }
                        item {
                            val muted = tv.controller.isMuted
                            Chip(
                                text = if (muted) "已静音" else "静音",
                                selected = muted,
                                accentColor = Coral,
                                onFocus = onActivity,
                            ) {
                                onActivity()
                                val nowMuted = tv.controller.toggleMute()
                                tv.toast(if (nowMuted) "已静音" else "已取消静音")
                            }
                        }
                        item {
                            Chip(
                                text = if (sleepMin > 0) "定时 · ${sleepMin}分" else "定时关闭",
                                selected = sleepMin > 0,
                                accentColor = Violet,
                                onFocus = onActivity,
                            ) {
                                onActivity()
                                val cur = tv.sleepRemainingMinutes()
                                val next = sleepOptions.firstOrNull { it > cur } ?: 0
                                tv.setSleepTimerMinutes(next)
                            }
                        }
                        if (station != null && station.routes.size > 1) {
                            item {
                                Chip("刷新", onFocus = onActivity) {
                                    onActivity()
                                    tv.retryPlayback()
                                    tv.panel = Panel.None
                                }
                            }
                        }
                        item {
                            Chip("搜索", onFocus = onActivity) {
                                onActivity()
                                tv.showSearch = true
                            }
                        }
                        item {
                            Chip("设置", initial = station == null, onFocus = onActivity) {
                                onActivity()
                                tv.openSettings(0)
                            }
                        }
                    }
                }

                // Row 2: Real-Time Translation & Subtitle Styling (fits cleanly on 1280px)
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Label("字幕", size = 12, color = Muted, weight = FontWeight.SemiBold, modifier = Modifier.width(34.dp))
                    LazyRow(
                        Modifier.weight(1f),
                        horizontalArrangement = spacing,
                    ) {
                        if (station != null) {
                            item {
                                Chip(
                                    text = "字幕 · ${if (pref.enabled) "开" else "关"}",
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
                                Chip("源语 · ${languageLabel(pref.source)}$detected", onFocus = onActivity) {
                                    onActivity()
                                    val next = sourceKeys[(sourceKeys.indexOf(pref.source) + 1) % sourceKeys.size]
                                    tv.edit {
                                        it.copy(translation = it.translation + (station.key to pref.copy(source = next, detected = "")))
                                    }
                                    tv.toast("源语言：${languageLabel(next)}")
                                }
                            }
                            item {
                                Chip("显示 · ${modes[s.mode.coerceIn(0, modes.lastIndex)]}", onFocus = onActivity) {
                                    onActivity()
                                    val next = (s.mode + 1) % modes.size
                                    tv.edit { it.copy(mode = next) }
                                    tv.subtitlePreviewTick++
                                }
                            }
                            if (s.mode != 3) {
                                item {
                                    Chip("目标 · ${languageLabel(s.target)}", onFocus = onActivity) {
                                        onActivity()
                                        val next = targetKeys[(targetKeys.indexOf(s.target) + 1) % targetKeys.size]
                                        tv.edit { it.copy(target = next) }
                                        tv.toast("目标语言：${languageLabel(next)}")
                                    }
                                }
                            }
                        }
                        item {
                            val isTop = s.captionAlign == 1
                            Chip("位置 · ${if (isTop) "顶" else "底"}", onFocus = onActivity) {
                                onActivity()
                                val next = if (isTop) 0 else 1
                                tv.edit { it.copy(captionAlign = next) }
                                tv.subtitlePreviewTick++
                            }
                        }
                        item {
                            val isTop = s.captionAlign == 1
                            val pct = if (isTop) s.captionTop else s.captionBottom
                            Chip("距边 · $pct%", onFocus = onActivity) {
                                onActivity()
                                val next = if (pct >= 45) 5 else (pct / 5 + 1) * 5
                                tv.edit {
                                    if (isTop) it.copy(captionTop = next) else it.copy(captionBottom = next)
                                }
                                tv.subtitlePreviewTick++
                            }
                        }
                        item {
                            Chip("字号 · ${s.size}", onFocus = onActivity) {
                                onActivity()
                                val next = if (s.size >= 40) 16 else s.size + 2
                                tv.edit { it.copy(size = next) }
                                tv.subtitlePreviewTick++
                            }
                        }
                    }
                }
            }
        }
    }
}

@UnstableApi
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
    var probeStatus by remember(s.ws, s.token, s.network.globalProxy) { mutableStateOf("") }
    var previewStatus by remember(s.ws, s.target, s.token) { mutableStateOf("") }
    var previewBusy by remember { mutableStateOf(false) }
    val sourceKeys = remember { sourceLanguages.keys.toList() }
    val targetKeys = remember { targetLanguages.keys.toList() }

    fun stepOption(list: List<Int>, current: Int, delta: Int): Int {
        val idx = list.indexOf(current).let { if (it < 0) 0 else it }
        return list[(idx + delta + list.size) % list.size]
    }

    PanelBackdrop(
        autoClose = false,
        onDismiss = { tv.panel = Panel.None },
        contentAlignment = Alignment.Center,
    ) { onActivity ->
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val compact = maxWidth < 680.dp

            @Composable
            fun categoryDetail(modifier: Modifier) {
                key(category) {
                    Column(
                        modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when (category) {
                            0 -> {
                                // Compact live subtitle preview card
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(CardShape)
                                        .background(Night)
                                        .border(1.dp, Hairline, CardShape)
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Label("滚动字幕实时预览", size = 11, color = Muted)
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
                                                text = "Welcome to the live bilingual broadcast.",
                                                translated = "欢迎收看实时双语直播字幕。",
                                                committed = true,
                                            ),
                                        ),
                                        resetKey = "settings-preview",
                                    )
                                }

                                SettingRow(
                                    title = "风语服务地址",
                                    subtitle = s.ws.ifBlank { "未配置，点击直接在设备上输入（或去“手机扫码配置”）" },
                                    value = if (s.ws.isBlank()) "未设置" else "编辑",
                                ) {
                                    tv.activeInput = InputDialogRequest(
                                        title = "翻译服务地址",
                                        hint = "填写服务根地址或直播地址，修改地址后需重新填写令牌",
                                        placeholder = "ws://192.168.1.2:18080",
                                        initialValue = s.ws,
                                    ) { value ->
                                        if (value.isNotEmpty() && backendUrl(value) == null) {
                                            "地址需以 ws:// 或 wss:// 开头且格式正确"
                                        } else {
                                            tv.edit { if (value == it.ws) it else it.copy(ws = value, token = "") }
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
                                        if (value.any { it.code !in 33..126 }) "令牌不能含空格或非 ASCII 字符" else {
                                            tv.edit { it.copy(token = value) }
                                            tv.toast(if (value.isEmpty()) "已清空访问令牌" else "已保存访问令牌")
                                            null
                                        }
                                    }
                                }

                                SettingRow(
                                    title = if (probeBusy) "正在检测翻译服务…" else "检测风语服务",
                                    subtitle = probeStatus.ifEmpty { "验证令牌与 Index-Translate-2B 状态" },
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
                                            probeStatus = probeTranslationBackend(s)
                                            tv.toast(probeStatus)
                                        } catch (e: IOException) {
                                            probeStatus = "连接失败：${e.message ?: "无法到达服务端"}"
                                            tv.toast(probeStatus)
                                        } finally {
                                            probeBusy = false
                                        }
                                    }
                                }

                                tv.station?.let { st ->
                                    val pref = s.translation[st.key] ?: Translation()
                                    SettingRow(
                                        title = "当前频道字幕",
                                        subtitle = st.name,
                                        checked = pref.enabled,
                                    ) {
                                        toggleChannelTranslation(tv, s, st) { category = 0 }
                                    }
                                    val detected = if (pref.source == "auto" && pref.detected.isNotEmpty()) {
                                        "（已识别：${languageLabel(pref.detected)}）"
                                    } else ""
                                    fun stepSource(delta: Int) {
                                        val idx = sourceKeys.indexOf(pref.source).coerceAtLeast(0)
                                        val next = sourceKeys[(idx + delta + sourceKeys.size) % sourceKeys.size]
                                        tv.edit {
                                            it.copy(translation = it.translation + (st.key to pref.copy(source = next, detected = "")))
                                        }
                                    }
                                    SettingRow(
                                        title = "原声语言",
                                        subtitle = "按频道记忆，自动检测约需 2 秒人声$detected",
                                        value = languageLabel(pref.source),
                                        onLeft = { stepSource(-1) },
                                        onRight = { stepSource(1) },
                                    ) { stepSource(1) }
                                }

                                fun stepRelay(delta: Int) = tv.edit {
                                    it.copy(relayDelaySec = stepOption(listOf(0, 10, 15), it.relayDelaySec, delta))
                                }
                                SettingRow(
                                    title = "中转听译",
                                    subtitle = when (s.relayDelaySec) {
                                        10, 15 -> "风语代拉直播，减轻电视负担。直播额外延迟约 ${s.relayDelaySec} 秒"
                                        else -> "开字幕时将线路地址发给风语提前听译，直播约慢 10 或 15 秒"
                                    },
                                    value = when (s.relayDelaySec) {
                                        10 -> "10 秒"
                                        15 -> "15 秒"
                                        else -> "关 · 直连"
                                    },
                                    onLeft = { stepRelay(-1) },
                                    onRight = { stepRelay(1) },
                                ) { stepRelay(1) }

                                fun stepMode(delta: Int) = tv.edit { it.copy(mode = (it.mode + delta + modes.size) % modes.size) }
                                SettingRow(
                                    title = "字幕内容",
                                    subtitle = "仅原文只听写，不调用翻译服务（支持左右键切换）",
                                    value = modes[s.mode.coerceIn(0, modes.lastIndex)],
                                    onLeft = { stepMode(-1) },
                                    onRight = { stepMode(1) },
                                ) { stepMode(1) }

                                if (s.mode != 3) {
                                    fun stepTarget(delta: Int) {
                                        val idx = targetKeys.indexOf(s.target).coerceAtLeast(0)
                                        val next = targetKeys[(idx + delta + targetKeys.size) % targetKeys.size]
                                        tv.edit { it.copy(target = next) }
                                    }
                                    SettingRow(
                                        title = "翻译成",
                                        subtitle = "所有直播频道共用",
                                        value = languageLabel(s.target),
                                        onLeft = { stepTarget(-1) },
                                        onRight = { stepTarget(1) },
                                    ) { stepTarget(1) }

                                    SettingRow(
                                        title = "试译 · ${languageLabel(s.target)}",
                                        subtitle = previewStatus.ifEmpty { if (s.target == "en") "下一班火车中午到站。" else "The next train arrives at noon." },
                                        value = if (previewBusy) "加载中" else "试译",
                                    ) {
                                        if (previewBusy) return@SettingRow
                                        previewBusy = true
                                        scope.launch {
                                            try {
                                                previewStatus = previewTranslation(s)
                                            } catch (e: IOException) {
                                                previewStatus = e.message ?: "试译失败"
                                            } finally {
                                                previewBusy = false
                                            }
                                        }
                                    }
                                }

                                fun stepSize(delta: Int) = tv.edit {
                                    val next = (it.size + delta * 2).let { v -> if (v > 42) 14 else if (v < 14) 42 else v }
                                    it.copy(size = next)
                                }
                                SettingRow(
                                    title = "主字幕字号",
                                    subtitle = "支持左右键微调，步进 2sp",
                                    value = "${s.size}sp",
                                    onLeft = { stepSize(-1) },
                                    onRight = { stepSize(1) },
                                ) { stepSize(1) }

                                fun toggleAlign() = tv.edit { it.copy(captionAlign = if (it.captionAlign == 1) 0 else 1) }
                                SettingRow(
                                    title = "字幕对齐位置",
                                    subtitle = "支持顶部对齐或底部对齐，均采用动态向上滚动消失效果",
                                    value = if (s.captionAlign == 1) "顶部对齐" else "底部对齐",
                                    onLeft = { toggleAlign() },
                                    onRight = { toggleAlign() },
                                ) { toggleAlign() }

                                val isTopAlign = s.captionAlign == 1
                                val edgePct = if (isTopAlign) s.captionTop else s.captionBottom
                                fun stepEdge(delta: Int) {
                                    val next = (edgePct + delta * 5).let { v -> if (v > 45) 5 else if (v < 5) 45 else v }
                                    tv.edit { if (isTopAlign) it.copy(captionTop = next) else it.copy(captionBottom = next) }
                                }
                                SettingRow(
                                    title = if (isTopAlign) "字幕距屏幕顶部" else "字幕距屏幕底部",
                                    subtitle = if (isTopAlign) "默认 8%，可微调以避开台标" else "默认 25%，避开新闻底部滚动条",
                                    value = "$edgePct%",
                                    onLeft = { stepEdge(-1) },
                                    onRight = { stepEdge(1) },
                                ) { stepEdge(1) }

                                fun stepBg(delta: Int) = tv.edit {
                                    val next = (it.background + delta * 10).let { v -> if (v > 90) 0 else if (v < 0) 90 else v }
                                    it.copy(background = next)
                                }
                                SettingRow(
                                    title = "字幕背景不透明度",
                                    subtitle = "调高可增强亮画面下的字幕可读性",
                                    value = "${s.background}%",
                                    onLeft = { stepBg(-1) },
                                    onRight = { stepBg(1) },
                                ) { stepBg(1) }

                                fun stepOutline(delta: Int) = tv.edit { it.copy(outline = (it.outline + delta + 6) % 6) }
                                SettingRow(
                                    title = "字幕描边粗细",
                                    subtitle = "0 为无描边，推荐 2",
                                    value = "${s.outline}",
                                    onLeft = { stepOutline(-1) },
                                    onRight = { stepOutline(1) },
                                ) { stepOutline(1) }
                            }

                            1 -> {
                                SettingRow(
                                    title = "直播源地址 (M3U / TVBox)",
                                    subtitle = s.playlist.ifBlank { "未配置，点击输入订阅链接" },
                                    value = if (s.playlist.isBlank()) "未设置" else "编辑",
                                ) {
                                    tv.activeInput = InputDialogRequest(
                                        title = "直播源订阅地址",
                                        hint = "支持标准 M3U 和 TVBox 文本源，自动发现 x-tvg-url 节目单与 catchup 回看参数。",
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

                                val epgDesc = when {
                                    s.epg.isNotBlank() -> s.epg
                                    tv.discoveredEpgUrl.isNotBlank() -> "自动发现 M3U 内置节目单：${tv.discoveredEpgUrl}"
                                    else -> "留空时将自动使用 M3U 头部自带的 x-tvg-url 节目单"
                                }
                                SettingRow(
                                    title = "节目单地址 (EPG)",
                                    subtitle = epgDesc,
                                    value = when {
                                        s.epg.isNotBlank() -> "手动"
                                        tv.discoveredEpgUrl.isNotBlank() -> "自动"
                                        else -> "未设置"
                                    },
                                    accentColor = if (tv.discoveredEpgUrl.isNotBlank() && s.epg.isBlank()) Emerald else Cyan,
                                ) {
                                    tv.activeInput = InputDialogRequest(
                                        title = "自定义节目单地址 (EPG)",
                                        hint = "留空则自动使用直播源内置的 x-tvg-url，支持 XMLTV (.xml / .xml.gz)。",
                                        placeholder = "https://example.com/epg.xml.gz",
                                        initialValue = s.epg,
                                    ) { value ->
                                        if (value.isNotEmpty() && value.toHttpUrlOrNull() == null) {
                                            "请输入有效的 http:// 或 https:// 地址"
                                        } else {
                                            tv.edit { it.copy(epg = value) }
                                            tv.toast(if (value.isEmpty()) "已恢复自动发现节目单" else "已更新节目单地址")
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

                                fun stepEngine(delta: Int) = tv.edit { cfg ->
                                    val i = availableEngines.indexOf(cfg.defaultEngine())
                                    cfg.copy(liveEngine = availableEngines[(i + delta + availableEngines.size) % availableEngines.size].name)
                                }
                                SettingRow(
                                    title = "默认直播内核",
                                    subtitle = "菜单键可单独设置频道。直连字幕、回看、代理和 HTTPS 使用 Media3",
                                    value = s.defaultEngine().label,
                                    onLeft = { stepEngine(-1) },
                                    onRight = { stepEngine(1) },
                                ) { stepEngine(1) }
                                SettingRow(
                                    title = "播放失败自动切换备用线路",
                                    subtitle = "当前线路超时或报错时自动依次尝试同频道其他线路",
                                    checked = s.autoNextRoute,
                                ) {
                                    tv.edit { it.copy(autoNextRoute = !it.autoNextRoute) }
                                }

                                SettingRow(
                                    title = "线路连接超时时长",
                                    subtitle = "超时未出画面自动判定失败（支持左右键调整）",
                                    value = "${s.bufferTimeoutSec} 秒",
                                    onLeft = { tv.edit { it.copy(bufferTimeoutSec = stepOption(timeoutOptions, it.bufferTimeoutSec, -1)) } },
                                    onRight = { tv.edit { it.copy(bufferTimeoutSec = stepOption(timeoutOptions, it.bufferTimeoutSec, 1)) } },
                                ) {
                                    tv.edit { it.copy(bufferTimeoutSec = stepOption(timeoutOptions, it.bufferTimeoutSec, 1)) }
                                }

                                SettingRow(
                                    title = "订阅缓存时长",
                                    subtitle = "0 小时表示每次启动均拉取最新订阅",
                                    value = "${s.cacheHours} 小时",
                                    onLeft = { tv.edit { it.copy(cacheHours = stepOption(cacheOptions, it.cacheHours, -1)) } },
                                    onRight = { tv.edit { it.copy(cacheHours = stepOption(cacheOptions, it.cacheHours, 1)) } },
                                ) {
                                    tv.edit { it.copy(cacheHours = stepOption(cacheOptions, it.cacheHours, 1)) }
                                }

                                SettingRow(
                                    title = "立即刷新直播源和节目单",
                                    subtitle = "清除本地订阅缓存并重新拉取",
                                    value = "刷新",
                                ) {
                                    tv.clear()
                                }

                                if (s.sources.isNotEmpty()) {
                                    Label("历史直播源（点击切换 · 长按删除）", size = 12, color = Cyan, weight = FontWeight.SemiBold)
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
                                    Label("历史节目单（点击切换 · 长按删除）", size = 12, color = Cyan, weight = FontWeight.SemiBold)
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
                                fun toggleLayout() = tv.edit { it.copy(channelLayout = if (it.channelLayout == 0) 1 else 0) }
                                SettingRow(
                                    title = "选台界面样式",
                                    subtitle = "侧边三栏可同时浏览分组、频道与 7 天回看节目单",
                                    value = channelLayouts[s.channelLayout.coerceIn(0, channelLayouts.lastIndex)],
                                    onLeft = { toggleLayout() },
                                    onRight = { toggleLayout() },
                                ) { toggleLayout() }

                                SettingRow(
                                    title = "上下键换台反转",
                                    subtitle = if (s.reverse) "上键：下一个频道 · 下键：上一个频道" else "上键：上一个频道 · 下键：下一个频道",
                                    checked = s.reverse,
                                ) {
                                    tv.edit { it.copy(reverse = !it.reverse) }
                                }

                                fun stepAspect(delta: Int) = tv.edit { it.copy(aspect = (it.aspect + delta + aspects.size) % aspects.size) }
                                SettingRow(
                                    title = "画面比例",
                                    subtitle = "支持原始、16:9、4:3、拉伸与裁剪铺满（去黑边）",
                                    value = aspects[s.aspect.coerceIn(0, aspects.lastIndex)],
                                    onLeft = { stepAspect(-1) },
                                    onRight = { stepAspect(1) },
                                ) { stepAspect(1) }

                                val sleepRem = tv.sleepRemainingMinutes()
                                fun stepSleep(delta: Int) {
                                    val cur = if (sleepRem <= 0) 0 else sleepOptions.minByOrNull { kotlin.math.abs(it - sleepRem) } ?: 0
                                    val next = stepOption(sleepOptions, cur, delta)
                                    tv.setSleepTimerMinutes(next)
                                }
                                SettingRow(
                                    title = "定时关闭应用",
                                    subtitle = "适合夜间看电视，倒计时结束自动退出",
                                    value = if (sleepRem > 0) "${sleepRem} 分钟" else "关闭",
                                    accentColor = if (sleepRem > 0) Violet else Cyan,
                                    onLeft = { stepSleep(-1) },
                                    onRight = { stepSleep(1) },
                                ) { stepSleep(1) }

                                fun stepClock(delta: Int) = tv.edit { it.copy(clock = (it.clock + delta + clocks.size) % clocks.size) }
                                SettingRow(
                                    title = "屏显时钟",
                                    subtitle = "在右上角显示当前时间",
                                    value = clocks[s.clock.coerceIn(0, clocks.lastIndex)],
                                    onLeft = { stepClock(-1) },
                                    onRight = { stepClock(1) },
                                ) { stepClock(1) }

                                fun stepDensity(delta: Int) = tv.edit {
                                    val next = (it.density + delta * 10).let { v -> if (v > 120) 80 else if (v < 80) 120 else v }
                                    it.copy(density = next)
                                }
                                SettingRow(
                                    title = "界面缩放密度",
                                    subtitle = "调整菜单与卡片的整体大小，不影响视频与字幕",
                                    value = "${s.density}%",
                                    onLeft = { stepDensity(-1) },
                                    onRight = { stepDensity(1) },
                                ) { stepDensity(1) }

                                fun stepFont(delta: Int) = tv.edit {
                                    val next = (it.font + delta * 10).let { v -> if (v > 120) 80 else if (v < 80) 120 else v }
                                    it.copy(font = next)
                                }
                                SettingRow(
                                    title = "界面字体缩放",
                                    subtitle = "独立于字幕字号，适配不同客厅观看距离",
                                    value = "${s.font}%",
                                    onLeft = { stepFont(-1) },
                                    onRight = { stepFont(1) },
                                ) { stepFont(1) }
                            }

                            3 -> {
                                SettingRow(
                                    title = "总代理 (HTTP / SOCKS5)",
                                    subtitle = s.network.globalProxy.ifBlank { "未启用；用于订阅、台标、HTTP/HLS 播放与外网服务，局域网 IP 直连" },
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

                                // Remote shortcut cheat sheet
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(CardShape)
                                        .background(Night)
                                        .border(1.dp, Hairline, CardShape)
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Label("遥控器快捷键指南", size = 12, color = Cyan, weight = FontWeight.SemiBold)
                                    Label("上下键 / 数字键：防抖快速换台 / 直达频道号", size = 11, color = Subtle)
                                    Label("左右键：直播切线路 · 回看快退/快进 15 秒", size = 11, color = Subtle)
                                    Label("确认键：打开三栏选台与 7 天回看 · 长按确认/菜单键：快捷控制面板", size = 11, color = Subtle)
                                    Label("长按频道项：快速收藏 / 取消收藏 · 设置项左右键：直接微调数值", size = 11, color = Subtle)
                                }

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
                                    subtitle = "左上角实时显示 UI 帧率、码率、编码及翻译延迟",
                                    checked = s.debug,
                                ) {
                                    tv.edit { it.copy(debug = !it.debug) }
                                }

                                if (s.recent.isNotEmpty()) {
                                    SettingRow(
                                        title = "清空最近观看历史",
                                        subtitle = "当前已记录 ${s.recent.size} 个常看频道",
                                        value = "清空",
                                    ) {
                                        tv.edit { it.copy(recent = emptyList()) }
                                        tv.toast("已清空最近观看历史")
                                    }
                                }

                                SettingRow(
                                    title = "清除缓存与优选线路记忆",
                                    subtitle = "删除本地订阅/节目单缓存并重置所有频道线路记忆",
                                    value = "清除",
                                ) {
                                    tv.clear()
                                }

                                Label("最近运行日志", size = 12, color = Cyan, weight = FontWeight.SemiBold)
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(CardShape)
                                        .background(Night)
                                        .border(1.dp, Hairline, CardShape)
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    if (log.isEmpty()) {
                                        Label("暂无运行日志", size = 12, color = Muted)
                                    } else {
                                        log.take(30).forEach { entry ->
                                            Label(entry, size = 11, color = Subtle, maxLines = 2)
                                        }
                                    }
                                }
                            }

                            5 -> {
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    Pairing(
                                        address = address,
                                        pin = pin,
                                        heading = "局域网手机配置、遥控与推包",
                                        subtitle = "同一 Wi-Fi 下扫码即可批量编辑订阅、遥控换台或上传安装 APK",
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
                        .border(1.dp, Hairline, RoundedCornerShape(18.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Label("视译直播 · 设置", size = 18, weight = FontWeight.Bold)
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
                // Balanced landscape TV settings panel: fits all 6 categories + return button cleanly at 720p
                Row(
                    Modifier
                        .fillMaxSize(0.92f)
                        .absorbPanelTaps(onActivity)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Night.copy(alpha = 0.95f))
                        .border(1.dp, Hairline, RoundedCornerShape(20.dp))
                        .padding(18.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Column(
                        Modifier
                            .width(196.dp)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Column(Modifier.padding(bottom = 4.dp, start = 4.dp)) {
                                Label("视译直播", size = 19, weight = FontWeight.Bold)
                                Label("系统设置", size = 11, color = Muted)
                            }
                            categories.forEachIndexed { index, name ->
                                Tile(
                                    modifier = Modifier.fillMaxWidth(),
                                    initial = index == category,
                                    selected = index == category,
                                    showSelectedBar = true,
                                    horizontalPadding = 12.dp,
                                    verticalPadding = 8.dp,
                                    onFocus = { category = index },
                                    click = { category = index },
                                ) {
                                    Label(
                                        name,
                                        size = 14,
                                        color = if (index == category) Cyan else Snow,
                                        weight = if (index == category) FontWeight.SemiBold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                        Chip("返回播放", modifier = Modifier.fillMaxWidth()) { tv.panel = Panel.None }
                    }

                    Box(Modifier.width(1.dp).fillMaxHeight().background(Hairline))

                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Label(categories[category], size = 18, weight = FontWeight.Bold, color = Cyan)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Label("左右键微调 · 返回退出", size = 11, color = Muted)
                                if (category == 0) {
                                    Badge(
                                        if (s.ws.isNotBlank() && s.token.isNotBlank()) "翻译已配置" else "待配置翻译服务",
                                        color = if (s.ws.isNotBlank() && s.token.isNotBlank()) Emerald else Gold,
                                    )
                                }
                            }
                        }
                        categoryDetail(Modifier.weight(1f).fillMaxWidth())
                    }
                }
            }
        }
    }
}
