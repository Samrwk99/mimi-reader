package com.emogoth.android.phone.mimi.util

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.emogoth.android.phone.mimi.site.engine.Draft
import com.emogoth.android.phone.mimi.site.engine.mimeType
import com.google.gson.Gson
import com.google.gson.JsonParser
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * A post that has to be sent from the site's own page, because only that page can show what the
 * site asks for. Everything written in the app is filled in there, attachments included.
 */
class SiteForm(private val draft: Draft, val siteId: String) {
    // Only the page the form is filled in on is told where the attachments are.
    private val folder = "mimi-" + UUID.randomUUID()

    /** What the site made of the post: the thread and the post itself. */
    class Posted(val thread: Long, val post: Long)

    /**
     * [tried] is null until something was sent, and false again once the site refused it. [unclear]
     * is what the site said when that shows neither.
     */
    class State(val ready: String? = null, val filled: Boolean = false, val noFiles: Boolean = false, val tried: Boolean? = null,
                val posted: Posted? = null, val refused: String? = null, val unclear: String? = null)

    /** The user's text goes to the site it was written for, and nowhere else. */
    fun belongsOn(page: Uri): Boolean {
        val host = page.host?.lowercase()?.removePrefix("www.") ?: return false
        return page.scheme.equals("https", true) && (host == siteId || host.endsWith(".$siteId")) || host == LOCAL && siteId == LOCAL
    }

    fun script(context: Context): String = script(context.assets.open(SCRIPT).bufferedReader().use { it.readText() })

    internal fun script(source: String): String = source.replace("MIMI_DRAFT", Gson().toJson(mapOf(
            "thread" to draft.threadId, "name" to draft.name, "email" to draft.email, "subject" to draft.subject,
            "comment" to draft.comment, "password" to draft.password, "spoiler" to draft.spoiler, "flag" to draft.flag,
            "files" to draft.files.mapIndexed { index, file ->
                mapOf("address" to "/$folder/$index", "name" to file.name, "type" to mimeType(file.name))
            })))

    /** An attachment, when the page asks for one. */
    fun answer(request: WebResourceRequest): WebResourceResponse? {
        val path = request.url.pathSegments
        if (path.size != 2 || path[0] != folder || !belongsOn(request.url)) return null
        val file = path[1].toIntOrNull()?.let(draft.files::getOrNull) ?: return null
        return try {
            WebResourceResponse(mimeType(file.name), null, 200, "OK", mapOf("Cache-Control" to "no-store"), file.inputStream())
        } catch (e: IOException) {
            null
        }
    }

    companion object {
        private const val SCRIPT = "site_form.js"
        private const val LOCAL = "127.0.0.1"

        /** Asks the page how the form is doing. [state] reads the answer. */
        const val STATE = "JSON.stringify({ready: window.mimiReady, filled: window.mimiFilled, noFiles: window.mimiNoFiles, " +
                "tried: window.mimiTried, posted: window.mimiPosted, refused: window.mimiRefused, unclear: window.mimiUnclear})"

        /** The page's answer is a string of JSON, inside JSON. */
        fun state(answer: String?): State = if (answer == null) State() else try {
            val said = JsonParser.parseString(JsonParser.parseString(answer).asString).asJsonObject
            fun text(name: String) = said.get(name)?.takeIf { it.isJsonPrimitive }?.asString
            State(text("ready"), text("filled") == "true", text("noFiles") == "true", text("tried")?.toBoolean(),
                    read(text("posted")), text("refused")?.trim()?.ifEmpty { null }, text("unclear")?.trim())
        } catch (e: RuntimeException) {
            State()
        }

        internal fun read(answer: String?): Posted? {
            val numbers = answer.orEmpty().trim('"').split('/').mapNotNull { it.toLongOrNull() }
            return if (numbers.size == 2 && numbers[1] > 0) Posted(numbers[0], numbers[1]) else null
        }

        @JvmStatic
        fun toBundle(draft: Draft): Bundle = Bundle().apply {
            putString("board", draft.board)
            putLong("thread", draft.threadId)
            putString("name", draft.name)
            putString("email", draft.email)
            putString("subject", draft.subject)
            putString("comment", draft.comment)
            putString("password", draft.password)
            putStringArrayList("files", ArrayList(draft.files.map { it.path }))
            putBoolean("spoiler", draft.spoiler)
            putString("flag", draft.flag)
        }

        fun fromBundle(bundle: Bundle, siteId: String): SiteForm {
            fun text(key: String) = bundle.getString(key).orEmpty()
            return SiteForm(Draft(text("board"), bundle.getLong("thread"), text("name"), text("email"), text("subject"),
                    text("comment"), text("password"), bundle.getStringArrayList("files").orEmpty().map(::File),
                    bundle.getBoolean("spoiler"), text("flag")), siteId)
        }
    }
}
