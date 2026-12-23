package com.emogoth.android.phone.mimi.autorefresh

import android.content.Context
import android.util.Log
import androidx.work.RxWorker
import androidx.work.WorkerParameters
import com.emogoth.android.phone.mimi.db.RefreshQueueTableConnection
import io.reactivex.Flowable
import io.reactivex.Single

/** Checks every live bookmark in one wake-up while the app is in the background. */
class RefreshWorker(appContext: Context, workerParams: WorkerParameters) : RxWorker(appContext, workerParams) {

    override fun createWork(): Single<Result> {
        val refresher = ThreadRefresher()
        return RefreshQueueTableConnection.fetchAllItems()
                .flatMap { items ->
                    Flowable.fromIterable(items.filterNot { it.threadRemoved })
                            .concatMapSingle { refresher.refresh(it) }
                            .reduce(ThreadRefresher.Result()) { total, result ->
                                ThreadRefresher.Result(
                                        total.newPosts + result.newPosts,
                                        total.newReplies + result.newReplies)
                            }
                }
                .flatMap { RefreshNotification.show(it) }
                .map { Result.success() }
                .onErrorReturn {
                    Log.e(LOG_TAG, "Error refreshing bookmarks", it)
                    Result.success()
                }
                .doOnSuccess { RefreshScheduler2.instance.scheduleBackgroundRefresh() }
    }

    companion object {
        private const val LOG_TAG = "RefreshWorker"
    }
}
