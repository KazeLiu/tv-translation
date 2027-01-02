package com.tvtranslation.data

import com.tvtranslation.BuildConfig

enum class PlaybackEngine(val label: String) {
    IJK("IJK"), MPV("MPV"), MEDIA3("Media3"), SOFTWARE("Media3 软解");

    val native get() = this == IJK || this == MPV
}

val availableEngines = PlaybackEngine.entries.filter { it != PlaybackEngine.MPV || BuildConfig.WITH_MPV }

fun Settings.defaultEngine() = availableEngines.firstOrNull { it.name == liveEngine } ?: PlaybackEngine.IJK

fun Settings.engineFor(channel: String) =
    availableEngines.firstOrNull { it.name == channelEngines[channel] } ?: defaultEngine()

fun Settings.nextChannelEngine(channel: String): Settings {
    // Cycle through the other engines and back to following the global setting.
    val alternatives = availableEngines - defaultEngine()
    val current = channelEngines[channel]
    val index = alternatives.indexOfFirst { it.name == current }
    val next = alternatives.getOrNull(index + 1)
    val map = channelEngines - channel
    return copy(channelEngines = if (next == null) map else map + (channel to next.name))
}

fun PlaybackEngine.forStream(catchup: Boolean, captions: Boolean, network: NetworkSettings, url: String): PlaybackEngine {
    if (catchup) return PlaybackEngine.MEDIA3
    if (!native) return this
    // Native players don't expose post-decode PCM. Never open a second connection for ASR.
    if (captions) return PlaybackEngine.SOFTWARE
    if (network.globalProxy.isNotBlank() || network.githubProxy.isNotBlank() ||
        !url.startsWith("http://", true)) return PlaybackEngine.MEDIA3
    return this
}
