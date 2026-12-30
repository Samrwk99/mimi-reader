package com.emogoth.android.phone.mimi.util

import android.content.Context
import android.util.Log
import com.bumptech.glide.Glide
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.util.concurrent.TimeUnit

/** For files the site has lost, while their thumbnail is still there. */
object ThumbnailInstead {
    private const val LOG_TAG = "ThumbnailInstead"
    private const val TIMEOUT_SECONDS = 40L
    // Sites use one picture for every spoiler, and for kinds of files that have no picture of their own.
    private val STOCK_NAME = Regex("spoiler|generic|^(?:no-?(?:file|image|thumb)|deleted|file|audio|video|music|default|placeholder)\\b", RegexOption.IGNORE_CASE)
    private val STOCK_FOLDER = Regex("^\\.?(?:static|assets|icons?|stylesheets)$", RegexOption.IGNORE_CASE)

    /** False when there is no thumbnail, or when it isn't a picture of the file itself. */
    @JvmStatic
    fun isUseful(thumbUrl: String?, fileUrl: String): Boolean {
        if (thumbUrl.isNullOrBlank() || thumbUrl == fileUrl) return false
        val path = thumbUrl.toHttpUrlOrNull()?.pathSegments ?: return false
        // Only the first folder, because a board can have any name further on.
        return !STOCK_NAME.containsMatchIn(path.last()) && !(path.size > 1 && STOCK_FOLDER.matches(path.first()))
    }

    /** "cat.webm" becomes "cat (thumbnail).jpg", with the ending of what the thumbnail really is. */
    @JvmStatic
    fun nameFor(fileName: String, thumbnail: File): String {
        val dot = fileName.lastIndexOf('.')
        return (if (dot > 0) fileName.substring(0, dot) else fileName) + " (thumbnail)." + thumbnail.extension
    }

    /**
     * Puts the thumbnail in [folder], from the app's own copy when it has one. Null when it is gone
     * too, or isn't a picture. Blocks.
     */
    @JvmStatic
    fun fetch(context: Context, url: String, folder: File, name: String): File? {
        val request = Glide.with(context.applicationContext).downloadOnly().load(url).submit()
        return try {
            val kept = request.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            val ending = kept.inputStream().use { input ->
                val start = ByteArray(16)
                val count = input.read(start)
                endingOf(start.copyOf(count.coerceAtLeast(0)))
            } ?: return null
            folder.mkdirs()
            kept.copyTo(File(folder, "$name.$ending"), overwrite = true)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (e: Exception) {
            Log.w(LOG_TAG, "No thumbnail either: $url", e)
            null
        } finally {
            request.cancel(true)
        }
    }

    /** Goes by the picture itself, because addresses often have another ending. */
    internal fun endingOf(start: ByteArray): String? {
        fun at(index: Int, text: String) = start.size >= index + text.length &&
                text.indices.all { start[index + it] == text[it].code.toByte() }
        return when {
            start.size > 2 && start[0] == 0xFF.toByte() && start[1] == 0xD8.toByte() -> "jpg"
            at(1, "PNG") -> "png"
            at(0, "GIF8") -> "gif"
            at(0, "RIFF") && at(8, "WEBP") -> "webp"
            at(4, "ftypavif") || at(4, "ftypavis") -> "avif"
            at(0, "BM") -> "bmp"
            else -> null
        }
    }
}
