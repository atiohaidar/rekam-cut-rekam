package io.github.atiohaidar.rekamcut.screen

import android.annotation.SuppressLint
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import androidx.camera.video.internal.muxer.Muxer
import io.github.atiohaidar.rekamcut.data.AUDIO_BITRATE
import io.github.atiohaidar.rekamcut.data.videoBitrate
import io.github.atiohaidar.rekamcut.media.TakeMuxer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max

private const val TAG = "RekamCut"
private const val RATE = 48_000
private const val FPS = 30

/**
 * Merekam layar dan mic ke [file] lewat [TakeMuxer], jadi sama tahannya dengan rekaman kamera.
 *
 * Layar hanya mengirim gambar kalau isinya berubah. Slide yang diam akan bolong, jadi gambar
 * terakhir digambar ulang 30 kali per detik lewat OpenGL.
 */
@SuppressLint("RestrictedApi", "WrongConstant") // Lihat TakeMuxer. Angkanya sama, tapi lint tidak mengenalinya.
class ScreenRecorder(
    private val file: File, private val projection: MediaProjection, wide: Boolean, shortSide: Int, private val dpi: Int,
    private val mic: AudioDeviceInfo?, private val onLevel: (Float) -> Unit, private val onFail: (Throwable) -> Unit,
) {
    private val long = shortSide * 16 / 9
    private val width = if (wide) long else shortSide
    private val height = if (wide) shortSide else long

    private val muxer = TakeMuxer()
    private val waiting = mutableListOf<Triple<Boolean, ByteBuffer, MediaCodec.BufferInfo>>()
    private var videoFormat: MediaFormat? = null
    private var audioFormat: MediaFormat? = null
    private var videoTrack = -1
    private var audioTrack = -1

    private val failed = AtomicBoolean()
    @Volatile private var running = true
    @Volatile private var began = 0L
    /** Panjang rekaman sejauh ini, mikrodetik. */
    val elapsed get() = if (began == 0L) 0 else (System.nanoTime() - began) / 1000

    private val glThread = HandlerThread("rekam-layar").apply { start() }
    private val gl = Handler(glThread.looper)
    private lateinit var codec: MediaCodec
    private lateinit var input: Surface
    private lateinit var painter: Painter
    private var display: VirtualDisplay? = null
    private var sound: Thread? = null

    /** Dipanggil dari utas mana pun selain utas gambar. Melempar galat kalau tidak bisa mulai. */
    fun start() {
        muxer.setOutput(file.path, Muxer.MUXER_FORMAT_MPEG_4)
        try {
            val record = openMic()
            sound = thread(name = "rekam-suara") { guard { listen(record) } }
            onGl {
                codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                codec.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, videoBitrate(width, height, FPS))
                    setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                input = codec.createInputSurface()
                codec.start()
                painter = Painter(input, width, height)
                display = projection.createVirtualDisplay(
                    "RekamCut", width, height, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, painter.target, null, gl,
                )
                gl.post(paint)
            }
        } catch (e: Throwable) {
            stop()
            throw e
        }
    }

    private val paint = object : Runnable {
        private var next = 0L

        override fun run() = guard {
            if (!running) return@guard
            val now = System.nanoTime()
            if (painter.draw(now)) {
                if (began == 0L) began = now
            }
            drain(codec, video = true, end = false)
            next = max(next + 1_000_000_000L / FPS, now)
            gl.postDelayed(this, (next - System.nanoTime()).coerceAtLeast(0) / 1_000_000)
        }
    }

    /** Menutup dengan rapi. Aman dipanggil dua kali. */
    fun stop() {
        if (!running) return
        running = false
        sound?.join(5_000)
        runCatching {
            onGl {
                display?.release()
                if (::painter.isInitialized) {
                    if (!failed.get()) runCatching {
                        codec.signalEndOfInputStream()
                        drain(codec, video = true, end = true)
                    }.onFailure { Log.e(TAG, "Menutup gambar layar", it) }
                    painter.close()
                }
                if (::codec.isInitialized) codec.release()
                if (::input.isInitialized) input.release()
            }
        }.onFailure { Log.e(TAG, "Menutup rekaman layar", it) }
        glThread.quitSafely()
        glThread.join(5_000)
        synchronized(muxer) { muxer.release() }
    }

    private fun onGl(work: () -> Unit) {
        var error: Throwable? = null
        val done = java.util.concurrent.CountDownLatch(1)
        gl.post {
            try {
                work()
            } catch (e: Throwable) {
                error = e
            } finally {
                done.countDown()
            }
        }
        if (!done.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw IOException("Perekam layar macet")
        error?.let { throw it }
    }

    private inline fun guard(work: () -> Unit) = try {
        work()
    } catch (e: Throwable) {
        if (running && failed.compareAndSet(false, true)) onFail(e)
        Unit
    }

    // ---- Suara ----

    @SuppressLint("MissingPermission") // Diperiksa sebelum meminta layar.
    private fun openMic(): AudioRecord {
        val least = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord(MediaRecorder.AudioSource.CAMCORDER, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(least, RATE))
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            r.release()
            throw IOException("Mic tidak bisa dibuka")
        }
        mic?.let { r.preferredDevice = it }
        return r
    }

    private fun listen(record: AudioRecord) {
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        try {
            encoder.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            record.startRecording()
            val part = ShortArray(1_024)
            val stamp = AudioTimestamp()
            var frames = 0L
            var last = 0L
            while (running) {
                val n = record.read(part, 0, part.size)
                if (n < 0) throw IOException("Mic berhenti: $n")
                if (n == 0) continue
                // Waktu dari perangkat keras, supaya suara tidak bergeser pada rekaman panjang.
                val at = if (record.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS)
                    stamp.nanoTime + (frames - stamp.framePosition) * 1_000_000_000L / RATE
                else System.nanoTime() - n * 1_000_000_000L / RATE
                frames += n
                var peak = 0
                for (i in 0 until n) peak = max(peak, abs(part[i].toInt()))
                onLevel(peak / 32768f)
                last = max(at / 1000, last + 1)
                val slot = encoder.dequeueInputBuffer(100_000)
                if (slot >= 0) {
                    encoder.getInputBuffer(slot)!!.apply { clear() }.order(ByteOrder.nativeOrder()).asShortBuffer().put(part, 0, n)
                    encoder.queueInputBuffer(slot, 0, n * 2, last, 0)
                }
                drain(encoder, video = false, end = false)
            }
            val slot = encoder.dequeueInputBuffer(500_000)
            if (slot >= 0) {
                encoder.queueInputBuffer(slot, 0, 0, last + 1, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                drain(encoder, video = false, end = true)
            }
        } finally {
            encoder.release()
            record.release()
        }
    }

    // ---- Berkas ----

    private fun drain(codec: MediaCodec, video: Boolean, end: Boolean) {
        val info = MediaCodec.BufferInfo()
        val until = System.nanoTime() + 3_000_000_000
        while (true) {
            val i = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(muxer) {
                    if (video) videoFormat = codec.outputFormat else audioFormat = codec.outputFormat
                    begin()
                }
            } else if (i >= 0) {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val b = codec.getOutputBuffer(i)!!
                    synchronized(muxer) { write(video, b, info) }
                }
                codec.releaseOutputBuffer(i, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            } else if (!end || System.nanoTime() > until) {
                return
            }
        }
    }

    /** Kedua jalur harus dikenal dulu. Yang datang lebih awal ditahan sebentar. */
    private fun begin() {
        val v = videoFormat ?: return
        val a = audioFormat ?: return
        if (videoTrack >= 0) return
        videoTrack = muxer.addTrack(v)
        audioTrack = muxer.addTrack(a)
        waiting.forEach { (video, data, info) -> write(video, data, info) }
        waiting.clear()
    }

    private fun write(video: Boolean, data: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (videoTrack >= 0) {
            // Suara sebelum gambar pertama tidak punya pasangan.
            if (!video && info.presentationTimeUs < began / 1000) return
            return muxer.writeSampleData(if (video) videoTrack else audioTrack, data, info)
        }
        val part = data.duplicate()
        part.position(info.offset).limit(info.offset + info.size)
        val copy = ByteBuffer.allocateDirect(info.size).apply { put(part).flip() }
        waiting += Triple(video, copy, MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) })
    }
}

/** Menyalin gambar layar terakhir ke pengode, juga kalau layarnya tidak berubah. Hanya dipakai dari satu utas. */
private class Painter(output: Surface, private val width: Int, private val height: Int) {
    private val egl = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val context: android.opengl.EGLContext
    private val surface: android.opengl.EGLSurface
    private val texture: SurfaceTexture
    val target: Surface
    private val program: Int
    private val matrix = FloatArray(16)
    @Volatile private var fresh = false
    private var any = false
    private val corners = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).flip() }

    init {
        val version = IntArray(2)
        check(EGL14.eglInitialize(egl, version, 0, version, 1)) { "EGL" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val want = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
        )
        check(EGL14.eglChooseConfig(egl, want, 0, configs, 0, 1, count, 0) && count[0] > 0) { "EGL tanpa format perekam" }
        context = EGL14.eglCreateContext(egl, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        surface = EGL14.eglCreateWindowSurface(egl, configs[0], output, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(egl, surface, surface, context)) { "EGL tidak aktif" }

        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0])
        for (f in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, f, GLES20.GL_LINEAR)
        for (w in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, w, GLES20.GL_CLAMP_TO_EDGE)
        texture = SurfaceTexture(ids[0])
        texture.setDefaultBufferSize(width, height)
        texture.setOnFrameAvailableListener({ fresh = true }, Handler(android.os.Looper.myLooper()!!))
        target = Surface(texture)
        program = GLES20.glCreateProgram()
        for ((kind, code) in listOf(
            GLES20.GL_VERTEX_SHADER to "attribute vec4 p; uniform mat4 m; varying vec2 t; void main() { gl_Position = p; t = (m * vec4(p.xy * 0.5 + 0.5, 0.0, 1.0)).xy; }",
            GLES20.GL_FRAGMENT_SHADER to "#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 t; uniform samplerExternalOES s; void main() { gl_FragColor = texture2D(s, t); }",
        )) {
            val s = GLES20.glCreateShader(kind)
            GLES20.glShaderSource(s, code)
            GLES20.glCompileShader(s)
            GLES20.glAttachShader(program, s)
        }
        GLES20.glLinkProgram(program)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] == GLES20.GL_TRUE) { "Shader: ${GLES20.glGetProgramInfoLog(program)}" }
    }

    /** false selama layar belum mengirim gambar apa pun. */
    fun draw(at: Long): Boolean {
        if (fresh) {
            fresh = false
            texture.updateTexImage()
            texture.getTransformMatrix(matrix)
            any = true
        }
        if (!any) return false
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(program)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "m"), 1, false, matrix, 0)
        val p = GLES20.glGetAttribLocation(program, "p")
        GLES20.glEnableVertexAttribArray(p)
        GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 0, corners)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        EGLExt.eglPresentationTimeANDROID(egl, surface, at)
        check(EGL14.eglSwapBuffers(egl, surface)) { "Gambar layar gagal dikirim" }
        return true
    }

    fun close() {
        target.release()
        texture.release()
        EGL14.eglMakeCurrent(egl, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(egl, surface)
        EGL14.eglDestroyContext(egl, context)
        EGL14.eglReleaseThread()
    }
}
