package io.github.atiohaidar.rekamcut.media

import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Pengode AAC menggeser suara puluhan milidetik, dan banyak ponsel tidak melaporkan berapa.
 * Jadi diukur: satu bunyi dikodekan, dibuka lagi, lalu dilihat bergeser berapa sampel.
 */
object AacDelay {
    private const val ONSET = 8_192
    private const val LENGTH = 20_480
    private const val LOUD = 16_000
    private var known: Int? = null

    /** `format` adalah format masukan pengode dua kanal. Hasilnya dalam sampel, 0 kalau gagal diukur. */
    @Synchronized
    fun measure(format: MediaFormat): Int = known ?: runCatching { shift(format) }
        .onFailure { Log.w("RekamCut", "Jeda pengode suara tidak terukur", it) }
        .getOrNull()?.takeIf { it in 0..8_192 }.also { known = it } ?: 0

    private fun shift(format: MediaFormat): Int {
        val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val packets = mutableListOf<Pair<Long, ByteBuffer>>()
        var config: ByteBuffer? = null
        var fed = 0
        run(MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC), format, MediaCodec.CONFIGURE_FLAG_ENCODE,
            feed = { b ->
                val n = minOf(LENGTH - fed, 1_024)
                val s = b.order(ByteOrder.nativeOrder()).asShortBuffer()
                // Gelombang kotak 1 kHz: langsung keras sejak sampel pertama.
                for (i in fed until fed + n) {
                    val v = if (i < ONSET) 0 else if ((i - ONSET) / 24 % 2 == 0) LOUD else -LOUD
                    s.put(v.toShort()).put(v.toShort())
                }
                (n * 4 to fed * 1_000_000L / rate).also { fed += n }
            },
            format = { config = it.getByteBuffer("csd-0") },
            take = { b, t -> packets += t to ByteBuffer.allocateDirect(b.remaining()).apply { put(b).flip() } })

        val plain = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 2)
        plain.setByteBuffer("csd-0", config ?: throw IllegalStateException("Tanpa csd"))
        var at = 0
        var found = -1L
        run(MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC), plain, 0,
            feed = { b ->
                val p = packets.getOrNull(at++)
                if (p == null) 0 to 0L else (p.second.remaining() to p.first).also { b.put(p.second) }
            },
            format = {},
            take = { b, t ->
                val s = b.order(ByteOrder.nativeOrder()).asShortBuffer()
                for (i in 0 until s.remaining() / 2) {
                    if (found < 0 && abs(s.get(i * 2).toInt()) > LOUD / 2) found = Math.round(t * rate / 1e6) + i
                }
            })
        check(found >= 0) { "Bunyi tidak ditemukan" }
        return (found - ONSET).toInt()
    }

    /** `feed` mengembalikan ukuran dan waktu; ukuran 0 berarti habis. */
    private fun run(
        codec: MediaCodec, setup: MediaFormat, flags: Int,
        feed: (ByteBuffer) -> Pair<Int, Long>, format: (MediaFormat) -> Unit, take: (ByteBuffer, Long) -> Unit,
    ) {
        try {
            codec.configure(setup, null, null, flags)
            codec.start()
            val info = MediaCodec.BufferInfo()
            val until = System.nanoTime() + 3_000_000_000
            var ended = false
            while (true) {
                check(System.nanoTime() < until) { "Terlalu lama" }
                val i = if (ended) -1 else codec.dequeueInputBuffer(0)
                if (i >= 0) {
                    val (size, time) = feed(codec.getInputBuffer(i)!!.apply { clear() })
                    ended = size == 0
                    codec.queueInputBuffer(i, 0, size, time, if (ended) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                }
                val o = codec.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format(codec.outputFormat)
                if (o < 0) continue
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val b = codec.getOutputBuffer(o)!!
                    b.position(info.offset).limit(info.offset + info.size)
                    take(b, info.presentationTimeUs)
                }
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
    }
}
