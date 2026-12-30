package com.emogoth.android.phone.mimi.util

import android.content.Context
import android.util.Log
import com.emogoth.android.phone.mimi.BuildConfig
import com.emogoth.android.phone.mimi.site.engine.SiteHttp
import io.reactivex.BackpressureStrategy
import io.reactivex.Flowable
import io.reactivex.FlowableSubscriber
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.schedulers.Schedulers
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.buffer
import okio.sink
import org.reactivestreams.Subscription
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs


/**
 * A queued download manager that keeps a strict concurrency limit and prioritizes files near the
 * currently visible gallery item.
 *
 *
 * @param concurrentDownloads the number of downloads to start
 * @property client the okhttp client to use for the downloads
 * @param downloadItems the list of items to download
 * @property app (optional) app context to determine if wifi is connected. If the context is non-null, wifi connectivity is used
 * @constructor Creates an empty group.
 */
class DownloadManager(
    private val client: OkHttpClient,
    downloadItems: List<DownloadItem>,
    concurrentDownloads: Int,
    private val app: Context? = null,
    initialPosition: Int = 0
) {
    companion object {
        val TAG = DownloadManager::class.java.simpleName
        const val BUFFER_SIZE = 64 * 1024L

        /** A stalled or dropped download is tried again this many times before showing an error. */
        const val MAX_AUTO_RETRIES = 2

        /** OkHttp needs about a second after a stall to notice that the connection itself is dead. */
        private const val AUTO_RETRY_DELAY_MILLIS = 1_500L
    }

    private val stateLock = Any()
    private val itemById = ConcurrentHashMap(downloadItems.associateBy { it.id })
    private val queue = GalleryDownloadQueue(downloadItems, concurrentDownloads, initialPosition)
    private val subscriberMap = ConcurrentHashMap<Long, Subscription>()
    private val callbackMap = ConcurrentHashMap<Long, DownloadListener>()
    /** Files the server says no longer exist, so they are not asked for again. */
    private val goneFiles = ConcurrentHashMap<Long, Throwable>()

    // Both are guarded by stateLock.
    private val autoRetries = HashMap<Long, Int>()
    private val waitingToRetry = HashSet<Long>()
    @Volatile
    private var destroyed = false

    fun start() {
        drainQueue()
    }

    fun prioritize(position: Int) {
        // Stop preloads that are now far from the visible item, so they don't hold up the one the
        // user is looking at. They go back in the queue.
        val abandoned = synchronized(stateLock) {
            if (destroyed) {
                return
            }
            queue.prioritize(position).mapNotNull { subscriberMap.remove(it) }
        }
        abandoned.forEach { it.cancel() }
        drainQueue()
    }

    /** Adds new files to the end. A file that is already in the list gets its new address. */
    fun update(items: List<DownloadItem>) {
        val outdated = synchronized(stateLock) {
            if (destroyed) {
                return
            }
            items.mapNotNull { item ->
                itemById[item.id] = item
                goneFiles.remove(item.id)
                autoRetries.remove(item.id)
                waitingToRetry.remove(item.id)
                queue.put(item)
                subscriberMap.remove(item.id)
            }
        }
        outdated.forEach { it.cancel() }
        drainQueue()
    }

    fun cancel(id: Long) {
        val subscription = synchronized(stateLock) {
            queue.remove(id)
            subscriberMap.remove(id)
        }
        subscription?.cancel()
        drainQueue()
    }

    fun addListener(id: Long, listener: DownloadListener): DownloadItem {
        val item = itemById[id] ?: return DownloadItem.empty()
        synchronized(stateLock) {
            if (destroyed) {
                return DownloadItem.empty()
            }
            callbackMap[item.id] = listener
            if (item.file.exists() && item.file.length() == 0L) {
                item.file.delete()
            }
            val gone = goneFiles[item.id]
            if (gone != null) {
                AndroidSchedulers.mainThread().scheduleDirect {
                    if (callbackMap[item.id] === listener) listener.onError(gone)
                }
                return item
            }
            autoRetries.remove(item.id)
            waitingToRetry.remove(item.id)
            queue.ensurePending(item)
        }

        // Existing files still pass through the scheduled downloader so the completion callback
        // cannot run before GalleryPage.bind() has stored the returned DownloadItem.
        drainQueue()
        return item
    }

    fun removeListener(id: Long, listener: DownloadListener) {
        // Another page may already be listening for this item.
        callbackMap.remove(id, listener)
    }

    fun retry(item: DownloadItem) {
        val subscription = synchronized(stateLock) {
            if (destroyed) {
                return
            }
            goneFiles.remove(item.id)
            autoRetries.remove(item.id)
            waitingToRetry.remove(item.id)
            queue.requeue(item)
            subscriberMap.remove(item.id)
        }
        subscription?.cancel()
        drainQueue()
    }

    private fun preloadEnabled(): Boolean {
        return app == null || MimiPrefs.preloadEnabled(app)
    }

    private fun drainQueue() {
        val abandoned: List<Subscription>
        val nextItems = synchronized(stateLock) {
            if (destroyed) {
                return
            }
            val preload = preloadEnabled()
            abandoned = queue.makeRoomForVisible(preload, callbackMap.keys).mapNotNull { subscriberMap.remove(it) }
            queue.takeAvailable(preload, callbackMap.keys)
        }
        abandoned.forEach { it.cancel() }
        for (item in nextItems) {
            createSubscriber(item)
        }
    }

    private fun createSubscriber(item: DownloadItem) {
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "Starting prioritized download for ${item.url}")
        }

        try {
            downloadToFile(client, item.url, item.file, item.expectedSize)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(object : FlowableSubscriber<Int> {
                        private var subscription: Subscription? = null

                        override fun onComplete() {
                            finishDownload(item, subscription, null)
                        }

                        override fun onSubscribe(s: Subscription) {
                            subscription = s
                            val cancel = synchronized(stateLock) {
                                if (destroyed || !queue.isActive(item.id)) {
                                    true
                                } else {
                                    subscriberMap[item.id] = s
                                    false
                                }
                            }
                            if (cancel) {
                                s.cancel()
                            } else {
                                s.request(Long.MAX_VALUE)
                            }
                        }

                        override fun onNext(progress: Int?) {
                            callbackMap[item.id]?.onBytesReceived(progress ?: 0)
                        }

                        override fun onError(error: Throwable?) {
                            finishDownload(
                                    item,
                                    subscription,
                                    error ?: Exception("Unknown download error")
                            )
                        }
                    })
        } catch (error: Throwable) {
            finishDownload(item, null, error)
        }
    }

    /** True when the download was cut short and will be started again shortly. */
    private fun retryLater(item: DownloadItem, error: Throwable): Boolean {
        val attempts = autoRetries[item.id] ?: 0
        if (destroyed || !error.mayPass() || attempts >= MAX_AUTO_RETRIES) {
            return false
        }
        autoRetries[item.id] = attempts + 1
        waitingToRetry.add(item.id)
        AndroidSchedulers.mainThread().scheduleDirect({
            val start = synchronized(stateLock) {
                // Skipped when something else has started it in the meantime.
                val waiting = !destroyed && waitingToRetry.remove(item.id)
                if (waiting) queue.ensurePending(item)
                waiting
            }
            if (start) drainQueue()
        }, AUTO_RETRY_DELAY_MILLIS, TimeUnit.MILLISECONDS)
        return true
    }

    private fun finishDownload(item: DownloadItem, subscription: Subscription?, error: Throwable?) {
        var retrying = false
        val listener = synchronized(stateLock) {
            val currentSubscription = subscriberMap[item.id]
            if (subscription != null && currentSubscription !== subscription) {
                return
            }
            subscriberMap.remove(item.id)
            queue.finished(item.id)
            if (error == null) {
                autoRetries.remove(item.id)
            } else if (error.isFileGone()) {
                goneFiles[item.id] = error
            } else {
                retrying = retryLater(item, error)
            }
            callbackMap[item.id]
        }

        if (error == null) {
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Finished download for ${item.url}")
            }
            listener?.onComplete()
        } else if (retrying) {
            Log.w(TAG, "Download interrupted; trying again: ${item.url}", error)
            listener?.onBytesReceived(0)
        } else {
            if (item.file.exists()) {
                item.file.delete()
            }
            listener?.onError(error)
        }
        drainQueue()
    }

    fun clear() {
        val subscriptions = synchronized(stateLock) {
            val current = subscriberMap.toMap()
            subscriberMap.clear()
            for (id in current.keys) {
                itemById[id]?.let { queue.requeue(it) }
            }
            current.values
        }
        subscriptions.forEach { it.cancel() }
    }

    fun destroy() {
        val subscriptions = synchronized(stateLock) {
            destroyed = true
            queue.clear()
            waitingToRetry.clear()
            callbackMap.clear()
            val current = subscriberMap.values.toList()
            subscriberMap.clear()
            current
        }
        subscriptions.forEach { it.cancel() }
    }
}

internal class GalleryDownloadQueue(
    downloadItems: List<DownloadItem>,
    concurrentDownloads: Int,
    initialPosition: Int = 0
) {
    companion object {
        /** Preload this many items either side of the visible one, not the whole thread. */
        const val PRELOAD_DISTANCE = 4
    }

    private val maxConcurrent = concurrentDownloads.coerceAtLeast(0)
    private val positions = downloadItems.mapIndexed { index, item -> item.id to index }.toMap(HashMap())
    private val itemsById = downloadItems.associateByTo(HashMap()) { it.id }
    private val pending = ArrayList(downloadItems.distinctBy { it.id })
    private val active = HashSet<Long>()
    private var focusPosition = normalizedPosition(initialPosition)

    init {
        reorderPending()
    }

    /** Adds [item] to the end, or replaces it where it is, and queues it. */
    @Synchronized
    fun put(item: DownloadItem) {
        positions.getOrPut(item.id) { positions.size }
        itemsById[item.id] = item
        requeue(item)
    }

    /** Returns the active items that are now out of range; they are pending again. */
    @Synchronized
    fun prioritize(position: Int): List<Long> {
        focusPosition = normalizedPosition(position)
        val abandoned = active.filter { distance(it) > PRELOAD_DISTANCE }
        for (id in abandoned) {
            itemsById[id]?.let { requeue(it) }
        }
        reorderPending()
        return abandoned
    }

    @Synchronized
    fun takeAvailable(preloadEnabled: Boolean, requestedIds: Set<Long>): List<DownloadItem> {
        val extraSlot = if (active.size == maxConcurrent && maxConcurrent > 0
                && visibleIsWaiting(preloadEnabled, requestedIds)) 1 else 0
        val availableSlots = (maxConcurrent - active.size).coerceAtLeast(extraSlot)
        if (availableSlots == 0) {
            return emptyList()
        }

        val selected = pending
                .asSequence()
                .filter {
                    requestedIds.contains(it.id) ||
                            (preloadEnabled && distance(it.id) <= PRELOAD_DISTANCE)
                }
                .take(availableSlots)
                .toList()
        if (selected.isEmpty()) {
            return emptyList()
        }

        val selectedIds = selected.mapTo(HashSet()) { it.id }
        pending.removeAll { selectedIds.contains(it.id) }
        active.addAll(selectedIds)
        return selected
    }

    /**
     * The item on screen never waits for its neighbours. It may use one slot more than the limit
     * and, if that is taken as well, the furthest neighbour gives its slot up and is queued again.
     */
    @Synchronized
    fun makeRoomForVisible(preloadEnabled: Boolean, requestedIds: Set<Long>): List<Long> {
        if (!visibleIsWaiting(preloadEnabled, requestedIds) || active.size <= maxConcurrent) {
            return emptyList()
        }
        val abandoned = active.sortedByDescending { distance(it) }.take(active.size - maxConcurrent)
        for (id in abandoned) {
            itemsById[id]?.let { requeue(it) }
        }
        return abandoned
    }

    private fun visibleIsWaiting(preloadEnabled: Boolean, requestedIds: Set<Long>): Boolean {
        val visible = pending.firstOrNull { distance(it.id) == 0 } ?: return false
        return preloadEnabled || requestedIds.contains(visible.id)
    }

    @Synchronized
    fun ensurePending(item: DownloadItem) {
        if (!active.contains(item.id) && pending.none { it.id == item.id }) {
            pending.add(item)
            reorderPending()
        }
    }

    @Synchronized
    fun requeue(item: DownloadItem) {
        active.remove(item.id)
        pending.removeAll { it.id == item.id }
        pending.add(item)
        reorderPending()
    }

    @Synchronized
    fun finished(id: Long) {
        active.remove(id)
    }

    @Synchronized
    fun remove(id: Long) {
        active.remove(id)
        pending.removeAll { it.id == id }
    }

    @Synchronized
    fun isActive(id: Long): Boolean = active.contains(id)

    @Synchronized
    fun clear() {
        active.clear()
        pending.clear()
    }

    private fun distance(id: Long): Int = abs((positions[id] ?: Int.MAX_VALUE) - focusPosition)

    private fun normalizedPosition(position: Int): Int {
        if (positions.isEmpty()) {
            return 0
        }
        return position.coerceIn(0, positions.size - 1)
    }

    private fun reorderPending() {
        pending.sortWith(
                compareBy<DownloadItem> {
                    distance(it.id)
                }.thenBy {
                    val position = positions[it.id] ?: Int.MAX_VALUE
                    if (position >= focusPosition) 0 else 1
                }.thenBy { positions[it.id] ?: Int.MAX_VALUE }
        )
    }
}

fun downloadToFile(
    client: OkHttpClient,
    url: String,
    file: File?,
    expectedSize: Long = -1L
): Flowable<Int> {
    return Flowable.create({ emitter ->
        val existingFileIsComplete = file != null && file.exists() && file.length() > 0L &&
                (expectedSize <= 0L || file.length() == expectedSize)
        if (existingFileIsComplete) {
            // Keeps recently viewed files at the front when the gallery cache is trimmed.
            file.setLastModified(System.currentTimeMillis())
            emitter.onComplete()
            return@create
        }
        if (file != null && file.exists()) {
            file.delete()
        }

        // A unique name, so a cancelled download still cleaning up can't delete its replacement.
        val partialFile = file?.let { File(it.parentFile, "${it.name}.${System.nanoTime()}.part") }

        val req = Request.Builder().url(url).get().build()
        val call = client.newCall(req)
        emitter.setCancellable { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                emitter.tryOnError(e)
            }

            @Throws(IOException::class)
            override fun onResponse(call: Call, response: Response) {
                var completed = false
                var failure: Exception? = null
                try {
                    response.use {
                        MediaPageException.of(response, url)?.let { throw it }
                        if (!response.isSuccessful) {
                            throw MediaDownloadHttpException(response.code, url)
                        }
                        val body = response.body
                                ?: throw IllegalStateException("Response from $url returned an empty body")
                        if (file == null || partialFile == null) {
                            throw IllegalStateException("Could not write to file; File object is null")
                        }

                        val contentLength = body.contentLength()
                        val source = body.source()
                        partialFile.parentFile?.mkdirs()
                        var totalBytes = 0L
                        var lastProgress = -1
                        partialFile.sink().buffer().use { sink ->
                            while (!emitter.isCancelled) {
                                val count = source.read(sink.buffer, DownloadManager.BUFFER_SIZE)
                                if (count == -1L) break
                                sink.emitCompleteSegments()

                                totalBytes += count
                                val progressLength = if (expectedSize > 0L) expectedSize else contentLength
                                if (progressLength > 0L) {
                                    val progress = ((totalBytes.toFloat() / progressLength) * 100)
                                            .toInt()
                                            .coerceIn(0, 100)
                                    if (progress != lastProgress) {
                                        lastProgress = progress
                                        emitter.onNext(progress)
                                    }
                                }
                            }
                        }

                        if (emitter.isCancelled) return
                        if (totalBytes <= 0L) {
                            throw NoSuchFileException(file, null, "Wrote a 0-byte file")
                        }
                        if (contentLength > 0L && totalBytes != contentLength) {
                            throw IOException("Incomplete download from $url: expected $contentLength bytes, received $totalBytes")
                        }
                        if (expectedSize > 0L && totalBytes != expectedSize) {
                            throw MediaSizeException("Unexpected download size from $url: expected $expectedSize bytes, received $totalBytes")
                        }
                        if (!partialFile.renameTo(file)) {
                            throw IOException("Could not finalize download to ${file.absolutePath}")
                        }
                        completed = true
                    }
                } catch (e: Exception) {
                    failure = e
                } finally {
                    if (!completed) {
                        partialFile?.delete()
                    }
                }
                // Terminal callbacks may immediately retry this same file. Close streams and
                // remove failed partials first, never after releasing the subscriber/queue slot.
                val error = failure
                if (error != null) {
                    emitter.tryOnError(error)
                } else if (completed) {
                    emitter.onComplete()
                }
            }
        })
    }, BackpressureStrategy.BUFFER)
}

/** Deletes the least recently used gallery files once they take up more than [maxBytes]. */
internal fun trimGalleryCache(directory: File, maxBytes: Long, nowMillis: Long = System.currentTimeMillis()) {
    val files = directory.listFiles { file -> file.isFile }?.toList() ?: return
    val (partial, complete) = files.partition { it.name.endsWith(".part") }
    // Partial files are only left behind when the app is killed; a recent one may be in use.
    partial.filter { nowMillis - it.lastModified() > STALE_PARTIAL_MILLIS }.forEach { it.delete() }

    var total = 0L
    for (file in complete.sortedByDescending { it.lastModified() }) {
        total += file.length()
        if (total > maxBytes) {
            file.delete()
        }
    }
}

private const val STALE_PARTIAL_MILLIS = 60 * 60 * 1000L

class MediaDownloadHttpException(val statusCode: Int, url: String) :
        IOException("HTTP $statusCode while downloading $url")

/** The site sent something else where the file should be. [gone] when that means it has lost the file. */
class MediaPageException(val gone: Boolean, url: String) : IOException("Not the file itself: $url") {
    companion object {
        private const val PEEK = 256L * 1024
        private val PAGES = listOf("text/html", "application/xhtml+xml", "application/json")
        private val NOT_FOUND_PICTURE = Regex("404|not-?_?found|missing|deleted|removed", RegexOption.IGNORE_CASE)
        private val STORE_LACKS_IT = Regex("<Code>(?:NoSuchKey|AccessDenied)</Code>")

        /**
         * Null when [response] can be the file at [asked]. Instead of saying 404, some sites send visitors to
         * their front page, show a page or a picture that says so, or keep files in a store that
         * calls everything it doesn't have forbidden.
         */
        @JvmStatic
        fun of(response: Response, asked: String): MediaPageException? {
            val shown = response.request.url
            val name = asked.toHttpUrl().pathSegments.last()
            val type = response.header("Content-Type").orEmpty().trim().lowercase()
            if (response.code == 403) {
                val lost = "xml" in type && STORE_LACKS_IT.containsMatchIn(response.peekBody(PEEK).string())
                return if (lost) MediaPageException(true, asked) else null
            }
            if (!response.isSuccessful) return null
            if (shown.pathSegments.last() != name && NOT_FOUND_PICTURE.containsMatchIn(shown.pathSegments.last())) {
                return MediaPageException(true, asked)
            }
            if (PAGES.none(type::startsWith) || name.substringAfterLast('.').lowercase() in setOf("html", "htm", "json")) return null
            return MediaPageException(SiteHttp.saysNotFound(shown, response.peekBody(PEEK).string()), asked)
        }
    }
}

/** The whole file arrived but isn't the one the thread describes, so fetching it again won't help. */
class MediaSizeException(message: String) : IOException(message)

/** True for dropped connections and server hiccups, which are worth another try. */
internal fun Throwable.mayPass(): Boolean = when (this) {
    is MediaDownloadHttpException -> statusCode == 408 || statusCode >= 500
    is MediaSizeException, is MediaPageException -> false
    else -> this is IOException
}

/** True when the file was deleted from the server, so trying again won't help. */
fun Throwable.isFileGone(): Boolean = this is MediaDownloadHttpException && (statusCode == 404 || statusCode == 410) ||
        this is MediaPageException && gone

data class DownloadItem(
    val id: Long,
    val url: String,
    val thumbUrl: String,
    val width: Int,
    val height: Int,
    val file: File,
    val saveFileName: String,
    val expectedSize: Long = -1L
) {
    companion object {
        fun empty(): DownloadItem {
            return DownloadItem(-1, "", "", 0, 0, File(""), "")
        }
    }
}

interface DownloadListener {
    fun onBytesReceived(progress: Int)
    fun onComplete()
    fun onError(t: Throwable)
}
