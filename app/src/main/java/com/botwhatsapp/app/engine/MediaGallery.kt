package com.botwhatsapp.app.engine

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/**
 * Puts a file where the phone's gallery will find it.
 *
 * From Android 10 an app cannot simply drop a file into a public folder, so it
 * goes through MediaStore — which is also what makes it appear in the gallery
 * straight away rather than after the next media scan.
 */
object MediaGallery {

    const val ALBUM = "BotWhatsApp"

    /** Returns where it ended up, or null if it could not be saved. */
    fun save(
        context: Context,
        file: File,
        name: String,
        mimeType: String,
        kind: String,
        album: String = ALBUM,
    ): String? = runCatching {
        val isImage = kind == "image"
        val folder = if (isImage) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_MOVIES
        val collection = if (isImage) {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        val resolver = context.contentResolver

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(
                    MediaStore.MediaColumns.MIME_TYPE,
                    mimeType.ifBlank { if (isImage) "image/jpeg" else "video/mp4" },
                )
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/$album")
                // Marked pending until the bytes are there, so the gallery
                // never shows a half-written file.
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values) ?: return@runCatching null
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                ?: return@runCatching null
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null,
            )
            "$folder/$album/$name"
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(folder), album)
            dir.mkdirs()
            val out = File(dir, name)
            file.copyTo(out, overwrite = true)
            out.absolutePath
        }
    }.getOrNull()

    /** A sensible file extension for what WhatsApp said the media is. */
    fun extensionFor(mimeType: String, kind: String): String = when {
        mimeType.contains("png") -> "png"
        mimeType.contains("webp") -> "webp"
        mimeType.contains("gif") -> "gif"
        mimeType.contains("jpeg") || mimeType.contains("jpg") -> "jpg"
        mimeType.contains("ogg") -> "ogg"
        mimeType.contains("mpeg") || mimeType.contains("mp3") -> "mp3"
        mimeType.contains("m4a") || mimeType.contains("mp4a") -> "m4a"
        kind == "image" -> "jpg"
        kind == "audio" -> "ogg"
        else -> "mp4"
    }
}
