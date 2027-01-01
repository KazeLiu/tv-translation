package com.tvtranslation.ui

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.tv.material3.Text
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.tvtranslation.data.*
import com.tvtranslation.translation.Subtitle
import com.tvtranslation.translation.SubtitleCue
import com.tvtranslation.translation.activeRollingCues
import com.tvtranslation.translation.languageLabel
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

val Night = Color(0xff0b0e14)
val PanelColor = Color(0xf2131822)
val CardIdle = Color(0xd9171e2d)
val CardSelected = Color(0xf01a3550)
val CardFocused = Color(0xff144b73)
val Cyan = Color(0xff38bdf8)
val CyanSoft = Color(0x2e38bdf8)
val Gold = Color(0xfff59e0b)
val Emerald = Color(0xff34d399)
val Coral = Color(0xfff87171)
val Snow = Color(0xfff8fafc)
val Muted = Color(0xff94a3b8)
val Subtle = Color(0xffcbd5e1)
val CardShape = RoundedCornerShape(14.dp)
val PillShape = RoundedCornerShape(999.dp)
val Shade = Brush.verticalGradient(listOf(Color.Transparent, Color(0xd4080b10), Color(0xf2080b10)))
val TopShade = Brush.verticalGradient(listOf(Color(0xc8080b10), Color.Transparent))

private val clockFormat = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
fun time(ms: Long): String = clockFormat.format(Instant.ofEpochMilli(ms))

@Composable
fun Label(
    text: String,
    modifier: Modifier = Modifier,
    size: Int = 15,
    color: Color = Snow,
    weight: FontWeight = FontWeight.Normal,
    maxLines: Int = 1,
    align: TextAlign = TextAlign.Start,
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontSize = size.sp,
        fontWeight = weight,
        maxLines = maxLines,
        textAlign = align,
        style = TextStyle(fontFeatureSettings = "tnum"),
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Badge(
    text: String,
    color: Color = Cyan,
    background: Color = color.copy(alpha = 0.16f),
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .clip(PillShape)
            .background(background)
            .border(1.dp, color.copy(alpha = 0.32f), PillShape)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Label(text, size = 11, color = color, weight = FontWeight.SemiBold)
    }
}

@Composable
fun Spinner(modifier: Modifier = Modifier.size(20.dp), color: Color = Cyan, strokeWidth: Dp = 2.5.dp) {
    val transition = rememberInfiniteTransition(label = "spinner")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
        label = "angle",
    )
    Canvas(modifier) {
        val stroke = Stroke(width = strokeWidth.toPx(), cap = StrokeCap.Round)
        drawCircle(color = color.copy(alpha = 0.18f), style = stroke)
        drawArc(
            color = color,
            startAngle = angle,
            sweepAngle = 100f,
            useCenter = false,
            style = stroke,
        )
    }
}

@Composable
fun TogglePill(checked: Boolean) {
    val trackColor = if (checked) Cyan else Color.White.copy(alpha = 0.18f)
    val thumbOffset by animateDpAsState(if (checked) 18.dp else 0.dp, spring(stiffness = 700f), label = "toggle")
    Box(
        Modifier
            .width(42.dp)
            .height(24.dp)
            .clip(PillShape)
            .background(trackColor)
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .offset(x = thumbOffset)
                .size(18.dp)
                .clip(CircleShape)
                .background(if (checked) Night else Snow)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Tile(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    initial: Boolean = false,
    accentColor: Color = Cyan,
    focusRequester: FocusRequester? = null,
    onFocus: (() -> Unit)? = null,
    onLong: (() -> Unit)? = null,
    click: () -> Unit,
    content: @Composable () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val requester = focusRequester ?: remember { FocusRequester() }
    val scale by animateFloatAsState(if (focused) 1.03f else 1f, spring(stiffness = 650f), label = "focus")
    val borderColor = when {
        focused -> accentColor
        selected -> accentColor.copy(alpha = 0.45f)
        else -> Color.White.copy(alpha = 0.10f)
    }
    val fillColor = when {
        focused -> CardFocused
        selected -> CardSelected
        else -> CardIdle
    }
    Box(
        modifier
            .scale(scale)
            .shadow(if (focused) 10.dp else 0.dp, CardShape)
            .clip(CardShape)
            .background(fillColor)
            .border(if (focused) 2.dp else 1.dp, borderColor, CardShape)
            .focusRequester(requester)
            .onFocusChanged {
                val nowFocused = it.isFocused
                focused = nowFocused
                if (nowFocused) onFocus?.invoke()
            }
            .combinedClickable(onLongClick = onLong, onClick = click)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        content()
    }
    LaunchedEffect(initial) {
        if (initial) runCatching { requester.requestFocus() }
    }
}

@Composable
fun Chip(
    text: String,
    initial: Boolean = false,
    selected: Boolean = false,
    accentColor: Color = Cyan,
    modifier: Modifier = Modifier,
    onFocus: (() -> Unit)? = null,
    onLong: (() -> Unit)? = null,
    click: () -> Unit,
) {
    Tile(
        modifier = modifier,
        initial = initial,
        selected = selected,
        accentColor = accentColor,
        onFocus = onFocus,
        onLong = onLong,
        click = click,
    ) {
        Label(
            text = text,
            color = if (selected) accentColor else Snow,
            weight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}

@Composable
fun SettingRow(
    title: String,
    subtitle: String = "",
    value: String? = null,
    checked: Boolean? = null,
    selected: Boolean = false,
    initial: Boolean = false,
    onLong: (() -> Unit)? = null,
    click: () -> Unit,
) {
    Tile(
        modifier = Modifier.fillMaxWidth(),
        selected = selected,
        initial = initial,
        onLong = onLong,
        click = click,
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Label(title, size = 15, weight = FontWeight.Medium, color = Snow)
                if (subtitle.isNotEmpty()) {
                    Label(subtitle, size = 12, color = Muted, maxLines = 2)
                }
            }
            when {
                checked != null -> TogglePill(checked)
                value != null -> Badge(value, color = if (selected) Gold else Cyan)
            }
        }
    }
}

@Composable
fun Pairing(
    address: String?,
    pin: String,
    heading: String,
    subtitle: String = "",
    loading: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Column(
        Modifier
            .widthIn(max = 560.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(PanelColor)
            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(20.dp))
            .padding(horizontal = 28.dp, vertical = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (loading) Spinner(Modifier.size(20.dp), Cyan)
            Label(heading, size = 20, weight = FontWeight.SemiBold, maxLines = 2, align = TextAlign.Center)
        }
        if (subtitle.isNotEmpty()) {
            Label(subtitle, size = 13, color = Gold, maxLines = 3, align = TextAlign.Center)
        }
        if (address?.startsWith("http://") == true) {
            val qr = remember(address, pin) {
                val matrix = QRCodeWriter().encode("$address#$pin", BarcodeFormat.QR_CODE, 384, 384)
                val pixels = IntArray(384 * 384) {
                    if (matrix[it % 384, it / 384]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                }
                Bitmap.createBitmap(pixels, 384, 384, Bitmap.Config.ARGB_8888).asImageBitmap()
            }
            Box(
                Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White)
                    .padding(8.dp)
            ) {
                Image(qr, "手机扫码配置", Modifier.size(136.dp))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Label("手机浏览器访问 $address", size = 13, color = Subtle, align = TextAlign.Center)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Label("配对码", size = 13, color = Muted)
                    Badge(pin, color = Cyan)
                }
            }
        } else {
            Label(address ?: "等待局域网连接…", size = 14, color = Muted)
        }
        Row(
            Modifier.padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
            content = actions,
        )
    }
}

val LocalLogoLoader = staticCompositionLocalOf<ImageLoader> { error("Missing logo loader") }

@Composable
fun rememberLogoLoader(network: NetworkSettings): ImageLoader {
    val context = LocalContext.current.applicationContext
    val loader = remember(network) {
        val base = SingletonImageLoader.get(context)
        if (network.content === http) base else base.newBuilder().components {
            add(OkHttpNetworkFetcherFactory(callFactory = { network.content }))
        }.build()
    }
    DisposableEffect(loader) {
        onDispose { if (loader !== SingletonImageLoader.get(context)) loader.shutdown() }
    }
    return loader
}

@Composable
fun Logo(station: Station, size: Dp = 38.dp) {
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(11.dp))
            .background(Brush.linearGradient(listOf(Color(0xff145b82), Color(0xff243652)))),
        contentAlignment = Alignment.Center,
    ) {
        val loader = LocalLogoLoader.current
        var failed by remember(station.logo, loader) { mutableStateOf(false) }
        if (station.logo.isBlank() || failed) {
            Label(station.name.take(1).ifEmpty { "TV" }, size = 17, weight = FontWeight.Bold)
        } else {
            AsyncImage(
                model = station.logo,
                imageLoader = loader,
                contentDescription = station.name,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
fun Timeline(programme: Programme, now: Long) {
    val duration = (programme.end - programme.start).coerceAtLeast(1L)
    val amount = ((now - programme.start).toFloat() / duration).coerceIn(0f, 1f)
    Box(
        Modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(PillShape)
            .background(Color.White.copy(alpha = 0.16f))
    ) {
        Box(
            Modifier
                .fillMaxWidth(amount)
                .fillMaxHeight()
                .background(Brush.horizontalGradient(listOf(Color(0xff0ea5e9), Cyan)))
        )
    }
}

private class RollEntry<T>(
    val id: Any,
    initialItem: T,
    val state: MutableTransitionState<Boolean>,
) {
    var item by mutableStateOf(initialItem)
}

@Composable
private fun <T> RollUpColumn(
    items: List<T>,
    resetKey: Any,
    key: (T) -> Any,
    modifier: Modifier = Modifier,
    itemContent: @Composable (T) -> Unit,
) {
    val entries = remember(resetKey) { mutableStateListOf<RollEntry<T>>() }

    SideEffect {
        val activeIds = HashSet<Any>(items.size)
        for (item in items) activeIds.add(key(item))

        for (entry in entries) {
            if (entry.id !in activeIds) {
                entry.state.targetState = false
            }
        }
        for (item in items) {
            val id = key(item)
            val existing = entries.firstOrNull { it.id == id }
            if (existing != null) {
                existing.item = item
                existing.state.targetState = true
            } else {
                entries.add(
                    RollEntry(
                        id = id,
                        initialItem = item,
                        state = MutableTransitionState(false).apply { targetState = true },
                    )
                )
            }
        }
    }

    val idleExitedIds = entries.filter { !it.state.targetState && it.state.isIdle }.map { it.id }
    LaunchedEffect(idleExitedIds) {
        if (idleExitedIds.isNotEmpty()) {
            entries.removeAll { it.id in idleExitedIds && !it.state.targetState && it.state.isIdle }
        }
    }

    Column(
        modifier = modifier
            .clipToBounds()
            .animateContentSize(animationSpec = tween(220, easing = FastOutSlowInEasing)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        for (entry in entries) {
            key(entry.id) {
                AnimatedVisibility(
                    visibleState = entry.state,
                    enter = fadeIn(tween(180)) +
                        slideInVertically(tween(220, easing = FastOutSlowInEasing)) { it / 2 } +
                        expandVertically(tween(220, easing = FastOutSlowInEasing), expandFrom = Alignment.Bottom),
                    exit = fadeOut(tween(240)) +
                        slideOutVertically(tween(260, easing = FastOutSlowInEasing)) { -it } +
                        shrinkVertically(tween(260, easing = FastOutSlowInEasing), shrinkTowards = Alignment.Top),
                ) {
                    itemContent(entry.item)
                }
            }
        }
    }
}

private data class RollingVisualLine(
    val id: String,
    val text: String,
    val committed: Boolean,
    val isLatest: Boolean,
)

@Composable
private fun OutlinedSubtitleText(
    text: String,
    color: Color,
    outline: Int,
    style: TextStyle,
    maxLines: Int = 1,
) {
    Box(contentAlignment = Alignment.Center) {
        if (outline > 0) {
            Text(
                text = text,
                color = Color.Black,
                maxLines = maxLines,
                style = style.copy(drawStyle = Stroke(width = outline.toFloat() * 2f)),
            )
        }
        Text(
            text = text,
            color = color,
            maxLines = maxLines,
            style = style,
        )
    }
}

// Exiting rows stay composed briefly even after a channel change clears the list.
internal fun latestTranslation(cues: List<SubtitleCue>): Long? =
    cues.lastOrNull { it.translated.isNotBlank() }?.segment

@Composable
fun Caption(
    s: Settings,
    cues: List<SubtitleCue>,
    lang: String = "",
    resetKey: Any = Unit,
) {
    val measurer = rememberTextMeasurer()
    val singleTrack = s.mode == 2 || s.mode == 3
    val nonItalicLang = lang.startsWith("zh") || s.mode == 2

    BoxWithConstraints(contentAlignment = Alignment.Center) {
        val maxTextPx = (constraints.maxWidth - 36).coerceAtLeast(1)
        val hasBounded = constraints.hasBoundedWidth && constraints.maxWidth > 40

        if (singleTrack) {
            val baseStyle = TextStyle(
                fontSize = s.size.sp,
                textAlign = TextAlign.Center,
                fontWeight = FontWeight.SemiBold,
            )
            val visualLines = buildList {
                val latestSeg = cues.lastOrNull()?.segment ?: -1L
                for (cue in cues) {
                    val content = if (s.mode == 2) cue.translated else cue.text
                    if (content.isEmpty()) continue
                    val style = baseStyle.copy(
                        fontStyle = if (cue.committed || nonItalicLang) FontStyle.Normal else FontStyle.Italic,
                    )
                    if (hasBounded) {
                        val layout = measurer.measure(
                            text = content,
                            style = style,
                            constraints = Constraints(maxWidth = maxTextPx),
                        )
                        for (lineIdx in 0 until layout.lineCount) {
                            val start = layout.getLineStart(lineIdx)
                            val end = layout.getLineEnd(lineIdx, visibleEnd = true)
                            val piece = content.substring(start, end).trimEnd()
                            if (piece.isNotEmpty()) {
                                add(
                                    RollingVisualLine(
                                        id = "${cue.segment}:$lineIdx",
                                        text = piece,
                                        committed = cue.committed,
                                        isLatest = cue.segment == latestSeg,
                                    )
                                )
                            }
                        }
                    } else {
                        add(
                            RollingVisualLine(
                                id = "${cue.segment}:0",
                                text = content,
                                committed = cue.committed,
                                isLatest = cue.segment == latestSeg,
                            )
                        )
                    }
                }
            }.takeLast(3)

            AnimatedVisibility(
                visible = visualLines.isNotEmpty(),
                enter = fadeIn(tween(180)),
                exit = fadeOut(tween(260)),
            ) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.Black.copy(alpha = s.background / 100f))
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    RollUpColumn(
                        items = visualLines,
                        resetKey = resetKey,
                        key = { it.id },
                    ) { line ->
                        val lineAlpha by animateFloatAsState(
                            targetValue = when {
                                line.isLatest && line.committed -> 1f
                                line.isLatest -> 0.92f
                                else -> 0.78f
                            },
                            animationSpec = tween(200),
                            label = "lineAlpha",
                        )
                        val lineStyle = baseStyle.copy(
                            fontStyle = if (line.committed || nonItalicLang) FontStyle.Normal else FontStyle.Italic,
                        )
                        Box(Modifier.alpha(lineAlpha).padding(vertical = 1.dp)) {
                            OutlinedSubtitleText(
                                text = line.text,
                                color = Snow,
                                outline = s.outline,
                                style = lineStyle,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        } else {
            val visibleCues = cues.takeLast(2)
            val translatedSeg = latestTranslation(visibleCues)
            val latestSeg = visibleCues.lastOrNull()?.segment ?: -1L
            AnimatedVisibility(
                visible = visibleCues.isNotEmpty(),
                enter = fadeIn(tween(180)),
                exit = fadeOut(tween(260)),
            ) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.Black.copy(alpha = s.background / 100f))
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    RollUpColumn(
                        items = visibleCues,
                        resetKey = resetKey,
                        key = { it.segment },
                    ) { cue ->
                        val isLatest = cue.segment == latestSeg
                        val cueAlpha by animateFloatAsState(
                            targetValue = when {
                                isLatest && cue.committed -> 1f
                                isLatest -> 0.92f
                                else -> 0.72f
                            },
                            animationSpec = tween(200),
                            label = "cueAlpha",
                        )
                        val tracks = if (cue.text.isNotEmpty() && cue.text == cue.translated) {
                            listOf(cue.text to true)
                        } else when (s.mode) {
                            0 -> listOf(cue.translated to true, cue.text to false)
                            else -> listOf(cue.text to false, cue.translated to true)
                        }.filter { it.first.isNotEmpty() }

                        Column(
                            Modifier
                                .alpha(cueAlpha)
                                .padding(vertical = if (visibleCues.size > 1) 3.dp else 1.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            for ((text, main) in tracks) {
                                val style = TextStyle(
                                    fontSize = (if (main) s.size else (s.size * 18 / 26).coerceAtLeast(12)).sp,
                                    textAlign = TextAlign.Center,
                                    fontWeight = if (main) FontWeight.SemiBold else FontWeight.Normal,
                                    fontStyle = if (cue.committed || main || lang.startsWith("zh")) {
                                        FontStyle.Normal
                                    } else {
                                        FontStyle.Italic
                                    },
                                )
                                // A new ASR draft often arrives before the previous translation.
                                // Keep two lines for the newest available translation until replaced.
                                val limit = if (isLatest || (main && cue.segment == translatedSeg)) 2 else 1
                                val trimmed = if (hasBounded) {
                                    val layout = measurer.measure(
                                        text = text,
                                        style = style,
                                        constraints = Constraints(maxWidth = maxTextPx),
                                    )
                                    if (layout.lineCount <= limit) text
                                    else text.substring(layout.getLineStart(layout.lineCount - limit))
                                } else text

                                OutlinedSubtitleText(
                                    text = trimmed,
                                    color = if (main) Snow else Subtle,
                                    outline = s.outline,
                                    style = style,
                                    maxLines = limit,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun Caption(s: Settings, sub: Subtitle, resetKey: Any = Unit) {
    val fallbackCues = remember(sub.segment, sub.text, sub.translated, sub.committed, sub.cues) {
        if (sub.cues.isNotEmpty()) {
            sub.cues
        } else if (sub.text.isNotEmpty() || sub.translated.isNotEmpty()) {
            listOf(
                SubtitleCue(
                    segment = sub.segment.coerceAtLeast(1L),
                    text = sub.text,
                    translated = sub.translated,
                    committed = sub.committed,
                    updatedAt = SystemClock.elapsedRealtime(),
                )
            )
        } else {
            emptyList()
        }
    }
    Caption(s = s, cues = fallbackCues, lang = sub.lang, resetKey = resetKey)
}

@Composable
fun ToastOverlay(message: String, tick: Int) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(tick) {
        if (tick == 0 || message.isEmpty()) return@LaunchedEffect
        visible = true
        delay(2600)
        visible = false
    }
    Box(
        Modifier
            .fillMaxSize()
            .padding(top = 24.dp, start = 24.dp, end = 24.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = visible && message.isNotEmpty(),
            enter = fadeIn(tween(180)) + slideInVertically { -it / 2 },
            exit = fadeOut(tween(220)) + slideOutVertically { -it / 2 },
        ) {
            Row(
                Modifier
                    .shadow(12.dp, PillShape)
                    .clip(PillShape)
                    .background(PanelColor)
                    .border(1.dp, Cyan.copy(alpha = 0.45f), PillShape)
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(Cyan))
                Label(message, size = 14, weight = FontWeight.Medium, color = Snow)
            }
        }
    }
}

@Composable
fun Overlay(tv: Tv, s: Settings, station: Station, subtitle: Subtitle?) {
    var showPreviewSample by remember { mutableStateOf(false) }
    var showBuffering by remember { mutableStateOf(false) }
    var captionClock by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }

    val rawCues = subtitle?.cues.orEmpty()
    LaunchedEffect(rawCues) {
        if (rawCues.isEmpty()) return@LaunchedEffect
        while (true) {
            val now = SystemClock.elapsedRealtime()
            captionClock = now
            if (activeRollingCues(rawCues, now, s.mode).isEmpty()) break
            delay(350)
        }
    }

    LaunchedEffect(tv.subtitlePreviewTick) {
        if (tv.subtitlePreviewTick == 0) return@LaunchedEffect
        showPreviewSample = true
        delay(3800)
        showPreviewSample = false
    }

    LaunchedEffect(tv.buffering, tv.playbackError) {
        if (tv.buffering && tv.playbackError.isEmpty()) {
            delay(550)
            showBuffering = true
        } else {
            showBuffering = false
        }
    }

    val liveCues = remember(rawCues, captionClock, s.mode) {
        activeRollingCues(rawCues, captionClock, s.mode)
    }

    val previewCues = remember(s.captionAlign, s.captionTop, s.captionBottom) {
        val alignLabel = if (s.captionAlign == 1) "顶部对齐 · 距顶 ${s.captionTop}%" else "底部对齐 · 距底 ${s.captionBottom}%"
        listOf(
            SubtitleCue(
                segment = 1001L,
                text = "Previous line rolls up smoothly.",
                translated = "上一句字幕会随新内容平滑向上滚动",
                committed = true,
                updatedAt = 0L,
            ),
            SubtitleCue(
                segment = 1002L,
                text = "Live caption position preview.",
                translated = "当前字幕预览（$alignLabel）",
                committed = false,
                updatedAt = 0L,
            ),
        )
    }

    val displayCues = when {
        liveCues.isNotEmpty() -> liveCues
        showPreviewSample && tv.panel == Panel.Quick -> previewCues
        else -> emptyList()
    }

    val allowSubtitle = tv.panel == Panel.None || tv.panel == Panel.Quick
    if (allowSubtitle) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val screenH = maxHeight
            val isTop = s.captionAlign == 1
            if (isTop) {
                val effectiveTopPct = if (s.debug) maxOf(s.captionTop, 10) else s.captionTop
                val topPad = screenH * (effectiveTopPct / 100f)
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(top = topPad, start = 48.dp, end = 48.dp),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Box(Modifier.fillMaxWidth(0.92f), contentAlignment = Alignment.TopCenter) {
                        Caption(
                            s = s,
                            cues = displayCues,
                            lang = subtitle?.lang.orEmpty(),
                            resetKey = station.key,
                        )
                    }
                }
            } else {
                val effectiveBottomPct = when {
                    tv.panel == Panel.Quick -> maxOf(s.captionBottom, 28)
                    tv.banner -> maxOf(s.captionBottom, 26)
                    else -> s.captionBottom
                }
                val bottomPad = screenH * (effectiveBottomPct / 100f)
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(bottom = bottomPad, start = 28.dp, end = 28.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(Modifier.fillMaxWidth(0.92f), contentAlignment = Alignment.BottomCenter) {
                        Caption(
                            s = s,
                            cues = displayCues,
                            lang = subtitle?.lang.orEmpty(),
                            resetKey = station.key,
                        )
                    }
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 20.dp)) {
        if (tv.panel == Panel.None) {
            val clock = time(tv.now)
            Row(
                Modifier.align(Alignment.TopEnd),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (s.clock == 1 || s.clock >= 2 && (clock.endsWith(":00") || s.clock == 3 && clock.endsWith(":30"))) {
                    Box(
                        Modifier
                            .clip(PillShape)
                            .background(Color(0x88080b10))
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Label(clock, size = 18, weight = FontWeight.Medium)
                    }
                }
                if (subtitle != null) {
                    val color = when (subtitle.status) {
                        "识别中" -> Emerald
                        "检测中", "连接中", "离线重连" -> Gold
                        else -> Coral
                    }
                    Row(
                        Modifier
                            .clip(PillShape)
                            .background(Color(0x88080b10))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                        if (subtitle.status != "识别中") {
                            Label(subtitle.status, size = 12, color = color, weight = FontWeight.Medium)
                        }
                    }
                }
            }

            if (tv.banner && tv.playbackError.isEmpty()) {
                val entries = tv.guide[station.key].orEmpty()
                val p = entries.indexOfFirst { tv.now in it.start until it.end }
                val pref = s.translation[station.key]
                Row(
                    Modifier
                        .align(Alignment.BottomStart)
                        .widthIn(max = 540.dp)
                        .shadow(16.dp, CardShape)
                        .clip(CardShape)
                        .background(PanelColor)
                        .border(1.dp, Color.White.copy(alpha = 0.12f), CardShape)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Logo(station, size = 44.dp)
                    Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Badge((tv.index + 1).toString().padStart(2, '0'), color = Cyan)
                            Label(station.name, size = 19, weight = FontWeight.SemiBold)
                            if (station.key in s.favorites) Label("★", size = 15, color = Gold)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Badge("线路 ${tv.line + 1}/${station.routes.size}", color = Subtle, background = Color.White.copy(alpha = 0.08f))
                            if (tv.quality.isNotEmpty()) Badge(tv.quality, color = Cyan)
                            if (pref?.enabled == true) {
                                val srcCode = subtitle?.lang?.takeIf { it.isNotEmpty() } ?: pref.source
                                val langText = if (s.mode == 3) "${languageLabel(srcCode)}听写"
                                else "${languageLabel(srcCode)} → ${languageLabel(s.target)}"
                                Badge(langText, color = Gold)
                            }
                        }
                        if (p >= 0) {
                            val next = entries.getOrNull(p + 1)?.title
                            Label(
                                "正在播出：${entries[p].title}" + (next?.let { "   ·   稍后：$it" } ?: ""),
                                size = 13,
                                color = Subtle,
                            )
                            Timeline(entries[p], tv.now)
                        }
                    }
                }
            }
        }

        if (s.debug) {
            var fps by remember { mutableIntStateOf(0) }
            LaunchedEffect(Unit) {
                var start = withFrameMillis { it }
                var count = 0
                while (true) {
                    val now = withFrameMillis { it }
                    count++
                    if (now - start >= 1000) {
                        fps = count
                        count = 0
                        start = now
                    }
                }
            }
            val subMetrics = subtitle?.let {
                "  |  ${it.status} ${languageLabel(it.lang)}  取音→回包 ${it.audioAge}ms  ASR ${it.asr}ms  译 ${it.latency}ms"
            }.orEmpty()
            Label(
                "UI ${fps}fps  ·  ${tv.quality.ifEmpty { "缓冲中" }}  ·  ${tv.route?.host.orEmpty()}$subMetrics",
                Modifier
                    .align(Alignment.TopStart)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xb8080b10))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                size = 12,
                color = Subtle,
            )
        }

        if (showBuffering && tv.panel == Panel.None && tv.playbackError.isEmpty()) {
            Row(
                Modifier
                    .align(Alignment.Center)
                    .clip(PillShape)
                    .background(PanelColor)
                    .border(1.dp, Color.White.copy(alpha = 0.12f), PillShape)
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Spinner(Modifier.size(20.dp), Cyan)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Label("正在缓冲 · ${station.name}", size = 14, weight = FontWeight.Medium)
                    Label(
                        "线路 ${tv.line + 1}/${station.routes.size}" +
                            (tv.route?.host?.takeIf(String::isNotBlank)?.let { " · $it" } ?: ""),
                        size = 11,
                        color = Muted,
                    )
                }
            }
        }

        if (tv.playbackError.isNotEmpty() && tv.panel == Panel.None) {
            Column(
                Modifier
                    .align(Alignment.Center)
                    .widthIn(max = 500.dp)
                    .shadow(18.dp, RoundedCornerShape(18.dp))
                    .clip(RoundedCornerShape(18.dp))
                    .background(PanelColor)
                    .border(1.dp, Coral.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Badge("播放中断", color = Coral)
                Label("${station.name}（线路 ${tv.line + 1}/${station.routes.size}）", size = 17, weight = FontWeight.SemiBold)
                Label(tv.playbackError, size = 13, color = Subtle, maxLines = 3, align = TextAlign.Center)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Chip("重试播放", initial = true) { tv.retryPlayback() }
                    if (station.routes.size > 1) {
                        Chip("切换线路") { tv.showRoutePicker = true }
                    }
                    Chip("下一频道") { tv.select(tv.index + if (s.reverse) -1 else 1, s) }
                    Chip("选台") { tv.panel = Panel.Channels }
                    Chip("设置") { tv.openSettings(3) }
                }
            }
        }
    }
}
