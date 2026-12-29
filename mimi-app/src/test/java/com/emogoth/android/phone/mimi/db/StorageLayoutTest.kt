package com.emogoth.android.phone.mimi.db

import com.emogoth.android.phone.mimi.site.BoardName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageLayoutTest {
    /**
     * Room writes this fingerprint of the tables into the storage file, and a version of the app
     * whose fingerprint or version number differs can't open it. If this test fails, a table was
     * changed: undo that and keep the new data in a separate file instead, or people who go back
     * to a version without other image boards will lose access to their history and bookmarks.
     */
    @Test
    fun fourChanStorageKeepsTheLayoutOlderVersionsCanOpen() {
        val generated = listOf("MimiDatabase_Impl.class", "MimiDatabase_Impl$1.class").joinToString("") {
            javaClass.getResourceAsStream(it)?.use { file -> file.readBytes().toString(Charsets.ISO_8859_1) }.orEmpty()
        }
        assertTrue("version 23 layout", "c9f92c596cfc3c3f1edcec19e205c4d0" in generated)
    }

    @Test
    fun aThreadKeyIsTheNumberOnFourChanAndCoversTheBoardElsewhere() {
        assertEquals(123L, BoardName.threadKey("g", 123))
        assertEquals(123L, BoardName.threadKey(null, 123))

        val key = BoardName.threadKey("a@board.test", 500)
        assertTrue(key < 0)
        assertEquals(key, BoardName.threadKey("a@board.test", 500))
        assertNotEquals(key, BoardName.threadKey("b@board.test", 500))
        assertNotEquals(key, BoardName.threadKey("a@other.test", 500))
        assertNotEquals(key, BoardName.threadKey("a@board.test", 501))
    }

    @Test
    fun eachSiteHasItsOwnSafeFileName() {
        assertEquals("site_8kun.top.db", SiteStorage.fileName("8kun.top"))
        assertEquals("site_.._x_8080.db", SiteStorage.fileName("../x:8080"))
    }
}
