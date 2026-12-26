package com.emogoth.android.phone.mimi.site.engine

import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Seconds since 1970 for "2026-12-21T15:12:00.000Z", or 0 when it can't be read. */
internal fun isoSeconds(text: String?): Long {
    // Written without the fraction, which not every site sends.
    val start = text?.take(19) ?: return 0
    return seconds(start, "yyyy-MM-dd'T'HH:mm:ss", "UTC")
}

/** Seconds since 1970 for Futaba's "26/12/23(水)19:55:09", which is in Japanese time. */
internal fun futabaSeconds(text: String?): Long =
        seconds(text?.replace(Regex("\\(.*?\\)"), " ")?.trim() ?: return 0, "yy/MM/dd HH:mm:ss", "Asia/Tokyo")

private fun seconds(text: String, pattern: String, zone: String): Long = try {
    val format = SimpleDateFormat(pattern, Locale.ROOT)
    format.timeZone = TimeZone.getTimeZone(zone)
    (format.parse(text)?.time ?: 0) / 1000
} catch (e: ParseException) {
    0
}
