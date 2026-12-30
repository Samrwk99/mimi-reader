package com.emogoth.android.phone.mimi.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import com.emogoth.android.phone.mimi.db.MimiDatabase
import com.emogoth.android.phone.mimi.db.models.Post
import com.emogoth.android.phone.mimi.db.models.SavedThread
import com.emogoth.android.phone.mimi.db.models.ThreadVersion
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

    @Query("DELETE FROM ${MimiDatabase.POSTS_TABLE} WHERE ${Post.THREAD_ID} = :threadId AND ${Post.POST_ID} = :postId AND +${Post.BOARD_NAME} = :boardName")
    abstract fun deletePost(boardName: String, threadId: Long, postId: Long): Int

    @Transaction
    open fun deleteThreads(threads: List<SavedThread>) {
        threads.forEach { deleteThread(it.boardName, it.threadId) }
    }

    @Query("DELETE FROM ${MimiDatabase.POSTS_TABLE}")
    abstract fun clear()

    @Query("SELECT * FROM ${MimiDatabase.POSTS_TABLE} WHERE ${Post.THREAD_ID} = :threadId AND +${Post.BOARD_NAME} = :boardName ORDER BY ${Post.ID}")
    abstract fun getThreadNow(boardName: String, threadId: Long): List<Post>

    /**
     * Changes whenever posts are added or removed. Screens watch this instead of the posts, because
     * every open thread is asked again when any other one is saved.
     */
    @Query("SELECT COUNT(*) AS size, COALESCE(SUM(${Post.ID}), 0) AS ids FROM ${MimiDatabase.POSTS_TABLE} WHERE ${Post.THREAD_ID} = :threadId AND +${Post.BOARD_NAME} = :boardName")
    abstract fun watchVersion(boardName: String, threadId: Long): Flowable<ThreadVersion>

    /**
     * Saves only what is different from the saved copy. That is normally a few new posts at the
     * end, or nothing at all, while writing a long thread again takes longer than downloading it.
     */
    @Transaction
    open fun saveThread(boardName: String, threadId: Long, posts: List<Post>): Boolean {
        val saved = getThreadNow(boardName, threadId)
        if (saved.isEmpty() || saved.size > posts.size || saved.indices.any { saved[it].postId != posts[it].postId }) {
            if (saved.isNotEmpty()) deleteThread(boardName, threadId)
            return insert(posts).all { it > 0 }
        }
        val changed = saved.indices.filterNot { saved[it].hasSameContent(posts[it]) }
                .map { index -> posts[index].also { it.id = saved[index].id } }
        if (changed.isNotEmpty()) update(changed)
        return posts.size == saved.size || insert(posts.subList(saved.size, posts.size)).all { it > 0 }
    }
}
