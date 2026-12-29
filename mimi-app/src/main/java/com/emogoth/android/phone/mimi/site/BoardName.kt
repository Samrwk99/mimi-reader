package com.emogoth.android.phone.mimi.site

/**
 * How a board is named while it travels through the app. 4chan boards keep their plain name ("g").
 * A board on any other site also names that site ("b@8kun.top"), so everything that already carries
 * a board carries the site too.
 */
object BoardName {
    private const val SEPARATOR = '@'

    /** The site a board belongs to, or null for 4chan. */
    @JvmStatic
    fun siteId(boardName: String?): String? {
        val at = boardName?.lastIndexOf(SEPARATOR) ?: -1
        return if (at < 0) null else boardName!!.substring(at + 1)
    }

    /** The board's own name on its site: "b" for both "b" and "b@8kun.top". */
    @JvmStatic
    fun path(boardName: String?): String {
        val name = boardName ?: return ""
        val at = name.lastIndexOf(SEPARATOR)
        return if (at < 0) name else name.substring(0, at)
    }

    /**
     * One number that stands for a thread anywhere in the app. On 4chan it is the thread's own
     * number. Other sites reuse low numbers on every board, so theirs also covers board and site,
     * and is always negative to stay clear of 4chan's.
     */
    @JvmStatic
    fun threadKey(boardName: String?, threadId: Long): Long {
        if (siteId(boardName) == null) return threadId
        var hash = -0x340d631b7bdddcdbL
        for (char in "$boardName/$threadId") {
            hash = (hash xor char.code.toLong()) * 0x100000001b3L
        }
        return hash or Long.MIN_VALUE
    }

    /** "/g/" on 4chan, "/b/ 8kun.top" elsewhere. */
    @JvmStatic
    fun label(boardName: String?): String = "/${path(boardName)}/" + (siteId(boardName)?.let { " $it" } ?: "")

    /** "/g/123" on 4chan, "/b/123 8kun.top" elsewhere. */
    @JvmStatic
    fun label(boardName: String?, threadId: Any?): String =
            "/${path(boardName)}/$threadId" + (siteId(boardName)?.let { " $it" } ?: "")

    @JvmStatic
    fun of(path: String, siteId: String?): String =
            if (siteId == null || siteId == Sites.FOURCHAN_ID) path else "$path$SEPARATOR$siteId"
}
