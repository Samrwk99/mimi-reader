package com.emogoth.android.phone.mimi.autorefresh

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import com.emogoth.android.phone.mimi.R
import com.emogoth.android.phone.mimi.activity.StartupActivity
import com.emogoth.android.phone.mimi.app.MimiApplication.Companion.instance
import com.emogoth.android.phone.mimi.db.RefreshQueueTableConnection
import com.emogoth.android.phone.mimi.db.models.QueueItem
import com.emogoth.android.phone.mimi.site.BoardName
import com.emogoth.android.phone.mimi.util.Extras
import com.emogoth.android.phone.mimi.util.MimiPrefs
import com.emogoth.android.phone.mimi.util.NotificationUtils
import com.emogoth.android.phone.mimi.util.Pages
import io.reactivex.Single

object RefreshNotification {
    const val NOTIFICATION_GROUP = "mimi_autorefresh"
    const val NOTIFICATION_ID = 1013
    const val REFRESH_CHANNEL_ID = "mimi_autorefresh_channel"

    const val NOTIFICATIONS_NONE = 1
    const val NOTIFICATIONS_ONLY_ME = 2
    const val NOTIFICATIONS_ALL = 3

    const val NOTIFICATIONS_KEY_THREAD_SIZE = "mimi_thread_size"

    private fun bookmarksPendingIntent(context: Context): PendingIntent {
        val openActivityIntent = Intent(context, StartupActivity::class.java)
        val args = Bundle()

        args.putString(Extras.OPEN_PAGE, Pages.BOOKMARKS.name)
        openActivityIntent.putExtras(args)

        return PendingIntent.getActivity(
                context,
                0,
                openActivityIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** Shows or updates the notification after a check that found [found]. */
    fun show(found: ThreadRefresher.Result): Single<Boolean> {
        if (found.newPosts <= 0 || !instance.background || !NotificationUtils.canPostNotifications(instance)) {
            return Single.just(false)
        }

        val notificationLevel = MimiPrefs.refreshNotificationLevel()
        if (notificationLevel == NOTIFICATIONS_NONE
                || (notificationLevel == NOTIFICATIONS_ONLY_ME && found.newReplies <= 0)) {
            return Single.just(false)
        }

        return RefreshQueueTableConnection.fetchAllItems().map { queueItems ->
            notify(queueItems)
            true
        }
    }

    private fun notify(queueItems: List<QueueItem>) {
        val context = instance.applicationContext
        val resources = context.resources
        val style = NotificationCompat.InboxStyle()

        var totalThreads = 0
        var totalReplyCount = 0
        var newPostCount = 0
        for (queueItem in queueItems) {
            if (queueItem.unread > 0) {
                totalThreads++
                val hasUnread = resources.getQuantityString(R.plurals.has_unread_plural, queueItem.unread, queueItem.unread)
                style.addLine("${BoardName.label(queueItem.boardName, queueItem.threadId)} $hasUnread")
            }
            totalReplyCount += queueItem.replyCount
            newPostCount += queueItem.unread
        }

        val threadsUpdated = resources.getQuantityString(R.plurals.threads_updated_plural, totalThreads, totalThreads)
        val repliesToYou = resources.getQuantityString(R.plurals.replies_to_you_plurals, totalReplyCount, totalReplyCount)
        val newPostsText = resources.getQuantityString(R.plurals.new_post_plural, newPostCount, newPostCount)
        style.setBigContentTitle("$threadsUpdated with $newPostsText")
        style.setSummaryText(repliesToYou)

        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager? ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channelName = context.getString(R.string.mimi_thread_watcher)
            notificationManager.createNotificationChannel(
                    NotificationChannel(REFRESH_CHANNEL_ID, channelName, NotificationManager.IMPORTANCE_DEFAULT))
        }

        val notification = NotificationCompat.Builder(context, REFRESH_CHANNEL_ID)
                .setStyle(style)
                .setContentIntent(bookmarksPendingIntent(context))
                .setSmallIcon(R.drawable.ic_stat_leaf_icon)
                .setContentTitle(newPostsText)
                .setContentText(context.getString(R.string.tap_to_open_bookmarks))
                // Later checks update a notification that is still showing without a new sound.
                .setOnlyAlertOnce(true)
                .build()
        notificationManager.notify(NOTIFICATION_ID, notification)
    }
}
