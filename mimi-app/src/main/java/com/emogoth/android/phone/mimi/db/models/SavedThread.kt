package com.emogoth.android.phone.mimi.db.models

import androidx.room.ColumnInfo
import com.emogoth.android.phone.mimi.site.BoardName

/** A thread with something saved on the phone, without what was saved. */
data class SavedThread(
        @ColumnInfo(name = "board") val boardName: String,
        @ColumnInfo(name = "thread") val threadId: Long) {
    val key: Long get() = BoardName.threadKey(boardName, threadId)
}
