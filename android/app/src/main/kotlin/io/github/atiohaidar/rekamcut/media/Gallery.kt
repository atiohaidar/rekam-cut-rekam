package io.github.atiohaidar.rekamcut.media

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume

/** Satu video yang sedang ditulis ke galeri. Belum terlihat di galeri sampai [publish]. */
interface GalleryItem {
    val uri: Uri
    val fd: ParcelFileDescriptor
    suspend fun publish(): Uri
    fun discard()
}

object Gallery {
    private const val FOLDER = "RekamCut"
    private const val PENDING = "belum_selesai"
    private fun prefs(c: Context) = c.getSharedPreferences("galeri", Context.MODE_PRIVATE)

    fun cleanName(raw: String) =
        raw.trim().replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]"), "-").trimStart('.').take(80).trim().ifEmpty { "Rekaman" }

    @Throws(IOException::class)
    fun create(context: Context, name: String): GalleryItem =
        if (Build.VERSION.SDK_INT >= 29) create29(context, cleanName(name)) else create26(context, cleanName(name))

    /** Membuang sisa simpanan yang terputus karena aplikasi mati. true kalau memang ada yang dibuang. */
    fun cleanUp(context: Context): Boolean {
        val left = prefs(context).getString(PENDING, null) ?: return false
        val gone = runCatching {
            if (left.startsWith("/")) {
                File(left).delete()
            } else if (Build.VERSION.SDK_INT >= 29) {
                // Kalau ternyata sudah terbit, biarkan.
                context.contentResolver.delete(left.toUri(), "${MediaStore.MediaColumns.IS_PENDING}=1", null) > 0
            } else {
                false
            }
        }.getOrDefault(false)
        prefs(context).edit(commit = true) { remove(PENDING) }
        return gone
    }

    @RequiresApi(29)
    private fun create29(context: Context, name: String): GalleryItem {
        val resolver = context.contentResolver
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$name.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$FOLDER")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }) ?: throw IOException("Galeri menolak berkas baru")
        prefs(context).edit(commit = true) { putString(PENDING, uri.toString()) }
        fun drop() {
            runCatching { resolver.delete(uri, null, null) }
            prefs(context).edit(commit = true) { remove(PENDING) }
        }
        val fd = try {
            resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Galeri tidak bisa ditulis")
        } catch (e: Exception) {
            drop()
            throw e
        }
        return object : GalleryItem {
            override val uri = uri
            override val fd = fd
            override suspend fun publish(): Uri {
                fd.close()
                val n = resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
                if (n != 1) throw IOException("Galeri gagal menerbitkan video")
                prefs(context).edit(commit = true) { remove(PENDING) }
                return uri
            }

            override fun discard() {
                runCatching { fd.close() }
                drop()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun create26(context: Context, name: String): GalleryItem {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), FOLDER)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Folder galeri tidak bisa dibuat")
        // Berkas berawalan titik tidak dilirik galeri.
        val temp = File(dir, ".$name-${System.currentTimeMillis()}.tmp")
        prefs(context).edit(commit = true) { putString(PENDING, temp.path) }
        fun drop() {
            temp.delete()
            prefs(context).edit(commit = true) { remove(PENDING) }
        }
        val fd = try {
            ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE)
        } catch (e: IOException) {
            drop()
            throw e
        }
        return object : GalleryItem {
            override val uri: Uri = Uri.fromFile(temp)
            override val fd = fd
            override suspend fun publish(): Uri {
                fd.close()
                val target = generateSequence(0) { it + 1 }
                    .map { File(dir, if (it == 0) "$name.mp4" else "$name ($it).mp4") }.first { !it.exists() }
                if (!temp.renameTo(target)) throw IOException("Berkas gagal dipindah")
                prefs(context).edit(commit = true) { remove(PENDING) }
                return suspendCancellableCoroutine { c ->
                    MediaScannerConnection.scanFile(context, arrayOf(target.path), arrayOf("video/mp4")) { _, found ->
                        if (c.isActive) c.resume(found ?: idOf(context, target) ?: Uri.fromFile(target))
                    }
                }
            }

            override fun discard() {
                runCatching { fd.close() }
                drop()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun idOf(context: Context, file: File): Uri? {
        val base = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        return context.contentResolver.query(
            base, arrayOf(MediaStore.Video.Media._ID), "${MediaStore.Video.Media.DATA}=?", arrayOf(file.path), null,
        )?.use { if (it.moveToFirst()) ContentUris.withAppendedId(base, it.getLong(0)) else null }
    }
}
