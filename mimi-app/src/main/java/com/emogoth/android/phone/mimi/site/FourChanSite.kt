package com.emogoth.android.phone.mimi.site

import com.emogoth.android.phone.mimi.fourchan.FourChanCommentParser
import com.emogoth.android.phone.mimi.fourchan.FourChanConnector
import com.emogoth.android.phone.mimi.fourchan.FourChanEndpoints
import com.emogoth.android.phone.mimi.util.MediaContract
import com.mimireader.chanlib.ChanConnector
import com.mimireader.chanlib.models.ChanPost
import com.mimireader.chanlib.util.CommentParser
import okhttp3.OkHttpClient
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

    override fun reportUrl(boardName: String, threadId: Long, postId: Long): String =
            "${FourChanEndpoints.Post}/$boardName/imgboard.php?mode=report&no=$postId"
}
