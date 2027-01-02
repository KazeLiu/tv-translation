package com.tvtranslation.player

import android.content.Context

@Suppress("UNUSED_PARAMETER")
internal fun createMpvSession(context: Context, events: LiveEvents): NativeSession =
    error("MPV is not included in this build")
