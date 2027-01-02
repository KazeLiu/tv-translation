package com.tvtranslation.player

import android.view.Surface
import tv.danmaku.ijk.media.player.IMediaPlayer
import tv.danmaku.ijk.media.player.IjkMediaPlayer
import tv.danmaku.ijk.media.player.misc.ITrackInfo

internal class IjkSession(private val events: LiveEvents) : NativeSession {
    private val player = IjkMediaPlayer()
    private var prepared = false
    private var started = false
    private var playing = true

    override fun start(surface: Surface, source: LiveSource) {
        IjkMediaPlayer.native_setLogLevel(IjkMediaPlayer.IJK_LOG_SILENT)
        with(player) {
            setSurface(surface)
            // Bypass the device AVC/HEVC MediaCodec path, including broken vendor decoders.
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec", 0L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "framedrop", 1L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "max-fps", 60L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "start-on-prepared", 0L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "protocol_whitelist", "http,https,tcp,tls,crypto")
            setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "rw_timeout", source.timeoutMs * 1000)
            setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "user_agent", source.agent)
            if (source.headers.isNotEmpty()) {
                val headers = source.headers.entries.joinToString("") { "${it.key}: ${it.value}\r\n" }
                setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "headers", headers)
            }
            setOnPreparedListener {
                prepared = true
                if (playing) start()
            }
            setOnInfoListener { _, what, _ ->
                when (what) {
                    IMediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START -> {
                        started = true
                        report()
                    }
                    IMediaPlayer.MEDIA_INFO_AUDIO_RENDERING_START -> if (videoWidth == 0 &&
                        trackInfo?.none { it.trackType == ITrackInfo.MEDIA_TRACK_TYPE_VIDEO } == true) {
                        started = true
                        report()
                    }
                    IMediaPlayer.MEDIA_INFO_BUFFERING_START -> events.buffering()
                    IMediaPlayer.MEDIA_INFO_BUFFERING_END -> if (started) report()
                }
                false
            }
            setOnVideoSizeChangedListener { _, _, _, _, _ -> if (started) report() }
            setOnErrorListener { _, _, _ -> events.failed("解码或连接失败"); true }
            setOnCompletionListener { events.failed("直播流已中断") }
            mute(source.muted)
            dataSource = source.url
            prepareAsync()
        }
    }

    private fun report() {
        val selected = player.getSelectedTrack(ITrackInfo.MEDIA_TRACK_TYPE_AUDIO)
        var audioIndex = 0
        val tracks = player.trackInfo.orEmpty().mapIndexedNotNull { index, track ->
            if (track.trackType != ITrackInfo.MEDIA_TRACK_TYPE_AUDIO) return@mapIndexedNotNull null
            audioIndex++
            val title = track.language?.takeUnless { it.isBlank() || it == "und" } ?: "音轨 $audioIndex"
            AudioTrackOption(0, index, title, selected == index)
        }
        events.ready(player.videoWidth, player.videoHeight, tracks)
    }

    override fun positionMs(): Long = if (prepared) player.currentPosition else -1L

    override fun play(playing: Boolean) {
        this.playing = playing
        if (prepared) {
            if (playing) player.start() else player.pause()
        }
    }
    override fun mute(muted: Boolean) {
        val v = if (muted) 0f else 1f
        player.setVolume(v, v)
    }
    override fun selectAudio(index: Int) {
        player.selectTrack(index)
        report()
    }
    override fun release() {
        prepared = false
        player.resetListeners()
        player.setSurface(null)
        player.release()
    }
}
