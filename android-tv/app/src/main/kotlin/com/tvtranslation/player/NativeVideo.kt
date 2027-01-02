package com.tvtranslation.player

import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.util.UnstableApi
import com.tvtranslation.data.PlaybackEngine
import com.tvtranslation.data.Route
import kotlinx.coroutines.delay

internal interface NativeSession {
    fun start(surface: Surface, source: LiveSource)
    fun positionMs(): Long
    fun play(playing: Boolean)
    fun mute(muted: Boolean)
    fun selectAudio(index: Int)
    fun resize(width: Int, height: Int) {}
    fun release()
}

internal data class LiveSource(
    val url: String,
    val agent: String,
    val headers: Map<String, String>,
    val timeoutMs: Long,
    val muted: Boolean,
)

internal interface LiveEvents {
    fun buffering()
    fun ready(width: Int, height: Int, tracks: List<AudioTrackOption>)
    fun failed(reason: String)
}

@UnstableApi
@Composable
internal fun NativeVideo(
    engine: PlaybackEngine, route: Route, ua: String, aspect: Int, timeoutMs: Long,
    controller: PlaybackController, onBuffering: (Boolean) -> Unit,
    ready: (String) -> Unit, fail: (String) -> Unit,
) {
    val context = LocalContext.current
    val view = remember { SurfaceView(context).apply { isFocusable = false } }
    var ratio by remember { mutableFloatStateOf(16f / 9f) }
    var waiting by remember { mutableStateOf(true) }
    val notifyBuffering by rememberUpdatedState(onBuffering)
    val notifyReady by rememberUpdatedState(ready)
    val notifyFail by rememberUpdatedState(fail)
    VideoSurface(view, aspect, ratio)

    DisposableEffect(view) {
        controller.resetForNewMedia(false)
        controller.isPlaying = true
        val main = Handler(Looper.getMainLooper())
        val callback = object : SurfaceHolder.Callback {
            var session: NativeSession? = null
            var generation = 0

            override fun surfaceCreated(holder: SurfaceHolder) {
                if (session != null) return
                waiting = true
                notifyBuffering(true)
                val id = ++generation
                val events = object : LiveEvents {
                    // Observers may run on libmpv's event thread or after a zap.
                    private fun publish(block: () -> Unit) {
                        main.post { if (id == generation) block() }
                    }
                    override fun buffering() = publish {
                        waiting = true
                        notifyBuffering(true)
                    }
                    override fun ready(width: Int, height: Int, tracks: List<AudioTrackOption>) = publish {
                        val video = height > 0 && width > 0
                        if (video) ratio = width.toFloat() / height
                        controller.isAudioOnly = !video
                        controller.audioTracks = tracks
                        waiting = false
                        notifyBuffering(false)
                        notifyReady(if (video) "${height}P" else "音频")
                    }
                    override fun failed(reason: String) = publish {
                        generation++
                        notifyFail(reason)
                    }
                }
                try {
                    val source = LiveSource(
                        route.url, (route.headers["User-Agent"] ?: ua).filter { it.code in 32..126 },
                        route.headers.filter { (name, value) ->
                            name in listOf("Origin", "Referer") && value.all { it.code in 32..126 }
                        }, timeoutMs, controller.isMuted
                    )
                    val backend = if (engine == PlaybackEngine.IJK) IjkSession(events)
                        else createMpvSession(context.applicationContext, events)
                    session = backend
                    controller.native = backend
                    backend.start(holder.surface, source)
                    if (!controller.isPlaying) backend.play(false)
                } catch (_: LinkageError) {
                    events.failed("设备不支持此内核")
                } catch (_: Exception) {
                    events.failed("启动失败")
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                session?.resize(width, height)
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                generation++
                waiting = false
                val old = session ?: return
                session = null
                if (controller.native === old) controller.native = null
                old.release()
            }
        }
        view.holder.addCallback(callback)
        if (view.holder.surface.isValid) callback.surfaceCreated(view.holder)
        onDispose {
            view.holder.removeCallback(callback)
            callback.surfaceDestroyed(view.holder)
            main.removeCallbacksAndMessages(null)
        }
    }

    LaunchedEffect(waiting, controller.isPlaying) {
        if (waiting && controller.isPlaying) {
            delay(timeoutMs)
            notifyFail("等待画面超时")
        }
    }
}
