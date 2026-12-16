package com.jayveerraj.fileshare

import android.content.Context
import android.os.ParcelFileDescriptor
import com.jayveerraj.fileshare.net.HttpServer
import com.jayveerraj.fileshare.net.LocalSend
import com.jayveerraj.fileshare.net.LocalSendServer
import com.jayveerraj.fileshare.net.SharedFile
import com.jayveerraj.fileshare.net.WebShare
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.SecureRandom

/** The "Browser link" server and the open files it serves. */
class BrowserLink(
    private val context: Context,
    receiver: LocalSendServer,
    alias: () -> String,
    private val files: () -> List<OutgoingFile>,
    onServed: (Long) -> Unit,
) {
    val token: String = randomToken()
    private val handles = HashMap<String, ParcelFileDescriptor>()
    private val share = WebShare(token, alias, { files().map(::shared) }, receiver, onServed)
    private val server = HttpServer(null, share::handle)
    var port = 0
        private set

    fun start() {
        port = server.start((LocalSend.PORT + 1..LocalSend.PORT + 20).toList() + 0)
    }

    fun stop() {
        server.stop()
        synchronized(handles) {
            handles.values.forEach { runCatching { it.close() } }
            handles.clear()
        }
    }

    fun url(ip: String) = "http://$ip:$port/?k=$token"

    /**
     * Opens the files now, while the read permission from "Share" or the picker is certain to
     * be valid; each download then reads from its own duplicate of the handle.
     */
    fun syncFiles(current: List<OutgoingFile>) {
        synchronized(handles) {
            val ids = current.map { it.id }.toSet()
            handles.keys.filter { it !in ids }.forEach { handles.remove(it)?.let { pfd -> runCatching { pfd.close() } } }
            for (file in current) {
                if (file.id in handles) continue
                val pfd = runCatching { context.contentResolver.openFileDescriptor(file.uri, "r") }.getOrNull() ?: continue
                // Pipes can't be read from an offset, so those are opened again for each download.
                if (pfd.statSize >= 0) handles[file.id] = pfd else runCatching { pfd.close() }
            }
        }
    }

    private fun shared(file: OutgoingFile) = object : SharedFile {
        override val id = file.id
        override val name = file.name
        override val size = file.size
        override val mimeType = file.mimeType
        override fun open(offset: Long): InputStream {
            val base = synchronized(handles) { handles[file.id]?.dup() }
            if (base != null) return PositionalInputStream(base, offset)
            val input = context.contentResolver.openInputStream(file.uri) ?: throw IOException("Can't open ${file.name}")
            var left = offset
            while (left > 0) {
                val skipped = input.skip(left)
                if (skipped <= 0) {
                    input.close()
                    throw IOException("Can't skip to $offset")
                }
                left -= skipped
            }
            return input
        }
    }

    companion object {
        private fun randomToken(): String {
            val alphabet = "abcdefghijkmnpqrstuvwxyz23456789"
            val random = SecureRandom()
            return (1..12).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        }
    }
}

/** Reads with pread, so parallel downloads of the same file don't move each other's position. */
private class PositionalInputStream(private val pfd: ParcelFileDescriptor, private var position: Long) : InputStream() {
    private val stream = FileInputStream(pfd.fileDescriptor)
    private val channel: FileChannel = stream.channel

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        val n = channel.read(ByteBuffer.wrap(b, off, len), position)
        if (n > 0) position += n
        return n
    }

    override fun close() {
        runCatching { stream.close() }
        runCatching { pfd.close() }
    }
}
