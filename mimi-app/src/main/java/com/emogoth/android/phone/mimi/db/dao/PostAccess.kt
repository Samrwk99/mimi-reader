package com.emogoth.android.phone.mimi.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import com.emogoth.android.phone.mimi.db.MimiDatabase
import com.emogoth.android.phone.mimi.db.models.Post
import com.emogoth.android.phone.mimi.db.models.SavedThread
import io.reactivex.Flowable

@Dao
abstract class PostAccess : BaseDao<Post>() {
    @Query("SELECT * FROM ${MimiDatabase.POSTS_TABLE}")
    abstract fun getAll(): Flowable<List<Post>>

    // The + makes SQLite look threads up by number. A whole board would be far more rows to check.
    @Query("SELECT * FROM ${MimiDatabase.POSTS_TABLE} WHERE ${Post.THREAD_ID} = :threadId AND +${Post.BOARD_NAME} = :boardName")
    abstract fun getThread(boardName: String, threadId: Long): Flowable<List<Post>>

    @Query("SELECT ${Post.BOARD_NAME} AS board, ${Post.THREAD_ID} AS thread FROM ${MimiDatabase.POSTS_TABLE} WHERE ${Post.THREAD_ID} = ${Post.POST_ID}")
    abstract fun getThreads(): List<SavedThread>

    @Query("DELETE FROM ${MimiDatabase.POSTS_TABLE} WHERE ${Post.THREAD_ID} = :threadId AND +${Post.BOARD_NAME} = :boardName")
    abstract fun deleteThread(boardName: String, threadId: Long)

    @Transaction
    open fun deleteThreads(threads: List<SavedThread>) {
        threads.forEach { deleteThread(it.boardName, it.threadId) }
    }

    @Query("DELETE FROM ${MimiDatabase.POSTS_TABLE}")
    abstract fun clear()

    @Transaction
    open fun replaceThread(boardName: String, threadId: Long, posts: List<Post>): List<Long> {
        deleteThread(boardName, threadId)
        return insert(posts)
    }
}
