package com.emogoth.android.phone.mimi.async

import com.mimireader.chanlib.models.ChanPost

/** Remembers the finished text of a thread's posts, so that a refresh only has to do the new ones. */
class PreparedPosts {
    private class Texts(val source: List<Any?>, val name: CharSequence?, val subject: CharSequence?,
                        val comment: CharSequence?, val repliesTo: List<String>)

    private val byNumber = HashMap<Long, Texts>()
    private var madeWith: List<Any?>? = null

    /** The colours and the user's own posts change how every comment looks. */
    @Synchronized
    fun start(settings: List<Any?>) {
        if (settings == madeWith) return
        madeWith = ArrayList(settings)
        byNumber.clear()
    }

    /** Fills in [post] and returns true when the same post was done before. */
    @Synchronized
    fun fill(post: ChanPost): Boolean {
        val texts = byNumber[post.no]?.takeIf { it.source == sourceOf(post) } ?: return false
        post.displayedName = texts.name
        post.subject = texts.subject
        post.comment = texts.comment
        post.repliesTo = ArrayList(texts.repliesTo)
        return true
    }

    @Synchronized
    fun keep(post: ChanPost) {
        byNumber[post.no] = Texts(sourceOf(post), post.displayedName, post.subject, post.comment, ArrayList(post.repliesTo))
    }

    private fun sourceOf(post: ChanPost): List<Any?> =
            listOf(post.com?.toString(), post.sub?.toString(), post.name?.toString(), post.capcode, post.resto)
}
