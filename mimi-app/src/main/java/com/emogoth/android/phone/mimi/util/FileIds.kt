package com.emogoth.android.phone.mimi.util

/**
 * One number for each file in a thread. The first file of a post uses the post's own number, so
 * nothing changes for posts with a single file, and the others add their position on top.
 */
object FileIds {
    private const val STEP = 1L shl 40

    @JvmStatic
    fun of(postId: Long, index: Int): Long = postId + index * STEP

    /** The number of the post a file belongs to. */
    @JvmStatic
    fun postId(fileId: Long): Long = if (fileId < 0) fileId else fileId % STEP
}
