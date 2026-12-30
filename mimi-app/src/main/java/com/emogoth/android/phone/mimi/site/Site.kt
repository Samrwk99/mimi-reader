package com.emogoth.android.phone.mimi.site

import com.emogoth.android.phone.mimi.site.engine.Captcha
import com.emogoth.android.phone.mimi.site.engine.CaptchaAnswer
import com.emogoth.android.phone.mimi.site.engine.PostRefusedException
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

    // Deleting the user's own posts. Everything that isn't a property blocks.

    /** False when the site has no way for users to delete their posts. */
    open val canDelete: Boolean get() = false

    /** What the password of a post may look like on this site, likeliest first. */
    open fun passwords(full: String): List<String> = emptyList()

    /** What the site asks for before it deletes something. */
    open fun deleteCaptcha(boardName: String, threadId: Long): Captcha = Captcha.None

    /** Returns once the site says that the post is gone, and throws what it said otherwise. */
    open fun delete(boardName: String, threadId: Long, postId: Long, password: String, answer: CaptchaAnswer?): Unit =
            throw PostRefusedException("This site doesn't let users delete their posts.")

    /** Whether the reply form can hide a file behind a spoiler. 4chan decides per board instead. */
    open val hasSpoilers: Boolean get() = false
}
