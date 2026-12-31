package com.tvtranslation.player

import android.content.Context
import android.net.Uri
import android.view.SurfaceView
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.tvtranslation.data.NetworkSettings
import com.tvtranslation.data.Route
import com.tvtranslation.data.http
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

@UnstableApi
private class Renderers(context: Context, val tap: PcmTap) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink {
        val sink = DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf(tap))
            .build()
        return object : ForwardingAudioSink(sink) {
            override fun supportsFormat(format: Format) =
                format.sampleMimeType == MimeTypes.AUDIO_RAW && super.supportsFormat(format)

            override fun getFormatSupport(format: Format): Int =
                if (format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format)
                else AudioSink.SINK_FORMAT_UNSUPPORTED
        }
    }
}

@UnstableApi
private fun describePlaybackError(ex: PlaybackException): String {
    val cause = ex.cause
    if (cause is HttpDataSource.InvalidResponseCodeException) {
        return when (cause.responseCode) {
            401, 403 -> "线路拒绝访问 (HTTP ${cause.responseCode})"
            404 -> "直播源不存在 (HTTP 404)"
            in 500..599 -> "源服务器异常 (HTTP ${cause.responseCode})"
            else -> "请求失败 (HTTP ${cause.responseCode})"
        }
    }
    return when (ex.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> "无法连接直播源"
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "连接直播源超时"
        PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> "明文连接被阻止"
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "直播源响应异常"
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> "不支持该流格式"
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> "直播流数据解析失败"
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED -> "视频或音频解码失败"
        else -> "播放失败 (${ex.errorCodeName.removePrefix("ERROR_CODE_")})"
    }
}

@UnstableApi
private fun formatMediaInfo(player: ExoPlayer): String {
    val video = player.videoFormat
    val audio = player.audioFormat
    val parts = buildList {
        if (video != null && video.height > 0) {
            val res = if (video.height >= 2100) "4K" else "${video.height}P"
            val codec = when (val mime = video.sampleMimeType?.substringAfter('/')?.lowercase()) {
                "hevc" -> "HEVC"
                "avc" -> "AVC"
                "av01" -> "AV1"
                "mp2v", "mpeg2" -> "MPEG2"
                null, "" -> ""
                else -> mime.uppercase()
            }
            add(if (codec.isNotEmpty()) "$res · $codec" else res)
            if (video.frameRate > 0f) add("${video.frameRate.roundToInt()}fps")
        }
        val audioCodec = when (val mime = audio?.sampleMimeType?.substringAfter('/')?.lowercase()) {
            "mp4a-latm" -> "AAC"
            "ac3" -> "AC3"
            "eac3" -> "E-AC3"
            "mpeg", "mpeg-l2" -> "MP2"
            "opus" -> "OPUS"
            null, "" -> ""
            else -> mime.uppercase()
        }
        if (audioCodec.isNotEmpty()) add(audioCodec)
    }
    return parts.joinToString(" · ")
}

@UnstableApi
@Composable
fun LiveVideo(
    route: Route,
    attempt: Int,
    ua: String,
    network: NetworkSettings,
    tap: PcmTap,
    aspect: Int,
    onBuffering: (Boolean) -> Unit,
    ready: (String) -> Unit,
    fail: (String) -> Unit,
) {
    val context = LocalContext.current
    var ratio by remember { mutableFloatStateOf(16f / 9f) }
    var buffering by remember { mutableStateOf(true) }
    var failedReason by remember { mutableStateOf<String?>(null) }
    val onBufferingUpdated by rememberUpdatedState(onBuffering)
    val onReady by rememberUpdatedState(ready)
    val onFailure by rememberUpdatedState(fail)

    val surface = remember {
        SurfaceView(context).apply {
            isFocusable = false
            isFocusableInTouchMode = false
        }
    }
    val player = remember(tap) {
        val renderers = Renderers(context, tap)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        ExoPlayer.Builder(context, renderers)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
            .build()
            .apply {
                setVideoSurfaceView(surface)
                playWhenReady = true
            }
    }

    var retryWithAlternateContainer by remember { mutableStateOf<(() -> Boolean)?>(null) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    ratio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                    val info = formatMediaInfo(player)
                    if (info.isNotEmpty()) onReady(info)
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (player.playbackState == Player.STATE_READY) {
                    val info = formatMediaInfo(player)
                    if (info.isNotEmpty()) onReady(info)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        buffering = false
                        failedReason = null
                        onBufferingUpdated(false)
                        onReady(formatMediaInfo(player))
                    }
                    Player.STATE_BUFFERING -> {
                        buffering = true
                        onBufferingUpdated(true)
                    }
                    Player.STATE_ENDED -> {
                        buffering = false
                        onBufferingUpdated(false)
                        failedReason = "直播流已中断"
                    }
                }
            }

            override fun onPlayerError(ex: PlaybackException) {
                when {
                    ex.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                        player.seekToDefaultPosition()
                        player.prepare()
                    }
                    ex.errorCode in 3001..3004 && retryWithAlternateContainer?.invoke() == true -> Unit
                    else -> {
                        buffering = false
                        onBufferingUpdated(false)
                        failedReason = describePlaybackError(ex)
                    }
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(player, route, attempt, ua, network) {
        buffering = true
        failedReason = null
        onBufferingUpdated(true)

        val agent = route.headers["User-Agent"] ?: ua
        val extraHeaders = route.headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }
        val factory = if (network.content === http) {
            DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(15000)
                .setAllowCrossProtocolRedirects(true)
                .setUserAgent(agent)
                .setDefaultRequestProperties(extraHeaders)
        } else {
            val client = network.content.newBuilder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
            OkHttpDataSource.Factory(client)
                .setUserAgent(agent)
                .setDefaultRequestProperties(extraHeaders)
        }

        val uri = Uri.parse(route.url)
        val item = MediaItem.fromUri(uri)
        val rtsp = uri.scheme.equals("rtsp", true)
        var hls = Util.inferContentType(uri) == C.CONTENT_TYPE_HLS ||
            route.url.contains(".m3u8", true) ||
            uri.path?.contains(".m3u", true) == true
        var triedOther = false

        fun prepareSource() {
            val source = when {
                rtsp -> RtspMediaSource.Factory().setUserAgent(agent).setTimeoutMs(15000).createMediaSource(item)
                hls -> HlsMediaSource.Factory(factory).createMediaSource(item)
                else -> ProgressiveMediaSource.Factory(factory).createMediaSource(item)
            }
            player.setMediaSource(source)
            player.prepare()
            player.playWhenReady = true
        }

        retryWithAlternateContainer = {
            if (rtsp || triedOther) {
                false
            } else {
                triedOther = true
                hls = !hls
                prepareSource()
                true
            }
        }

        player.stop()
        player.clearMediaItems()
        prepareSource()
    }

    LaunchedEffect(route, attempt, buffering, failedReason) {
        val reason = failedReason
        if (reason != null) {
            delay(600)
            onFailure(reason)
        } else if (buffering) {
            delay(15000)
            player.stop()
            buffering = false
            onBufferingUpdated(false)
            onFailure("连接直播源超时")
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val targetRatio = when (aspect) {
            1 -> 16f / 9f
            2 -> 4f / 3f
            3 -> null
            else -> ratio.coerceIn(0.4f, 4f)
        }
        val sizeModifier = if (targetRatio == null || maxWidth.value <= 0f || maxHeight.value <= 0f) {
            Modifier.fillMaxSize()
        } else {
            val containerRatio = maxWidth.value / maxHeight.value
            if (containerRatio > targetRatio) {
                Modifier.height(maxHeight).width(maxHeight * targetRatio)
            } else {
                Modifier.width(maxWidth).height(maxWidth / targetRatio)
            }
        }
        AndroidView(factory = { surface }, modifier = sizeModifier)
    }
}
