package com.tvtranslation.player

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import okhttp3.WebSocket
import okio.ByteString.Companion.toByteString
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class AudioBlock(val bytes: ByteArray, val format: AudioFormat, val pts: Long)

@UnstableApi
class PcmTap : BaseAudioProcessor() {
    @Volatile private var output: Channel<AudioBlock>? = null

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        // Media3 may use the same EMPTY_BUFFER for both input and output while draining.
        if (size == 0) return
        output?.let { queue ->
            val copy = ByteArray(size)
            inputBuffer.duplicate().get(copy)
            queue.trySend(AudioBlock(copy, inputAudioFormat, SystemClock.elapsedRealtime()))
        }
        replaceOutputBuffer(size).apply { put(inputBuffer); flip() }
    }

    suspend fun pump(socket: WebSocket, generation: Long) {
        val queue = Channel<AudioBlock>(64, BufferOverflow.DROP_OLDEST)
        output = queue
        try {
            val packet = ByteBuffer.allocate(1296)
            var phase = 0
            var sum = 0L
            var rate = 0
            for (block in queue) {
                val input = ByteBuffer.wrap(block.bytes).order(ByteOrder.LITTLE_ENDIAN)
                val channels = block.format.channelCount
                if (rate != block.format.sampleRate) {
                    rate = block.format.sampleRate
                    phase = 0
                    sum = 0
                    packet.clear()
                }
                while (input.remaining() >= channels * 2) {
                    var mono = 0
                    repeat(channels) { mono += input.short.toInt() }
                    mono /= channels
                    // Weighted area per output sample keeps fractional 44.1 kHz boundaries.
                    var left = 16000
                    while (left > 0) {
                        val weight = minOf(rate - phase, left)
                        sum += mono.toLong() * weight
                        phase += weight
                        left -= weight
                        if (phase != rate) continue
                        if (packet.position() == 0) {
                            packet.order(ByteOrder.BIG_ENDIAN).putInt(0x54560101).putInt(generation.toInt())
                                .putLong(block.pts).order(ByteOrder.LITTLE_ENDIAN)
                        }
                        packet.putShort((sum / rate).toShort())
                        phase = 0
                        sum = 0
                        if (!packet.hasRemaining()) {
                            if (socket.queueSize() < 64000 && !socket.send(packet.array().toByteString())) return
                            packet.clear()
                        }
                    }
                }
            }
        } finally {
            if (output === queue) output = null
            queue.cancel()
        }
    }
}
