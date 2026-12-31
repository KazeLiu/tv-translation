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

data class AudioBlock(
    val bytes: ByteArray,
    val sampleRate: Int,
    val channelCount: Int,
    val encoding: Int,
    val pts: Long,
)

/**
 * Pure PCM downmixer and weighted-area resampler to 16 kHz mono i16le packets (40 ms = 640 samples).
 * Protocol frame: 16-byte big-endian header ("TV", v1, codec=1, generation, pts) + 1280-byte payload.
 */
class PcmResampler(private val generation: Long) {
    private val packet = ByteBuffer.allocate(1296)
    private var phase = 0
    private var sum = 0L
    private var rate = 0

    fun push(
        bytes: ByteArray,
        sampleRate: Int,
        channelCount: Int,
        encoding: Int,
        pts: Long,
        onPacket: (ByteArray) -> Boolean,
    ): Boolean {
        if (sampleRate <= 0 || channelCount <= 0) return true
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> return true
        }
        val frameBytes = channelCount * bytesPerSample
        if (rate != sampleRate) {
            rate = sampleRate
            phase = 0
            sum = 0L
            packet.clear()
        }
        val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        while (input.remaining() >= frameBytes) {
            var acc = 0L
            repeat(channelCount) {
                acc += when (encoding) {
                    C.ENCODING_PCM_16BIT -> input.short.toLong()
                    C.ENCODING_PCM_FLOAT -> (input.float.coerceIn(-1f, 1f) * 32767f).toLong()
                    C.ENCODING_PCM_24BIT -> {
                        val b0 = input.get().toInt() and 0xff
                        val b1 = input.get().toInt() and 0xff
                        val b2 = input.get().toInt()
                        ((b0 or (b1 shl 8) or (b2 shl 16)) shr 8).toLong()
                    }
                    C.ENCODING_PCM_32BIT -> (input.int shr 16).toLong()
                    else -> 0L
                }
            }
            val mono = (acc / channelCount).coerceIn(-32768L, 32767L)
            var left = 16000
            while (left > 0) {
                val weight = minOf(rate - phase, left)
                sum += mono * weight
                phase += weight
                left -= weight
                if (phase != rate) continue
                if (packet.position() == 0) {
                    packet.order(ByteOrder.BIG_ENDIAN)
                        .putInt(0x54560101)
                        .putInt(generation.toInt())
                        .putLong(pts)
                        .order(ByteOrder.LITTLE_ENDIAN)
                }
                packet.putShort((sum / rate).coerceIn(-32768L, 32767L).toShort())
                phase = 0
                sum = 0L
                if (!packet.hasRemaining()) {
                    if (!onPacket(packet.array().copyOf())) return false
                    packet.clear()
                }
            }
        }
        return true
    }
}

@UnstableApi
class PcmTap : BaseAudioProcessor() {
    @Volatile private var output: Channel<AudioBlock>? = null

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_FLOAT,
            C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_32BIT,
            -> inputAudioFormat
            else -> AudioFormat.NOT_SET
        }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        // Media3 may use the same EMPTY_BUFFER for both input and output while draining.
        if (size == 0) return
        output?.let { queue ->
            val copy = ByteArray(size)
            inputBuffer.duplicate().get(copy)
            queue.trySend(
                AudioBlock(
                    bytes = copy,
                    sampleRate = inputAudioFormat.sampleRate,
                    channelCount = inputAudioFormat.channelCount,
                    encoding = inputAudioFormat.encoding,
                    pts = SystemClock.elapsedRealtime(),
                )
            )
        }
        replaceOutputBuffer(size).apply { put(inputBuffer); flip() }
    }

    suspend fun pump(socket: WebSocket, generation: Long) {
        val queue = Channel<AudioBlock>(64, BufferOverflow.DROP_OLDEST)
        output = queue
        try {
            val resampler = PcmResampler(generation)
            for (block in queue) {
                val ok = resampler.push(
                    bytes = block.bytes,
                    sampleRate = block.sampleRate,
                    channelCount = block.channelCount,
                    encoding = block.encoding,
                    pts = block.pts,
                ) { frame ->
                    if (socket.queueSize() < 64000) socket.send(frame.toByteString()) else true
                }
                if (!ok) return
            }
        } finally {
            if (output === queue) output = null
            queue.cancel()
        }
    }
}
