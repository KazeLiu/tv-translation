package com.tvtranslation.player

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.view.SurfaceView
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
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
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.tvtranslation.data.NetworkSettings
import com.tvtranslation.data.PlaybackEngine
import com.tvtranslation.data.Route
import com.tvtranslation.data.http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class AudioTrackOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val selected: Boolean,
)

@UnstableApi
class PlaybackController {
    internal var player: ExoPlayer? = null
    internal var native: NativeSession? = null
    internal var currentTrackGroups: List<Tracks.Group> = emptyList()

    var isPlaying by mutableStateOf(true)
    var isMuted by mutableStateOf(false)
    var playbackSpeed by mutableFloatStateOf(1f)
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    var bufferedPositionMs by mutableLongStateOf(0L)
    var isSeekable by mutableStateOf(false)
    var isAudioOnly by mutableStateOf(false)
    var audioTracks by mutableStateOf<List<AudioTrackOption>>(emptyList())
    var videoBitrateKbps by mutableIntStateOf(0)

    fun mediaClock(): Long = native?.positionMs() ?: player?.currentPosition ?: -1L

    fun togglePlayPause(): Boolean {
        applyPlaying(!isPlaying)
        return isPlaying
    }

    fun applyPlaying(play: Boolean) {
        if (player == null && native == null) return
        player?.playWhenReady = play
        native?.play(play)
        isPlaying = play
    }

    fun toggleMute(): Boolean {
        isMuted = !isMuted
        player?.volume = if (isMuted) 0f else 1f
        native?.mute(isMuted)
        return isMuted
    }

    fun seekBy(deltaMs: Long): Long {
        val p = player ?: return positionMs
        val dur = p.duration.takeIf { it != C.TIME_UNSET && it > 0L }
        val raw = p.currentPosition + deltaMs
        val target = if (dur != null) raw.coerceIn(0L, (dur - 1500L).coerceAtLeast(0L)) else raw.coerceAtLeast(0L)
        p.seekTo(target)
        positionMs = target
        return target
    }

    fun seekTo(targetMs: Long) {
        val p = player ?: return
        val dur = p.duration.takeIf { it != C.TIME_UNSET && it > 0L }
        val target = if (dur != null) targetMs.coerceIn(0L, dur) else targetMs.coerceAtLeast(0L)
        p.seekTo(target)
        positionMs = target
    }

    fun setSpeed(speed: Float) {
        val p = player ?: return
        val clamped = speed.coerceIn(0.5f, 2.0f)
        playbackSpeed = clamped
        p.setPlaybackParameters(PlaybackParameters(clamped))
    }

    fun selectAudioTrack(option: AudioTrackOption) {
        native?.selectAudio(option.trackIndex)
        val p = player ?: return
        val group = currentTrackGroups.getOrNull(option.groupIndex) ?: return
        val override = TrackSelectionOverride(group.mediaTrackGroup, listOf(option.trackIndex))
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .addOverride(override)
            .build()
    }

    internal fun resetForNewMedia(isCatchup: Boolean) {
        positionMs = 0L
        durationMs = 0L
        bufferedPositionMs = 0L
        isSeekable = isCatchup
        isAudioOnly = false
        audioTracks = emptyList()
        videoBitrateKbps = 0
        if (!isCatchup && playbackSpeed != 1f) {
            playbackSpeed = 1f
            player?.setPlaybackParameters(PlaybackParameters.DEFAULT)
        }
    }
}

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
private fun shortAudioCodec(mime: String?): String = when (val m = mime?.substringAfter('/')?.lowercase()) {
    "mp4a-latm" -> "AAC"
    "ac3" -> "AC3"
    "eac3" -> "E-AC3"
    "mpeg", "mpeg-l2" -> "MP2"
    "opus" -> "OPUS"
    "flac" -> "FLAC"
    null, "" -> ""
    else -> m.uppercase()
}

@UnstableApi
private fun formatMediaInfo(player: ExoPlayer): String {
    val video = player.videoFormat
    val audio = player.audioFormat
    val parts = buildList {
        if (video != null && video.height > 0) {
            val res = when {
                video.height >= 2100 -> "4K"
                video.height >= 1400 -> "2K"
                else -> "${video.height}P"
            }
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
        val audioCodec = shortAudioCodec(audio?.sampleMimeType)
        if (audioCodec.isNotEmpty()) {
            val ch = audio?.channelCount ?: 0
            add(if (ch >= 6) "$audioCodec 5.1" else audioCodec)
        }
    }
    return parts.joinToString(" · ")
}

@UnstableApi
private fun extractAudioTracks(tracks: Tracks): List<AudioTrackOption> {
    val result = mutableListOf<AudioTrackOption>()
    var counter = 0
    tracks.groups.forEachIndexed { groupIdx, group ->
        if (group.type != C.TRACK_TYPE_AUDIO) return@forEachIndexed
        for (trackIdx in 0 until group.length) {
            if (!group.isTrackSupported(trackIdx)) continue
            counter++
            val fmt = group.getTrackFormat(trackIdx)
            val langName = fmt.language?.takeIf { it.isNotBlank() && it != "und" }?.let { code ->
                when (code.lowercase()) {
                    "zh", "zho", "chi", "cmn" -> "国语"
                    "yue", "zh-hk" -> "粤语"
                    "en", "eng" -> "英语"
                    "ja", "jpn" -> "日语"
                    "ko", "kor" -> "韩语"
                    else -> Locale.forLanguageTag(code).getDisplayLanguage(Locale.SIMPLIFIED_CHINESE)
                        .ifBlank { code.uppercase() }
                }
            }
            val titlePart = fmt.label?.takeIf { it.isNotBlank() } ?: langName ?: "音轨 $counter"
            val codec = shortAudioCodec(fmt.sampleMimeType)
            val ch = if (fmt.channelCount > 0) "${fmt.channelCount}ch" else ""
            val meta = listOf(codec, ch).filter(String::isNotEmpty).joinToString(" ")
            val label = if (meta.isNotEmpty()) "$titlePart · $meta" else titlePart
            result.add(
                AudioTrackOption(
                    groupIndex = groupIdx,
                    trackIndex = trackIdx,
                    label = label,
                    selected = group.isTrackSelected(trackIdx),
                )
            )
        }
    }
    return result
}

suspend fun probeRouteLatency(route: Route, ua: String, network: NetworkSettings): Long? =
    withContext(Dispatchers.IO) {
        if (route.url.startsWith("rtsp://", true)) return@withContext null
        val client = network.content.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
        val agent = route.headers["User-Agent"] ?: ua
        val reqBuilder = Request.Builder()
            .url(route.url)
            .header("User-Agent", agent)
            .header("Range", "bytes=0-1023")
        route.headers.forEach { (k, v) ->
            if (!k.equals("User-Agent", ignoreCase = true)) reqBuilder.header(k, v)
        }
        val start = SystemClock.elapsedRealtime()
        runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.isSuccessful || resp.code == 206) {
                    (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                } else {
                    null
                }
            }
        }.getOrNull()
    }

@UnstableApi
@Composable
fun LiveVideo(
    engine: PlaybackEngine,
    onFallback: (String) -> Unit,
    route: Route,
    playbackUrl: String = route.url,
    isCatchup: Boolean = false,
    attempt: Int,
    ua: String,
    network: NetworkSettings,
    tap: PcmTap,
    aspect: Int,
    timeoutMs: Long = 10000L,
    controller: PlaybackController = remember { PlaybackController() },
    onBuffering: (Boolean) -> Unit,
    ready: (String) -> Unit,
    fail: (String) -> Unit,
) {
    var active by remember(engine, route, playbackUrl, attempt, network, ua) { mutableStateOf(engine) }
    val fallback: (String) -> Unit = { reason ->
        if (active.native) {
            onFallback("${active.label} · $reason，改用 Media3")
            active = PlaybackEngine.MEDIA3
        } else fail(reason)
    }
    val report: (String) -> Unit = { info ->
        ready(listOf(active.label, info).filter(String::isNotBlank).joinToString(" · "))
    }
    if (active.native) {
        key(active, route, attempt, ua, timeoutMs) {
            NativeVideo(active, route, ua, aspect, timeoutMs, controller, onBuffering, report, fallback)
        }
        return
    }
    val software = active == PlaybackEngine.SOFTWARE
    val context = LocalContext.current
    var ratio by remember { mutableFloatStateOf(16f / 9f) }
    var buffering by remember { mutableStateOf(true) }
    var failedReason by remember { mutableStateOf<String?>(null) }
    val onBufferingUpdated by rememberUpdatedState(onBuffering)
    val onReady by rememberUpdatedState(report)
    val onFailure by rememberUpdatedState(fail)
    val catchupNow by rememberUpdatedState(isCatchup)

    val surface = remember {
        SurfaceView(context).apply {
            isFocusable = false
            isFocusableInTouchMode = false
        }
    }
    val player = remember(tap, software) {
        val renderers = Renderers(context, tap)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        if (software) {
            renderers.setMediaCodecSelector { mime, secure, tunneled ->
                val codecs = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneled)
                if (mime.startsWith("video/")) codecs.sortedByDescending { it.softwareOnly } else codecs
            }
        }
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

    var retryWithAlternateContainer by remember(player) { mutableStateOf<(() -> Boolean)?>(null) }

    DisposableEffect(player, controller) {
        controller.player = player
        player.volume = if (controller.isMuted) 0f else 1f
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    ratio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                    controller.isAudioOnly = false
                    val info = formatMediaInfo(player)
                    if (player.playbackState == Player.STATE_READY && info.isNotEmpty()) onReady(info)
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                controller.currentTrackGroups = tracks.groups
                controller.audioTracks = extractAudioTracks(tracks)
                val hasVideo = tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                val hasAudio = tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
                if (player.playbackState == Player.STATE_READY) {
                    controller.isAudioOnly = !hasVideo && hasAudio
                    controller.videoBitrateKbps = (player.videoFormat?.bitrate ?: 0).coerceAtLeast(0) / 1000
                    val info = formatMediaInfo(player)
                    if (info.isNotEmpty()) onReady(info)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                controller.isPlaying = player.playWhenReady
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        buffering = false
                        failedReason = null
                        controller.isPlaying = player.playWhenReady
                        controller.isSeekable = catchupNow || player.isCurrentMediaItemSeekable
                        val dur = player.duration
                        if (dur != C.TIME_UNSET && dur > 0L) controller.durationMs = dur
                        val hasVideo = player.currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                        val hasAudio = player.currentTracks.groups.any { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
                        controller.isAudioOnly = !hasVideo && hasAudio
                        controller.videoBitrateKbps = (player.videoFormat?.bitrate ?: 0).coerceAtLeast(0) / 1000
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
                        failedReason = if (catchupNow) "当前回看节目已播放结束" else "直播流已中断"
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
            if (controller.player === player) controller.player = null
            player.release()
        }
    }

    // STATE_READY may continue while audio advances and the decoder submits no more frames.
    // Watch rendered buffers, not player position, and only retry this route once.
    LaunchedEffect(player, route, playbackUrl, attempt, isCatchup, timeoutMs) {
        val watchdog = FrameWatchdog(timeoutMs)
        while (isActive && !isCatchup) {
            delay(1000)
            val count = if (player.isPlaying && player.videoFormat != null) {
                player.videoDecoderCounters?.apply { ensureUpdated() }?.renderedOutputBufferCount
            } else null
            if (watchdog.stalled(SystemClock.elapsedRealtime(), count)) {
                if (!software) {
                    onFallback("画面停滞，改用 Media3 软解")
                    active = PlaybackEngine.SOFTWARE
                } else {
                    player.stop()
                    failedReason = "视频画面停滞"
                }
                break
            }
        }
    }

    // Track position/duration smoothly for catchup replay and seekable streams
    LaunchedEffect(player, isCatchup) {
        while (isActive) {
            if (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING) {
                controller.positionMs = player.currentPosition.coerceAtLeast(0L)
                controller.bufferedPositionMs = player.bufferedPosition.coerceAtLeast(0L)
                val dur = player.duration
                if (dur != C.TIME_UNSET && dur > 0L) {
                    controller.durationMs = dur
                }
                controller.isSeekable = isCatchup || player.isCurrentMediaItemSeekable
            }
            delay(if (isCatchup) 400L else 1000L)
        }
    }

    LaunchedEffect(player, route, playbackUrl, isCatchup, attempt, ua, network) {
        buffering = true
        failedReason = null
        controller.resetForNewMedia(isCatchup)
        onBufferingUpdated(true)

        val connectMs = timeoutMs.coerceIn(6000L, 25000L).toInt()
        val agent = route.headers["User-Agent"] ?: ua
        val extraHeaders = route.headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }
        val factory = if (network.content === http) {
            DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(connectMs)
                .setReadTimeoutMs(connectMs)
                .setAllowCrossProtocolRedirects(true)
                .setUserAgent(agent)
                .setDefaultRequestProperties(extraHeaders)
        } else {
            val client = network.content.newBuilder()
                .connectTimeout(connectMs.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(connectMs.toLong(), TimeUnit.MILLISECONDS)
                .build()
            OkHttpDataSource.Factory(client)
                .setUserAgent(agent)
                .setDefaultRequestProperties(extraHeaders)
        }

        val uri = Uri.parse(playbackUrl)
        val item = MediaItem.fromUri(uri)
        val rtsp = uri.scheme.equals("rtsp", true)
        var hls = Util.inferContentType(uri) == C.CONTENT_TYPE_HLS ||
            playbackUrl.contains(".m3u8", true) ||
            uri.path?.contains(".m3u", true) == true
        var triedOther = false

        fun prepareSource() {
            val source = when {
                rtsp -> RtspMediaSource.Factory().setUserAgent(agent).setTimeoutMs(connectMs.toLong()).createMediaSource(item)
                hls -> HlsMediaSource.Factory(factory).setAllowChunklessPreparation(true).createMediaSource(item)
                else -> ProgressiveMediaSource.Factory(factory).createMediaSource(item)
            }
            player.setMediaSource(source)
            player.prepare()
            player.playWhenReady = true
            controller.isPlaying = true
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

    LaunchedEffect(player, route, playbackUrl, attempt, buffering, failedReason, timeoutMs) {
        val reason = failedReason
        if (reason != null) {
            delay(500)
            onFailure(reason)
        } else if (buffering) {
            delay(timeoutMs.coerceIn(6000L, 25000L))
            player.stop()
            buffering = false
            onBufferingUpdated(false)
            onFailure("连接直播源超时")
        }
    }

    VideoSurface(surface, aspect, ratio)
}

@Composable
internal fun VideoSurface(surface: SurfaceView, aspect: Int, ratio: Float) {
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .clipToBounds(),
        contentAlignment = Alignment.Center,
    ) {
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
            if (aspect == 4) {
                // Crop-fill zoom preserving video aspect ratio
                if (containerRatio > targetRatio) {
                    Modifier.requiredWidth(maxWidth).requiredHeight(maxWidth / targetRatio)
                } else {
                    Modifier.requiredHeight(maxHeight).requiredWidth(maxHeight * targetRatio)
                }
            } else {
                if (containerRatio > targetRatio) {
                    Modifier.height(maxHeight).width(maxHeight * targetRatio)
                } else {
                    Modifier.width(maxWidth).height(maxWidth / targetRatio)
                }
            }
        }
        AndroidView(factory = { surface }, modifier = sizeModifier)
    }
}
