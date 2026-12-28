package dev.pockettts.android.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import dev.pockettts.core.Audio
import dev.pockettts.core.Wav
import java.nio.ByteOrder
import java.io.File
import java.io.Closeable
import java.io.RandomAccessFile
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Streams float PCM to the speaker as it is generated. */
class PcmPlayer(private val sampleRate: Int = 24000) {
    private val track: AudioTrack
    @Volatile private var stopped = false
    private var written = 0L

    init {
        val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            )
            .setBufferSizeInBytes(max(min, sampleRate * 4 / 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track.play()
    }

    fun write(pcm: FloatArray) {
        if (stopped || pcm.isEmpty()) return
        track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
        written += pcm.size
    }

    /** Blocks until everything written has been played (or [stop] is called). */
    fun drain() {
        val deadline = System.currentTimeMillis() + written * 1000 / sampleRate + 2000
        while (!stopped && track.playbackHeadPosition.toLong() and 0xffffffffL < written && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
    }

    fun stop() {
        if (stopped) return
        stopped = true
        runCatching { track.pause(); track.flush(); track.stop() }
        track.release()
    }

    /** Plays a whole clip, blocking. */
    companion object {
        fun playBlocking(audio: Audio, isCancelled: () -> Boolean = { false }) {
            val p = PcmPlayer(audio.sampleRate)
            try {
                var i = 0
                val step = audio.sampleRate / 10
                while (i < audio.samples.size && !isCancelled()) {
                    val n = minOf(step, audio.samples.size - i)
                    p.write(audio.samples.copyOfRange(i, i + n)); i += n
                }
                if (!isCancelled()) p.drain()
            } finally {
                p.stop()
            }
        }
    }
}

/**
 * Writes generated audio to a WAV incrementally. The Speak screen can retain a shareable result
 * without also keeping every decoded packet and a second concatenated FloatArray in RAM.
 */
class StreamingWavWriter(
    private val file: File,
    private val sampleRate: Int = 24000,
) : Closeable {
    private val output = RandomAccessFile(file.apply { parentFile?.mkdirs() }, "rw")
    private var dataBytes = 0L
    private var finished = false

    init {
        require(sampleRate > 0)
        output.setLength(0)
        output.seek(44) // Reserve the standard PCM WAV header; fill it in when the length is known.
    }

    fun write(samples: FloatArray) {
        check(!finished) { "The audio file has already been finalised." }
        if (samples.isEmpty()) return
        val pcm = Wav.toPcm16(samples)
        require(dataBytes + pcm.size <= Int.MAX_VALUE.toLong() - 36L) {
            "This recording is too long for the WAV format used by Pocket TTS."
        }
        output.write(pcm)
        dataBytes += pcm.size
    }

    fun finish(): File {
        check(!finished) { "The audio file has already been finalised." }
        require(dataBytes > 0L) { "No audio was written to the WAV file." }
        val header = java.nio.ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray())
        header.putInt(36 + dataBytes.toInt())
        header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray())
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(sampleRate)
        header.putInt(sampleRate * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray())
        header.putInt(dataBytes.toInt())
        output.seek(0)
        output.write(header.array())
        output.close()
        finished = true
        return file
    }

    override fun close() {
        if (finished) return
        runCatching { output.close() }
        file.delete()
    }
}

/** Records mono speech from the microphone. Requires RECORD_AUDIO. */
class VoiceRecorder(private val sampleRate: Int = 24000) {
    @Volatile private var running = false

    /**
     * Records until [stop] is called or [maxSeconds] elapse, reporting an input level (0..1)
     * roughly 20 times per second.
     */
    @SuppressLint("MissingPermission")
    fun record(maxSeconds: Int, onLevel: (Float, Float) -> Unit): Audio {
        require(maxSeconds in 1..20) { "Recording length must be between 1 and 20 seconds." }
        val min = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(min, sampleRate))
        check(rec.state == AudioRecord.STATE_INITIALIZED) { "Microphone unavailable" }
        val out = FloatArray(sampleRate * maxSeconds)
        var count = 0
        val buf = ShortArray(sampleRate / 20)
        running = true
        rec.startRecording()
        try {
            while (running && count < out.size) {
                val n = minOf(rec.read(buf, 0, buf.size), out.size - count)
                if (n <= 0) continue
                var s = 0.0
                for (i in 0 until n) {
                    val v = buf[i] / 32768f
                    out[count++] = v; s += v * v
                }
                onLevel(sqrt(s / n).toFloat(), count.toFloat() / sampleRate)
            }
        } finally {
            running = false
            rec.stop(); rec.release()
        }
        return Audio(if (count == out.size) out else out.copyOf(count), sampleRate)
    }

    fun stop() { running = false }
}

/** Decodes supported audio files to a bounded mono float buffer without retaining multichannel PCM bytes. */
object AudioDecoder {
    fun decode(
        context: Context,
        uri: Uri,
        maxSeconds: Double = 60.0,
        isCancelled: () -> Boolean = { false },
    ): Audio {
        require(maxSeconds.isFinite() && maxSeconds > 0.0) { "Maximum audio length must be positive and finite." }
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(context, uri, null)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No audio track found")
            ex.selectTrack(track)
            val inputFormat = ex.getTrackFormat(track)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            var rate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var maxFrames = 0
            var mono = FloatArray(0)
            var framesWritten = 0

            fun resetOutputFormat(newRate: Int, newChannels: Int, newEncoding: Int) {
                require(newRate > 0 && newChannels > 0) { "The audio decoder returned an invalid output format." }
                if (framesWritten > 0 && (rate != newRate || channels != newChannels || pcmEncoding != newEncoding)) {
                    error("The audio decoder changed its output format while decoding.")
                }
                rate = newRate
                channels = newChannels
                pcmEncoding = newEncoding
                val capacity = kotlin.math.ceil(maxSeconds * rate).toLong()
                require(capacity in 1..Int.MAX_VALUE.toLong()) { "The selected audio length is too large to decode safely." }
                maxFrames = capacity.toInt()
                if (mono.isEmpty()) mono = FloatArray(minOf(maxFrames, maxOf(1024, rate * 2)))
            }

            resetOutputFormat(rate, channels, pcmEncoding)

            fun ensureCapacity(required: Int) {
                if (required <= mono.size) return
                var next = mono.size.coerceAtLeast(1)
                while (next < required) next = minOf(maxFrames, maxOf(required, next * 2))
                mono = mono.copyOf(next)
            }

            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()
            while (!outputDone && framesWritten < maxFrames) {
                if (isCancelled()) throw CancellationException("Audio import was cancelled.")
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)
                            ?: error("The audio decoder did not provide an input buffer.")
                        val size = ex.readSampleData(inputBuffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, size, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }

                when (val outputIndex = codec.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outputFormat = codec.outputFormat
                        val outputRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val outputChannels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        val encoding = if (outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        } else AudioFormat.ENCODING_PCM_16BIT
                        require(encoding == AudioFormat.ENCODING_PCM_FLOAT ||
                            encoding == AudioFormat.ENCODING_PCM_16BIT ||
                            encoding == AudioFormat.ENCODING_PCM_8BIT
                        ) { "The audio decoder returned an unsupported PCM format." }
                        resetOutputFormat(outputRate, outputChannels, encoding)
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER, MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                    else -> if (outputIndex >= 0) {
                        val outputBuffer = codec.getOutputBuffer(outputIndex)
                            ?: error("The audio decoder did not provide an output buffer.")
                        outputBuffer.order(ByteOrder.LITTLE_ENDIAN)
                        val bytesPerSample = when (pcmEncoding) {
                            AudioFormat.ENCODING_PCM_FLOAT -> 4
                            AudioFormat.ENCODING_PCM_16BIT -> 2
                            AudioFormat.ENCODING_PCM_8BIT -> 1
                            else -> error("Unsupported PCM encoding: $pcmEncoding")
                        }
                        val bytesPerFrame = bytesPerSample * channels
                        val availableFrames = info.size / bytesPerFrame
                        val count = minOf(availableFrames, maxFrames - framesWritten)
                        ensureCapacity(framesWritten + count)
                        for (frame in 0 until count) {
                            val frameOffset = info.offset + frame * bytesPerFrame
                            var sum = 0f
                            for (channel in 0 until channels) {
                                val sampleOffset = frameOffset + channel * bytesPerSample
                                val sample = when (pcmEncoding) {
                                    AudioFormat.ENCODING_PCM_FLOAT -> outputBuffer.getFloat(sampleOffset)
                                    AudioFormat.ENCODING_PCM_16BIT -> outputBuffer.getShort(sampleOffset) / 32768f
                                    AudioFormat.ENCODING_PCM_8BIT -> ((outputBuffer.get(sampleOffset).toInt() and 0xff) - 128) / 128f
                                    else -> error("Unsupported PCM encoding: $pcmEncoding")
                                }
                                sum += sample
                            }
                            mono[framesWritten++] = sum / channels
                        }
                        val reachedLimit = framesWritten >= maxFrames
                        val reachedEnd = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(outputIndex, false)
                        if (reachedLimit || reachedEnd) outputDone = true
                    }
                }
            }

            if (isCancelled()) throw CancellationException("Audio import was cancelled.")
            require(framesWritten > 0) { "The selected audio file contains no decodable audio." }
            val samples = if (framesWritten == mono.size) mono else mono.copyOf(framesWritten)
            return Audio(samples, rate)
        } finally {
            codec?.let {
                runCatching { it.stop() }
                it.release()
            }
            ex.release()
        }
    }

    fun peak(a: FloatArray): Float { var m = 0f; for (v in a) m = max(m, abs(v)); return m }
}
