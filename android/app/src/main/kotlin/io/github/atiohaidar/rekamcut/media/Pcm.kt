package io.github.atiohaidar.rekamcut.media

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Sepotong suara mentah: dua kanal berselang-seling. */
class Pcm(val time: Long, val rate: Int, val data: ShortArray) {
    val frames get() = data.size / 2
}

/** Membuka suara jadi PCM dua kanal, sebongkah demi sebongkah. */
class PcmReader(private val source: Source) : AutoCloseable {
    private val codec: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private var rate = source.format.int(MediaFormat.KEY_SAMPLE_RATE, 48000)
    private var channels = source.format.int(MediaFormat.KEY_CHANNEL_COUNT, 2)
    private var float = false
    private var inputDone = false
    private var outputDone = false
    private var fed = false

    init {
        val mime = source.format.getString(MediaFormat.KEY_MIME)!!
        codec = MediaCodec.createDecoderByType(mime)
        try {
            codec.configure(source.format, null, null, 0)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            throw IOException(e)
        }
    }

    fun seek(t: Long) {
        // Mundur sedikit karena AAC butuh bingkai sebelumnya untuk terdengar benar.
        source.seekBack(maxOf(0, t - 100_000))
        if (fed) codec.flush()
        fed = false
        inputDone = false
        outputDone = false
    }

    /** null kalau sudah habis. */
    fun next(): Pcm? {
        var idle = 0
        while (!outputDone) {
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(0)
                if (i >= 0) {
                    fed = true
                    if (source.done) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val n = source.readInto(codec.getInputBuffer(i)!!)
                        codec.queueInputBuffer(i, 0, maxOf(0, n), source.time, 0)
                        source.next()
                    }
                }
            }
            when (val o = codec.dequeueOutputBuffer(info, 5_000)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> if (++idle > 2_000) throw IOException("Suara berhenti terbaca")
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val f = codec.outputFormat
                    rate = f.int(MediaFormat.KEY_SAMPLE_RATE, rate)
                    channels = f.int(MediaFormat.KEY_CHANNEL_COUNT, channels)
                    float = f.int(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) == AudioFormat.ENCODING_PCM_FLOAT
                }
                else -> if (o >= 0) {
                    idle = 0
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    val b = codec.getOutputBuffer(o)!!
                    b.position(info.offset).limit(info.offset + info.size)
                    val pcm = if (info.size > 0) Pcm(info.presentationTimeUs, rate, stereo(b)) else null
                    codec.releaseOutputBuffer(o, false)
                    if (pcm != null) return pcm
                }
            }
        }
        return null
    }

    private fun stereo(raw: ByteBuffer): ShortArray {
        val b = raw.order(ByteOrder.nativeOrder())
        val samples = if (float) {
            val f = b.asFloatBuffer()
            ShortArray(f.remaining()) { (f.get(it) * 32767).toInt().coerceIn(-32768, 32767).toShort() }
        } else {
            val s = b.asShortBuffer()
            ShortArray(s.remaining()).also(s::get)
        }
        if (channels == 2) return samples
        val n = samples.size / channels
        return ShortArray(n * 2) { i ->
            val at = i / 2 * channels
            if (channels == 1) samples[at]
            else {
                // Kanal ketiga adalah tengah, tempat suara orang pada video berkanal banyak.
                (samples[at + i % 2] * 0.6f + samples[at + 2] * 0.4f).toInt().toShort()
            }
        }
    }

    override fun close() {
        runCatching { codec.stop() }
        codec.release()
        source.close()
    }
}
