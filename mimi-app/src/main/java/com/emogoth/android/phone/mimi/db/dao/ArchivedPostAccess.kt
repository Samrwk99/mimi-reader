package com.emogoth.android.phone.mimi.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import com.emogoth.android.phone.mimi.db.MimiDatabase
import com.emogoth.android.phone.mimi.db.models.ArchivedPost
import com.emogoth.android.phone.mimi.db.models.SavedThread
import io.reactivex.Flowable

@Dao
abstract class ArchivedPostAccess: BaseDao<ArchivedPost>() {
    @Query("SELECT * FROM ${MimiDatabase.ARCHIVED_POSTS_TABLE}")
    abstract fun getAll(): Flowable<List<ArchivedPost>>

    @Query("SELECT * FROM ${MimiDatabase.ARCHIVED_POSTS_TABLE} WHERE ${ArchivedPost.BOARD_NAME} = :boardName AND ${ArchivedPost.THREAD_ID} = :threadId")
    abstract fun getThread(boardName: String, threadId: Long): Flowable<List<ArchivedPost>>

    @Query("DELETE FROM ${MimiDatabase.ARCHIVED_POSTS_TABLE} WHERE ${ArchivedPost.BOARD_NAME} = :boardName AND ${ArchivedPost.THREAD_ID} = :threadId")
    abstract fun removeThread(boardName: String, threadId: Long)

    @Transaction
    open fun removeThreads(threads: List<SavedThread>) {
        threads.forEach { removeThread(it.boardName, it.threadId) }
    }

    @Query("DELETE FROM ${MimiDatabase.ARCHIVED_POSTS_TABLE}")
    abstract fun clear()
}