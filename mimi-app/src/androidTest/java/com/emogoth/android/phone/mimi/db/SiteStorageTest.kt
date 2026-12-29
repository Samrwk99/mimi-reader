package com.emogoth.android.phone.mimi.db

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.emogoth.android.phone.mimi.db.models.Filter
import com.emogoth.android.phone.mimi.db.models.HiddenThread
import com.emogoth.android.phone.mimi.db.models.History
import com.emogoth.android.phone.mimi.db.models.Post
import com.emogoth.android.phone.mimi.db.models.RefreshQueue
import com.emogoth.android.phone.mimi.db.models.UserPost
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SiteStorageTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "site-storage-test"
    private var database: MimiDatabase? = null

    @After
    fun tearDown() {
        database?.close()
        context.deleteDatabase(name)
    }

    @Test
    fun twoBoardsOnOneSiteCanShareAThreadNumber() {
        val db = SiteStorage.open(context, name).also { database = it }
        for (board in listOf("a@board.test", "b@board.test")) {
            assertTrue(db.history().insert(History(threadId = 500, boardName = board, text = board)) > 0)
            assertTrue(db.hiddenThreads().insert(HiddenThread().apply { boardName = board; threadId = 500 }) > 0)
            assertTrue(db.userPosts().insert(UserPost(null, 500, 501, board, 1)) > 0)
            assertTrue(db.filters().insert(Filter().apply { boardName = board; this.name = "spam"; filter = "x" }) > 0)
            db.posts().replaceThread(board, 500, listOf(post(board, 500), post(board, 501)))
        }
        // The same thread again is still refused.
        assertEquals(-1L, db.history().insert(History(threadId = 500, boardName = "a@board.test")))

        assertEquals(2, db.posts().getThread("a@board.test", 500).blockingFirst().size)
        val first = db.history().getThreads(false).filter { it.boardName == "a@board.test" }
        db.history().removeUnwatched(first)
        db.posts().deleteThreads(first)
        assertEquals(listOf("b@board.test"), db.history().getThreads(false).map { it.boardName })
        assertEquals(listOf("b@board.test"), db.posts().getThreads().map { it.boardName })
        assertEquals(2, db.posts().getThread("b@board.test", 500).blockingFirst().size)
    }

    @Test
    fun rulesSurviveClosingAndTheQueueFollowsHistory() {
        SiteStorage.open(context, name).apply {
            history().insert(History(threadId = 7, boardName = "a@board.test", watched = true))
            close()
        }
        val db = SiteStorage.open(context, name).also { database = it }
        assertTrue(db.history().insert(History(threadId = 7, boardName = "b@board.test", watched = true)) > 0)
        val ids = db.history().getBookmarks().blockingFirst().map { it.id!! }
        ids.forEach { db.refreshQueue().upsert(RefreshQueue(null, it, 1, 0, 0)) }
        assertEquals(2, db.refreshQueue().getAllQueueItems().blockingGet().size)
        db.history().removeThread("a@board.test", 7)
        assertEquals("b@board.test", db.refreshQueue().getAllQueueItems().blockingGet().single().boardName)
    }

    /** What an older version of the app does with 4chan's file after this version has used it. */
    @Test
    fun fourChanStorageOpensWithoutAnyUpgradeOrChange() {
        val plain = { Room.databaseBuilder(context, MimiDatabase::class.java, name).build() }
        plain().apply {
            history().insert(History(threadId = 100, boardName = "g", text = "saved", watched = true))
            posts().replaceThread("g", 100, listOf(post("g", 100)))
            close()
        }
        val db = plain().also { database = it }
        assertEquals(23, db.openHelper.readableDatabase.version)
        assertEquals("saved", db.history().getBookmarks().blockingFirst().single().text)
        assertEquals(1, db.posts().getThread("g", 100).blockingFirst().size)
        // 4chan keeps the rule older versions expect.
        assertEquals(-1L, db.history().insert(History(threadId = 100, boardName = "a")))
    }

    private fun post(board: String, id: Long) = Post().apply {
        boardName = board
        threadId = if (id == 501L) 500 else id
        postId = id
    }
}
