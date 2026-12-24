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
            try {
                resolver.openOutputStream(uri)?.use { output ->
                    source.inputStream().use { input -> input.copyTo(output) }
                } ?: throw IllegalStateException("Could not write to Downloads")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                return SavedFile(displayName, uri)
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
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
        try {
            source.copyTo(target, overwrite = false)
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
        return SavedFile(target.name, Uri.fromFile(target))
    }

    /** Copies a user-selected local document into the app's Downloads folder. */
    fun saveUriToDownloads(context: Context, source: Uri, displayName: String): SavedFile {
        val cleanName = sanitize(displayName)
        val dot = cleanName.lastIndexOf('.')
        val uniqueName = if (dot > 0) {
            cleanName.substring(0, dot) + "-" + System.currentTimeMillis() + cleanName.substring(dot)
        } else {
            cleanName + "-" + System.currentTimeMillis()
        }
        val mime = mimeFor(uniqueName)
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, uniqueName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MDOWN")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Could not create the file in Downloads")
            try {
                resolver.openInputStream(source)?.use { input ->
                    resolver.openOutputStream(target)?.use { output -> input.copyTo(output) }
                        ?: throw IllegalStateException("Could not write to Downloads")
                } ?: throw IllegalStateException("Could not read the selected file")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(target, values, null, null)
            } catch (t: Throwable) {
                runCatching { resolver.delete(target, null, null) }
                throw t
            }
            return SavedFile(uniqueName, target)
        }

        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "MDOWN"
        )
        if (!dir.exists()) dir.mkdirs()
        val target = File(dir, uniqueName)
        try {
            resolver.openInputStream(source)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IllegalStateException("Could not read the selected file")
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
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
