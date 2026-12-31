package com.tvtranslation.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.*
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
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

val Night = Color(0xff0b0e14)
val PanelColor = Color(0xf0131822)
val Cyan = Color(0xff38bdf8)
val Gold = Color(0xfff59e0b)
val Snow = Color(0xfff8fafc)
val Muted = Color(0xffcbd5e1)
val CardShape = RoundedCornerShape(16.dp)
val Shade = Brush.verticalGradient(listOf(Color.Transparent, Color(0xe0080b10)))
private val clockFormat = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
fun time(ms: Long): String = clockFormat.format(Instant.ofEpochMilli(ms))

@Composable
fun Label(text: String, modifier: Modifier = Modifier, size: Int = 15, color: Color = Snow) {
    Text(text, modifier, color = color, fontSize = size.sp, maxLines = 1,
        style = TextStyle(fontFeatureSettings = "tnum"), overflow = TextOverflow.Ellipsis)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Tile(
    modifier: Modifier = Modifier, selected: Boolean = false, initial: Boolean = false,
    onLong: (() -> Unit)? = null, click: () -> Unit, content: @Composable () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val scale by animateFloatAsState(if (focused) 1.04f else 1f, spring(stiffness = 600f), label = "focus")
    val accent = if (focused) Cyan else Color.White.copy(alpha = .12f)
    Box(modifier.scale(scale).shadow(if (focused) 8.dp else 0.dp, CardShape)
        .clip(CardShape).background(if (focused) Color(0xff164669) else if (selected) Color(0xff1c3853) else PanelColor)
        .border(if (focused) 2.dp else 1.dp, accent, CardShape)
        .focusRequester(focus).onFocusChanged { focused = it.isFocused }
        .combinedClickable(onLongClick = onLong, onClick = click).padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart) { content() }
    LaunchedEffect(initial) { if (initial) focus.requestFocus() }
}

@Composable
fun Chip(text: String, initial: Boolean = false, selected: Boolean = false, onLong: (() -> Unit)? = null,
         click: () -> Unit) {
    Tile(initial = initial, selected = selected, onLong = onLong, click = click) {
        Label(text, color = if (selected) Cyan else Snow)
    }
}

@Composable
fun Pairing(address: String?, pin: String, heading: String) {
    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
        Label(heading, size = 22)
        if (address?.startsWith("http://") == true) {
            val qr = remember(address, pin) {
                val matrix = QRCodeWriter().encode("$address#$pin", BarcodeFormat.QR_CODE, 384, 384)
                val pixels = IntArray(384 * 384) { if (matrix[it % 384, it / 384]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
                Bitmap.createBitmap(pixels, 384, 384, Bitmap.Config.ARGB_8888).asImageBitmap()
            }
            Image(qr, "手机扫码配置", Modifier.size(144.dp).clip(RoundedCornerShape(10.dp)))
            Label(address, color = Muted)
            Label("配对码  $pin", size = 18, color = Cyan)
        } else Label(address ?: "等待局域网连接", color = Muted)
    }
}

val LocalLogoLoader = staticCompositionLocalOf<ImageLoader> { error("Missing logo loader") }

@Composable
fun rememberLogoLoader(network: NetworkSettings): ImageLoader {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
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
fun Logo(station: Station) {
    Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp))
        .background(Brush.linearGradient(listOf(Color(0xff145b82), Color(0xff243652)))),
        contentAlignment = Alignment.Center) {
        val loader = LocalLogoLoader.current
        var failed by remember(station.logo, loader) { mutableStateOf(false) }
        if (station.logo.isBlank() || failed) Label(station.name.take(1), size = 19)
        else AsyncImage(model = station.logo, imageLoader = loader, contentDescription = station.name, onError = { failed = true },
            modifier = Modifier.fillMaxSize())
    }
}

@Composable
fun Timeline(programme: Programme, now: Long) {
    val amount = ((now - programme.start).toFloat() / (programme.end - programme.start)).coerceIn(0f, 1f)
    Box(Modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = .16f))) {
        Box(Modifier.fillMaxWidth(amount).fillMaxHeight()
            .background(Brush.horizontalGradient(listOf(Color(0xff0ea5e9), Cyan))))
    }
}

@Composable
fun Caption(s: Settings, sub: Subtitle) {
    val alpha by animateFloatAsState(if (sub.committed) 1f else .92f, tween(150), label = "subtitle")
    val lines = when (s.mode) {
        0 -> listOf(sub.translated to true, sub.text to false)
        1 -> listOf(sub.text to false, sub.translated to true)
        2 -> listOf(sub.translated to true)
        else -> listOf(sub.text to true)
    }.filter { it.first.isNotEmpty() }
    if (lines.isEmpty()) return
    val measurer = rememberTextMeasurer()
    Column(Modifier.alpha(alpha).background(Color.Black.copy(alpha = s.background / 100f), RoundedCornerShape(8.dp))
        .padding(horizontal = 14.dp, vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        for ((text, main) in lines) {
            val style = TextStyle(fontSize = (if (main) s.size else s.size * 18 / 26).sp,
                textAlign = TextAlign.Center, fontWeight = if (main) FontWeight.SemiBold else FontWeight.Normal,
                fontStyle = if (sub.committed || sub.lang.startsWith("zh")) FontStyle.Normal else FontStyle.Italic)
            BoxWithConstraints {
                // A partial contains the entire open sentence. Keep its newest two wrapped lines.
                val layout = measurer.measure(text, style, constraints = Constraints(maxWidth = constraints.maxWidth))
                val visible = if (layout.lineCount <= 2) text else text.substring(layout.getLineStart(layout.lineCount - 2))
                if (s.outline > 0) Text(visible, color = Color.Black, maxLines = 2,
                    style = style.copy(drawStyle = Stroke(width = s.outline.toFloat() * 2)))
                Text(visible, color = if (main) Snow else Muted, maxLines = 2, style = style)
            }
        }
    }
}

@Composable
fun Overlay(tv: Tv, s: Settings, station: Station, subtitle: Subtitle?) {
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(subtitle?.segment, subtitle?.text, subtitle?.translated, subtitle?.committed) {
        show = !subtitle?.text.isNullOrEmpty() || !subtitle?.translated.isNullOrEmpty()
        delay(3500)
        show = false
    }
    if (show && subtitle != null && !tv.banner && tv.panel == Panel.None) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(1f - s.captionBottom / 100f).padding(horizontal = 32.dp),
            contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.fillMaxWidth(.9f), contentAlignment = Alignment.Center) {
                Caption(s, subtitle)
            }
        }
    }
    Box(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp)) {
        if (tv.panel == Panel.None) {
            val clock = time(tv.now)
            Row(Modifier.align(Alignment.TopEnd), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (s.clock == 1 || s.clock >= 2 && (clock.endsWith(":00") || s.clock == 3 && clock.endsWith(":30"))) {
                    Label(clock, size = 19)
                }
                if (subtitle != null) {
                    val color = when (subtitle.status) {
                        "识别中" -> Color(0xff34d399)
                        "检测中", "连接中", "离线重连" -> Gold
                        else -> Color(0xfff87171)
                    }
                    Label(if (subtitle.status == "识别中") "●" else "●  ${subtitle.status}", color = color)
                }
            }
            if (tv.banner) {
                val entries = tv.guide[station.key].orEmpty()
                val p = entries.indexOfFirst { tv.now in it.start until it.end }
                Row(Modifier.align(Alignment.BottomStart).widthIn(max = 510.dp).background(PanelColor, CardShape)
                    .padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Logo(station)
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Label("${tv.index + 1}   ${station.name}", size = 20)
                        val lang = subtitle?.let { " · ${it.lang} → ${s.target}" }.orEmpty()
                        Label("线路 ${tv.line + 1}/${station.routes.size}   ${tv.quality}$lang", color = Cyan)
                        if (p >= 0) {
                            Label(entries[p].title + (entries.getOrNull(p + 1)?.let { "    下档  ${it.title}" } ?: ""))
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
            Label("UI $fps FPS   ${tv.quality}   ${subtitle?.let { "${it.status} ${it.lang}  取音至回包 ${it.audioAge}ms  ASR ${it.asr}ms  译 ${it.latency}ms" }.orEmpty()}",
                Modifier.background(Night).padding(8.dp), 13)
        }
        if (tv.issue.isNotEmpty()) Label(tv.issue, Modifier.align(Alignment.Center).background(Night).padding(10.dp), color = Gold)
    }
}
