package com.emogoth.android.phone.mimi.util

import android.content.Context
import androidx.preference.PreferenceManager
import java.util.UUID

/**
 * Goes along with every post, and is what lets the user delete it later. It must never change,
 * because the posts made with it could no longer be deleted.
 */
object PostPassword {
    private const val KEY = "posting_delete_password"

    @JvmStatic
    @Synchronized
    fun get(context: Context): String {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return prefs.getString(KEY, null) ?: UUID.randomUUID().toString().also { prefs.edit().putString(KEY, it).apply() }
    }
}
