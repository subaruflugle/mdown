package com.subaruflugle.mdown

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

data class SavedFile(val name: String, val uri: Uri?)

/** Writes a finished download into the phone's Downloads folder, under Download/MDOWN. */
object Storage {

    fun saveToDownloads(context: Context, source: File, displayName: String): SavedFile {
        val mime = mimeFor(displayName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MDOWN")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val uri = resolver.insert(collection, values)
                ?: throw IllegalStateException("Could not create the file in Downloads")
            resolver.openOutputStream(uri)?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IllegalStateException("Could not write to Downloads")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return SavedFile(displayName, uri)
        }

        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "MDOWN"
        )
        if (!dir.exists()) dir.mkdirs()
        var target = File(dir, displayName)
        var index = 1
        while (target.exists()) {
            target = File(dir, indexed(displayName, index))
            index++
        }
        source.copyTo(target, overwrite = false)
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
        return SavedFile(target.name, Uri.fromFile(target))
    }

    /** Already inside Download/MDOWN: just make it visible to the gallery and the files app. */
    fun registerExisting(context: Context, file: File): SavedFile {
        MediaScannerConnection.scanFile(
            context, arrayOf(file.absolutePath), arrayOf(mimeFor(file.name)), null
        )
        return SavedFile(file.name, Uri.fromFile(file))
    }

    /** Copies a user-selected document into Downloads without requesting broad storage access. */
    fun saveUriToDownloads(
        context: Context,
        sourceUri: Uri,
        displayName: String,
        sourceMime: String?
    ): SavedFile {
        val safeName = sanitize(displayName)
        val mime = sourceMime?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: mimeFor(safeName)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "MDOWN"
            )
            if (!dir.exists() && !dir.mkdirs()) {
                throw IllegalStateException("Could not create the Downloads folder")
            }
            var target = File(dir, safeName)
            var index = 1
            while (target.exists()) {
                target = File(dir, indexed(safeName, index++))
            }
            val input = context.contentResolver.openInputStream(sourceUri)
                ?: throw IllegalStateException("Could not read the selected status")
            input.use { source -> target.outputStream().use { output -> source.copyTo(output) } }
            MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
            return SavedFile(target.name, Uri.fromFile(target))
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MDOWN")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val destination = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Could not create the file in Downloads")
        try {
            val input = resolver.openInputStream(sourceUri)
                ?: throw IllegalStateException("Could not read the selected status")
            val output = resolver.openOutputStream(destination)
                ?: throw IllegalStateException("Could not write to Downloads")
            input.use { source -> output.use { target -> source.copyTo(target) } }
            val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(destination, ready, null, null)
            return SavedFile(safeName, destination)
        } catch (t: Throwable) {
            resolver.delete(destination, null, null)
            throw t
        }
    }

    fun sanitize(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), " ").trim()
        return if (cleaned.isEmpty()) "mdown-file" else cleaned.take(120)
    }

    fun mimeFor(name: String): String {
        return when (name.substringAfterLast('.', "").lowercase()) {
            "mp4" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "3gp" -> "video/3gpp"
            "m4a" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "opus", "ogg" -> "audio/ogg"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> "application/octet-stream"
        }
    }

    private fun indexed(name: String, index: Int): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) {
            name.substring(0, dot) + " (" + index + ")" + name.substring(dot)
        } else {
            name + " (" + index + ")"
        }
    }
}
