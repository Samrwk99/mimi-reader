package com.emogoth.android.phone.mimi.site

import com.mimireader.chanlib.ChanConnector
import com.mimireader.chanlib.models.ChanPost
import com.mimireader.chanlib.util.CommentParser
import okhttp3.OkHttpClient

/**
 * One image board. The screens ask this for everything that differs between sites, so none of them
 * needs to know which site they are showing. Board names are the ones described in [BoardName].
 */
abstract class Site {
    abstract val id: String
    abstract val name: String

    /** Reads boards, catalogs and threads, and sends posts. */
    abstract fun connector(client: OkHttpClient): ChanConnector

    /** Turns the site's post HTML into styled text. */
    abstract fun commentParser(): CommentParser.Builder

    abstract fun mediaUrl(boardName: String, post: ChanPost): String

    /** Empty when the site has no thumbnail for this file. */
    abstract fun thumbnailUrl(boardName: String, post: ChanPost): String

    /** What history and bookmarks keep about the first post's file, to show its thumbnail later. */
    open fun savedThumbnail(post: ChanPost): String = post.tim.orEmpty()

    /** The thumbnail for something [savedThumbnail] returned. */
    abstract fun savedThumbnailUrl(boardName: String, savedName: String): String

    /** The picture shown instead of a spoilered thumbnail. */
    abstract fun spoilerUrl(boardName: String, post: ChanPost): String

    /** Null when the post has no flag. */
    abstract fun flagUrl(post: ChanPost): String?

    abstract fun threadUrl(boardName: String, threadId: Long): String

    abstract fun boardUrl(boardName: String): String

    abstract fun postUrl(boardName: String, threadId: Long, postId: Long): String

    abstract fun reportUrl(boardName: String, threadId: Long, postId: Long): String

    /** Whether the reply form can hide a file behind a spoiler. 4chan decides per board instead. */
    open val hasSpoilers: Boolean get() = false
}
