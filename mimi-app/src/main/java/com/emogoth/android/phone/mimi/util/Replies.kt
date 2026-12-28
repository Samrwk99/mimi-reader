package com.emogoth.android.phone.mimi.util

import android.os.Bundle

/** Unsent replies, kept while the app runs so that closing a thread doesn't lose what was written. */
object ReplyDrafts {
    private const val MOST = 30

    private val drafts = object : LinkedHashMap<String, Bundle>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bundle>?) = size > MOST
    }

    @JvmStatic
    fun keep(boardName: String, threadId: Long, form: Bundle) {
        drafts["$boardName/$threadId"] = Bundle(form)
    }

    /** For a form that Android saved before it closed the app. */
    @JvmStatic
    fun restore(boardName: String, threadId: Long, form: Bundle) {
        if ("$boardName/$threadId" !in drafts) keep(boardName, threadId, form)
    }

    @JvmStatic
    fun find(boardName: String, threadId: Long): Bundle? = drafts["$boardName/$threadId"]?.let(::Bundle)

    @JvmStatic
    fun forget(boardName: String, threadId: Long) {
        drafts.remove("$boardName/$threadId")
    }
}

/** "Reply" chosen on a board. The thread opens first, and shows the reply form once it's there. */
object PendingReply {
    private var thread: String? = null

    @JvmStatic
    fun ask(boardName: String, threadId: Long) {
        thread = "$boardName/$threadId"
    }

    @JvmStatic
    fun cancel() {
        thread = null
    }

    /** For the thread now on screen. If it's another one, the user has moved on and it's off. */
    @JvmStatic
    fun take(boardName: String, threadId: Long): Boolean {
        val wanted = thread == "$boardName/$threadId"
        thread = null
        return wanted
    }
}
