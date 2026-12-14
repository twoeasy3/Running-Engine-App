package dev.runningengine.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decodes any audio file Android can read into mono float PCM at a target sample rate. */
object AudioDecoder {
    private const val MAX_SECONDS = 60

    fun decodeMono(file: File, targetRate: Int): FloatArray {
        if (file.extension.equals("wav", ignoreCase = true)) {
            readWav(file)?.let { (data, rate) -> return ClipTools.resample(data, rate, targetRate) }
        }
        return decodeWithMediaCodec(file, targetRate)
    }

    private class FloatAcc {
        var data = FloatArray(1 shl 16)
        var size = 0
        fun add(v: Float) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = v
        }
        fun toArray() = data.copyOf(size)
    }

    private fun decodeWithMediaCodec(file: File, targetRate: Int): FloatArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            var track = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    track = i; break
                }
            }
            if (track < 0) throw IOException("No audio track in ${file.name}")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var encoding = AudioFormat.ENCODING_PCM_16BIT

            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(format, null, null, 0)
            c.start()

            val info = MediaCodec.BufferInfo()
            val acc = FloatAcc()
            var inputDone = false
            var outputDone = false
            var guard = 0
            while (!outputDone && guard < 200_000) {
                guard++
                if (!inputDone) {
                    val inIdx = c.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = c.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            c.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            c.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = c.dequeueOutputBuffer(info, 10_000)
                if (outIdx >= 0) {
                    val buf = c.getOutputBuffer(outIdx)
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        appendMono(buf.slice().order(ByteOrder.nativeOrder()), encoding, channels, acc)
                    }
                    c.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    if (acc.size > MAX_SECONDS * rate) outputDone = true
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = c.outputFormat
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        encoding = f.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                }
            }
            val mono = acc.toArray()
            if (mono.isEmpty()) throw IOException("Could not decode ${file.name}")
            return ClipTools.resample(mono, rate, targetRate)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    private fun appendMono(buf: ByteBuffer, encoding: Int, channels: Int, acc: FloatAcc) {
        val ch = channels.coerceAtLeast(1)
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
            val fb = buf.asFloatBuffer()
            val frames = fb.remaining() / ch
            for (i in 0 until frames) {
                var s = 0f
                for (k in 0 until ch) s += fb.get()
                acc.add(s / ch)
            }
        } else {
            val sb = buf.asShortBuffer()
            val frames = sb.remaining() / ch
            for (i in 0 until frames) {
                var s = 0f
                for (k in 0 until ch) s += sb.get() / 32768f
                acc.add(s / ch)
            }
        }
    }

    /** Minimal WAV reader (PCM 8/16/24/32-bit and 32-bit float). Returns null if unsupported. */
    private fun readWav(file: File): Pair<FloatArray, Int>? {
        RandomAccessFile(file, "r").use { raf ->
            val bytes = ByteArray(raf.length().coerceAtMost(256L * 1024 * 1024).toInt())
            raf.readFully(bytes)
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            if (bytes.size < 12 || String(bytes, 0, 4) != "RIFF" || String(bytes, 8, 4) != "WAVE") return null
            var pos = 12
            var format = -1
            var channels = 0
            var rate = 0
            var bits = 0
            var dataOff = -1
            var dataLen = 0
            while (pos + 8 <= bytes.size) {
                val id = String(bytes, pos, 4)
                val len = bb.getInt(pos + 4)
                val body = pos + 8
                if (id == "fmt " && body + 16 <= bytes.size) {
                    format = bb.getShort(body).toInt() and 0xffff
                    channels = bb.getShort(body + 2).toInt()
                    rate = bb.getInt(body + 4)
                    bits = bb.getShort(body + 14).toInt()
                    if (format == 0xFFFE && len >= 26 && body + 26 <= bytes.size) {
                        format = bb.getShort(body + 24).toInt() and 0xffff
                    }
                } else if (id == "data") {
                    dataOff = body
                    dataLen = minOf(if (len < 0) Int.MAX_VALUE else len, bytes.size - body)
                    break
                }
                if (len < 0) return null
                pos = body + len + (len and 1)
            }
            if (dataOff < 0 || channels <= 0 || rate <= 0) return null
            val bytesPer = bits / 8
            if (bytesPer <= 0) return null
            val frameSize = bytesPer * channels
            val frames = minOf(dataLen / frameSize, MAX_SECONDS * rate)
            val out = FloatArray(frames)
            for (f in 0 until frames) {
                var s = 0f
                for (c in 0 until channels) {
                    val p = dataOff + f * frameSize + c * bytesPer
                    s += when {
                        format == 3 && bits == 32 -> bb.getFloat(p)
                        format != 1 -> return null
                        bits == 8 -> ((bytes[p].toInt() and 0xff) - 128) / 128f
                        bits == 16 -> bb.getShort(p) / 32768f
                        bits == 24 -> {
                            val v = (bytes[p].toInt() and 0xff) or
                                ((bytes[p + 1].toInt() and 0xff) shl 8) or
                                (bytes[p + 2].toInt() shl 16)
                            v / 8388608f
                        }
                        bits == 32 -> bb.getInt(p) / 2147483648f
                        else -> return null
                    }
                }
                out[f] = s / channels
            }
            return out to rate
        }
    }
}
