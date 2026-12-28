package com.emogoth.android.phone.mimi.site.engine

import com.google.gson.JsonArray
import com.google.gson.JsonObject

enum class EngineType(val label: String) {
    VICHAN("vichan"), LYNXCHAN("LynxChan"), JSCHAN("jschan"), FUTABA("Futaba"), DVACH("Dvach");

    companion object {
        fun of(name: String?): EngineType? = values().firstOrNull { it.name == name }
    }
}

/** Everything the app remembers about an added site. */
data class SiteConfig(
        /** The site's host name, such as "8kun.top". */
        val id: String,
        val engine: EngineType,
        /** Without a slash at the end, such as "https://8kun.top". */
        val address: String,
        /** Boards typed in by hand, for sites that don't publish a list. */
        val boards: List<String> = emptyList(),
        /** Where vichan sites keep files and thumbnails, when that isn't the site itself. */
        val fileHost: String = "",
        val thumbHost: String = "",
        /**
         * File ending of vichan image thumbnails. Empty when they keep the picture's own ending. Kinds
         * of files that differ from the rest follow it, as in ".webp;.gif=.gif".
         */
        val thumbExt: String = "",
        /** Whether the site has published a board list before, so a missing one is only a hiccup. */
        val listsBoards: Boolean = false,
        /** The part of a thread's address between board and number, which vichan sites can change. */
        val threadFolder: String = "res") {

    /** The ending most thumbnails have, or empty when they keep the picture's own. */
    val usualThumbExt: String get() = thumbExt.substringBefore(';')

    /** Kinds of files whose thumbnails have another ending than the rest. */
    val oddThumbExts: Map<String, String> get() = thumbExt.split(';').drop(1).filter { '=' in it }
            .associate { it.substringBefore('=') to it.substringAfter('=') }

    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("id", id)
        addProperty("engine", engine.name)
        addProperty("address", address)
        add("boards", JsonArray().also { array -> boards.forEach(array::add) })
        addProperty("fileHost", fileHost)
        addProperty("thumbHost", thumbHost)
        addProperty("thumbExt", thumbExt)
        addProperty("listsBoards", listsBoards)
        addProperty("threadFolder", threadFolder)
    }

    companion object {
        /** Null when the entry can't be used, for example because it names an unknown engine. */
        fun fromJson(json: JsonObject): SiteConfig? {
            val id = json.text("id") ?: return null
            val engine = EngineType.of(json.text("engine")) ?: return null
            val address = json.text("address") ?: return null
            return SiteConfig(id, engine, address,
                    json.list("boards").mapNotNull { it.asTextOrNull() },
                    json.text("fileHost").orEmpty(), json.text("thumbHost").orEmpty(), json.text("thumbExt").orEmpty(),
                    json.text("listsBoards") == "true", json.text("threadFolder") ?: "res")
        }
    }
}
