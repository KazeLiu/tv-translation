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
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.tvtranslation.data.Route
import com.tvtranslation.data.NetworkSettings
import com.tvtranslation.data.http
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay

@UnstableApi
private class Renderers(context: Context, val tap: PcmTap) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink {
        val sink = DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(tap)).build()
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
@Composable
fun LiveVideo(
    route: Route, ua: String, network: NetworkSettings, tap: PcmTap?, aspect: Int,
    ready: (String) -> Unit, fail: () -> Unit,
) {
    val context = LocalContext.current
    var ratio by remember { mutableFloatStateOf(16f / 9f) }
    var buffering by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf(false) }
    val onReady by rememberUpdatedState(ready)
    val onFailure by rememberUpdatedState(fail)
    val surface = remember { SurfaceView(context) }
    DisposableEffect(Unit) {
        val renderers = if (tap == null) DefaultRenderersFactory(context) else Renderers(context, tap)
        renderers.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        val player = ExoPlayer.Builder(context, renderers).build()
        player.setVideoSurfaceView(surface)
        val agent = route.headers["User-Agent"] ?: ua
        val factory = if (network.content === http) {
            DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(15000).setReadTimeoutMs(15000).setAllowCrossProtocolRedirects(true)
                .setUserAgent(agent).setDefaultRequestProperties(route.headers)
        } else {
            val client = network.content.newBuilder()
                .connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
            OkHttpDataSource.Factory(client).setUserAgent(agent).setDefaultRequestProperties(route.headers)
        }
        val uri = Uri.parse(route.url)
        val item = MediaItem.fromUri(uri)
        val rtsp = uri.scheme.equals("rtsp", true)
        var hls = uri.path?.contains(".m3u", true) == true
        var triedOther = false
        fun prepare() {
            val source = when {
                rtsp -> RtspMediaSource.Factory().setUserAgent(ua).createMediaSource(item)
                hls -> HlsMediaSource.Factory(factory).createMediaSource(item)
                else -> ProgressiveMediaSource.Factory(factory).createMediaSource(item)
            }
            player.setMediaSource(source)
            player.prepare()
        }
        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    ratio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                }
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        buffering = false
                        val format = player.videoFormat
                        onReady(if (format == null) "" else "${format.height}P · ${format.sampleMimeType?.substringAfter('/')?.uppercase().orEmpty()}")
                    }
                    Player.STATE_BUFFERING -> buffering = true
                    Player.STATE_ENDED -> error = true
                }
            }
            override fun onPlayerError(ex: PlaybackException) {
                when {
                    ex.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                        player.seekToDefaultPosition()
                        player.prepare()
                    }
                    !rtsp && !triedOther && ex.errorCode in 3001..3004 -> {
                        triedOther = true
                        hls = !hls
                        prepare()
                    }
                    else -> error = true
                }
            }
        })
        player.playWhenReady = true
        prepare()
        onDispose { player.release() }
    }
    LaunchedEffect(buffering, error) {
        if (error) delay(1200) else if (buffering) delay(15000) else return@LaunchedEffect
        onFailure()
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val bounds = when (aspect) {
            1 -> Modifier.aspectRatio(16f / 9f)
            2 -> Modifier.aspectRatio(4f / 3f)
            3 -> Modifier.fillMaxSize()
            else -> Modifier.aspectRatio(ratio)
        }
        AndroidView(factory = { surface }, modifier = bounds)
    }
}
