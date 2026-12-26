package com.emogoth.android.phone.mimi.db

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.emogoth.android.phone.mimi.app.MimiApplication
import com.emogoth.android.phone.mimi.db.models.*
import com.emogoth.android.phone.mimi.site.BoardName
import com.emogoth.android.phone.mimi.site.Sites
import io.reactivex.Flowable
import io.reactivex.Single

/**
 * Gives every image board its own storage file. 4chan keeps the one it always had. Added sites use
 * the same tables, but a thread is identified by its board and number together, because small sites
 * reuse the same low numbers on every board.
 */
object SiteStorage {
    private const val LOG_TAG = "SiteStorage"

    private val opened = HashMap<String, MimiDatabase>()

    /** The storage a board belongs to. Null when the site has been removed. */
    @JvmStatic
    fun forBoard(boardName: String?): MimiDatabase? = forSite(BoardName.siteId(boardName))

    @JvmStatic
    fun forSite(siteId: String?): MimiDatabase? {
        if (siteId == null || siteId == Sites.FOURCHAN_ID) return MimiDatabase.getInstance()
        if (Sites.byId(siteId) == null) return null
        return synchronized(opened) {
            opened.getOrPut(siteId) { open(MimiApplication.instance.applicationContext, fileName(siteId)) }
        }
    }

    /** 4chan's storage first, then each added site's. */
    fun all(): List<MimiDatabase> = Sites.all().mapNotNull { forSite(it.id) }

    /** Deletes everything saved for a site that is no longer in the list. */
    fun delete(siteId: String) {
        if (siteId == Sites.FOURCHAN_ID) return
        synchronized(opened) {
            opened.remove(siteId)?.close()
            MimiApplication.instance.applicationContext.deleteDatabase(fileName(siteId))
        }
    }

    /**
     * Watches a list that is spread over every site. With only 4chan set up this is 4chan's own
     * list, untouched. [arrange] puts the lists of several sites in one order.
     */
    fun <T> watchAll(arrange: (List<T>) -> List<T>, select: (MimiDatabase) -> Flowable<List<T>>): Flowable<List<T>> {
        return Sites.watch().switchMap {
            val all = all()
            if (all.size == 1) {
                select(all[0])
            } else {
                Flowable.combineLatest(all.map(select)) { lists ->
                    @Suppress("UNCHECKED_CAST")
                    arrange(lists.flatMap { list -> list as List<T> })
                }
            }
        }
    }

    /** Runs [work] on every site's storage. A site whose storage fails doesn't stop the others. */
    fun onEach(work: (MimiDatabase) -> Unit) {
        var failure: Exception? = null
        for (database in all()) {
            try {
                work(database)
            } catch (e: Exception) {
                Log.e(LOG_TAG, "Storage task failed for one site", e)
                failure = e
            }
        }
        failure?.let { throw it }
    }

    internal fun fileName(siteId: String): String = "site_" + siteId.replace(Regex("[^A-Za-z0-9.-]"), "_") + ".db"

    internal fun open(context: Context, name: String): MimiDatabase =
            Room.databaseBuilder(context, MimiDatabase::class.java, name).addCallback(BoardAndNumber).build()

    /** Replaces the rules that make a bare number unique, which only suit 4chan. */
    private object BoardAndNumber : RoomDatabase.Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) {
            unique(db, MimiDatabase.HISTORY_TABLE, History.THREAD_ID, History.BOARD_NAME)
            unique(db, MimiDatabase.HIDDEN_THREADS_TABLE, HiddenThread.THREAD_ID, HiddenThread.BOARD_NAME)
            unique(db, MimiDatabase.USER_POSTS_TABLE, UserPost.POST_ID, UserPost.BOARD_NAME)
            unique(db, MimiDatabase.FILTERS_TABLE, Filter.NAME, Filter.BOARD_NAME)
        }

        private fun unique(db: SupportSQLiteDatabase, table: String, column: String, board: String) {
            val index = "index_${table}_$column"
            db.execSQL("DROP INDEX IF EXISTS `$index`")
            db.execSQL("CREATE UNIQUE INDEX `$index` ON `$table` (`$column`, `$board`)")
        }
    }
}
