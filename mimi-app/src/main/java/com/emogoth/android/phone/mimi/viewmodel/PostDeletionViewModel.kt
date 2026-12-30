package com.emogoth.android.phone.mimi.viewmodel

import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.emogoth.android.phone.mimi.app.MimiApplication
import com.emogoth.android.phone.mimi.db.PostTableConnection
import com.emogoth.android.phone.mimi.db.UserPostTableConnection
import com.emogoth.android.phone.mimi.site.DeletedPosts
import com.emogoth.android.phone.mimi.site.PostDeletion
import com.emogoth.android.phone.mimi.site.Sites
import com.emogoth.android.phone.mimi.site.engine.Captcha
import com.emogoth.android.phone.mimi.site.engine.CaptchaAnswer
import com.emogoth.android.phone.mimi.site.engine.CaptchaWantedException
import com.emogoth.android.phone.mimi.util.PostPassword
import io.reactivex.Single
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.schedulers.Schedulers

/** Deletes one post, and carries on when the phone is turned or the screen is left. */
class PostDeletionViewModel : ViewModel() {
    sealed class State {
        object Asking : State()
        object Working : State()

        /** [note] says why it is asked again. */
        class Question(val captcha: Captcha, val note: String?) : State()
        class Failed(val error: Throwable) : State()
        object Done : State()
    }

    private val _state = MutableLiveData<State>(State.Asking)
    private var deletion: PostDeletion? = null
    private var boardName = ""
    private var threadId = 0L
    private var postId = 0L

    val state: LiveData<State> get() = _state

    fun open(boardName: String, threadId: Long, postId: Long, postedAt: Long) {
        if (deletion != null) return
        this.boardName = boardName
        this.threadId = threadId
        this.postId = postId
        deletion = PostDeletion(Sites.of(boardName), boardName, threadId, postId, PostPassword.get(MimiApplication.instance), postedAt)
    }

    /** Asks the site what it wants first, and deletes at once when that is nothing. */
    fun start(note: String? = null) = work { deletion ->
        val captcha = deletion.captcha()
        if (captcha == Captcha.None) finish(deletion, null) else State.Question(captcha, note)
    }

    fun answer(answer: CaptchaAnswer) = work { finish(it, answer) }

    /** The question is on screen now, and must not appear twice. */
    fun questionShown() {
        _state.value = State.Asking
    }

    private fun finish(deletion: PostDeletion, answer: CaptchaAnswer?): State {
        try {
            if (!deletion.run(answer)) return State.Question(deletion.captcha(), ONCE_MORE)
        } catch (e: CaptchaWantedException) {
            val captcha = deletion.captcha()
            if (captcha == Captcha.None) throw e
            return State.Question(captcha, e.message)
        }
        forget()
        return State.Done
    }

    /** Also when nobody is looking any more, because the post really is gone. */
    private fun forget() {
        DeletedPosts.add(boardName, postId)
        try {
            UserPostTableConnection.removePost(boardName, threadId, postId).blockingGet()
            if (postId != threadId) PostTableConnection.removePost(boardName, threadId, postId).blockingGet()
        } catch (e: RuntimeException) {
            Log.e(LOG_TAG, "Could not remove a deleted post from storage", e)
        }
    }

    private fun work(work: (PostDeletion) -> State) {
        val deletion = deletion ?: return
        if (_state.value == State.Working) return
        _state.value = State.Working
        val working = Single.fromCallable { work(deletion) }
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe({ _state.value = it }, {
                    Log.w(LOG_TAG, "Could not delete a post", it)
                    _state.value = State.Failed(it)
                })
    }

    private companion object {
        const val LOG_TAG = "PostDeletion"
        const val ONCE_MORE = "Not deleted yet. The site needs one more captcha to try the other form of your password."
    }
}
