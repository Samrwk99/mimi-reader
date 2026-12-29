package com.emogoth.android.phone.mimi.viewmodel

import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.emogoth.android.phone.mimi.db.UserPostTableConnection
import com.emogoth.android.phone.mimi.fourchan.PostingProtocol
import com.emogoth.android.phone.mimi.site.EarlierPostException
import com.emogoth.android.phone.mimi.site.NotPostedException
import com.emogoth.android.phone.mimi.site.PostAttempt
import com.emogoth.android.phone.mimi.site.PostCheck
import com.emogoth.android.phone.mimi.site.PostLookalikeException
import com.emogoth.android.phone.mimi.site.PostUncheckedException
import com.emogoth.android.phone.mimi.site.SentFile
import com.emogoth.android.phone.mimi.site.engine.PostUnconfirmedException
import com.emogoth.android.phone.mimi.util.ReplyDrafts
import io.reactivex.Single
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.schedulers.Schedulers
import java.io.File
import java.io.IOException

/** One user-confirmed attempt, retained across view/activity recreation. */
class PostSubmissionViewModel : ViewModel() {
    class State(
            @JvmField val sending: Boolean,
            /** The site gave no clear answer, and the app is looking for the post. */
            @JvmField val checking: Boolean = false,
            @JvmField val receipt: PostingProtocol.Receipt? = null,
            @JvmField val error: Throwable? = null,
            /** An earlier, unclear post was looked for and isn't there, so this one can go. */
            @JvmField val mayGo: Boolean = false)

    /** What the user wrote, and where. */
    class Text(val boardName: String, val threadId: Long, val subject: String, val comment: String, val files: List<File>)

    var check = PostCheck()

    private val _state = MutableLiveData(State(false))
    private var newest: Single<Long>? = null
    private var closed = false
    private var sent: Text? = null

    val state: LiveData<State> get() = _state
    val isSending: Boolean get() = _state.value?.sending == true

    /** The newest post there was when the form was opened, once that is known. */
    @Volatile
    var known = 0L
        private set

    /** Notes which posts are there already. None of those can be the one about to be written. */
    fun open(boardName: String, threadId: Long, known: Long) {
        if (newest != null) return
        val lookup = if (known > 0) Single.just(known) else Single.fromCallable { PostCheck.newestKnown(boardName, threadId) }
        newest = lookup.subscribeOn(Schedulers.io()).onErrorReturnItem(0L).doOnSuccess { this.known = it }
                .cache().also { val looking = it.subscribe({}, {}) }
    }

    /** Finishes at once, for a post whose number is known. */
    fun finish(receipt: PostingProtocol.Receipt) = run(false) { receipt }

    fun submit(text: Text, operation: Single<PostingProtocol.Receipt>) {
        if (isSending) return
        sent = text
        run(false) { send(text, operation) }
    }

    /** Something was sent on the site's own page, but not whether it arrived. The user may have seen that. */
    fun lookFor(text: Text) = run(true) {
        val attempt = attemptOf(text)
        PostCheck.remember(attempt)
        try {
            check.settle(attempt)
        } catch (e: NotPostedException) {
            throw PostUncheckedException(e)
        }
    }

    /** The app was closed in the middle of sending this. */
    fun interrupted(text: Text, known: Long) {
        if (PostCheck.unclear(text.boardName, text.threadId) == null) {
            // The files can be large, and names and sizes will do.
            PostCheck.remember(PostAttempt(text.boardName, text.threadId, text.subject, text.comment,
                    text.files.map { SentFile(it.name, it.length(), null) }, known))
        }
    }

    /** Looks for an earlier post that may have arrived after all, before the user sends again. */
    fun recheck(text: Text) {
        val earlier = PostCheck.unclear(text.boardName, text.threadId) ?: return
        run(true) {
            val found = try {
                check.look(earlier)
            } catch (e: IOException) {
                throw PostUncheckedException(e)
            } catch (e: retrofit2.HttpException) {
                throw PostUncheckedException(e)
            }
            when {
                found == null -> null
                !found.certain -> throw PostLookalikeException(earlier, found.post)
                earlier.says(text.subject, text.comment) -> PostCheck.receipt(earlier, found.post)
                else -> throw EarlierPostException(earlier, found.post)
            }
        }
    }

    private fun attemptOf(text: Text): PostAttempt {
        val known = newest?.blockingGet() ?: 0L
        val earlier = PostCheck.unclear(text.boardName, text.threadId)
        return PostAttempt(text.boardName, text.threadId, text.subject, text.comment, text.files.map(SentFile::of),
                if (earlier == null) known else minOf(known, earlier.after)).also { if (earlier != null) it.notMine += earlier.notMine }
    }

    private fun send(text: Text, operation: Single<PostingProtocol.Receipt>): PostingProtocol.Receipt {
        val earlier = PostCheck.unclear(text.boardName, text.threadId)
        val attempt = attemptOf(text)
        // From here on, until the site says otherwise.
        PostCheck.remember(attempt)
        try {
            return operation.blockingGet()
        } catch (wrapped: RuntimeException) {
            // Waiting for the result wraps everything that isn't a RuntimeException.
            val error = if (wrapped.javaClass == RuntimeException::class.java) wrapped.cause ?: wrapped else wrapped
            if (PostCheck.mayHaveArrived(error)) {
                Log.w(LOG_TAG, "Looking for the post, because the site didn't confirm it", error)
                _state.postValue(State(true, checking = true))
                return check.settle(attempt, (error as? PostUnconfirmedException)?.said.orEmpty())
            }
            if (earlier == null) PostCheck.forget(text.boardName, text.threadId) else PostCheck.remember(earlier)
            if (earlier != null && PostCheck.soundsRepeated(error)) {
                val found = runCatching { check.look(earlier) }.getOrNull()
                if (found?.certain == true) return PostCheck.receipt(earlier, found.post)
            }
            throw error
        }
    }

    /** Null as an outcome means that a new post may be sent. */
    private fun run(checking: Boolean, work: () -> PostingProtocol.Receipt?) {
        if (isSending) return
        _state.value = State(true, checking)
        val sending = Single.fromCallable { listOf(work()) }
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe({ (receipt) ->
                    if (closed && receipt != null) finishWithoutForm(receipt)
                    _state.value = State(false, receipt = receipt, mayGo = receipt == null)
                },
                        { error -> _state.value = State(false, error = error) })
    }

    /** The user has left, and has to find the post marked as theirs and an empty form. */
    private fun finishWithoutForm(receipt: PostingProtocol.Receipt) {
        val text = sent ?: return
        PostCheck.forget(text.boardName, text.threadId)
        ReplyDrafts.forget(text.boardName, text.threadId)
        UserPostTableConnection.addPost(text.boardName, receipt.thread, receipt.post)
                .subscribeOn(Schedulers.io())
                .subscribe({}, { Log.e(LOG_TAG, "Could not remember the post", it) })
    }

    fun consume() {
        _state.value = State(false)
    }

    /** A post that is on its way isn't stopped, because then nobody would know whether it arrived. */
    override fun onCleared() {
        closed = true
    }

    private companion object {
        const val LOG_TAG = "PostSubmission"
    }
}
