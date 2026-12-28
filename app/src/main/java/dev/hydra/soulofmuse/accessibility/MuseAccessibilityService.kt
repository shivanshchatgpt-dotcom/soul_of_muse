package dev.hydra.soulofmuse.accessibility

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.hydra.soulofmuse.MainActivity
import dev.hydra.soulofmuse.R

/**
 * Phase 1 offline AccessibilityService.
 *
 * - Starts strictly OFF (`PreviewStateHolder.isPreviewEnabled == false`).
 * - Performs NO gestures, NO clicks, NO typing, and NO screenshots yet.
 * - Has NO network permissions and sends NO data anywhere.
 * - Shows a persistent indicator notification with a one-tap STOP action
 *   whenever continuous local preview reading is ON.
 */
class MuseAccessibilityService : AccessibilityService(), PreviewStateHolder.ServiceActions {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingCaptureRunnable: Runnable? = null
    private var lastCaptureAtMs: Long = 0L
    private var stopReceiverRegistered = false

    private val stopPreviewReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_STOP_PREVIEW) {
                dev.hydra.soulofmuse.safety.SafetyRuntime.triggerKill("notification")
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        ensureNotificationChannel()
        if (!stopReceiverRegistered) {
            ContextCompat.registerReceiver(
                this,
                stopPreviewReceiver,
                IntentFilter(ACTION_STOP_PREVIEW),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            stopReceiverRegistered = true
        }
        PreviewStateHolder.attachService(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!PreviewStateHolder.isPreviewEnabled.value) return
        if (event == null) return

        // Avoid tight loops triggered by our own UI tree preview text changing.
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg == packageName) return

        scheduleDebouncedCapture()
    }

    override fun onInterrupt() {
        PreviewStateHolder.stopImmediately()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    override fun onPreviewToggled(enabled: Boolean) {
        cancelScheduledCapture()
        if (enabled) {
            showPreviewNotification()
            captureNow()
        } else {
            cancelPreviewNotification()
        }
    }

    override fun onRefreshRequested() {
        captureNow()
    }

    private fun scheduleDebouncedCapture() {
        val now = System.currentTimeMillis()
        val elapsed = now - lastCaptureAtMs
        val delayMs = if (elapsed >= DEBOUNCE_MS) 80L else DEBOUNCE_MS - elapsed

        cancelScheduledCapture()
        val runnable = Runnable {
            if (PreviewStateHolder.isPreviewEnabled.value) {
                captureNow()
            }
        }
        pendingCaptureRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelScheduledCapture() {
        pendingCaptureRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingCaptureRunnable = null
    }

    private fun captureNow() {
        lastCaptureAtMs = System.currentTimeMillis()
        val snapshot = AccessibilityNodeMapper.captureSnapshot(this)
        PreviewStateHolder.publishSnapshot(snapshot)
    }

    private fun ensureNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(channel)
    }

    private fun showPreviewNotification() {
        val manager = NotificationManagerCompat.from(this)
        if (!manager.areNotificationsEnabled()) return

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(ACTION_STOP_PREVIEW).setPackage(packageName)
        val stopPendingIntent = PendingIntent.getBroadcast(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_muse)
            .setContentTitle(getString(R.string.notification_preview_title))
            .setContentText(getString(R.string.notification_preview_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openPendingIntent)
            .addAction(0, getString(R.string.notification_action_stop), stopPendingIntent)
            .build()

        try {
            manager.notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Owner may revoke POST_NOTIFICATIONS while service is enabled.
        }
    }

    private fun cancelPreviewNotification() {
        NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
    }

    private fun cleanup() {
        instance = null
        cancelScheduledCapture()
        cancelPreviewNotification()
        if (stopReceiverRegistered) {
            try {
                unregisterReceiver(stopPreviewReceiver)
            } catch (_: IllegalArgumentException) {
                // Already unregistered.
            }
            stopReceiverRegistered = false
        }
        PreviewStateHolder.detachService()
    }

    companion object {
        @Volatile
        var instance: MuseAccessibilityService? = null
            private set

        private const val CHANNEL_ID = "soul_of_muse_preview_indicator"
        private const val NOTIFICATION_ID = 1001
        private const val DEBOUNCE_MS = 400L
        const val ACTION_STOP_PREVIEW = "dev.hydra.soulofmuse.action.STOP_PREVIEW"
    }
}
