package com.tvtranslation.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Surface
import dev.jdtech.mpv.MPVLib

internal fun createMpvSession(context: Context, events: LiveEvents): NativeSession =
    MpvSession(context, events)

// libmpv 0.5 owns one process-wide player. Compose disposes the previous Surface before creating another.
private class MpvSession(private val context: Context, private val events: LiveEvents) :
    NativeSession, MPVLib.EventObserver {
    private val main = Handler(Looper.getMainLooper())
    private var created = false
    private var attached = false
    private var playing = true
    private var ready = false

    override fun start(surface: Surface, source: LiveSource) {
        MPVLib.create(context)
        created = true
        withMpvOptions(source)
        MPVLib.init()
        MPVLib.addObserver(this)
        MPVLib.observeProperty("paused-for-cache", MPVLib.MPV_FORMAT_FLAG)
        MPVLib.attachSurface(surface)
        attached = true
        MPVLib.setPropertyString("vo", "gpu")
        mute(source.muted)
        MPVLib.command(arrayOf("loadfile", source.url, "replace"))
    }

    private fun withMpvOptions(source: LiveSource) {
        fun option(key: String, value: String) { MPVLib.setOptionString(key, value) }
        option("config", "no")
        option("load-scripts", "no")
        option("ytdl", "no")
        option("idle", "yes")
        option("terminal", "no")
        option("msg-level", "all=no")
        option("profile", "fast")
        option("vo", "gpu")
        option("gpu-context", "android")
        option("opengl-es", "yes")
        option("hwdec", "no")
        option("ao", "audiotrack,opensles")
        option("keepaspect", "no") // VideoSurface applies the user-selected aspect ratio.
        option("network-timeout", (source.timeoutMs / 1000).toString())
        option("user-agent", source.agent)
        option("cache", "yes")
        option("cache-pause-initial", "yes")
        option("cache-pause-wait", "2")
        option("cache-secs", "12")
        option("demuxer-max-bytes", "16MiB")
        option("demuxer-max-back-bytes", "1MiB")
        option("demuxer-lavf-o", "protocol_whitelist=[http,https,tcp,tls,crypto]")
        option("sub-auto", "no")
        option("audio-file-auto", "no")
        if (source.headers.isNotEmpty()) {
            option("http-header-fields", source.headers.entries.joinToString(",") {
                "${it.key}: ${it.value.replace(",", "\\,")}"
            })
        }
    }

    private fun report() {
        val tracks = (0 until (MPVLib.getPropertyInt("track-list/count") ?: 0).coerceIn(0, 100)).mapNotNull { i ->
            val key = "track-list/$i"
            if (MPVLib.getPropertyString("$key/type") != "audio") return@mapNotNull null
            val id = MPVLib.getPropertyInt("$key/id") ?: return@mapNotNull null
            val label = MPVLib.getPropertyString("$key/lang") ?: "音轨 $id"
            AudioTrackOption(0, id, label, MPVLib.getPropertyBoolean("$key/selected") == true)
        }
        events.ready(MPVLib.getPropertyInt("width") ?: 0, MPVLib.getPropertyInt("height") ?: 0, tracks)
    }

    override fun event(eventId: Int) {
        main.post {
            if (!created) return@post
            when (eventId) {
                MPVLib.MPV_EVENT_PLAYBACK_RESTART -> {
                    ready = true
                    report()
                }
                MPVLib.MPV_EVENT_VIDEO_RECONFIG -> if (ready) report()
                MPVLib.MPV_EVENT_END_FILE -> events.failed("直播源中断")
            }
        }
    }

    override fun eventProperty(property: String, value: Boolean) {
        if (property == "paused-for-cache") main.post {
            if (created && playing && ready) {
                if (value) events.buffering() else report()
            }
        }
    }
    override fun eventProperty(property: String) {}
    override fun eventProperty(property: String, value: Long) {}
    override fun eventProperty(property: String, value: Double) {}
    override fun eventProperty(property: String, value: String) {}

    override fun positionMs(): Long =
        if (ready) MPVLib.getPropertyDouble("time-pos")?.let { (it * 1000).toLong() } ?: -1L else -1L

    override fun play(playing: Boolean) {
        this.playing = playing
        MPVLib.setPropertyBoolean("pause", !playing)
    }
    override fun mute(muted: Boolean) = MPVLib.setPropertyBoolean("mute", muted)
    override fun selectAudio(index: Int) {
        MPVLib.setPropertyInt("aid", index)
        report()
    }
    override fun resize(width: Int, height: Int) {
        if (attached) MPVLib.setPropertyString("android-surface-size", "${width}x$height")
    }
    override fun release() {
        if (!created) return
        created = false
        MPVLib.removeObserver(this)
        main.removeCallbacksAndMessages(null)
        if (attached) {
            MPVLib.setPropertyString("vo", "null")
            MPVLib.detachSurface()
            attached = false
        }
        MPVLib.destroy()
    }
}
