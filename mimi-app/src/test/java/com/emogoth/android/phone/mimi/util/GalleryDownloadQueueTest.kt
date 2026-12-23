package com.emogoth.android.phone.mimi.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GalleryDownloadQueueTest {
    @Test
    fun prioritizesPendingItemsByDistanceFromVisiblePosition() {
        val queue = GalleryDownloadQueue(items(7), 7, 3)

        val orderedIds = queue.takeAvailable(true, emptySet()).map { it.id }

        assertEquals(listOf(3L, 4L, 2L, 5L, 1L, 6L, 0L), orderedIds)
    }

    @Test
    fun neverExceedsTheConfiguredConcurrencyLimit() {
        val queue = GalleryDownloadQueue(items(6), 2, 2)

        assertEquals(listOf(2L, 3L), queue.takeAvailable(true, emptySet()).map { it.id })
        assertTrue(queue.takeAvailable(true, emptySet()).isEmpty())

        queue.finished(2L)

        assertEquals(listOf(1L), queue.takeAvailable(true, emptySet()).map { it.id })
    }

    @Test
    fun downloadsOnlyRequestedItemsWhenPreloadingIsDisabled() {
        val queue = GalleryDownloadQueue(items(6), 2, 2)

        assertTrue(queue.takeAvailable(false, emptySet()).isEmpty())
        assertEquals(
                listOf(3L, 0L),
                queue.takeAvailable(false, setOf(0L, 3L)).map { it.id }
        )
    }

    @Test
    fun reprioritizesRemainingItemsWhenVisiblePositionChanges() {
        val queue = GalleryDownloadQueue(items(8), 2, 0)
        assertEquals(listOf(0L, 1L), queue.takeAvailable(true, emptySet()).map { it.id })

        queue.prioritize(7)
        queue.finished(0L)
        queue.finished(1L)

        assertEquals(listOf(7L, 6L), queue.takeAvailable(true, emptySet()).map { it.id })
    }

    @Test
    fun preloadsOnlyNearTheVisibleItem() {
        val queue = GalleryDownloadQueue(items(200), 200, 100)

        assertEquals((96L..104L).toList(), queue.takeAvailable(true, emptySet()).map { it.id }.sorted())
        assertEquals(listOf(150L), queue.takeAvailable(true, setOf(150L)).map { it.id })
    }

    @Test
    fun swipingFarAwayFreesTheSlotsUsedByOldPreloads() {
        val queue = GalleryDownloadQueue(items(200), 2, 0)
        assertEquals(listOf(0L, 1L), queue.takeAvailable(true, emptySet()).map { it.id })

        assertEquals(listOf(0L, 1L), queue.prioritize(50).sorted())
        assertEquals(listOf(50L, 51L), queue.takeAvailable(true, emptySet()).map { it.id })

        queue.prioritize(0)
        assertEquals(listOf(0L, 1L), queue.takeAvailable(true, emptySet()).map { it.id })
    }

    @Test
    fun theVisibleItemNeverWaitsForItsNeighbours() {
        val queue = GalleryDownloadQueue(items(10), 2, 1)
        assertEquals(listOf(1L, 2L), queue.takeAvailable(true, emptySet()).map { it.id })

        // Both slots are busy with neighbours, so the visible item gets an extra one.
        queue.prioritize(3)
        assertTrue(queue.makeRoomForVisible(true, emptySet()).isEmpty())
        assertEquals(listOf(3L), queue.takeAvailable(true, emptySet()).map { it.id })
        assertTrue(queue.takeAvailable(true, emptySet()).isEmpty())

        // The extra one is taken too, so the furthest neighbour is put back in the queue.
        queue.prioritize(4)
        assertEquals(listOf(1L), queue.makeRoomForVisible(true, emptySet()))
        assertEquals(listOf(4L), queue.takeAvailable(true, emptySet()).map { it.id })
        assertTrue(queue.isActive(2L) && queue.isActive(3L) && queue.isActive(4L) && !queue.isActive(1L))

        // With preloading off, nothing makes room for an item that no page has asked for.
        queue.prioritize(5)
        assertTrue(queue.makeRoomForVisible(false, emptySet()).isEmpty())
    }

    @Test
    fun filesFoundLaterGoToTheEndAndMovedFilesKeepTheirPlace() {
        val all = items(5)
        val queue = GalleryDownloadQueue(all.take(4), 2, 1)
        assertEquals(listOf(1L, 2L), queue.takeAvailable(true, emptySet()).map { it.id })

        queue.put(all[4])
        val moved = all[1].copy(url = "https://archive.test/1")
        queue.put(moved)

        assertEquals("starts again from its new address", moved, queue.takeAvailable(true, emptySet()).single())
        queue.finished(1L)
        queue.finished(2L)
        assertEquals(listOf(0L, 3L), queue.takeAvailable(true, emptySet()).map { it.id })
        queue.prioritize(4)
        queue.finished(3L)
        assertEquals("the new file is last", 4L, queue.takeAvailable(true, emptySet()).first().id)
    }

    @Test
    fun trimmingTheCacheKeepsTheMostRecentlyUsedFiles() {
        val directory = java.nio.file.Files.createTempDirectory("mimi-cache-").toFile()
        val now = System.currentTimeMillis()
        for (age in 1..4) {
            File(directory, "$age.webm").apply { writeBytes(ByteArray(100)); setLastModified(now - age * 1_000L) }
        }
        val stale = File(directory, "old.webm.1.part").apply { writeBytes(ByteArray(10)); setLastModified(now - 7_200_000L) }
        val active = File(directory, "new.webm.2.part").apply { writeBytes(ByteArray(10)); setLastModified(now) }

        trimGalleryCache(directory, 250L, now)

        assertEquals(listOf("1.webm", "2.webm"), directory.list()!!.filter { it.endsWith(".webm") }.sorted())
        assertTrue(!stale.exists() && active.exists())
        directory.deleteRecursively()
    }

    private fun items(count: Int): List<DownloadItem> {
        return (0 until count).map { index ->
            DownloadItem(
                    index.toLong(),
                    "https://example.test/$index",
                    "https://example.test/${index}s",
                    1,
                    1,
                    File("$index.bin"),
                    "$index.bin"
            )
        }
    }
}
