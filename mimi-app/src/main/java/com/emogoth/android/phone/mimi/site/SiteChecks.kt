package com.emogoth.android.phone.mimi.site

import com.emogoth.android.phone.mimi.site.engine.BrowserCheckException
import java.util.concurrent.ConcurrentHashMap

/** Remembers which sites are waiting for the user to pass their browser check. */
object SiteChecks {
    private const val PAUSE_NANOS = 15 * 60 * 1_000_000_000L

    private class Waiting(val page: String, val since: Long)

    private val waiting = ConcurrentHashMap<String, Waiting>()

    /** Finds a browser check anywhere behind an error, and remembers it. */
    @JvmStatic
    fun find(error: Throwable?): BrowserCheckException? {
        var current = error
        while (current != null) {
            if (current is BrowserCheckException) {
                // The same error can be looked at again long after the check was passed.
                if (current.counts) waiting[current.siteId] = Waiting(current.url, System.nanoTime())
                current.counts = false
                return current
            }
            current = current.cause
        }
        return null
    }

    /** The page to open for a board's site, or null when nothing is waiting. */
    @JvmStatic
    fun pageFor(boardName: String?): String? = BoardName.siteId(boardName)?.let { waiting[it]?.page }

    @JvmStatic
    fun isWaiting(boardName: String?): Boolean = pageFor(boardName) != null

    fun isWaitingSite(siteId: String): Boolean = waiting.containsKey(siteId)

    /**
     * True for a while after a check came up. Looking for new posts skips the site until then, and
     * tries again afterwards in case the check has gone away by itself.
     */
    fun isPaused(boardName: String?): Boolean {
        val since = BoardName.siteId(boardName)?.let { waiting[it] }?.since ?: return false
        return System.nanoTime() - since < PAUSE_NANOS
    }

    /** How often a check was passed, to tell whether trying again makes sense. */
    @Volatile
    var passes = 0
        private set

    private val passedSites = ConcurrentHashMap<String, Boolean>()

    /** The user has seen the site itself since the app started. */
    fun wasPassed(siteId: String): Boolean = passedSites.containsKey(siteId)

    @Synchronized
    fun passed(siteId: String) {
        passes++
        passedSites[siteId] = true
        waiting.remove(siteId)
    }
}
