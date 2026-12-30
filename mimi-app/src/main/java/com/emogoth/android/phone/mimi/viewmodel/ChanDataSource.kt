package com.emogoth.android.phone.mimi.viewmodel

import android.util.Log
import com.emogoth.android.phone.mimi.app.MimiApplication
import com.emogoth.android.phone.mimi.async.PreparedPosts
import com.emogoth.android.phone.mimi.async.ProcessThreadTask
import com.emogoth.android.phone.mimi.db.ArchivedPostTableConnection
import com.emogoth.android.phone.mimi.db.CatalogTableConnection
import com.emogoth.android.phone.mimi.db.HistoryTableConnection
import com.emogoth.android.phone.mimi.db.PostTableConnection
import com.emogoth.android.phone.mimi.db.UserPostTableConnection
import com.emogoth.android.phone.mimi.db.models.Archive
import com.emogoth.android.phone.mimi.db.models.ArchivedPost
import com.emogoth.android.phone.mimi.site.DeletedPosts
import com.emogoth.android.phone.mimi.site.Sites
import com.emogoth.android.phone.mimi.util.ArchivesManager
import com.emogoth.android.phone.mimi.util.HttpClientFactory
import com.emogoth.android.phone.mimi.util.MimiUtil
import com.emogoth.android.phone.mimi.util.NetworkError

import com.mimireader.chanlib.ChanConnector
import com.mimireader.chanlib.models.*
import io.reactivex.Flowable
import io.reactivex.Single
import io.reactivex.rxkotlin.combineLatest
import io.reactivex.rxkotlin.zipWith
import java.util.*
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.collections.ArrayList

open class ChanDataSource {
    companion object {
        /** How many threads keep a saved copy, not counting bookmarks. */
        private const val SAVED_THREADS = 50
    }

    private val TAG = ChanDataSource::class.java.simpleName

    /** Read by the screen while a background thread may be filling it. */
    val userPosts: MutableList<Long> = CopyOnWriteArrayList()

    // Colouring and linking a comment is slow, and a refresh brings mostly posts that were done before.
    private val prepared = PreparedPosts()
    // 4chan's is kept, because building it takes a moment. The other sites keep their own.
    private val fourChan: ChanConnector by lazy { Sites.FOURCHAN.connector(HttpClientFactory.getInstance().client) }

    /** Looked up when the request starts, so a removed site is an ordinary error and not a crash. */
    private fun <T> request(boardName: String, call: (ChanConnector) -> Single<T>): Single<T> {
        return Single.defer {
            val site = Sites.of(boardName)
            call(if (site === Sites.FOURCHAN) fourChan else site.connector(HttpClientFactory.getInstance().client))
        }
    }

    fun watchThread(boardName: String, threadId: Long): Flowable<ChanThread> {
        return PostTableConnection.watchThread(boardName, threadId)
                .flatMap { Flowable.just(PostTableConnection.convertDbPostsToChanThread(boardName, threadId, it)) }
                .flatMap { chanThread ->
                    UserPostTableConnection.fetchPosts(chanThread.boardName, chanThread.threadId)
                            .flatMap { userPostList ->
                                Log.d(TAG, "user posts size: ${userPostList.size}")
                                Single.just(prepare(chanThread, UserPostTableConnection.postIdList(userPostList)))
                            }
                            .toFlowable()

                }
                .combineLatest(ArchivedPostTableConnection.watchPosts(boardName, threadId))
                .flatMap { data ->
                    Flowable.just(withArchiveLinks(boardName, threadId, data.first, data.second))
                }
    }

    private fun prepare(thread: ChanThread, postIds: List<Long>): ChanThread {
        if (userPosts != postIds) {
            userPosts.clear()
            userPosts.addAll(postIds)
        }
        return ProcessThreadTask.processThread(thread.posts, postIds, thread.boardName, thread.threadId, prepared)
    }

    /** Makes a downloaded thread ready to show. Reads storage, so never on the main thread. */
    fun prepare(thread: ChanThread): ChanThread = prepare(thread,
            UserPostTableConnection.postIdList(UserPostTableConnection.fetchPosts(thread.boardName, thread.threadId).blockingGet()))

    /** Uses the archive's links for the files of a thread that has gone from the site. */
    protected fun withArchiveLinks(boardName: String, threadId: Long, savedThread: ChanThread, archivedPosts: List<ArchivedPost>): ChanThread {
        Log.d(TAG, "Thread contains ${savedThread.posts.size} posts from the database with ${archivedPosts.size} archive augmentations")
        if (archivedPosts.isEmpty()) {
            return savedThread
        }

        val chanThread = ArchivedChanThread(boardName, threadId, ArrayList(), archivedPosts[0].archiveName, archivedPosts[0].archiveDomain)
        for (archivedPost in archivedPosts) {
            val item = savedThread.posts.find { it.no == archivedPost.postId }
                    ?: ChanPost()

            if (!item.empty()) {
                val post = ArchivedChanPost(item, archivedPost.mediaLink, archivedPost.thumbLink)
                chanThread.posts.add(post)
            }
        }
        return chanThread
    }

    /**
     * While "Save History" is off only threads that are already saved are saved again. [opened] is
     * for the thread screen, which saves the thread for as long as it is open. [onLoaded] gets a thread
     * that arrived from its site before it is saved, because saving can take longer than loading.
     */
    @JvmOverloads
    fun fetchThread(boardName: String, threadId: Long, size: Int = 0, opened: Boolean = false,
                    onLoaded: ((ChanThread) -> Unit)? = null): Single<ChanThread> {
        return request(boardName) { it.fetchThread(boardName, threadId, ChanConnector.CACHE_DEFAULT) }
                .onErrorResumeNext { throwable: Throwable -> fetchArchivesOrError(boardName, threadId, throwable).first(ErrorChanThread(ChanThread(boardName, threadId, Collections.emptyList()), throwable)) }
                .map(DeletedPosts::leaveOut)
                .flatMap { chanThread ->
                    if (onLoaded != null && chanThread !is ErrorChanThread && chanThread !is ArchivedChanThread && chanThread.posts.isNotEmpty()) {
                        onLoaded(chanThread)
                    }
                    val saving = shouldSave(boardName, threadId, opened).flatMap { save ->
                        when {
                            save -> cacheFetchedThread(boardName, threadId, size, chanThread)
                            chanThread is ArchivedChanThread ->
                                ArchivedPostTableConnection.removeThread(boardName, threadId).map { chanThread }
                            else -> Single.just(chanThread)
                        }
                    }
                    if (opened) finishAnyway(saving) else saving
                }
    }

    /** Opening a picture right away leaves the screen, but the viewer needs the saved thread. */
    private fun finishAnyway(saving: Single<ChanThread>): Single<ChanThread> {
        val shared = saving.cache()
        val finishing = shared.subscribe({}, { Log.e(TAG, "Could not save the thread", it) })
        return shared
    }

    private fun shouldSave(boardName: String, threadId: Long, opened: Boolean): Single<Boolean> {
        return if (opened || MimiUtil.historyEnabled(MimiApplication.instance)) {
            Single.just(true)
        } else {
            HistoryTableConnection.isSaved(boardName, threadId).onErrorReturnItem(false)
        }
    }

    private fun cacheFetchedThread(
        boardName: String,
        threadId: Long,
        previousSize: Int,
        chanThread: ChanThread
    ): Single<ChanThread> {
        if (chanThread.posts.isEmpty()) {
            if (chanThread is ErrorChanThread) {
                Log.d(TAG, "No cached posts available for /$boardName/$threadId", chanThread.error)
            }
            return Single.just(chanThread)
        }

        return HistoryTableConnection.keepLatest(SAVED_THREADS, boardName, threadId)
                .flatMap {
                    HistoryTableConnection.putHistory(
                            boardName,
                            threadId,
                            chanThread.posts[0],
                            chanThread.posts.size
                    )
                }
                .flatMap {
                    when {
                        chanThread is ErrorChanThread -> {
                            Log.d(TAG, "Error fetching thread: ${chanThread.error.localizedMessage}", chanThread.error)
                            Single.just(true)
                        }
                        chanThread.posts.size > previousSize -> {
                            if (chanThread is ArchivedChanThread) {
                                Log.d(TAG, "Thread has been archived")
                            } else {
                                Log.d(TAG, "Loading active thread from 4chan")
                            }
                            Log.d(TAG, "Putting thread into the database")
                            PostTableConnection.putThread(chanThread)
                        }
                        else -> Single.just(true)
                    }
                }
                .map { chanThread }
                .onErrorReturn {
                    Log.e(TAG, "Error caching /$boardName/$threadId", it)
                    chanThread
                }
    }

    private fun fetchArchivesOrError(boardName: String, threadId: Long, throwable: Throwable): Flowable<ChanThread> {
        if (NetworkError.from(throwable).kind != NetworkError.Kind.NOT_FOUND) {
            Log.e(TAG, "An exception occurred while trying to fetch thread [/$boardName/$threadId]")

            return PostTableConnection.fetchThread(boardName, threadId)
                    .map(PostTableConnection.mapDbPostsToChanThread(boardName, threadId))
                    .map {
                        ErrorChanThread(it, throwable) as ChanThread
                    }
                    .toFlowable()
        } else {

            val archivesManager = ArchivesManager(this)
            return archivesManager.thread(boardName, threadId)
                    // Removing the onErrorReturn() and the doOnError() calls may make the system more robust
                    // by passing exceptions through to the containing Rx stream which should turn it into
                    // an ErrorChanThread object by itself.
                    .onErrorReturn {
                        Log.e(TAG, "Could not fetch archive for /$boardName/$threadId", it)
                        // Report the original 404: the thread is gone, whatever the archive said.
                        ErrorChanThread(ChanThread(boardName, threadId, Collections.emptyList()), throwable)
                    }
                    .zipWith(ArchivedPostTableConnection.removeThread(boardName, threadId))
                    .flatMap { (a, _) ->
                        Single.just(a)
                    }
                    .flatMap {
                        if (it is ErrorChanThread) {
                            Log.w(TAG, "Passing error through")
                            Single.just(it as ChanThread)
                        } else {
                            ArchivedPostTableConnection.putThread(it as ArchivedChanThread)
                                    .map { _ -> it as ChanThread }
                        }
                    }
                    .doOnError { Single.just(ErrorChanThread(ChanThread(boardName, threadId, Collections.emptyList()), it)) }
                    .toFlowable()
        }
    }

    fun updateHistoryLastRead(boardName: String, threadId: Long, lastReadPosition: Int, unreadCount: Int): Single<Boolean> {
        return HistoryTableConnection.setLastRead(boardName, threadId, lastReadPosition, unreadCount.coerceAtLeast(0))
    }

    fun updateHistoryBookmark(boardName: String, threadId: Long, bookmarked: Boolean): Single<Boolean> {
        return HistoryTableConnection.setBookmark(boardName, threadId, bookmarked)
    }

    fun fetchCatalog(boardName: String): Single<ChanCatalog> {
        return request(boardName) { it.fetchCatalog(boardName) }
                .doOnSuccess { catalog ->
                    // Save a copy in the background; showing the board doesn't need to wait for it.
                    val copy = ChanCatalog()
                    copy.boardName = catalog.boardName
                    copy.posts = ArrayList(catalog.posts ?: emptyList())
                    val saving = CatalogTableConnection.replacePosts(copy)
                            .subscribe({}, { error -> Log.e(TAG, "Could not cache catalog /$boardName/", error) })
                }
                .onErrorResumeNext { error: Throwable ->
                    Log.w(TAG, "Could not refresh catalog /$boardName/; loading cached content", error)
                    CatalogTableConnection.fetchPosts(boardName)
                            .map(CatalogTableConnection.convertDbPostsToChanPosts())
                            .map { posts -> CachedCatalog(boardName, posts, error) as ChanCatalog }
                            .onErrorReturn { cacheError ->
                                Log.e(TAG, "Could not load cached catalog /$boardName/", cacheError)
                                CachedCatalog(boardName, emptyList(), error)
                            }
                }
    }

    fun fetchArchivedThread(boardName: String, threadId: Long, archive: Archive): Single<ArchivedChanThread> {
        if (archive.name == null || archive.domain == null) {
            return Single.just(ArchivedChanThread(boardName, threadId, Collections.emptyList(), "", ""))
        }

        val protocol = if (archive.https) "https" else "http"
        val domain = archive.domain
        val name = archive.name
        val url = String.format("%s://%s/_/api/chan/thread/?board=%s&num=%d", protocol, domain, boardName, threadId)
        Log.v(TAG, "Archive URL: $url")
        return request(boardName) { it.fetchArchivedThread(boardName, threadId, name, domain, url) }
    }

}
