package com.emogoth.android.phone.mimi.db

import com.emogoth.android.phone.mimi.db.models.Post
import com.mimireader.chanlib.models.ChanPost
import com.mimireader.chanlib.models.ChanThread
import io.reactivex.Flowable
import io.reactivex.Single
import io.reactivex.schedulers.Schedulers
import io.reactivex.functions.Function

object PostTableConnection {
    val LOG_TAG = PostTableConnection::class.java.simpleName

    @JvmStatic
    fun fetchThread(boardName: String, threadId: Long): Single<List<Post>> {
        return SiteStorage.forBoard(boardName)?.posts()?.getThread(boardName, threadId)?.firstOrError()
                ?: Single.just(emptyList())
    }

    /** For a post that was deleted on the site. */
    @JvmStatic
    fun removePost(boardName: String, threadId: Long, postId: Long): Single<Boolean> = DatabaseUtils.singleOnIo {
        (SiteStorage.forBoard(boardName)?.posts()?.deletePost(boardName, threadId, postId) ?: 0) > 0
    }

    @JvmStatic
    fun watchThread(boardName: String, threadId: Long): Flowable<List<Post>> {
        val posts = SiteStorage.forBoard(boardName)?.posts() ?: return Flowable.just(emptyList())
        return posts.watchVersion(boardName, threadId)
                .distinctUntilChanged()
                .observeOn(Schedulers.io())
                .map { posts.getThreadNow(boardName, threadId) }
    }

    @JvmStatic
    fun mapDbPostsToChanThread(boardName: String, threadId: Long): Function<List<Post>, ChanThread> {
        return Function { Posts: List<Post> -> convertDbPostsToChanThread(boardName, threadId, Posts) }
    }

    fun convertDbPostsToChanThread(boardName: String, threadId: Long, posts: List<Post>): ChanThread {
        if (posts.isEmpty()) {
            return ChanThread.empty()
        }
        val p: ArrayList<ChanPost> = ArrayList(posts.size)
        for (dbPost in posts) {
            p.add(dbPost.toPost())
        }
        return ChanThread(boardName, threadId, p)
    }

    @JvmStatic
    fun putThread(thread: ChanThread): Single<Boolean> {
        return DatabaseUtils.singleOnIo {
            val postDao = SiteStorage.forBoard(thread.boardName)?.posts() ?: return@singleOnIo false
            postDao.saveThread(thread.boardName, thread.threadId, convertToPosts(thread))
        }
    }

    private fun convertToPosts(thread: ChanThread): List<Post> {
        if (thread.posts.size == 0) {
            return emptyList()
        }
        val posts: MutableList<Post> = ArrayList(thread.posts.size)
        for (i in thread.posts.indices) {
            posts.add(Post(thread.boardName, thread.threadId, thread.posts[i]))
        }
        return posts
    }

    @JvmStatic
    fun removeAllThreads(): Single<Boolean> {
        return DatabaseUtils.singleOnIo {
            SiteStorage.onEach { it.posts().clear() }
            true
        }
    }
}
