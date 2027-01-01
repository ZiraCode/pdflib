package io.github.ziracode.pdflib.android

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import io.github.ziracode.pdflib.RandomAccessSource
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * A [RandomAccessSource] over a seekable [ParcelFileDescriptor], such as the
 * one [ContentResolver.openFileDescriptor] returns for documents picked with
 * the Storage Access Framework. Reads use positional I/O, so the descriptor's
 * own offset is never moved. Closing the source closes the descriptor.
 *
 * Pipes and sockets are not seekable: copy those to a file first.
 */
public class ParcelFileDescriptorSource(private val descriptor: ParcelFileDescriptor) : RandomAccessSource {
    private val stream = FileInputStream(descriptor.fileDescriptor)
    private val channel: FileChannel = stream.channel

    override val length: Long = descriptor.statSize.also {
        if (it < 0) throw IOException("not a seekable file descriptor")
    }

    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position < 0 || position >= this.length || length <= 0) return -1
        return channel.read(ByteBuffer.wrap(buffer, offset, length), position)
    }

    override fun close() {
        try {
            stream.close()
        } finally {
            descriptor.close()
        }
    }

    /** Factory for content URIs. */
    public companion object {
        /**
         * Opens [uri] read-only through [resolver]. Throws [FileNotFoundException]
         * if it cannot be opened and [IOException] if it is not seekable.
         */
        @JvmStatic
        public fun open(resolver: ContentResolver, uri: Uri): ParcelFileDescriptorSource {
            val pfd = resolver.openFileDescriptor(uri, "r") ?: throw FileNotFoundException(uri.toString())
            try {
                return ParcelFileDescriptorSource(pfd)
            } catch (e: Throwable) {
                pfd.close()
                throw e
            }
        }
    }
}
