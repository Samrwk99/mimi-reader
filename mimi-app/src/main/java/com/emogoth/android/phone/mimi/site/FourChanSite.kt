package com.emogoth.android.phone.mimi.site

import android.webkit.CookieManager
import android.webkit.WebSettings
import com.emogoth.android.phone.mimi.app.MimiApplication
import com.emogoth.android.phone.mimi.fourchan.FourChanCommentParser
import com.emogoth.android.phone.mimi.fourchan.FourChanConnector
import com.emogoth.android.phone.mimi.fourchan.FourChanEndpoints
import com.emogoth.android.phone.mimi.fourchan.PostingProtocol
import com.emogoth.android.phone.mimi.site.engine.CaptchaAnswer
import com.emogoth.android.phone.mimi.util.HttpClientFactory
import com.emogoth.android.phone.mimi.util.MediaContract
import com.mimireader.chanlib.ChanConnector
import com.mimireader.chanlib.models.ChanPost
import com.mimireader.chanlib.util.CommentParser
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale

/** 4chan, through the connector and text reader the app has always used. */
class FourChanSite : Site() {
    override val id = Sites.FOURCHAN_ID
    override val name = "4chan"

    override fun connector(client: OkHttpClient): ChanConnector = FourChanConnector.Builder()
            .setEndpoint(FourChanConnector.getDefaultEndpoint())
            .setPostEndpoint(FourChanConnector.getDefaultPostEndpoint())
            .setClient(client)
            .build<ChanConnector>()

    override fun commentParser(): CommentParser.Builder = FourChanCommentParser.Builder()

    override fun mediaUrl(boardName: String, post: ChanPost): String =
            MediaContract.mediaUrl(FourChanEndpoints.Image, boardName, post)

    override fun thumbnailUrl(boardName: String, post: ChanPost): String =
            MediaContract.thumbnailUrl(FourChanEndpoints.Thumbnail, boardName, post)

    /** /f/ has no thumbnails. */
    override fun savedThumbnailUrl(boardName: String, savedName: String): String =
            if (boardName == "f") "" else "${FourChanEndpoints.Thumbnail}/$boardName/${savedName}s.jpg"

    override fun spoilerUrl(boardName: String, post: ChanPost): String =
            if (post.customSpoiler > 0) "${FourChanEndpoints.Static}/image/spoiler-$boardName${post.customSpoiler}.png"
            else "${FourChanEndpoints.Static}/image/spoiler.png"

    override fun flagUrl(post: ChanPost): String? {
        val country = post.country
        val troll = post.trollCountry
        return when {
            country != null -> FourChanEndpoints.Flag + country.lowercase(Locale.ROOT) + ".gif"
            troll != null -> FourChanEndpoints.Troll + troll.lowercase(Locale.ROOT) + ".gif"
            else -> null
        }
    }

    override fun threadUrl(boardName: String, threadId: Long): String =
            "${FourChanEndpoints.Boards}/$boardName/thread/$threadId"

    override fun boardUrl(boardName: String): String = "${FourChanEndpoints.Boards}/$boardName/"

    override fun postUrl(boardName: String, threadId: Long, postId: Long): String =
            threadUrl(boardName, threadId) + if (postId == threadId) "" else "#q$postId"

    override val canDelete: Boolean get() = true

    /** The site can also have used the one it gave out itself, which is kept as a cookie. */
    override fun passwords(full: String): List<String> {
        val saved = HttpClientFactory.getInstance().client.cookieJar.loadForRequest(PostingProtocol.SYSTEM_ORIGIN.toHttpUrl())
                .firstOrNull { it.name == PASSWORD_COOKIE }?.value
        return listOfNotNull(full, saved).distinct()
    }

    override fun delete(boardName: String, threadId: Long, postId: Long, password: String, answer: CaptchaAnswer?) {
        val fields = FormBody.Builder().add(postId.toString(), "delete").add("mode", "usrdel").add("pwd", password).build()
        val request = Request.Builder().url(PostingProtocol.SYSTEM_ORIGIN + PostingProtocol.board(boardName) + "/imgboard.php")
                .post(fields).build()
        val client = HttpClientFactory.getInstance().getPostingClient(WebSettings.getDefaultUserAgent(MimiApplication.instance),
                CookieManager.getInstance().getCookie(PostingProtocol.SYSTEM_ORIGIN), PostingProtocol.browserUrl(boardName, threadId))
        client.newCall(request).execute().use { PostingProtocol.checkDeleted(it.code, it.body?.string().orEmpty()) }
    }

    private companion object {
        const val PASSWORD_COOKIE = "4chan_pass"
    }

    override fun reportUrl(boardName: String, threadId: Long, postId: Long): String =
            "${FourChanEndpoints.Post}/$boardName/imgboard.php?mode=report&no=$postId"
}
