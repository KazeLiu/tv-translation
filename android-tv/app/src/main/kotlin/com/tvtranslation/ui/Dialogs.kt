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
import com.tvtranslation.data.Settings
import com.tvtranslation.data.Station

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
                .fillMaxWidth(0.88f)
                .widthIn(max = 560.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(PanelColor)
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(18.dp))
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

@Composable
fun ChannelSearchDialog(tv: Tv, s: Settings, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var fieldFocused by remember { mutableStateOf(false) }
    val fieldFocus = remember { FocusRequester() }

    val matches = remember(query, tv.stations) {
        val q = query.trim().lowercase()
        tv.stations.withIndex().filter { (idx, st) ->
            q.isEmpty() ||
                st.name.lowercase().contains(q) ||
                st.group.lowercase().contains(q) ||
                st.alias.lowercase().contains(q) ||
                (idx + 1).toString() == q
        }.take(60)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.9f)
                .fillMaxHeight(0.84f)
                .widthIn(max = 640.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(PanelColor)
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Label("搜索频道", size = 19, weight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Badge("共 ${matches.size} 项", color = Subtle)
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
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                if (query.isEmpty()) {
                    Label("输入频道名称、分组或频道号（如 CCTV、卫视、NHK、13）", size = 14, color = Muted)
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
            if (matches.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Label("没有找到匹配的频道", size = 15, color = Muted)
                }
            } else {
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 2.dp),
                ) {
                    items(matches, key = { it.value.key }) { item ->
                        val station = item.value
                        val favourite = station.key in s.favorites
                        val currentProg = tv.guide[station.key]?.firstOrNull { tv.now in it.start until it.end }
                        Tile(
                            modifier = Modifier.fillMaxWidth(),
                            selected = item.index == tv.index,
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
                                            "${item.index + 1}  ${station.name}",
                                            size = 15,
                                            weight = FontWeight.Medium,
                                            color = if (favourite) Gold else Snow,
                                        )
                                        if (favourite) Label("★", size = 13, color = Gold)
                                        if (s.translation[station.key]?.enabled == true) Badge("译", color = Gold)
                                    }
                                    Label(
                                        "${station.group}  ·  ${currentProg?.title ?: "${station.routes.size} 条线路"}",
                                        size = 12,
                                        color = Muted,
                                    )
                                }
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

@Composable
fun RoutePickerDialog(tv: Tv, s: Settings, station: Station, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.86f)
                .widthIn(max = 520.dp)
                .heightIn(max = 460.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(PanelColor)
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Label("选择播放线路", size = 18, weight = FontWeight.SemiBold)
                    Label("${station.name} · 共 ${station.routes.size} 条线路", size = 12, color = Muted)
                }
                Chip("关闭") { onDismiss() }
            }
            LazyColumn(
                Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(station.routes) { idx, route ->
                    val active = idx == tv.line
                    val preferred = route.host in s.hosts
                    SettingRow(
                        title = "线路 ${idx + 1}" + if (active) "（当前）" else "",
                        subtitle = route.host.ifBlank { route.url },
                        value = when {
                            active -> "当前"
                            preferred -> "已连通"
                            else -> "切换"
                        },
                        selected = active,
                        initial = active,
                    ) {
                        tv.select(tv.index, s, idx)
                        tv.toast("已切换到线路 ${idx + 1}/${station.routes.size}")
                        onDismiss()
                    }
                }
            }
        }
    }
}
