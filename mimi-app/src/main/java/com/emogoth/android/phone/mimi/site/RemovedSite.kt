package com.emogoth.android.phone.mimi.site

import com.mimireader.chanlib.ChanConnector
import com.mimireader.chanlib.models.ChanPost
import com.mimireader.chanlib.util.CommentParser
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * Stands in for a site that was removed while one of its tabs or screens was still around. Showing
 * it does nothing harmful, and loading anything fails with an ordinary error.
 */
internal class RemovedSite(override val id: String) : Site() {
    override val name: String get() = id

    override fun connector(client: OkHttpClient): ChanConnector = throw SiteRemovedException(id)
    override fun commentParser(): CommentParser.Builder = SiteCommentParser.Builder(TextRules.VICHAN, "https://$id/")
    override fun mediaUrl(boardName: String, post: ChanPost): String = ""
    override fun thumbnailUrl(boardName: String, post: ChanPost): String = ""
    override fun savedThumbnailUrl(boardName: String, savedName: String): String = ""
    override fun spoilerUrl(boardName: String, post: ChanPost): String = ""
    override fun flagUrl(post: ChanPost): String? = null
    override fun threadUrl(boardName: String, threadId: Long): String = "https://$id/"
    override fun boardUrl(boardName: String): String = "https://$id/"
    override fun postUrl(boardName: String, threadId: Long, postId: Long): String = "https://$id/"
    override fun reportUrl(boardName: String, threadId: Long, postId: Long): String = "https://$id/"
}

class SiteRemovedException(id: String) : IOException("$id was removed from the app")
