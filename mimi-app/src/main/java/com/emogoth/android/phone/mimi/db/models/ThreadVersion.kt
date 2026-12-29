package com.emogoth.android.phone.mimi.db.models

/** Tells saved copies of a thread apart without reading the posts. */
data class ThreadVersion(val size: Int, val ids: Long)
