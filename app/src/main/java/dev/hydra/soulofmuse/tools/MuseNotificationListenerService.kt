package dev.hydra.soulofmuse.tools

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.hydra.soulofmuse.safety.SafetyRuntime

/**
 * Optional notification reader (OFF by default until owner enables it in
 * Android Settings). Blocked apps (banks, UPI, payments, password managers,
 * authenticators) are dropped right inside the listener before anything enters
 * the in-memory ring buffer.
 */
class MuseNotificationListenerService : NotificationListenerService() {

    override fun onCreate() {
        super.onCreate()
        SafetyRuntime.init(this)
        SafetyRuntime.killSwitch.registerTeardownHook {
            NotificationBuffer.clear()
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName.orEmpty()
        if (SafetyRuntime.blockedApps.value.isBlocked(pkg)) {
            return // Hard Rule 6: never buffer or expose blocked-app notifications.
        }
        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        NotificationBuffer.add(
            NotificationEntry(
                packageName = pkg,
                title = title.take(120),
                text = text.take(400),
                postedAtEpochMs = sbn.postTime,
            ),
        )
    }

    override fun onDestroy() {
        NotificationBuffer.clear()
        super.onDestroy()
    }
}

object NotificationBuffer {
    private const val MAX_ITEMS = 40
    private val items = ArrayDeque<NotificationEntry>()

    @Synchronized
    fun add(entry: NotificationEntry) {
        if (items.size >= MAX_ITEMS) items.removeFirst()
        items.addLast(entry)
    }

    @Synchronized
    fun snapshotFiltered(blockedCheck: (String) -> Boolean): List<NotificationEntry> =
        items.filterNot { blockedCheck(it.packageName) }.asReversed()

    @Synchronized
    fun clear() {
        items.clear()
    }
}
