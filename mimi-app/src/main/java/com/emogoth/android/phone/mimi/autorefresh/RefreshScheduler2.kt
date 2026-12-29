package com.emogoth.android.phone.mimi.autorefresh

import android.annotation.SuppressLint
import android.util.Log
import androidx.work.*
import com.emogoth.android.phone.mimi.app.MimiApplication
import com.emogoth.android.phone.mimi.db.HistoryTableConnection
import com.emogoth.android.phone.mimi.db.RefreshQueueTableConnection
import com.emogoth.android.phone.mimi.db.models.QueueItem
import com.emogoth.android.phone.mimi.util.MimiPrefs
import io.reactivex.Single
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import java.util.concurrent.TimeUnit

/**
 * Keeps threads up to date. While the app is open a timer checks one queued thread at a time. In
 * the background a job checks every bookmark in one wake-up.
 */
@SuppressLint("CheckResult")
class RefreshScheduler2 private constructor() {
    private val refresher by lazy { ThreadRefresher() }
    private var foregroundLoop: Disposable? = null

    @Synchronized
    fun foreground() {
        workManager().cancelAllWorkByTag(REFRESH_WORKER_TAG)
        foregroundLoop?.dispose()
        foregroundLoop = Single.defer { nextTick() }
                .subscribeOn(Schedulers.io())
                .onErrorReturn {
                    Log.e(LOG_TAG, "Error refreshing thread", it)
                    false
                }
                .repeat()
                .subscribe()
    }

    @Synchronized
    fun background() {
        foregroundLoop?.dispose()
        foregroundLoop = null
        workManager().cancelAllWorkByTag(REFRESH_WORKER_TAG)
        RefreshQueueTableConnection.keepOnlyBookmarks()
                .subscribe({ scheduleBackgroundRefresh() }, {
                    Log.e(LOG_TAG, "Error preparing the background refresh", it)
                })
    }

    /** Reads the interval every time, so a change in settings applies straight away. */
    private fun nextTick(): Single<Boolean> {
        val seconds = MimiPrefs.refreshInterval()
        if (seconds <= 0) {
            return Single.timer(DISABLED_RECHECK_SECONDS, TimeUnit.SECONDS).map { false }
        }
        return Single.timer(seconds.toLong(), TimeUnit.SECONDS).flatMap { refreshOldest(seconds * 1000L) }
    }

    private fun refreshOldest(intervalMillis: Long): Single<Boolean> {
        if (!MimiPrefs.networkConnected(MimiApplication.instance)) {
            return Single.just(false)
        }
        return RefreshQueueTableConnection.nextItem()
                .toSingle(QueueItem())
                .flatMap { item ->
                    val justChecked = System.currentTimeMillis() - item.lastRefresh < intervalMillis
                    if (item.threadId <= 0 || justChecked) {
                        Single.just(false)
                    } else {
                        refresher.refresh(item).map { true }
                    }
                }
    }

    internal fun scheduleBackgroundRefresh() {
        val seconds = MimiPrefs.backgroundRefreshInterval()
        if (seconds <= 0) {
            return
        }
        RefreshQueueTableConnection.nextItem()
                .toSingle(QueueItem())
                .subscribeOn(Schedulers.io())
                .subscribe({ item ->
                    // Nothing left to watch means nothing to wake the phone for.
                    if (item.threadId > 0 && MimiApplication.instance.background) {
                        workManager().enqueue(backgroundRequest(seconds.toLong()))
                    }
                }, { Log.e(LOG_TAG, "Error scheduling the background refresh", it) })
    }

    private fun backgroundRequest(delaySeconds: Long): OneTimeWorkRequest {
        return OneTimeWorkRequestBuilder<RefreshWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .addTag(REFRESH_WORKER_TAG)
                .build()
    }

    private fun workManager() = WorkManager.getInstance(MimiApplication.instance.applicationContext)

    companion object {
        private const val LOG_TAG = "RefreshScheduler(2)"
        private const val DISABLED_RECHECK_SECONDS = 10L

        // A thread that never loads would otherwise be waited for as long as the app runs.
        private const val LOADING_MINUTES = 2L

        const val REFRESH_WORKER_TAG = "refresh_worker_tag"

        val instance = RefreshScheduler2()

        /** Queues a thread that is on screen or bookmarked. Does nothing if it is already queued. */
        @JvmStatic
        @SuppressLint("CheckResult")
        fun addThread(boardName: String, threadId: Long) {
            RefreshQueueTableConnection.fetchItem(boardName, threadId)
                    .onErrorReturn { QueueItem() } // not queued yet
                    .subscribeOn(Schedulers.io())
                    .observeOn(Schedulers.io())
                    .flatMap { queued ->
                        if (queued.queueId >= 0) {
                            Single.just(true)
                        } else {
                            // Waits for the history row, which appears once the thread has loaded.
                            HistoryTableConnection.fetchPost(boardName, threadId).timeout(LOADING_MINUTES, TimeUnit.MINUTES).flatMap { history ->
                                val historyId = history.id
                                if (historyId == null) {
                                    Single.just(false)
                                } else {
                                    RefreshQueueTableConnection.addItem(boardName, historyId, history.threadSize, 0, history.lastAccess)
                                }
                            }
                        }
                    }
                    .subscribe({}, { Log.e(LOG_TAG, "Error queueing /$boardName/$threadId", it) })
        }

        @JvmStatic
        @SuppressLint("CheckResult")
        fun removeThread(boardName: String, threadId: Long) {
            RefreshQueueTableConnection.removeItem(boardName, threadId)
                    .subscribeOn(Schedulers.io())
                    .subscribe({}, { Log.e(LOG_TAG, "Error removing /$boardName/$threadId from the queue", it) })
        }
    }
}
