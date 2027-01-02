package com.tvtranslation.player

internal class FrameWatchdog(private val timeoutMs: Long) {
    private var lastCount: Int? = null
    private var lastChange = 0L

    fun stalled(now: Long, rendered: Int?): Boolean {
        if (rendered == null || rendered != lastCount) {
            lastCount = rendered
            lastChange = now
            return false
        }
        return now - lastChange >= timeoutMs
    }
}
