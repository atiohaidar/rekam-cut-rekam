@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package io.github.atiohaidar.rekamcut.media

import androidx.media3.muxer.SeekableMuxerOutput
import java.io.FileOutputStream
import java.nio.ByteBuffer

/** Tujuan tulis yang tidak menutup berkasnya, supaya bisa disinkronkan dan diperiksa sesudahnya. */
internal class KeepOpen(private val file: FileOutputStream) : SeekableMuxerOutput {
    private val channel = file.channel
    override fun getPosition() = channel.position()
    override fun setPosition(position: Long) { channel.position(position) }
    override fun getSize() = channel.size()
    override fun truncate(size: Long) { channel.truncate(size) }
    override fun write(src: ByteBuffer): Int {
        val n = src.remaining()
        while (src.hasRemaining()) channel.write(src)
        return n
    }
    override fun isOpen() = channel.isOpen
    override fun close() = Unit
}
