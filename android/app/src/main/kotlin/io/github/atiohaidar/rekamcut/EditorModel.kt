package io.github.atiohaidar.rekamcut

import android.annotation.SuppressLint
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import android.util.Log
import androidx.camera.video.AudioStats
import androidx.camera.video.Recording
import androidx.camera.video.VideoRecordEvent
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.atiohaidar.rekamcut.camera.CameraController
import io.github.atiohaidar.rekamcut.camera.Lens
import io.github.atiohaidar.rekamcut.camera.Mics
import io.github.atiohaidar.rekamcut.camera.NoCamera
import io.github.atiohaidar.rekamcut.camera.Size
import io.github.atiohaidar.rekamcut.data.clock
import io.github.atiohaidar.rekamcut.data.*
import io.github.atiohaidar.rekamcut.media.Exporter
import io.github.atiohaidar.rekamcut.media.Gallery
import io.github.atiohaidar.rekamcut.screen.ScreenTake
import io.github.atiohaidar.rekamcut.media.TimelinePlayer
import io.github.atiohaidar.rekamcut.media.finishTake
import io.github.atiohaidar.rekamcut.media.measure
import io.github.atiohaidar.rekamcut.media.readPeaks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.abs

enum class Mode { Memuat, Siap, Merekam, Jeda }

/** Pesan di atas layar. `video` diisi kalau ada hasil simpan, `undo` kalau yang baru terjadi bisa diurungkan. */
class Notice(val text: String, val video: Uri? = null, val undo: Boolean = false, val mic: Boolean = false)

/** Panjang rentang, misalnya "1,5 dtk". */
fun seconds(t: Long) = "${t / 1_000_000},${t / 100_000 % 10} dtk"

class EditorModel(private val app: Application) : AndroidViewModel(app) {
    private val store = ProjectStore(app.filesDir)
    private val uriOf = { id: String -> Uri.fromFile(store.file(id)) }
    val mics = Mics(app, viewModelScope)
    val camera = CameraController(app) { mics.chosen?.device }
    val player = TimelinePlayer(app, uriOf)

    var mode by mutableStateOf(Mode.Memuat); private set
    private var working by mutableStateOf(false)
    /** Selama menyimpan, rekamannya sedang dibaca, jadi tidak boleh diubah atau dihapus. */
    val busy get() = working || Saving.running
    var notice by mutableStateOf<Notice?>(null)
    var project by mutableStateOf(Project()); private set
    var head by mutableLongStateOf(0L); private set
    var mark by mutableStateOf<Mark?>(null); private set
    var base by mutableLongStateOf(0L); private set
    var elapsed by mutableLongStateOf(0L); private set
    /** Panjang yang menyusul sesudah rekaman ini. Lebih dari 0 berarti sedang menyisipkan. */
    val behind get() = project.pending?.rest?.total() ?: 0L
    /** Yang sedang diisi rekaman ini, supaya jelas bagian mana yang aman. */
    var filling by mutableStateOf<String?>(null); private set
    var quiet by mutableStateOf(false); private set
    var secondsLeft by mutableStateOf<Long?>(null); private set
    /** Kemajuan simpan 0..1, null kalau tidak sedang menyimpan. */
    val saving get() = Saving.progress
    /** Kemajuan impor 0..1. */
    var importing by mutableStateOf<Float?>(null); private set
    val peaks = mutableStateMapOf<String, ByteArray>()

    val segments get() = project.segments
    val total by derivedStateOf { project.segments.total() }
    val atEnd by derivedStateOf { total - head <= 50_000 }
    val minutesLeft get() = secondsLeft?.let { it / 60 }

    private var allowed = false
    private var recording: Recording? = null
    private var finished: CompletableDeferred<VideoRecordEvent.Finalize>? = null
    private var stopping = false
    private var heardAt = 0L
    private var importJob: Job? = null
    private var restJob: Job? = null
    private var waveJob: Job? = null
    private var waking: Job? = null

    init {
        player.onEnd = { head = total }
        mics.onPlugged = { if (mode == Mode.Siap || mode == Mode.Jeda) notice = Notice("${it.name} terpasang.", mic = true) }
        mics.onUnplugged = { if (mode == Mode.Merekam) notice = Notice("${it.name} terlepas. Rekaman lanjut dengan mic lain.") }
        player.onError = {
            Log.e(TAG, "Pemutar", it)
            notice = Notice("Video ini tidak bisa diputar di ponsel ini. Filenya tetap aman.")
        }
        act(always = { if (mode == Mode.Memuat) mode = Mode.Siap }) { load() }
        viewModelScope.launch {
            Saving.outcome.collect {
                if (it == null) return@collect
                while (mode == Mode.Memuat) delay(30)
                Saving.outcome.value = null
                saved(it)
            }
        }
        viewModelScope.launch {
            ScreenTake.ended.collect {
                if (it == null) return@collect
                while (mode == Mode.Memuat) delay(30)
                halt(it.message)
                ScreenTake.ended.compareAndSet(it, null)
            }
        }
        viewModelScope.launch {
            while (true) {
                delay(33)
                if (ScreenTake.active) {
                    elapsed = ScreenTake.elapsed
                    quiet = ScreenTake.quiet
                }
                if (player.playing) head = player.time.coerceIn(0, total)
            }
        }
        viewModelScope.launch {
            while (true) {
                measureSpace()
                delay(10_000)
            }
        }
    }

    /** Satu tindakan dalam satu waktu. Kegagalan selalu tampil di layar. */
    private fun act(always: () -> Unit = {}, work: suspend () -> Unit): Job? {
        if (working || Saving.running && mode != Mode.Memuat) return null
        working = true
        return viewModelScope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                notice = Notice(explain(e))
            } finally {
                working = false
                always()
                measureSpace()
            }
        }
    }

    private class Unread(cause: Throwable) : Exception(cause)

    private fun explain(e: Throwable): String {
        Log.e(TAG, "Gagal", e)
        return when {
            e is Unread -> "Rekaman terakhir belum bisa dibuka, tapi filenya disimpan. Buka ulang aplikasi untuk mencoba lagi."
            Exporter.full(e) -> "Penyimpanan penuh. Kosongkan ruang, lalu coba lagi."
            e is NoCamera -> "Kamera tidak ditemukan."
            e is SecurityException -> "Kamera dan mic belum diizinkan."
            else -> "Ada yang gagal. Coba lagi."
        }
    }

    private suspend fun commit(next: Project) {
        // Sekali mulai tidak boleh dibatalkan, supaya layar dan penyimpanan selalu sama.
        withContext(NonCancellable) {
            withContext(Dispatchers.IO) { store.save(next) }
            project = next
        }
    }

    private suspend fun measureSpace() {
        val free = withContext(Dispatchers.IO) { runCatching { StatFs(app.filesDir.path).availableBytes }.getOrNull() }
        secondsLeft = free?.let { secondsLeft(it, timelineBytes(segments, project.clips), camera.bytesPerSecond) }
    }

    // ---- Memuat dan memulihkan ----

    private suspend fun load() {
        withContext(Dispatchers.IO) {
            store.takes.listFiles().orEmpty().filter { it.extension == "impor" }.forEach { it.delete() }
        }
        // Aplikasi dibuka lagi selagi menyimpan: berkas yang sedang ditulis dan dibaca jangan disentuh.
        val cut = !Saving.running && withContext(Dispatchers.IO) { Gallery.cleanUp(app) }
        if (cut) notice = Notice("Penyimpanan tadi terputus. Rekamanmu aman, coba simpan lagi.")
        val saved = try {
            withContext(Dispatchers.IO) { store.load() }
        } catch (_: ProjectStore.Damaged) {
            rebuild()
            notice = Notice("Catatan proyek rusak. Rekaman yang masih terbaca sudah dikumpulkan lagi.")
            null
        }
        if (saved != null) project = saved
        // Dibuka lagi di tengah presentasi: filenya masih ditulis, jadi jangan dipulihkan atau dibersihkan.
        if (ScreenTake.active && project.pending != null) {
            base = project.pending!!.base.total()
            mode = Mode.Merekam
            return fillWaves()
        }
        dropMissing()
        try {
            finishPending()
        } catch (e: Unread) {
            // Sudah dipindah ke daftar yang belum terbaca, dan dicoba lagi sekali di bawah.
            Log.e(TAG, "Pemulihan", e)
        }
        retryBroken()
        if (!Saving.running) withContext(Dispatchers.IO) { unusedClips(project, store.takeIds()).forEach(store::delete) }
        fillWaves()
        settle()
    }

    /** Menyusun garis waktu dari semua rekaman yang ada, dari yang paling lama. */
    private suspend fun rebuild() {
        val clips = mutableListOf<Clip>()
        val broken = mutableSetOf<String>()
        withContext(Dispatchers.IO) {
            for (id in store.takeIds().sortedBy { store.file(it).lastModified() }) {
                try {
                    open(id)?.let(clips::add)
                } catch (e: Exception) {
                    Log.e(TAG, "Tidak terbaca: $id", e)
                    broken += id
                }
            }
        }
        val all = clips.map { Segment(it.id, it.start, it.end) }
        commit(Project(if (all.isEmpty()) listOf(emptyList()) else listOf(emptyList(), all), clips.associateBy { it.id }, null, broken))
    }

    private suspend fun dropMissing() {
        val files = withContext(Dispatchers.IO) { store.takeIds() }
        val gone = project.history.flatten().map { it.clip }.filter { it !in files }.toSet()
        if (gone.isEmpty()) return
        fun List<Segment>.left() = filter { it.clip !in gone }
        commit(project.copy(
            history = project.history.map { it.left() },
            pending = project.pending?.let { it.copy(base = it.base.left(), rest = it.rest.left()) },
        ))
        notice = Notice("Ada file rekaman yang hilang dari ponsel. Sisanya aman.")
    }

    private suspend fun retryBroken() {
        for (id in project.broken) {
            val clip = withContext(Dispatchers.IO) { runCatching { open(id) }.getOrNull() }
            if (clip == null) {
                notice = notice ?: Notice("Ada rekaman yang belum bisa dibuka. Filenya tetap disimpan.")
                continue
            }
            commit(project.copy(
                history = project.history + listOf(segments + Segment(id, clip.start, clip.end)),
                clips = project.clips + (id to clip), broken = project.broken - id,
            ))
            notice = Notice("Rekaman yang tadi belum terbuka sudah kembali. Ada di bagian akhir.")
        }
    }

    /** Menyusun dan mengukur satu rekaman. null = tidak ada isinya. */
    private fun open(id: String, trim: Boolean = false): Clip? {
        if (!finishTake(store.file(id), store.journal(id))) return null
        return measure(app, store.file(id), id, trim)
    }

    /** Menutup rekaman, juga dipakai saat memulihkan rekaman yang terputus. */
    private suspend fun finishPending() {
        val p = project.pending ?: return
        val clip = try {
            withContext(Dispatchers.IO) {
                if (store.file(p.clip).length() == 0L) null else open(p.clip, trim = true)
            }
        } catch (e: Exception) {
            commit(project.copy(pending = null, broken = project.broken + p.clip))
            throw Unread(e)
        }
        if (clip == null) {
            commit(project.copy(pending = null))
            withContext(Dispatchers.IO) { store.delete(p.clip) }
            return
        }
        commit(project.copy(
            history = project.history + listOf(p.finish(project.clips, clip)),
            clips = project.clips + (clip.id to clip), pending = null,
        ))
        fillWaves()
    }

    private fun settle(at: Long = total) {
        head = at.coerceIn(0, total)
        mark = null
        if (segments.isEmpty()) {
            mode = Mode.Siap
            restJob?.cancel()
            wakeCamera()
        } else {
            mode = Mode.Jeda
            if (!Saving.running) player.seek(segments, head)
            // Kamera tetap siap sebentar supaya Lanjut terasa cepat, lalu dimatikan agar ponsel tidak panas.
            restJob?.cancel()
            restJob = viewModelScope.launch {
                delay(30_000)
                if (mode == Mode.Jeda) camera.unbind()
            }
        }
    }

    // ---- Kamera ----

    fun permitted() {
        allowed = true
        wakeCamera()
    }

    fun wakeCamera() {
        if (!allowed || camera.bound || mode != Mode.Siap || waking?.isActive == true) return
        waking = viewModelScope.launch {
            try {
                camera.bind()
                measureSpace()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = Notice(explain(e))
            }
        }
    }

    private fun onCamera(work: () -> Unit) {
        try {
            work()
        } catch (e: Exception) {
            notice = Notice(explain(e))
        }
        viewModelScope.launch { measureSpace() }
    }

    fun lens(lens: Lens) {
        if (mode == Mode.Merekam && !camera.sameCamera(lens)) return
        onCamera { camera.use(lens) }
    }

    fun quality(size: Size, fps: Int) = onCamera { camera.choose(size, fps) }

    /** Saat merekam, ganti kamera berarti jeda, balik, lalu lanjut. */
    fun flip() {
        if (mode != Mode.Merekam) return onCamera { camera.flip() }
        val inserting = behind > 0
        viewModelScope.launch {
            halt()
            if (mode != Mode.Jeda) return@launch
            onCamera { camera.flip() }
            if (inserting) recordInto() else record()
        }
    }

    // ---- Merekam ----

    /** Rentang yang akan diisi: bagian yang ditandai, atau titik posisi sekarang (menyisip, tidak ada yang dibuang). */
    private fun target() = mark ?: Mark(head, head)

    /** Merekam dari posisi sekarang dan mengganti semua yang sesudahnya. */
    fun record() = record(Mark(head, total))

    /** Merekam untuk mengganti bagian yang ditandai, atau menyisip di posisi sekarang. */
    fun recordInto() = record(target())

    private fun record(into: Mark) {
        if (mode != Mode.Siap && mode != Mode.Jeda || !allowed) return
        act { start(into) }
    }

    /** Mencatat rekaman yang akan masuk ke `into`, supaya bisa dipulihkan kalau aplikasi mati. */
    private suspend fun open(into: Mark): String {
        val kept = segments.keepBefore(into.a)
        val id = "r-" + UUID.randomUUID()
        commit(project.copy(pending = Pending(id, kept, segments.keepAfter(into.b))))
        base = kept.total()
        filling = when {
            into.b - into.a <= 50_000 -> if (into.a >= total - 50_000) null else "Menyisipkan · bagian lain aman"
            into.b >= total -> "Merekam ulang dari ${clock(into.a)}"
            else -> "Mengganti ${clock(into.a)}–${clock(into.b)}"
        }
        return id
    }

    /** Layar sedang direkam, atau tinggal menunggu tombol Mulai di layar presentasi. */
    val screen get() = ScreenTake.active

    /** Menyiapkan rekam layar di posisi sekarang. `onReady` dipanggil saat pemakai boleh pindah aplikasi. */
    fun recordScreen(consent: Intent, wide: Boolean, onReady: () -> Unit) {
        if (mode != Mode.Siap && mode != Mode.Jeda || !allowed) return
        act {
            notice = null
            restJob?.cancel()
            player.rest()
            mics.quiet()
            val heard = mics.open()
            waking?.join()
            camera.unbind()
            val id = open(target())
            elapsed = 0
            quiet = false
            try {
                ScreenTake.prepare(app, ScreenTake.Request(consent, store.file(id), wide, mics.chosen?.device))
            } catch (e: RuntimeException) {
                commit(project.copy(pending = null))
                settle(head)
                throw e
            }
            mode = Mode.Merekam
            if (!heard) mics.chosen?.let { notice = Notice("${it.name} tidak tersambung. Merekam dengan mic lain.") }
            onReady()
        }
    }

    @SuppressLint("MissingPermission") // Diperiksa lewat `allowed`.
    private suspend fun start(into: Mark) {
        notice = null
        restJob?.cancel()
        player.rest()
        mics.quiet()
        val heard = mics.open()
        waking?.join()
        if (!camera.bound) camera.bind()
        val id = open(into)
        elapsed = 0
        quiet = false
        stopping = false
        heardAt = System.nanoTime()
        val done = CompletableDeferred<VideoRecordEvent.Finalize>()
        finished = done
        try {
            recording = camera.record(store.file(id)) { onEvent(it, done) }
        } catch (e: Exception) {
            finished = null
            commit(project.copy(pending = null))
            settle(head)
            throw e
        }
        mode = Mode.Merekam
        val mic = mics.chosen
        if (!heard && mic != null) notice = Notice("${mic.name} tidak tersambung. Merekam dengan mic lain.")
        else if (mic != null) viewModelScope.launch {
            delay(1_500)
            val used = if (finished === done && !stopping) runCatching { camera.hearing?.routedDevice }.getOrNull() else null
            if (used != null && used.type != mic.device.type) notice = Notice("Ponsel tidak memakai ${mic.name}. Suaranya dari mic lain.")
        }
        viewModelScope.launch {
            delay(NO_IMAGE_MS)
            if (finished === done && !stopping && elapsed == 0L) halt("Kamera tidak mengirim gambar. Coba lagi.")
        }
    }

    private fun onEvent(e: VideoRecordEvent, done: CompletableDeferred<VideoRecordEvent.Finalize>) {
        if (done !== finished) return
        val stats = e.recordingStats
        elapsed = stats.recordedDurationNanos / 1000
        val now = System.nanoTime()
        val a = stats.audioStats
        if (a.audioState == AudioStats.AUDIO_STATE_ACTIVE && a.audioAmplitude > 0.003) heardAt = now
        quiet = now - heardAt > 4_000_000_000
        if (e is VideoRecordEvent.Finalize) {
            done.complete(e)
            if (!stopping) {
                val why = when (e.error) {
                    VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE -> "Penyimpanan penuh. Rekaman sampai sini aman."
                    VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE -> "Kamera berhenti. Rekaman sampai sini aman."
                    else -> "Rekaman berhenti sendiri. Yang sampai sini aman."
                }
                Log.w(TAG, "Rekaman berhenti: ${e.error}", e.cause)
                viewModelScope.launch { halt(why) }
            }
        }
    }

    fun pause() {
        viewModelScope.launch { halt() }
    }

    private suspend fun halt(message: String = "") {
        // Kegagalan bisa datang saat tindakan lain belum selesai. Jangan sampai terlewat.
        while (busy) delay(30)
        if (mode != Mode.Merekam) {
            if (message.isNotEmpty()) notice = Notice(message)
            return
        }
        // Sesudah menyisipkan, posisinya di ujung sisipan, bukan di ujung video.
        val after = behind
        val dropped = project.pending?.let { segments.total() - it.base.total() - it.rest.total() } ?: 0L
        val steps = project.history.size
        act(always = { settle(total - after) }) {
            stopping = true
            if (ScreenTake.active) withTimeoutOrNull(20_000) { ScreenTake.finish() }
            recording?.stop()
            try {
                withTimeout(20_000) { finished?.await() }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                val id = project.pending?.clip
                commit(project.copy(pending = null, broken = project.broken + setOfNotNull(id)))
                throw Unread(e)
            } finally {
                recording = null
                finished = null
                mics.rest()
            }
            finishPending()
        }?.join()
        if (message.isNotEmpty() && notice == null) notice = Notice(message)
        // Kurang dari sedetik biasanya cuma ujung yang dirapikan.
        if (notice == null && dropped > SECOND && project.history.size > steps) notice = Notice("${seconds(dropped)} yang lama diganti.", undo = true)
    }

    /** Aplikasi ditinggal: telepon masuk, tombol beranda, layar mati. */
    fun left() {
        player.pause()
        mics.quiet()
        if (mode == Mode.Merekam && !screen) viewModelScope.launch { halt("Rekaman dijeda karena aplikasi ditinggal.") }
    }

    // ---- Menyunting ----

    fun seek(t: Long, dragging: Boolean = false) {
        // Pesan "Tersimpan" dan "Urungkan" sudah lewat begitu menyunting lagi.
        if (notice?.undo == true) notice = null
        head = t.coerceIn(0, total)
        player.scrub(dragging)
        player.seek(segments, head)
    }

    fun toggle() {
        if (player.playing) return player.pause()
        player.play(segments, mark?.a ?: if (atEnd) 0 else head)
    }

    fun startMark() {
        val a = minOf(head, maxOf(0, total - 3 * SECOND))
        mark = Mark(a, minOf(total, a + 3 * SECOND))
        seek(a)
    }

    fun setMark(m: Mark, dragging: Boolean) {
        val old = mark ?: return
        mark = m
        // Gambar mengikuti batas yang digeser. Kalau cuma dilepas, tetap di tempatnya.
        seek(if (m == old) head else if (m.a == old.a) maxOf(m.a, m.b - 50_000) else m.a, dragging)
    }

    fun cancelMark() {
        mark = null
    }

    fun cut() {
        val m = mark ?: return
        act {
            player.pause()
            commit(project.copy(history = project.history + listOf(segments.remove(m.a, m.b))))
            settle(m.a)
            notice = Notice("Dibuang ${seconds(m.b - m.a)}.", undo = true)
        }
    }

    val canUndo get() = project.history.size > 1

    fun undo() {
        if (!canUndo) return
        act {
            player.pause()
            notice = null
            commit(project.copy(history = project.history.dropLast(1)))
            settle(head)
        }
    }

    fun reset() = act {
        player.rest()
        waveJob?.cancel()
        withContext(Dispatchers.IO) { store.clear() }
        project = Project()
        peaks.clear()
        notice = null
        settle()
    }

    // ---- Impor ----

    /** Video dari galeri mengganti bagian yang ditandai, atau menyisip di posisi sekarang. */
    fun import(uri: Uri) {
        importJob = act(always = { importing = null }) {
            importing = 0f
            player.pause()
            val id = "i-" + UUID.randomUUID()
            val temp = File(store.takes, "$id.impor")
            val clip = try {
                withContext(Dispatchers.IO) {
                    copyIn(uri, temp)
                    if (!temp.renameTo(store.file(id))) throw IOException("Gagal memindah berkas")
                    val c = runCatching { measure(app, store.file(id), id, trimSilence = false, created = System.currentTimeMillis()) }
                        .onFailure { Log.e(TAG, "Impor", it) }.getOrNull()
                    ensureActive()
                    c
                }
            } catch (e: Throwable) {
                temp.delete()
                store.delete(id)
                if (e is NoSpace) {
                    notice = Notice("Ruang tidak cukup untuk video ini.")
                    return@act
                }
                throw e
            }
            if (clip == null) {
                store.delete(id)
                notice = Notice("Video ini tidak bisa dibuka.")
                return@act
            }
            val into = target()
            commit(project.copy(
                history = project.history + listOf(segments.replace(into.a, into.b, Segment(id, clip.start, clip.end))),
                clips = project.clips + (id to clip),
            ))
            fillWaves()
            settle(into.a + clip.end - clip.start)
            notice = if (into.b > into.a) Notice("${seconds(into.b - into.a)} yang lama diganti.", undo = true) else null
        }
    }

    fun cancelImport() = importJob?.cancel()

    private class NoSpace : IOException()

    private suspend fun copyIn(uri: Uri, target: File) = withContext(Dispatchers.IO) {
        val size = runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else 0L }
        }.getOrNull() ?: 0L
        if (size + 100_000_000 > StatFs(app.filesDir.path).availableBytes) throw NoSpace()
        val input = app.contentResolver.openInputStream(uri) ?: throw IOException("Video tidak bisa dibaca")
        input.use {
            target.outputStream().use { out ->
                val buffer = ByteArray(1 shl 18)
                var copied = 0L
                while (true) {
                    ensureActive()
                    val n = it.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    copied += n
                    if (size > 0) importing = copied.toFloat() / size
                }
                out.fd.sync()
            }
        }
    }

    // ---- Simpan ----

    /** Penyimpanannya jalan di [SaveService], jadi tidak ikut mati bersama layar ini. */
    fun save(name: String) {
        act {
            notice = null
            player.rest()
            val free = withContext(Dispatchers.IO) { StatFs(app.filesDir.path).availableBytes }
            if (timelineBytes(segments, project.clips) * 11 / 10 + 50_000_000 > free) {
                notice = Notice("Ruang tidak cukup untuk menyimpan. Kosongkan ruang, lalu coba lagi.")
                player.seek(segments, head)
                return@act
            }
            Saving.begin(app, segments, name, uriOf)
        }
    }

    fun cancelSave() = Saving.cancel()

    private fun saved(result: Saving.Outcome) {
        if (result.video != null) head = total
        result.text?.let { notice = Notice(it, result.video) }
        if (mode == Mode.Jeda) player.seek(segments, head)
    }

    // ---- Gelombang suara ----

    /** Menyusul di belakang, satu per satu, dan disimpan supaya tidak dihitung ulang. */
    private fun fillWaves() {
        if (waveJob?.isActive == true) return
        waveJob = viewModelScope.launch(Dispatchers.IO) {
            val failed = mutableSetOf<String>()
            while (true) {
                val clip = withContext(Dispatchers.Main) { project.clips.values.find { it.id !in peaks && it.id !in failed } } ?: break
                try {
                    val file = store.peaks(clip.id)
                    val found = if (file.exists()) file.readBytes() else readPeaks(app, store.file(clip.id), clip.end) { isActive }
                    if (found == null) break
                    if (!file.exists() && store.file(clip.id).exists()) file.writeBytes(found)
                    withContext(Dispatchers.Main) { peaks[clip.id] = found }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Gelombang ${clip.id}", e)
                    failed += clip.id
                }
            }
        }
    }

    override fun onCleared() {
        recording?.stop()
        camera.unbind()
        mics.close()
        player.release()
    }

    private companion object {
        const val TAG = "RekamCut"
        /** Kamera yang wajar mengirim gambar pertama jauh sebelum ini. */
        const val NO_IMAGE_MS = 8_000L
    }
}
