package com.emogoth.android.phone.mimi.viewmodel

import com.emogoth.android.phone.mimi.db.ArchivedPostTableConnection
import com.emogoth.android.phone.mimi.db.PostTableConnection
import com.mimireader.chanlib.models.ChanPost
import com.mimireader.chanlib.models.ChanThread
import io.reactivex.Flowable
import io.reactivex.Single
import io.reactivex.functions.BiFunction
import java.util.*

class GalleryDataSource : ChanDataSource() {
    /** The copy of the thread on the phone. It has no posts when the thread was never saved. */
    fun savedThread(boardName: String, threadId: Long): Single<ChanThread> {
        return Single.zip(
                PostTableConnection.fetchThread(boardName, threadId)
                        .map(PostTableConnection.mapDbPostsToChanThread(boardName, threadId)),
                ArchivedPostTableConnection.getPosts(boardName, threadId),
                BiFunction { thread, archivedPosts -> withArchiveLinks(boardName, threadId, thread, archivedPosts) })
    }

    fun postsWithImages(boardName: String, threadId: Long, ids: LongArray): Single<List<ChanPost>> {

        return watchThread(boardName, threadId)
                .flatMap { thread ->
                    val posts = thread.posts.filter {
                        ids.contains(it.no)
                    }
                    Flowable.just(posts)
                }
                .first(Collections.emptyList())
    }
}