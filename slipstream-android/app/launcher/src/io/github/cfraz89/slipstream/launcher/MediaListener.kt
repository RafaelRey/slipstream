package io.github.cfraz89.slipstream.launcher

import android.app.Notification
import android.app.PendingIntent
import android.graphics.drawable.Drawable
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.cfraz89.slipstream.shared

/** Lets [NowPlaying] see other apps' media sessions, and feeds [Notifications]. */
class MediaListener : NotificationListenerService() {
    private val icons = HashMap<String, Drawable?>()

    override fun onListenerConnected() {
        Notifications.listener = this
        refresh()
    }

    override fun onListenerDisconnected() {
        if (Notifications.listener === this) Notifications.listener = null
        Notifications.items = emptyList()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) = refresh()

    override fun onNotificationRemoved(sbn: StatusBarNotification?) = refresh()

    private fun refresh() {
        val active = runCatching { activeNotifications }.getOrNull() ?: return
        Notifications.items = active
            .filter { it.isClearable && !it.isOngoing && it.packageName != packageName }
            .filter { it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
            .mapNotNull { sbn ->
                val extras = sbn.notification.extras
                val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return@mapNotNull null
                val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
                    ?.toString().orEmpty()
                val icon = icons.getOrPut(sbn.packageName) {
                    runCatching { packageManager.getApplicationIcon(sbn.packageName) }.getOrNull()
                }
                Notifications.Item(sbn.key, title, text, sbn.postTime, icon, sbn.notification.contentIntent)
            }
            .sortedByDescending { it.time }
    }
}

/** Other apps' clearable notifications, newest first; main thread. */
object Notifications {
    class Item(val key: String, val title: String, val text: String, val time: Long, val icon: Drawable?, val open: PendingIntent?)

    var items by shared { mutableStateOf(emptyList<Item>()) }
        internal set

    internal var listener: MediaListener? = null

    fun dismiss(item: Item) {
        listener?.cancelNotification(item.key)
    }
}
