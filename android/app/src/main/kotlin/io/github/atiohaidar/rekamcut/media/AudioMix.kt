package io.github.atiohaidar.rekamcut.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.net.Uri
import io.github.atiohaidar.rekamcut.data.AUDIO_BITRATE
import io.github.atiohaidar.rekamcut.data.Segment
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Sampel terkompresi yang siap ditulis. Isinya hanya berlaku sampai sampel berikutnya diminta. */
class Packet(val time: Long, val key: Boolean, val data: ByteBuffer)

private const val RATE = 48_000
private const val FADE = 240 // 5 milidetik, supaya sambungan tidak berbunyi "tek".

/**
 * Suara seluruh garis waktu, dibuka, dirapikan di sambungan, lalu dikodekan lagi sedikit demi sedikit.
 * Letak tiap potongan dihitung dari garis waktu, bukan dari potongan sebelumnya, jadi tidak hanyut.
 */
class AudioMix(private val context: Context, segments: List<Segment>, private val uriOf: (String) -> Uri) : AutoCloseable {
    private var reader: PcmReader? = null
    private var readerClip = ""
    private val blocks = blocks(segments).iterator()
    private val total = segments.sumOf { it.length }
    private var block = ShortArray(0)
    private var used = 0
    private var fed = 0L
    private var inputDone = false
    private var outputDone = false
    private val lag: Int
    private val info = MediaCodec.BufferInfo()
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    var format: MediaFormat? = null
        private set

    init {
        try {
            val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2)
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            f.setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            lag = AacDelay.measure(f)
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            throw IOException(e)
        }
    }

    fun next(): Packet? {
        var idle = 0
        while (!outputDone) {
            if (!inputDone) feed()
            when (val o = codec.dequeueOutputBuffer(info, 5_000)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> if (++idle > 2_000) throw IOException("Suara gagal dikodekan")
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> format = codec.outputFormat
                else -> if (o >= 0) {
                    idle = 0
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    // Dimajukan sebesar jeda pengode. Bingkai pembuka yang jatuh sebelum nol isinya hening.
                    val time = info.presentationTimeUs - lag * 1_000_000L / RATE
                    val keep = info.size > 0 && time > -1_000 && time < total && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                    val packet = if (keep) {
                        val b = codec.getOutputBuffer(o)!!
                        b.position(info.offset).limit(info.offset + info.size)
                        val copy = ByteBuffer.allocateDirect(info.size)
                        copy.put(b).flip()
                        Packet(maxOf(0, time), true, copy)
                    } else null
                    codec.releaseOutputBuffer(o, false)
                    if (packet != null) return packet
                }
            }
        }
        return null
    }

    private fun feed() {
        val i = codec.dequeueInputBuffer(0)
        if (i < 0) return
        val time = fed * 1_000_000 / RATE
        while (used == block.size && blocks.hasNext()) {
            block = blocks.next()
            used = 0
        }
        if (used == block.size) {
            codec.queueInputBuffer(i, 0, 0, time, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            inputDone = true
            return
        }
        val b = codec.getInputBuffer(i)!!.order(ByteOrder.nativeOrder())
        b.clear()
        val n = minOf(block.size - used, b.capacity() / 4 * 2)
        b.asShortBuffer().put(block, used, n)
        used += n
        fed += n / 2
        codec.queueInputBuffer(i, 0, n * 2, time, 0)
    }

    private fun readerFor(clip: String): PcmReader? {
        if (clip != readerClip) {
            reader?.close()
            reader = null
            readerClip = clip
            reader = Source.open(context, uriOf(clip), video = false)?.let { PcmReader(it) }
        }
        return reader
    }

    private fun blocks(segments: List<Segment>) = sequence {
        var start = 0L
        for (s in segments) {
            val begin = frame(start)
            val end = frame(start + s.length)
            var cursor = begin

            fun fade(out: ShortArray): ShortArray {
                for (i in 0 until out.size / 2) {
                    val edge = minOf(cursor + i - begin, end - 1 - cursor - i)
                    if (edge < FADE) {
                        out[i * 2] = (out[i * 2] * edge / FADE).toShort()
                        out[i * 2 + 1] = (out[i * 2 + 1] * edge / FADE).toShort()
                    }
                }
                cursor += out.size / 2
                return out
            }

            val r = readerFor(s.clip)
            r?.seek(s.start)
            while (r != null && cursor < end) {
                val p = r.next() ?: break
                if (p.time >= s.end) break
                val at = begin + Math.round((p.time - s.start) * (RATE / 1e6))
                val stop = minOf(end, at + p.frames.toLong() * RATE / p.rate)
                if (stop <= cursor) continue
                // Celah beberapa sampel hanya pembulatan, jadi tidak perlu diisi hening.
                if (at - cursor > 64) {
                    while (cursor < at) yield(fade(ShortArray(minOf(at - cursor, RATE.toLong()).toInt() * 2)))
                }
                val from = cursor - at
                val step = p.rate.toDouble() / RATE
                yield(fade(ShortArray((stop - cursor).toInt() * 2) { i ->
                    val x = maxOf(0.0, (from + i / 2) * step)
                    val k = minOf(x.toInt(), p.frames - 1)
                    val a = p.data[k * 2 + i % 2]
                    val b = p.data[minOf(k + 1, p.frames - 1) * 2 + i % 2]
                    (a + (b - a) * (x - k)).toInt().coerceIn(-32768, 32767).toShort()
                }))
            }
            while (cursor < end) yield(fade(ShortArray(minOf(end - cursor, RATE.toLong()).toInt() * 2)))
            start += s.length
        }
        // Mendorong ujung suara keluar dari pengode.
        if (lag > 0) yield(ShortArray(lag * 2))
    }

    private fun frame(t: Long) = Math.round(t * (RATE / 1e6))

    override fun close() {
        reader?.close()
        runCatching { codec.stop() }
        codec.release()
    }
}
