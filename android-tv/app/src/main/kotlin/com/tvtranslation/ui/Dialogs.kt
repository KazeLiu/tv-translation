package com.tvtranslation.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.util.UnstableApi
import com.tvtranslation.data.Settings
import com.tvtranslation.data.Station
import com.tvtranslation.data.currentProgramme
import com.tvtranslation.player.probeRouteLatency
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

data class InputDialogRequest(
    val title: String,
    val hint: String = "",
    val placeholder: String = "",
    val initialValue: String = "",
    val isSecret: Boolean = false,
    val onSubmit: (String) -> String?,
)

@Composable
fun TextInputDialog(request: InputDialogRequest, onDismiss: () -> Unit) {
    var value by remember(request) { mutableStateOf(request.initialValue) }
    var error by remember(request) { mutableStateOf("") }
    var fieldFocused by remember { mutableStateOf(false) }
    val fieldFocus = remember { FocusRequester() }

    fun submit() {
        val message = request.onSubmit(value.trim())
        if (message == null) onDismiss() else error = message
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.86f)
                .widthIn(max = 560.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(PanelColor)
                .border(1.dp, Hairline, RoundedCornerShape(18.dp))
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Label(request.title, size = 19, weight = FontWeight.SemiBold)
            if (request.hint.isNotEmpty()) {
                Label(request.hint, size = 13, color = Muted, maxLines = 3)
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(CardShape)
                    .background(Night)
                    .border(
                        width = if (fieldFocused) 2.dp else 1.dp,
                        color = if (error.isNotEmpty()) Coral else if (fieldFocused) Cyan else Color.White.copy(alpha = 0.16f),
                        shape = CardShape,
                    )
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                if (value.isEmpty() && request.placeholder.isNotEmpty()) {
                    Label(request.placeholder, size = 15, color = Muted.copy(alpha = 0.7f))
                }
                BasicTextField(
                    value = value,
                    onValueChange = {
                        value = it
                        if (error.isNotEmpty()) error = ""
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(fieldFocus)
                        .onFocusChanged { fieldFocused = it.isFocused },
                    singleLine = true,
                    textStyle = TextStyle(color = Snow, fontSize = 15.sp),
                    cursorBrush = SolidColor(Cyan),
                    visualTransformation = if (request.isSecret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
            }
            if (error.isNotEmpty()) {
                Label(error, size = 13, color = Coral, maxLines = 2)
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            ) {
                if (value.isNotEmpty()) {
                    Chip("清空") {
                        value = ""
                        error = ""
                    }
                }
                Chip("取消") { onDismiss() }
                Chip("保存", selected = true) { submit() }
            }
        }
    }

    LaunchedEffect(request) {
        runCatching { fieldFocus.requestFocus() }
    }
}

private val quickSearchTags = listOf("CCTV", "卫视", "体育", "影视", "凤凰", "国际", "回看", "广播", "收藏")
private val tvKeypadRows = listOf(
    listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
    listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"),
    listOf("A", "S", "D", "F", "G", "H", "J", "K", "L"),
    listOf("Z", "X", "C", "V", "B", "N", "M", "退格", "清空"),
)

@UnstableApi
@Composable
fun ChannelSearchDialog(tv: Tv, s: Settings, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var showKeypad by remember { mutableStateOf(false) }
    var fieldFocused by remember { mutableStateOf(false) }
    val fieldFocus = remember { FocusRequester() }
    val nowBucket = tv.now / 30_000L

    val matches = remember(query, tv.stations, s.favorites) {
        val q = query.trim().lowercase()
        tv.stations.withIndex().filter { (idx, st) ->
            when {
                q.isEmpty() -> true
                q == "回看" -> st.hasCatchup
                q == "广播" -> st.isRadio
                q == "收藏" -> st.key in s.favorites
                else -> st.name.lowercase().contains(q) ||
                    st.group.lowercase().contains(q) ||
                    st.alias.lowercase().contains(q) ||
                    (idx + 1).toString() == q
            }
        }.take(80)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.92f)
                .fillMaxHeight(0.88f)
                .widthIn(max = 760.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(PanelColor)
                .border(1.dp, Hairline, RoundedCornerShape(18.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Label("搜索频道", size = 19, weight = FontWeight.Bold)
                    Badge("匹配 ${matches.size} 台", color = Cyan)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Chip(
                        text = if (showKeypad) "隐藏遥控键盘" else "遥控器键盘",
                        selected = showKeypad,
                        accentColor = Cyan,
                    ) { showKeypad = !showKeypad }
                    if (query.isNotEmpty()) {
                        Chip("清空") { query = "" }
                    }
                    Chip("关闭") { onDismiss() }
                }
            }

            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(CardShape)
                    .background(Night)
                    .border(
                        if (fieldFocused) 2.dp else 1.dp,
                        if (fieldFocused) Cyan else Color.White.copy(alpha = 0.16f),
                        CardShape,
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                if (query.isEmpty()) {
                    Label("输入频道名、分组、频道号，或点选下方快捷筛选 / 遥控器键盘", size = 13, color = Muted)
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(fieldFocus)
                        .onFocusChanged { fieldFocused = it.isFocused },
                    singleLine = true,
                    textStyle = TextStyle(color = Snow, fontSize = 15.sp),
                    cursorBrush = SolidColor(Cyan),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        matches.firstOrNull()?.let {
                            tv.select(it.index, s)
                            tv.panel = Panel.None
                            onDismiss()
                        }
                    }),
                )
            }

            // Quick filter chips for instant D-pad filtering
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                items(quickSearchTags) { tag ->
                    val active = query.equals(tag, ignoreCase = true)
                    Tile(
                        selected = active,
                        accentColor = if (tag == "收藏") Gold else if (tag == "回看") Emerald else Cyan,
                        horizontalPadding = 10.dp,
                        verticalPadding = 6.dp,
                        click = { query = if (active) "" else tag },
                    ) {
                        Label(
                            tag,
                            size = 12,
                            color = if (active) Snow else Subtle,
                            weight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        )
                    }
                }
            }

            if (showKeypad) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(CardShape)
                        .background(Night.copy(alpha = 0.85f))
                        .border(1.dp, Hairline, CardShape)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    tvKeypadRows.forEach { row ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            row.forEach { key ->
                                val isAction = key.length > 1
                                Tile(
                                    modifier = Modifier.weight(if (isAction) 1.6f else 1f),
                                    accentColor = if (isAction) Gold else Cyan,
                                    horizontalPadding = 4.dp,
                                    verticalPadding = 6.dp,
                                    click = {
                                        query = when (key) {
                                            "退格" -> query.dropLast(1)
                                            "清空" -> ""
                                            else -> query + key
                                        }
                                    },
                                ) {
                                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                        Label(
                                            key,
                                            size = if (isAction) 12 else 13,
                                            color = if (isAction) Gold else Snow,
                                            weight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (matches.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Label("没有找到匹配的频道，试试更换关键词", size = 15, color = Muted)
                }
            } else {
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                    contentPadding = PaddingValues(vertical = 2.dp),
                ) {
                    items(matches, key = { it.value.key }) { item ->
                        val station = item.value
                        val favourite = station.key in s.favorites
                        val currentProg = remember(tv.guide, station.key, nowBucket) {
                            tv.guide.currentProgramme(station.key, tv.now)
                        }
                        Tile(
                            modifier = Modifier.fillMaxWidth(),
                            selected = item.index == tv.index,
                            showSelectedBar = true,
                            accentColor = if (favourite) Gold else Cyan,
                            onLong = { tv.toggleFavorite(station, s) },
                            click = {
                                tv.select(item.index, s)
                                tv.panel = Panel.None
                                onDismiss()
                            },
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Logo(station, size = 36.dp)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Label(
                                            "${item.index + 1}",
                                            size = 12,
                                            color = Cyan,
                                            weight = FontWeight.SemiBold,
                                        )
                                        Label(
                                            station.name,
                                            modifier = Modifier.weight(1f, fill = false),
                                            size = 15,
                                            weight = FontWeight.Medium,
                                            color = if (favourite) Gold else Snow,
                                        )
                                        if (favourite) Label("★", size = 13, color = Gold)
                                        if (s.translation[station.key]?.enabled == true) Badge("译", color = Gold)
                                        if (station.hasCatchup) Badge("回看", color = Emerald)
                                    }
                                    Label(
                                        "${station.group}  ·  ${currentProg?.title ?: "${station.routes.size} 条线路"}",
                                        size = 12,
                                        color = Muted,
                                    )
                                }
                                Badge("${station.routes.size} 线", color = Subtle, background = Color.White.copy(alpha = 0.08f))
                            }
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        runCatching { fieldFocus.requestFocus() }
    }
}

@UnstableApi
@Composable
fun RoutePickerDialog(tv: Tv, s: Settings, station: Station, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var probing by remember { mutableStateOf(false) }
    val latencies = remember(station.key) { mutableStateMapOf<Int, Long>() } // -1L = failed/unreachable
    val preferredUrl = s.preferredRoutes[station.key]

    fun startProbe() {
        if (probing) return
        probing = true
        latencies.clear()
        scope.launch {
            val sem = Semaphore(6)
            val indices = station.routes.indices.take(24)
            indices.map { idx ->
                async {
                    sem.withPermit {
                        val ms = probeRouteLatency(station.routes[idx], s.ua, s.network)
                        latencies[idx] = ms ?: -1L
                    }
                }
            }.awaitAll()
            probing = false
            val best = latencies.entries.filter { it.value > 0L }.minByOrNull { it.value }
            if (best != null) {
                tv.toast("测速完成：最快为线路 ${best.key + 1} (${best.value}ms)")
            } else {
                tv.toast("测速完成：暂未检测到可用 HTTP 响应")
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.88f)
                .widthIn(max = 600.dp)
                .heightIn(max = 520.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(PanelColor)
                .border(1.dp, Hairline, RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Label("选择播放线路", size = 18, weight = FontWeight.Bold)
                    Label("${station.name} · 共 ${station.routes.size} 条线路", size = 12, color = Muted)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Chip(
                        text = if (probing) "测速中…" else "一键测速",
                        selected = probing,
                        accentColor = Emerald,
                    ) { startProbe() }
                    Chip("关闭") { onDismiss() }
                }
            }
            LazyColumn(
                Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                itemsIndexed(station.routes) { idx, route ->
                    val active = idx == tv.line
                    val isPreferred = route.url == preferredUrl
                    val latency = latencies[idx]
                    Tile(
                        modifier = Modifier.fillMaxWidth(),
                        selected = active,
                        initial = active,
                        showSelectedBar = true,
                        accentColor = if (active) Cyan else if (isPreferred) Gold else Cyan,
                        click = {
                            tv.select(tv.index, s, idx)
                            tv.toast("已切换到线路 ${idx + 1}/${station.routes.size}")
                            onDismiss()
                        },
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Label(
                                        "线路 ${idx + 1}",
                                        size = 14,
                                        weight = FontWeight.SemiBold,
                                        color = if (active) Cyan else Snow,
                                    )
                                    Badge(route.protocolTag, color = Subtle, background = Color.White.copy(alpha = 0.08f))
                                    if (route.supportsCatchup) Badge("回看", color = Emerald)
                                    if (isPreferred && !active) Badge("优选", color = Gold)
                                }
                                Label(route.displayLabel, size = 12, color = Muted)
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                when {
                                    latency != null && latency > 0L -> {
                                        val color = when {
                                            latency < 300L -> Emerald
                                            latency < 1000L -> Gold
                                            else -> Coral
                                        }
                                        Badge("${latency}ms", color = color)
                                    }
                                    latency == -1L -> Badge("超时", color = Coral)
                                }
                                if (active) Badge("当前", color = Cyan)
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
fun AudioTrackPickerDialog(tv: Tv, onDismiss: () -> Unit) {
    val tracks = tv.controller.audioTracks
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.75f)
                .widthIn(max = 460.dp)
                .heightIn(max = 420.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(PanelColor)
                .border(1.dp, Hairline, RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Label("切换音轨", size = 18, weight = FontWeight.Bold)
                Chip("关闭") { onDismiss() }
            }
            if (tracks.isEmpty()) {
                Label("当前频道仅检测到单音轨", size = 14, color = Muted)
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(tracks) { _, option ->
                        SettingRow(
                            title = option.label,
                            value = if (option.selected) "当前" else "选择",
                            selected = option.selected,
                            initial = option.selected,
                            accentColor = Emerald,
                        ) {
                            tv.controller.selectAudioTrack(option)
                            tv.toast("已切换音轨：${option.label}")
                            onDismiss()
                        }
                    }
                }
            }
        }
    }
}
