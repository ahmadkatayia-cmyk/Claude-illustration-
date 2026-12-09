package com.creatiq.penprobe

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32

/** Disposable cache of raw premultiplied ARGB_8888 pixels, never a project file. */
internal class ColdCompositeFile(private val file: File) {
    private companion object {
        const val MAGIC = 0x43524331
        const val REVISION = 47
        const val KEY_SIZE = 32
        const val CRC_OFFSET = 20L
        const val HEADER_SIZE = CRC_OFFSET + 4 + KEY_SIZE
    }

    private fun size(width: Int, height: Int, stride: Int): Long? {
        if (width !in 1..2560 || height !in 1..2560 || stride !in width * 4..width * 4 + 256) return null
        return (stride.toLong() * height).takeIf { it <= LOWER_CHECKPOINT_BYTES }
    }

    fun <T> read(key: ByteArray, consume: (Int, Int, Int, ByteBuffer) -> T?): T? {
        if (key.size != KEY_SIZE || !file.isFile) return null
        return try {
            RandomAccessFile(file, "r").use { input ->
                if (input.length() < HEADER_SIZE || input.readInt() != MAGIC || input.readInt() != REVISION) return null
                val width = input.readInt()
                val height = input.readInt()
                val stride = input.readInt()
                val bytes = size(width, height, stride) ?: return null
                if (input.length() != HEADER_SIZE + bytes) return null
                val checksum = input.readInt()
                val storedKey = ByteArray(KEY_SIZE).also { input.readFully(it) }
                if (!storedKey.contentEquals(key)) return null
                val pixels = input.channel.map(FileChannel.MapMode.READ_ONLY, HEADER_SIZE, bytes)
                if (CRC32().apply { update(pixels.duplicate()) }.value.toInt() != checksum) return null
                consume(width, height, stride, pixels)
            }
        } catch (_: IOException) { null }
    }

    fun write(key: ByteArray, width: Int, height: Int, stride: Int, copy: (ByteBuffer) -> Unit) {
        val bytes = size(width, height, stride) ?: return
        if (key.size != KEY_SIZE) return
        val temp = File.createTempFile("creatiq-cold-", ".tmp", file.parentFile)
        try {
            RandomAccessFile(temp, "rw").use { output ->
                output.setLength(HEADER_SIZE + bytes)
                output.writeInt(MAGIC); output.writeInt(REVISION)
                output.writeInt(width); output.writeInt(height); output.writeInt(stride)
                output.writeInt(0); output.write(key)
                val pixels = output.channel.map(FileChannel.MapMode.READ_WRITE, HEADER_SIZE, bytes)
                copy(pixels)
                check(pixels.position().toLong() == bytes)
                (pixels as java.nio.Buffer).flip()
                val checksum = CRC32().apply { update(pixels.duplicate()) }.value.toInt()
                pixels.force()
                output.seek(CRC_OFFSET)
                output.writeInt(checksum)
                output.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
    }
}
