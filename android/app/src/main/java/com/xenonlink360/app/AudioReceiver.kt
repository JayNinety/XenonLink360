package com.xenonlink360.app

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.content.Context
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.max

data class ReceiverStats(
    val state: String,
    val receivedBytes: Long,
    val bufferedMs: Int,
    val droppedBytes: Long,
    val bufferCapacityMs: Int
)

class AudioReceiver(
    context: Context,
    private val host: String,
    private val port: Int,
    networkBufferMs: Int = 2000,
    private val prebufferMs: Int = 400,
    private val playbackLatencyMs: Int = 15,
    private val listener: Listener
) {
    interface Listener {
        fun onStateChanged(state: String, message: String)
        fun onStats(stats: ReceiverStats)
    }

    companion object {
        private const val SAMPLE_RATE = 48000
        private const val CHANNELS = 2
        private const val BYTES_PER_SAMPLE = 2
        private const val FRAME_BYTES = CHANNELS * BYTES_PER_SAMPLE
        private const val BYTES_PER_SECOND =
            SAMPLE_RATE * FRAME_BYTES
    }

    private val appContext = context.applicationContext

    private val bufferCapacityBytes =
        (BYTES_PER_SECOND * networkBufferMs.coerceIn(100, 5000) / 1000)
            .let { it - it % FRAME_BYTES }

    private val prebufferBytes =
        (BYTES_PER_SECOND * prebufferMs.coerceIn(0, networkBufferMs) / 1000)
            .let { it - it % FRAME_BYTES }

    private val pcmBuffer = PcmRingBuffer(bufferCapacityBytes)

    @Volatile
    private var running = false

    @Volatile
    private var receivedBytes = 0L

    @Volatile
    private var droppedBytes = 0L

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    @Volatile
    private var networkThread: Thread? = null

    @Volatile
    private var playbackThread: Thread? = null
    @Volatile
    private var lastStatsTimeMs = 0L

    fun start() {
        if (running) return

        running = true

        val thread = Thread({ receiveLoop() }, "AudioRelay-Network")
        networkThread = thread
        thread.start()
    }

    fun stop() {
        running = false
        pcmBuffer.stop()

        try {
            socket?.close()
        } catch (_: Exception) {
        }

        networkThread?.interrupt()
        playbackThread?.interrupt()

        notifyState("stopped", "Disconnected")
    }

    private fun receiveLoop() {
        try {
            notifyState("connecting", "Connecting to Xbox...")

            val connection = Socket()
            socket = connection

            connection.tcpNoDelay = true
            connection.keepAlive = true
            connection.connect(InetSocketAddress(host, port), 5000)

            if (!running) return

            notifyState("connected", "Connected to Xbox")

            initializeAudioTrack()

            val input = connection.getInputStream()
            val incoming = ByteArray(8192)

            // TCP reads may split PCM frames. Preserve incomplete bytes.
            val carry = ByteArray(FRAME_BYTES)
            var carryCount = 0

            while (running) {
                val count = input.read(incoming)

                if (count < 0) break
                if (count == 0) continue

                receivedBytes += count

                var offset = 0

                if (carryCount > 0) {
                    val needed = FRAME_BYTES - carryCount
                    val copied = minOf(needed, count)

                    System.arraycopy(
                        incoming, 0,
                        carry, carryCount,
                        copied
                    )

                    carryCount += copied
                    offset += copied

                    if (carryCount == FRAME_BYTES) {
                        val dropped = pcmBuffer.write(
                            carry, 0, FRAME_BYTES
                        )
                        droppedBytes += dropped
                        carryCount = 0
                    }
                }

                val remaining = count - offset
                val aligned = remaining - remaining % FRAME_BYTES

                if (aligned > 0) {
                    val dropped = pcmBuffer.write(
                        incoming, offset, aligned
                    )
                    droppedBytes += dropped
                    offset += aligned
                }

                val leftover = count - offset

                if (leftover > 0) {
                    System.arraycopy(
                        incoming, offset,
                        carry, 0,
                        leftover
                    )
                    carryCount = leftover
                }

                sendStats()
            }

            if (running) {
                notifyState("disconnected", "Xbox connection closed")
            }

        } catch (e: Exception) {
            if (running) {
                notifyState(
                    "error",
                    e.message ?: "Connection failed"
                )
            }
        } finally {
            running = false
            pcmBuffer.stop()

            try {
                socket?.close()
            } catch (_: Exception) {
            }

            socket = null

            // Playback thread owns AudioTrack release once started.
            if (playbackThread == null) {
                releaseAudioTrack()
            }
        }
    }

    private fun initializeAudioTrack() {
        val minBuffer = AudioTrack.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) throw IOException("AudioTrack does not support this format")

        val requestedBytes = BYTES_PER_SECOND * playbackLatencyMs.coerceIn(5, 200) / 1000
        val trackBufferBytes = max(minBuffer, requestedBytes * 2)
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()

        val track = if (Build.VERSION.SDK_INT >= 26) {
            AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(trackBufferBytes)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build()
        } else {
            @Suppress("DEPRECATION")
            AudioTrack(AudioManager.STREAM_MUSIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT,
                trackBufferBytes, AudioTrack.MODE_STREAM)
        }
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            throw IOException("Could not initialize Android audio output")
        }
        audioTrack = track
        val thread = Thread({ playbackLoop(track) }, "AudioRelay-Playback")
        playbackThread = thread
        thread.start()
    }

    private fun playbackLoop(track: AudioTrack) {
        try {
            notifyState("buffering", "Waiting for audio buffer...")

            if (!pcmBuffer.awaitSize(prebufferBytes) || !running) {
                return
            }

            track.play()

            notifyState("playing", "Playing Xbox audio")

            // 20 ms of stereo PCM per playback request.
            val chunk = ByteArray(BYTES_PER_SECOND / 50)

            while (running) {
                val count = pcmBuffer.read(chunk)

                if (count <= 0) break

                var offset = 0

                while (offset < count && running) {
                    val written = track.write(
                        chunk,
                        offset,
                        count - offset
                    )

                    if (written < 0) {
                        throw IOException("AudioTrack playback error: $written")
                    }

                    if (written == 0) break

                    offset += written
                }

                sendStats()
            }
        } catch (e: Exception) {
            if (running) {
                notifyState("error", e.message ?: "Playback failed")
            }
            running = false
            pcmBuffer.stop()
            try {
                socket?.close()
            } catch (_: Exception) {
            }
        } finally {
            try {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.stop()
                }
            } catch (_: Exception) {
            }

            track.release()
            audioTrack = null
            playbackThread = null
        }
    }

    private fun releaseAudioTrack() {
        try {
            audioTrack?.release()
        } catch (_: Exception) {
        }
        audioTrack = null
    }

    private fun sendStats() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastStatsTimeMs < 250L) return
        lastStatsTimeMs = now
        val buffered = pcmBuffer.sizeBytes()

        listener.onStats(
            ReceiverStats(
                state = if (running) "connected" else "stopped",
                receivedBytes = receivedBytes,
                bufferedMs = buffered * 1000 / BYTES_PER_SECOND,
                droppedBytes = droppedBytes,
                bufferCapacityMs =
                    bufferCapacityBytes * 1000 / BYTES_PER_SECOND
            )
        )
    }

    private fun notifyState(state: String, message: String) {
        listener.onStateChanged(state, message)
    }

    /**
     * Fixed-capacity circular PCM buffer.
     *
     * When full, the oldest complete PCM frames are discarded.
     * Memory usage never exceeds the configured capacity.
     */
    private class PcmRingBuffer(capacity: Int) {
        private val data = ByteArray(capacity)
        private val frameSize = FRAME_BYTES

        private var readPosition = 0
        private var writePosition = 0
        private var size = 0
        private var stopped = false

        @Synchronized
        fun write(source: ByteArray, offset: Int, length: Int): Long {
            if (stopped || length <= 0) return 0

            require(length % frameSize == 0)

            var sourceOffset = offset
            var bytesToWrite = length
            var dropped = 0L

            // If one incoming block exceeds capacity, keep its newest part.
            if (bytesToWrite > data.size) {
                val skip = bytesToWrite - data.size
                sourceOffset += skip
                bytesToWrite -= skip
                dropped += skip
            }

            // Make room by discarding the oldest complete frames.
            val overflow = size + bytesToWrite - data.size

            if (overflow > 0) {
                val discard =
                    ((overflow + frameSize - 1) / frameSize) * frameSize

                readPosition = (readPosition + discard) % data.size
                size -= discard
                dropped += discard
            }

            val firstPart = minOf(
                bytesToWrite,
                data.size - writePosition
            )

            System.arraycopy(
                source, sourceOffset,
                data, writePosition,
                firstPart
            )

            val secondPart = bytesToWrite - firstPart

            if (secondPart > 0) {
                System.arraycopy(
                    source, sourceOffset + firstPart,
                    data, 0,
                    secondPart
                )
            }

            writePosition = (writePosition + bytesToWrite) % data.size
            size += bytesToWrite

            (this as java.lang.Object).notifyAll()

            return dropped
        }

        @Synchronized
        fun read(destination: ByteArray): Int {
            while (size == 0 && !stopped) {
                try {
                    (this as java.lang.Object).wait()
                } catch (_: InterruptedException) {
                    if (stopped) return -1
                }
            }

            if (stopped || size == 0) return -1

            val count = minOf(destination.size, size)
            val alignedCount = count - count % frameSize

            if (alignedCount == 0) return 0

            val firstPart = minOf(
                alignedCount,
                data.size - readPosition
            )

            System.arraycopy(
                data, readPosition,
                destination, 0,
                firstPart
            )

            val secondPart = alignedCount - firstPart

            if (secondPart > 0) {
                System.arraycopy(
                    data, 0,
                    destination, firstPart,
                    secondPart
                )
            }

            readPosition = (readPosition + alignedCount) % data.size
            size -= alignedCount

            return alignedCount
        }

        @Synchronized
        fun awaitSize(required: Int): Boolean {
            val target = required.coerceIn(0, data.size)

            while (size < target && !stopped) {
                try {
                    (this as java.lang.Object).wait()
                } catch (_: InterruptedException) {
                    if (stopped) return false
                }
            }

            return !stopped && size >= target
        }

        @Synchronized
        fun sizeBytes(): Int = size

        @Synchronized
        fun stop() {
            stopped = true
            (this as java.lang.Object).notifyAll()
        }
    }
}
