package com.callerfloat

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.Locale

class CallNotificationListener : NotificationListenerService() {

    companion object {
        @Volatile
        private var instance: CallNotificationListener? = null

        private val DIALING_KEYWORDS = listOf(
            "正在拨号", "拨号中", "正在呼叫", "呼叫中", "正在拨出", "拨出中",
            "等待接听", "响铃", "振铃", "来电", "calling", "dialing", "ringing", "incoming"
        )

        private val CONNECTED_KEYWORDS = listOf(
            "正在通话", "通话中", "ongoing call", "active call", "in call"
        )

        fun isPermissionGranted(context: Context): Boolean {
            return try {
                val flat = Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners"
                ).orEmpty()
                val cn = ComponentName(context, CallNotificationListener::class.java)
                flat.contains(cn.flattenToString()) || flat.contains(cn.flattenToShortString())
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Inspects currently active system call notifications.
         * Returns the exact epoch ms when the call connected if active, or null if still dialing/ringing/absent.
         */
        fun queryConnectedEpochMs(): Long? {
            val svc = instance ?: return null
            val list = try {
                svc.activeNotifications ?: return null
            } catch (_: Exception) {
                return null
            }
            for (sbn in list) {
                val connectedWhen = extractConnectedWhen(sbn)
                if (connectedWhen != null) return connectedWhen
            }
            return null
        }

        private fun isCallNotificationPackage(pkg: String): Boolean {
            val lower = pkg.lowercase(Locale.US)
            return lower.contains("incallui") ||
                lower.contains("dialer") ||
                lower.contains("telecom")
        }

        private fun extractConnectedWhen(sbn: StatusBarNotification): Long? {
            if (!isCallNotificationPackage(sbn.packageName)) return null
            val n = sbn.notification ?: return null
            val extras = n.extras ?: return null

            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            val sub = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
            val big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
            val allLower = "$title $text $sub $big".lowercase(Locale.CHINA)

            // Explicitly still dialing / ringing / waiting -> NOT connected yet
            if (DIALING_KEYWORDS.any { allLower.contains(it) }) {
                return null
            }

            val showChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
            val isCountDown = extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false)
            val hasConnectedText = CONNECTED_KEYWORDS.any { allLower.contains(it) }

            if ((showChronometer && !isCountDown) || hasConnectedText) {
                val now = System.currentTimeMillis()
                val whenMs = n.`when`
                return if (whenMs > 0L && kotlin.math.abs(now - whenMs) < 3_600_000L) {
                    whenMs
                } else {
                    now
                }
            }
            return null
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) {
            instance = null
        }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val connectedWhen = extractConnectedWhen(sbn) ?: return
        FloatingOverlayService.notifyCallConnected(connectedWhen)
    }
}
