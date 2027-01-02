package com.tvtranslation.ui

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.KeyEvent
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
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.media3.common.util.UnstableApi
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

val Night = Color(0xff080c14)
val PanelColor = Color(0xf0101724)
val SurfaceElevated = Color(0xf5172133)
val CardIdle = Color(0xd6161f30)
val CardSelected = Color(0xee16344d)
val CardFocused = Color(0xff14507a)
val Cyan = Color(0xff38bdf8)
val CyanSoft = Color(0x2e38bdf8)
val Gold = Color(0xfffbbf24)
val Emerald = Color(0xff34d399)
val Coral = Color(0xfff87171)
val Violet = Color(0xffa78bfa)
val Snow = Color(0xfff8fafc)
val Muted = Color(0xff94a3b8)
val Subtle = Color(0xffcbd5e1)
val Hairline = Color.White.copy(alpha = 0.11f)
val CardShape = RoundedCornerShape(12.dp)
val PillShape = RoundedCornerShape(999.dp)
val Shade = Brush.verticalGradient(listOf(Color.Transparent, Color(0xcc060a11), Color(0xf5060a11)))
val TopShade = Brush.verticalGradient(listOf(Color(0xc8060a11), Color.Transparent))

private val clockFormat = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
fun time(ms: Long): String = clockFormat.format(Instant.ofEpochMilli(ms))

fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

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
            .border(1.dp, color.copy(alpha = 0.34f), PillShape)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Label(text, size = 11, color = color, weight = FontWeight.SemiBold)
    }
}

@Composable
fun KeyHintBar(hints: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        hints.forEach { (key, desc) ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color.White.copy(alpha = 0.10f))
                        .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(5.dp))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                ) {
                    Label(key, size = 10, color = Subtle, weight = FontWeight.SemiBold)
                }
                Label(desc, size = 11, color = Muted)
            }
        }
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
    showSelectedBar: Boolean = false,
    horizontalPadding: Dp = 12.dp,
    verticalPadding: Dp = 9.dp,
    focusRequester: FocusRequester? = null,
    onFocus: (() -> Unit)? = null,
    onLeft: (() -> Unit)? = null,
    onRight: (() -> Unit)? = null,
    onLong: (() -> Unit)? = null,
    click: () -> Unit,
    content: @Composable () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val requester = focusRequester ?: remember { FocusRequester() }
    val scale by animateFloatAsState(if (focused) 1.022f else 1f, spring(stiffness = 700f), label = "focus")
    val borderColor = when {
        focused -> accentColor
        selected -> accentColor.copy(alpha = 0.48f)
        else -> Color.White.copy(alpha = 0.09f)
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
            .onPreviewKeyEvent { keyEvent ->
                val native = keyEvent.nativeKeyEvent
                if (native.action == KeyEvent.ACTION_DOWN) {
                    when (native.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> if (onLeft != null) {
                            onLeft()
                            return@onPreviewKeyEvent true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> if (onRight != null) {
                            onRight()
                            return@onPreviewKeyEvent true
                        }
                    }
                }
                false
            }
            .combinedClickable(onLongClick = onLong, onClick = click),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (showSelectedBar && (selected || focused)) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .padding(vertical = 8.dp)
                    .width(3.dp)
                    .height(22.dp)
                    .clip(PillShape)
                    .background(accentColor)
            )
        }
        Box(
            Modifier.padding(
                start = if (showSelectedBar) horizontalPadding + 2.dp else horizontalPadding,
                end = horizontalPadding,
                top = verticalPadding,
                bottom = verticalPadding,
            ),
            contentAlignment = Alignment.CenterStart,
        ) {
            content()
        }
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
    focusRequester: FocusRequester? = null,
    onFocus: (() -> Unit)? = null,
    onLong: (() -> Unit)? = null,
    click: () -> Unit,
) {
    Tile(
        modifier = modifier,
        initial = initial,
        selected = selected,
        accentColor = accentColor,
        focusRequester = focusRequester,
        onFocus = onFocus,
        onLong = onLong,
        click = click,
    ) {
        Label(
            text = text,
            size = 14,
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
    accentColor: Color = Cyan,
    onLeft: (() -> Unit)? = null,
    onRight: (() -> Unit)? = null,
    onLong: (() -> Unit)? = null,
    click: () -> Unit,
) {
    val adjustable = onLeft != null || onRight != null
    Tile(
        modifier = Modifier.fillMaxWidth(),
        selected = selected,
        initial = initial,
        accentColor = accentColor,
        onLeft = onLeft,
        onRight = onRight,
        onLong = onLong,
        click = click,
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Label(title, size = 14, weight = FontWeight.Medium, color = Snow)
                if (subtitle.isNotEmpty()) {
                    Label(subtitle, size = 11, color = Muted, maxLines = 2)
                }
            }
            when {
                checked != null -> TogglePill(checked)
                value != null -> {
                    val display = if (adjustable) "‹ $value ›" else value
                    Badge(display, color = if (selected) Gold else accentColor)
                }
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
            .border(1.dp, Hairline, RoundedCornerShape(20.dp))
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
            .clip(RoundedCornerShape((size.value * 0.26f).dp))
            .background(Brush.linearGradient(listOf(Color(0xff144b73), Color(0xff1e293b))))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape((size.value * 0.26f).dp)),
        contentAlignment = Alignment.Center,
    ) {
        val loader = LocalLogoLoader.current
        var failed by remember(station.logo, loader) { mutableStateOf(false) }
        if (station.logo.isBlank() || failed) {
            val badgeText = when {
                station.isRadio -> "FM"
                station.name.startsWith("CCTV", true) -> station.name.take(5)
                else -> station.name.take(2).ifEmpty { "TV" }
            }
            Label(
                badgeText,
                size = if (badgeText.length > 2) 10 else 15,
                weight = FontWeight.Bold,
                color = Cyan,
            )
        } else {
            AsyncImage(
                model = station.logo,
                imageLoader = loader,
                contentDescription = station.name,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize().padding(2.dp),
            )
        }
    }
}

@Composable
fun Timeline(programme: Programme, now: Long, height: Dp = 3.dp) {
    val duration = (programme.end - programme.start).coerceAtLeast(1L)
    val amount = ((now - programme.start).toFloat() / duration).coerceIn(0f, 1f)
    Box(
        Modifier
            .fillMaxWidth()
            .height(height)
            .clip(PillShape)
            .background(Color.White.copy(alpha = 0.16f))
    ) {
        Box(
            Modifier
                .fillMaxWidth(amount)
                .fillMaxHeight()
                .background(Brush.horizontalGradient(listOf(Color(0xff0284c7), Cyan)))
        )
    }
}

@Composable
private fun RadioStage(
    station: Station,
    programme: Programme?,
    now: Long,
    isPlaying: Boolean,
    isMuted: Boolean,
    quality: String,
) {
    val transition = rememberInfiniteTransition(label = "eq")
    val barHeights = listOf(
        transition.animateFloat(0.25f, 1f, infiniteRepeatable(tween(420, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "b0"),
        transition.animateFloat(0.45f, 0.95f, infiniteRepeatable(tween(560, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "b1"),
        transition.animateFloat(0.2f, 1f, infiniteRepeatable(tween(380, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "b2"),
        transition.animateFloat(0.5f, 0.85f, infiniteRepeatable(tween(610, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "b3"),
        transition.animateFloat(0.3f, 0.92f, infiniteRepeatable(tween(470, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "b4"),
    )

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xff0f2744), Color(0xff0a111f), Night),
                )
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .widthIn(max = 460.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(PanelColor.copy(alpha = 0.92f))
                .border(1.dp, Cyan.copy(alpha = 0.25f), RoundedCornerShape(24.dp))
                .padding(horizontal = 32.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Logo(station, size = 76.dp)
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Badge("音频广播", color = Violet)
                    Badge(station.group, color = Subtle)
                    if (quality.isNotEmpty()) Badge(quality, color = Cyan)
                }
                Label(station.name, size = 24, weight = FontWeight.Bold, align = TextAlign.Center, maxLines = 2)
            }
            Row(
                Modifier.height(34.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                barHeights.forEach { anim ->
                    val frac = if (isPlaying && !isMuted) anim.value else 0.22f
                    Box(
                        Modifier
                            .width(7.dp)
                            .fillMaxHeight(frac)
                            .clip(PillShape)
                            .background(Brush.verticalGradient(listOf(Cyan, Violet)))
                    )
                }
            }
            if (programme != null) {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Label("正在播出：${programme.title}", size = 14, color = Subtle, align = TextAlign.Center, maxLines = 2)
                    Timeline(programme, now, height = 4.dp)
                }
            }
        }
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
            .padding(top = 22.dp, start = 24.dp, end = 24.dp),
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
                    .padding(horizontal = 18.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(Cyan))
                Label(message, size = 14, weight = FontWeight.Medium, color = Snow)
            }
        }
    }
}

private val replaySpeeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

@UnstableApi
@Composable
fun ReplayControlBar(tv: Tv, s: Settings, session: CatchupSession) {
    val ctrl = tv.controller
    val totalMs = ctrl.durationMs.takeIf { it > 0L }
        ?: (session.programme.end - session.programme.start).coerceAtLeast(1000L)
    val posMs = ctrl.positionMs.coerceIn(0L, totalMs)
    val bufMs = ctrl.bufferedPositionMs.coerceIn(posMs, totalMs)
    val progress = (posMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
    val buffered = (bufMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)

    Box(
        Modifier
            .fillMaxSize()
            .background(Shade)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { tv.replayHudVisible = false })
            }
            .padding(horizontal = 28.dp, vertical = 22.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { tv.showReplayHud() })
                }
                .clip(RoundedCornerShape(18.dp))
                .background(PanelColor)
                .border(1.dp, Gold.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Badge("回看中", color = Gold)
                    Label(session.station.name, size = 15, color = Subtle, weight = FontWeight.Medium)
                    Label("·", size = 15, color = Muted)
                    Label(session.programme.title, modifier = Modifier.weight(1f, fill = false), size = 16, weight = FontWeight.SemiBold)
                }
                Label(
                    "${time(session.programme.start)} - ${time(session.programme.end)}",
                    size = 12,
                    color = Muted,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(PillShape)
                        .background(Color.White.copy(alpha = 0.14f))
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(buffered)
                            .fillMaxHeight()
                            .background(Color.White.copy(alpha = 0.28f))
                    )
                    Box(
                        Modifier
                            .fillMaxWidth(progress)
                            .fillMaxHeight()
                            .background(Brush.horizontalGradient(listOf(Gold, Cyan)))
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Label(formatDuration(posMs), size = 12, color = Snow)
                    Label(formatDuration(totalMs), size = 12, color = Muted)
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Chip("-30秒") {
                    ctrl.seekBy(-30_000L)
                    tv.showReplayHud()
                }
                Chip(if (ctrl.isPlaying) "暂停" else "继续播放", initial = true, selected = true) {
                    ctrl.togglePlayPause()
                    tv.showReplayHud()
                }
                Chip("+30秒") {
                    ctrl.seekBy(30_000L)
                    tv.showReplayHud()
                }
                Chip("倍速 ${ctrl.playbackSpeed}x") {
                    val idx = replaySpeeds.indexOfFirst { it > ctrl.playbackSpeed + 0.01f }.takeIf { it >= 0 } ?: 0
                    ctrl.setSpeed(replaySpeeds[idx])
                    tv.toast("回看倍速：${replaySpeeds[idx]}x")
                    tv.showReplayHud()
                }
                Chip("上一节目") {
                    if (!tv.stepCatchupProgramme(-1, s)) tv.toast("已是该频道最早可回看节目")
                    tv.showReplayHud()
                }
                Chip("下一节目") {
                    if (!tv.stepCatchupProgramme(1, s)) tv.toast("已到达最新节目")
                    tv.showReplayHud()
                }
                Spacer(Modifier.weight(1f))
                Chip("● 返回直播", selected = true, accentColor = Emerald) {
                    tv.exitCatchup()
                }
            }
        }
    }
}

@UnstableApi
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
            delay(500)
            showBuffering = true
        } else {
            showBuffering = false
        }
    }

    val currentProg = remember(tv.guide, station.key, tv.now / 15_000L) {
        tv.guide.currentProgramme(station.key, tv.now)
    }

    // Ambient audio stage for radio channels or audio-only streams
    if ((station.isRadio || tv.controller.isAudioOnly) && tv.playbackError.isEmpty()) {
        RadioStage(
            station = station,
            programme = tv.catchup?.programme ?: currentProg,
            now = tv.now,
            isPlaying = tv.controller.isPlaying,
            isMuted = tv.controller.isMuted,
            quality = tv.quality,
        )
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
                    tv.panel == Panel.Quick -> maxOf(s.captionBottom, 42)
                    tv.replayHudVisible && tv.catchup != null -> maxOf(s.captionBottom, 34)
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

    Box(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp)) {
        if (tv.panel == Panel.None) {
            val clock = time(tv.now)
            val sleepMin = tv.sleepRemainingMinutes()
            Row(
                Modifier.align(Alignment.TopEnd),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tv.catchup?.let { session ->
                    val speedSuffix = if (tv.controller.playbackSpeed != 1f) " · ${tv.controller.playbackSpeed}x" else ""
                    Row(
                        Modifier
                            .clip(PillShape)
                            .background(Color(0xb8101724))
                            .border(1.dp, Gold.copy(alpha = 0.55f), PillShape)
                            .padding(horizontal = 11.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(Gold))
                        Label("回看 · ${session.programme.title.take(14)}$speedSuffix", size = 12, color = Gold, weight = FontWeight.SemiBold)
                    }
                }
                if (tv.controller.isMuted) {
                    Badge("已静音", color = Coral, background = Color(0xb8101724))
                }
                if (sleepMin > 0) {
                    Badge("定时 ${sleepMin}分", color = Violet, background = Color(0xb8101724))
                }
                if (s.clock == 1 || s.clock >= 2 && (clock.endsWith(":00") || s.clock == 3 && clock.endsWith(":30"))) {
                    Box(
                        Modifier
                            .clip(PillShape)
                            .background(Color(0x98080c14))
                            .border(1.dp, Hairline, PillShape)
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Label(clock, size = 16, weight = FontWeight.Medium)
                    }
                }
                if (subtitle != null) {
                    val color = when (subtitle.status) {
                        "识别中" -> Emerald
                        "检测中", "连接中", "离线重连", "后台取流" -> Gold
                        else -> Coral
                    }
                    Row(
                        Modifier
                            .clip(PillShape)
                            .background(Color(0x98080c14))
                            .border(1.dp, color.copy(alpha = 0.35f), PillShape)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
                        if (subtitle.status != "识别中") {
                            Label(subtitle.status, size = 12, color = color, weight = FontWeight.Medium)
                        }
                    }
                }
            }

            // Cinema bottom info banner (uses displayStation for zero-latency channel zapping)
            val bannerStation = tv.displayStation ?: station
            val bannerIdx = tv.displayIndex
            val isSamePlaying = bannerStation.key == station.key
            val showBanner = tv.banner && tv.playbackError.isEmpty() && !(tv.catchup != null && tv.replayHudVisible)

            AnimatedVisibility(
                visible = showBanner,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 3 },
                exit = fadeOut(tween(220)) + slideOutVertically(tween(200)) { it / 3 },
            ) {
                val entries = tv.guide[bannerStation.key].orEmpty()
                val p = entries.currentIndexAt(tv.now)
                val pref = s.translation[bannerStation.key]
                val activeCatchup = tv.catchup?.takeIf { it.station.key == bannerStation.key }

                Column(
                    Modifier
                        .fillMaxWidth()
                        .shadow(18.dp, RoundedCornerShape(18.dp))
                        .clip(RoundedCornerShape(18.dp))
                        .background(PanelColor)
                        .border(1.dp, Hairline, RoundedCornerShape(18.dp))
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Logo(bannerStation, size = 48.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Badge((bannerIdx + 1).toString().padStart(2, '0'), color = Cyan)
                                Label(bannerStation.name, size = 20, weight = FontWeight.Bold)
                                Badge(bannerStation.group, color = Subtle, background = Color.White.copy(alpha = 0.08f))
                                if (bannerStation.key in s.favorites) Label("★", size = 15, color = Gold)
                                if (activeCatchup != null) Badge("回看中", color = Gold)
                                else if (bannerStation.hasCatchup && entries.isNotEmpty()) Badge("支持回看", color = Emerald)
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val lineNum = if (isSamePlaying) tv.line + 1 else 1
                                Badge(
                                    "线路 $lineNum/${bannerStation.routes.size}",
                                    color = Subtle,
                                    background = Color.White.copy(alpha = 0.08f),
                                )
                                if (isSamePlaying && tv.quality.isNotEmpty()) {
                                    Badge(tv.quality, color = Cyan)
                                }
                                if (pref?.enabled == true) {
                                    val srcCode = if (isSamePlaying) {
                                        subtitle?.lang?.takeIf { it.isNotEmpty() } ?: pref.source
                                    } else pref.source
                                    val langText = if (s.mode == 3) "${languageLabel(srcCode)}听写"
                                    else "${languageLabel(srcCode)} → ${languageLabel(s.target)}"
                                    Badge(langText, color = Gold)
                                }
                            }
                        }
                        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Label(time(tv.now), size = 20, weight = FontWeight.SemiBold, color = Snow)
                            Label(
                                if (activeCatchup != null) "左右键 快进退 · OK 控条" else "OK 选台 · 左右键 切线路 · 菜单 快捷",
                                size = 11,
                                color = Muted,
                            )
                        }
                    }

                    if (activeCatchup != null) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Label("正在回看：${activeCatchup.programme.title}", size = 13, color = Gold, weight = FontWeight.Medium)
                            Label(
                                "${time(activeCatchup.programme.start)} - ${time(activeCatchup.programme.end)}",
                                size = 12,
                                color = Muted,
                            )
                        }
                    } else if (p >= 0) {
                        val curr = entries[p]
                        val next = entries.getOrNull(p + 1)
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Label(
                                    "正在播出：${curr.title}（${time(curr.start)} - ${time(curr.end)}）",
                                    modifier = Modifier.weight(1f),
                                    size = 13,
                                    color = Snow,
                                    weight = FontWeight.Medium,
                                )
                                if (next != null) {
                                    Spacer(Modifier.width(14.dp))
                                    Label(
                                        "稍后 ${time(next.start)} ${next.title}",
                                        size = 12,
                                        color = Muted,
                                    )
                                }
                            }
                            Timeline(curr, tv.now, height = 3.5.dp)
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
            val bitrate = tv.controller.videoBitrateKbps.takeIf { it > 0 }?.let { " · ${it}kbps" }.orEmpty()
            val subMetrics = subtitle?.let {
                "  |  ${it.status} ${languageLabel(it.lang)}  延迟 ${it.audioAge}ms  ASR ${it.asr}ms  译 ${it.latency}ms"
            }.orEmpty()
            Label(
                "UI ${fps}fps  ·  ${tv.quality.ifEmpty { "缓冲中" }}$bitrate  ·  ${tv.route?.displayLabel.orEmpty()}$subMetrics",
                Modifier
                    .align(Alignment.TopStart)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xb8080c14))
                    .border(1.dp, Hairline, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                size = 11,
                color = Subtle,
            )
        }

        if (!tv.controller.isPlaying && tv.panel == Panel.None && !tv.replayHudVisible && tv.playbackError.isEmpty() && !showBuffering) {
            Row(
                Modifier
                    .align(Alignment.Center)
                    .clip(PillShape)
                    .background(PanelColor)
                    .border(1.dp, Cyan.copy(alpha = 0.45f), PillShape)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(Gold))
                Label("已暂停 · 按播放键继续", size = 14, weight = FontWeight.Medium)
            }
        }

        if (showBuffering && tv.panel == Panel.None && tv.playbackError.isEmpty()) {
            val elapsedSec = ((tv.now - tv.bufferingSince).coerceAtLeast(0L) / 1000L)
            Row(
                Modifier
                    .align(Alignment.Center)
                    .clip(PillShape)
                    .background(PanelColor)
                    .border(1.dp, Cyan.copy(alpha = 0.3f), PillShape)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Spinner(Modifier.size(20.dp), Cyan)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val remaining = ((tv.relayStartsAt - maxOf(System.currentTimeMillis(), tv.now) + 999) / 1000).coerceAtLeast(0)
                    val modeText = when {
                        tv.catchup != null -> "正在加载回看"
                        remaining > 0 -> "中转听译 · 预缓冲 ${remaining}s"
                        subtitle?.status == "后台取流" && tv.relayStartsAt == 0L -> "后台取流"
                        else -> "正在缓冲"
                    }
                    Label(
                        "$modeText · ${station.name}" + if (remaining == 0L && elapsedSec >= 2) " (${elapsedSec}s)" else "",
                        size = 14,
                        weight = FontWeight.Medium,
                    )
                    Label(
                        "线路 ${tv.line + 1}/${station.routes.size}" +
                            if (tv.relayStartsAt > 0L) " · 直播延迟约 ${s.relayDelaySec} 秒"
                            else (tv.route?.displayLabel?.takeIf(String::isNotBlank)?.let { " · $it" } ?: ""),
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
                    .widthIn(max = 560.dp)
                    .shadow(18.dp, RoundedCornerShape(18.dp))
                    .clip(RoundedCornerShape(18.dp))
                    .background(PanelColor)
                    .border(1.dp, Coral.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Badge(if (tv.catchup != null) "回看播放中断" else "播放中断", color = Coral)
                Label("${station.name}（线路 ${tv.line + 1}/${station.routes.size}）", size = 18, weight = FontWeight.SemiBold)
                Label(tv.playbackError, size = 13, color = Subtle, maxLines = 3, align = TextAlign.Center)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (tv.catchup != null) {
                        Chip("返回直播", initial = true, selected = true, accentColor = Emerald) { tv.exitCatchup() }
                    }
                    Chip("重试播放", initial = tv.catchup == null) { tv.retryPlayback() }
                    if (station.routes.size > 1 && tv.catchup == null) {
                        Chip("切换线路") { tv.showRoutePicker = true }
                    }
                    Chip("下一频道") { tv.select(tv.index + if (s.reverse) -1 else 1, s) }
                    Chip("选台") { tv.openChannels() }
                    Chip("设置") { tv.openSettings(3) }
                }
            }
        }
    }

    val catchupSession = tv.catchup
    if (catchupSession != null && tv.replayHudVisible && tv.panel == Panel.None && tv.playbackError.isEmpty()) {
        ReplayControlBar(tv, s, catchupSession)
    }
}
