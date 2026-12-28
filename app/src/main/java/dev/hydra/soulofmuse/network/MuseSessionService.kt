package dev.hydra.soulofmuse.network

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.hydra.soulofmuse.MainActivity
import dev.hydra.soulofmuse.R
import dev.hydra.soulofmuse.safety.SafetyRuntime

/**
 * Foreground service keeping an owner-started encrypted session alive with a
 * persistent notification and one-tap KILL switch (no wake-lock abuse).
 *
 * Uses `FOREGROUND_SERVICE_TYPE_SPECIAL_USE` to avoid Android 15's 6-hour
 * `dataSync` timeout while staying transparent in the notification shade.
 */
class MuseSessionService : Service() {

    private var killReceiverRegistered = false
    private var networkCallbackRegistered = false
    private var connectivityManager: ConnectivityManager? = null

    private val killReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_KILL_SESSION) {
                SafetyRuntime.triggerKill("session_notification")
                stopSelf()
            }
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            SessionRuntime.relayManager.onNetworkAvailable()
        }
    }

    override fun onCreate() {
        super.onCreate()
        SafetyRuntime.init(this)
        val dispatcher = dev.hydra.soulofmuse.tools.AndroidDeviceBridge.createDispatcher(this)
        SessionRuntime.relayManager.onEncryptedRequest = { json -> dispatcher.dispatch(json) }
        ensureChannel()
        if (!killReceiverRegistered) {
            ContextCompat.registerReceiver(
                this,
                killReceiver,
                IntentFilter(ACTION_KILL_SESSION),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            killReceiverRegistered = true
        }
        connectivityManager = getSystemService(ConnectivityManager::class.java)
        try {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        } catch (_: SecurityException) {
            // Fails gracefully to timer backoff.
        }
        SessionRuntime.relayManager.onSessionStateChanged = { state, detail ->
            val mgr = getSystemService(NotificationManager::class.java)
            if (state == ConnectionState.OFF || state == ConnectionState.REVOKED) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            } else {
                mgr?.notify(NOTIFICATION_ID, buildNotification(state.name, detail))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SERVICE) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val state = SessionRuntime.relayManager.connectionState.value
        val detail = SessionRuntime.relayManager.statusDetail.value
        val notification = buildNotification(state.name, detail)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        SessionRuntime.relayManager.onSessionStateChanged = null
        if (networkCallbackRegistered) {
            try {
                connectivityManager?.unregisterNetworkCallback(networkCallback)
            } catch (_: IllegalArgumentException) {
                // Already unregistered.
            }
            networkCallbackRegistered = false
        }
        if (killReceiverRegistered) {
            try {
                unregisterReceiver(killReceiver)
            } catch (_: IllegalArgumentException) {
                // Already unregistered.
            }
            killReceiverRegistered = false
        }
        super.onDestroy()
    }

    private fun ensureChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_session_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_session_channel_description)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    private fun buildNotification(stateLabel: String, detail: String): Notification {
        val openPendingIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val killPendingIntent = PendingIntent.getBroadcast(
            this,
            11,
            Intent(ACTION_KILL_SESSION).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_muse)
            .setContentTitle("Soul of Muse · $stateLabel")
            .setContentText(detail)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openPendingIntent)
            .addAction(0, getString(R.string.notification_action_kill), killPendingIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "soul_of_muse_active_session"
        private const val NOTIFICATION_ID = 1002
        const val ACTION_KILL_SESSION = "dev.hydra.soulofmuse.action.KILL_SESSION"
        const val ACTION_STOP_SERVICE = "dev.hydra.soulofmuse.action.STOP_SESSION_SERVICE"
    }
}

object SessionRuntime {
    val relayManager = RelaySessionManager()
}
