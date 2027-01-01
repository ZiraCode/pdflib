package io.github.ziracode.pdflib

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

/**
 * Random-access, read-only byte source a PDF is read from.
 *
 * Implementations must be safe to call from one thread at a time. Android
 * adapters (file descriptors, content resolvers) live in `pdf-android`.
 */
public interface RandomAccessSource : Closeable {
    /** Total length in bytes. */
    public val length: Long

    /**
     * Reads up to [length] bytes starting at [position] into [buffer] at [offset].
     *
     * @return the number of bytes read, or -1 if [position] is at or past the end.
     */
    public fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int
}

/** A [RandomAccessSource] over an in-memory byte array. */
public class ByteArraySource(private val data: ByteArray) : RandomAccessSource {
    override val length: Long get() = data.size.toLong()

    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position < 0 || position >= data.size || length <= 0) return -1
        val n = minOf(length.toLong(), data.size - position).toInt()
        System.arraycopy(data, position.toInt(), buffer, offset, n)
        return n
    }

    override fun close() {}
}

/** A [RandomAccessSource] over a file on disk. Closing it closes the file. */
public class FileSource(file: File) : RandomAccessSource {
    private val raf = RandomAccessFile(file, "r")
    override val length: Long = raf.length()

    @Synchronized
    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position < 0 || position >= this.length || length <= 0) return -1
        raf.seek(position)
        return raf.read(buffer, offset, length)
    }

    override fun close() {
        raf.close()
    }
}
