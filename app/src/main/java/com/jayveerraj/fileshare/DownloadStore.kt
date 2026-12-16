package com.jayveerraj.fileshare

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import com.jayveerraj.fileshare.net.FileInfo
import com.jayveerraj.fileshare.net.ReceivedFile
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/** Saves received files to Download/FileShare, where every file manager can see them. */
class DownloadStore(private val context: Context) {

    fun freeSpace(): Long = runCatching {
        StatFs(Environment.getExternalStorageDirectory().path).availableBytes
    }.getOrDefault(Long.MAX_VALUE)

    fun open(file: FileInfo): ReceivedFile {
        val path = FileNames.sanitize(file.fileName)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) openMediaStore(path, mimeType(path.name, file.fileType))
        else openLegacy(path)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun openMediaStore(path: SafePath, mime: String): ReceivedFile {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, path.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/${path.relativeDirectory}")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Can't create ${path.name}")
        val output = try {
            resolver.openOutputStream(uri, "w") ?: throw IOException("Can't write ${path.name}")
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return object : ReceivedFile {
            override val output: OutputStream = output

            override fun commit() {
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }

            override fun abort() {
                runCatching { resolver.delete(uri, null, null) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun openLegacy(path: SafePath): ReceivedFile {
        val root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER)
        val directory = path.folders.fold(root) { dir, name -> File(dir, name) }
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Can't create $directory")
        var target = File(directory, path.name)
        var n = 1
        while (target.exists() || File(directory, target.name + PARTIAL).exists()) {
            target = File(directory, FileNames.numbered(path.name, n++))
        }
        val partial = File(directory, target.name + PARTIAL)
        val output = FileOutputStream(partial)
        return object : ReceivedFile {
            override val output: OutputStream = output

            override fun commit() {
                if (!partial.renameTo(target)) throw IOException("Can't save ${target.name}")
                MediaScannerConnection.scanFile(context, arrayOf(target.path), null, null)
            }

            override fun abort() {
                partial.delete()
            }
        }
    }

    /** The type from the extension wins, so the system never renames the file to match another type. */
    private fun mimeType(name: String, sent: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: sent.takeIf { extension.isEmpty() && it.matches(Regex("^[\\w.+-]+/[\\w.+-]+$")) }
            ?: "application/octet-stream"
    }

    companion object {
        const val FOLDER = "FileShare"
        private const val PARTIAL = ".part"
    }
}
