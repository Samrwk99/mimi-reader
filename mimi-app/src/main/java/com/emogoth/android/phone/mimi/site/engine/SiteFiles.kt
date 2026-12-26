package com.emogoth.android.phone.mimi.site.engine

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mimireader.chanlib.models.ChanPost
import java.util.Locale

/** One file of a post, with the full addresses the site gave for it. */
data class SiteFile(
        val url: String,
        /** Empty when the site has no thumbnail. */
        val thumb: String,
        /** The uploader's name for it, without the ending. */
        val name: String,
        /** With the dot, such as ".jpg". */
        val ext: String,
        val size: Int = 0,
        val width: Int = 0,
        val height: Int = 0,
        val thumbWidth: Int = 0,
        val thumbHeight: Int = 0,
        val spoiler: Boolean = false) {

    /** Safe as a file name, and the same every time for the same address. */
    val savedName: String
        get() {
            val last = url.substringBefore('?').trimEnd('/').substringAfterLast('/')
            val base = if (last.endsWith(ext, ignoreCase = true)) last.dropLast(ext.length) else last
            return base.replace(UNSAFE, "_").take(MAX_NAME).ifEmpty { "file" }
        }

    private companion object {
        const val MAX_NAME = 100
        val UNSAFE = Regex("[^A-Za-z0-9._-]")
    }
}

/**
 * Posts elsewhere can have several files and flags with their own addresses, which 4chan's post
 * model has no room for. They travel in semanticUrl as text. Only 4chan gives that field a meaning
 * of its own, and it is already saved and passed between screens like the rest of the post.
 */
object SiteFiles {
    private const val MARK = "{\"site\":1"

    // Rows ask for the same post again and again while scrolling.
    private val recent = object : LinkedHashMap<String, List<SiteFile>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<SiteFile>>?) = size > 300
    }

    /** Puts [files] on a post. The first also fills the fields every screen already uses. */
    fun attach(post: ChanPost, files: List<SiteFile>, flagUrl: String? = null) {
        val first = files.firstOrNull()
        if (first == null) {
            post.tim = null
            post.ext = null
            post.filename = null
        } else {
            post.tim = first.savedName
            post.ext = first.ext
            post.filename = first.name.ifBlank { first.savedName }
            post.fsize = first.size
            post.width = first.width
            post.height = first.height
            post.thumbnailWidth = first.thumbWidth
            post.thumbnailHeight = first.thumbHeight
            post.spoiler = if (first.spoiler) 1 else 0
        }
        if (files.isEmpty() && flagUrl == null) {
            post.semanticUrl = null
            return
        }
        val json = JsonObject()
        json.addProperty("site", 1)
        flagUrl?.let { json.addProperty("flag", it) }
        json.add("files", JsonArray().also { array -> files.forEach { array.add(write(it)) } })
        post.semanticUrl = json.toString()
    }

    /** All files of a post. Empty for a post from 4chan. */
    @JvmStatic
    fun of(post: ChanPost?): List<SiteFile> {
        val text = post?.semanticUrl ?: return emptyList()
        if (!text.startsWith(MARK)) return emptyList()
        synchronized(recent) {
            return recent.getOrPut(text) {
                read(text)?.objects("files")?.mapNotNull(::readFile).orEmpty()
            }
        }
    }

    @JvmStatic
    fun flagUrl(post: ChanPost?): String? {
        val text = post?.semanticUrl ?: return null
        if (!text.startsWith(MARK) || "\"flag\"" !in text) return null
        return read(text)?.text("flag")
    }

    /** One copy of the post for each of its files, for lists that show one file at a time. */
    @JvmStatic
    fun split(post: ChanPost): List<ChanPost> {
        val files = of(post)
        if (files.size < 2) return listOf(post)
        val flag = flagUrl(post)
        return files.map { file -> ChanPost(post).also { attach(it, listOf(file), flag) } }
    }

    private fun read(text: String): JsonObject? = try {
        JsonParser.parseString(text).asObjectOrNull()
    } catch (e: RuntimeException) {
        null
    }

    private fun write(file: SiteFile) = JsonObject().apply {
        addProperty("u", file.url)
        addProperty("t", file.thumb)
        addProperty("n", file.name)
        addProperty("e", file.ext)
        addProperty("s", file.size)
        addProperty("w", file.width)
        addProperty("h", file.height)
        addProperty("tw", file.thumbWidth)
        addProperty("th", file.thumbHeight)
        if (file.spoiler) addProperty("sp", 1)
    }

    private fun readFile(json: JsonObject): SiteFile? {
        val url = json.text("u") ?: return null
        return SiteFile(url, json.text("t").orEmpty(), json.text("n").orEmpty(), json.text("e").orEmpty(),
                json.int("s"), json.int("w"), json.int("h"), json.int("tw"), json.int("th"), json.flag("sp"))
    }

    /** The ending of a file, worked out from its name, its address or its type. Never empty. */
    fun extension(name: String?, url: String?, mime: String?): String {
        for (candidate in listOf(url?.substringBefore('?')?.substringAfterLast('/'), name)) {
            val ext = candidate?.substringAfterLast('.', "").orEmpty().lowercase(Locale.ROOT)
            if (ext.length in 2..5 && ext.all { it in 'a'..'z' || it in '0'..'9' }) return ".$ext"
        }
        val type = mime?.lowercase(Locale.ROOT).orEmpty()
        return TYPES[type] ?: if (type.startsWith("image/")) ".jpg" else ".bin"
    }

    private val TYPES = mapOf("image/jpeg" to ".jpg", "image/png" to ".png", "image/apng" to ".png",
            "image/gif" to ".gif", "image/webp" to ".webp", "image/avif" to ".avif", "image/bmp" to ".bmp",
            "video/webm" to ".webm", "video/mp4" to ".mp4", "video/quicktime" to ".mov", "audio/mpeg" to ".mp3",
            "audio/mp3" to ".mp3", "audio/ogg" to ".ogg", "audio/webm" to ".webm", "audio/flac" to ".flac",
            "audio/wav" to ".wav", "audio/mp4" to ".m4a", "application/ogg" to ".ogg", "application/pdf" to ".pdf")
}
