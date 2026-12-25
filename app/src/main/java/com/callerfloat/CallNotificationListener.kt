package com.callerfloat

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewGroup
import android.widget.Chronometer
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import java.util.Locale

class CallNotificationListener : NotificationListenerService() {

    companion object {
        @Volatile
        private var instance: CallNotificationListener? = null

        @Volatile
        var lastCallNotifSummary: String = ""
            private set

        @Volatile
        var lastCallActionsSummary: String = ""
            private set

        @Volatile
        var lastRvClickableSummary: String = ""
            private set

        @Volatile
        var lastExtrasSummary: String = ""
            private set

        private val DIALING_STATUS_KEYWORDS = listOf(
            "正在拨号", "拨号中", "正在呼叫", "呼叫中", "正在拨出", "拨出中",
            "等待接听", "响铃中", "振铃中", "来电中",
            "dialing", "calling", "ringing", "incoming call"
        )

        private val CONNECTED_STATUS_KEYWORDS = listOf(
            "正在通话", "通话中", "ongoing call", "active call", "in call"
        )

        private val NON_CELLULAR_APPS = setOf(
            "com.tencent.mm",
            "com.tencent.mobileqq",
            "com.tencent.wework",
            "com.alibaba.android.rimet",
            "com.ss.android.lark",
            "com.whatsapp",
            "org.telegram.messenger",
            "com.discord"
        )

        private val TIMER_TEXT_REGEX = Regex("""\b(\d{1,2}):(\d{2})(?::(\d{2}))?\b""")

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

        fun isBound(): Boolean = instance != null

        fun ensureRebound(context: Context) {
            if (!isPermissionGranted(context) || instance != null) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try {
                    requestRebind(ComponentName(context, CallNotificationListener::class.java))
                } catch (_: Exception) {
                }
            }
        }

        /**
         * Inspects currently active system call notifications.
         * Returns the exact SystemClock.elapsedRealtime() base when connected, or null if still waiting.
         */
        fun queryConnectedElapsedBase(context: Context): Long? {
            val svc = instance ?: return null
            val list = try {
                svc.activeNotifications ?: return null
            } catch (_: Exception) {
                return null
            }
            for (sbn in list) {
                val base = extractConnectedElapsedBase(svc, sbn)
                if (base != null) return base
            }
            return null
        }

        /**
         * Triggers a matching call control button on Samsung InCallUI's active notification:
         * 1) Standard Notification.actions / WearableExtender.actions
         * 2) Custom RemoteViews (bigContentView / contentView / headsUpContentView) clickable icons & buttons
         */
        fun triggerCallNotificationAction(keywords: List<String>): Boolean {
            val svc = instance ?: return false
            val list = try {
                svc.activeNotifications ?: return false
            } catch (_: Exception) {
                return false
            }
            for (sbn in list) {
                if (!isCellularCallNotification(sbn)) continue
                val n = sbn.notification ?: continue

                // 1. Standard notification actions
                val actionList = ArrayList<Notification.Action>()
                n.actions?.let { actionList.addAll(it) }
                try {
                    val wearable = Notification.WearableExtender(n)
                    actionList.addAll(wearable.actions)
                } catch (_: Exception) {
                }
                if (actionList.isNotEmpty()) {
                    lastCallActionsSummary = actionList.joinToString(" | ") { it.title?.toString().orEmpty() }
                }
                for (act in actionList) {
                    val title = act.title?.toString()?.lowercase(Locale.CHINA).orEmpty()
                    if (keywords.any { title.contains(it) }) {
                        val sent = try {
                            act.actionIntent?.send()
                            true
                        } catch (_: Exception) {
                            false
                        }
                        if (sent) return true
                    }
                }

                // 2. Inflate Samsung One UI custom RemoteViews and click matching button/icon by contentDescription or text
                if (clickMatchingRemoteViewButton(svc, n, keywords)) {
                    return true
                }
            }
            return false
        }

        @Suppress("DEPRECATION")
        private fun clickMatchingRemoteViewButton(
            context: Context,
            n: Notification,
            keywords: List<String>
        ): Boolean {
            // Prefer bigContentView first because Samsung puts Speaker / Mute / End buttons in expanded view
            val candidates = listOfNotNull(n.bigContentView, n.contentView, n.headsUpContentView)
            val allClickables = ArrayList<String>()

            for (rv in candidates) {
                val inflated = inflateRemoteViewsSafely(context, rv) ?: continue
                val matched = findAndClickMatchingView(inflated, keywords, allClickables)
                if (matched) {
                    if (allClickables.isNotEmpty()) {
                        lastRvClickableSummary = allClickables.distinct().joinToString(" | ")
                    }
                    return true
                }
            }
            if (allClickables.isNotEmpty()) {
                lastRvClickableSummary = allClickables.distinct().joinToString(" | ")
            }
            return false
        }

        private fun findAndClickMatchingView(
            view: View,
            keywords: List<String>,
            collectedLabels: MutableList<String>
        ): Boolean {
            val desc = view.contentDescription?.toString()?.trim().orEmpty()
            val text = (view as? TextView)?.text?.toString()?.trim().orEmpty()
            val label = listOf(desc, text).filter { it.isNotEmpty() }.joinToString("/")

            if (label.isNotEmpty() && (view.isClickable || hasClickableAncestor(view))) {
                collectedLabels.add(label)
                val lower = label.lowercase(Locale.CHINA)
                if (keywords.any { lower.contains(it) }) {
                    val target = findClickableSelfOrAncestor(view)
                    if (target != null) {
                        val clicked = try {
                            target.performClick()
                        } catch (_: Exception) {
                            false
                        }
                        if (clicked) return true
                    }
                }
            }

            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    if (findAndClickMatchingView(view.getChildAt(i), keywords, collectedLabels)) {
                        return true
                    }
                }
            }
            return false
        }

        private fun hasClickableAncestor(view: View): Boolean = findClickableSelfOrAncestor(view) != null

        private fun findClickableSelfOrAncestor(view: View): View? {
            var cur: View? = view
            var depth = 0
            while (cur != null && depth < 4) {
                if (cur.isClickable) return cur
                cur = cur.parent as? View
                depth++
            }
            return null
        }

        private fun isCellularCallNotification(sbn: StatusBarNotification): Boolean {
            val pkg = sbn.packageName.orEmpty().lowercase(Locale.US)
            if (pkg in NON_CELLULAR_APPS) return false
            if (pkg.contains("incallui") ||
                pkg.contains("dialer") ||
                pkg.contains("telecom") ||
                pkg.contains("telephony") ||
                pkg == "com.sec.phone" ||
                pkg.contains("samsung.android.call")
            ) {
                return true
            }
            val cat = sbn.notification?.category
            if (cat == Notification.CATEGORY_CALL &&
                (pkg.startsWith("com.samsung.") || pkg.startsWith("com.sec.") || pkg.startsWith("com.android."))
            ) {
                return true
            }
            return false
        }

        private fun extractConnectedElapsedBase(context: Context, sbn: StatusBarNotification): Long? {
            if (!isCellularCallNotification(sbn)) return null
            val n = sbn.notification ?: return null
            val extras = n.extras

            val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            val sub = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
            val big = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
            val statusTextLower = "$text $sub $big".lowercase(Locale.CHINA)

            val showChronometer = extras?.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false) == true
            val isCountDown = extras?.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false) == true
            val extraChronoBase = extras?.getLong("android.chronometerBase", 0L) ?: 0L
            val whenMs = n.`when`
            val nowEpoch = System.currentTimeMillis()
            val nowElapsed = SystemClock.elapsedRealtime()

            // Inspect Samsung One UI custom RemoteViews (texts, contentDescriptions, clickable views & Chronometer)
            val rvInfo = inspectRemoteViews(context, n)
            val actsText = n.actions?.joinToString(",") { it.title?.toString().orEmpty() }.orEmpty()
            if (actsText.isNotEmpty()) lastCallActionsSummary = actsText
            if (rvInfo.clickLabels.isNotEmpty()) {
                lastRvClickableSummary = rvInfo.clickLabels.distinct().joinToString(" | ")
            }
            if (extras != null) {
                val interestingKeys = extras.keySet()
                    .filter { k ->
                        val kl = k.lowercase(Locale.US)
                        kl.contains("chrono") || kl.contains("call") || kl.contains("time") ||
                            kl.contains("ongoing") || kl.contains("samsung") || kl.contains("state") ||
                            kl.contains("text") || kl.contains("sub")
                    }
                    .take(10)
                    .joinToString(", ") { k ->
                        val v = extras.get(k)
                        val vs = v?.toString()?.take(24).orEmpty()
                        "$k=$vs"
                    }
                lastExtrasSummary = interestingKeys
            }
            lastCallNotifSummary =
                "${sbn.packageName} | chrono=$showChronometer | when=$whenMs | text='$text' | acts=[$actsText] | rvChrono=${rvInfo.chronometerBase > 0} | rv='${rvInfo.texts.take(4).joinToString(",")}'"

            val rvAllLower = rvInfo.texts.joinToString(" ").lowercase(Locale.CHINA)
            val isExplicitlyDialing = DIALING_STATUS_KEYWORDS.any { kw ->
                statusTextLower.contains(kw) || rvAllLower.contains(kw)
            }

            // 1. Direct Chronometer widget inside Samsung RemoteViews
            if (rvInfo.chronometerBase > 0L && !isExplicitlyDialing) {
                return rvInfo.chronometerBase
            }

            // 2. Live timer text ("00:01", "01:23") inside RemoteViews or notification extras
            val timerMatch = TIMER_TEXT_REGEX.find("$rvAllLower $statusTextLower")
            if (timerMatch != null && !isExplicitlyDialing) {
                val secs = parseTimerMatchSeconds(timerMatch)
                if (secs != null) {
                    return nowElapsed - secs * 1000L
                }
            }

            // 3. Standard Android CallStyle / Notification chronometer flag
            if (showChronometer && !isCountDown && !isExplicitlyDialing) {
                return when {
                    extraChronoBase > 0L -> extraChronoBase
                    whenMs > 0L && kotlin.math.abs(nowEpoch - whenMs) < 3_600_000L ->
                        nowElapsed - (nowEpoch - whenMs).coerceAtLeast(0L)
                    else -> nowElapsed
                }
            }

            // 4. Explicit android.chronometerBase extra
            if (extraChronoBase > 0L && !isExplicitlyDialing) {
                return extraChronoBase
            }

            // 5. Explicit connected status text
            val hasConnectedText = CONNECTED_STATUS_KEYWORDS.any { kw ->
                statusTextLower.contains(kw) || rvAllLower.contains(kw) || title.lowercase(Locale.CHINA).contains(kw)
            }
            if (hasConnectedText && !isExplicitlyDialing) {
                return if (whenMs > 0L && kotlin.math.abs(nowEpoch - whenMs) < 3_600_000L) {
                    nowElapsed - (nowEpoch - whenMs).coerceAtLeast(0L)
                } else {
                    nowElapsed
                }
            }

            return null
        }

        private data class RemoteViewsInspect(
            val chronometerBase: Long = 0L,
            val texts: List<String> = emptyList(),
            val clickLabels: List<String> = emptyList()
        )

        @Suppress("DEPRECATION")
        private fun inspectRemoteViews(context: Context, n: Notification): RemoteViewsInspect {
            val candidates = listOfNotNull(n.bigContentView, n.contentView, n.headsUpContentView)
            if (candidates.isEmpty()) return RemoteViewsInspect()
            var foundBase = 0L
            val foundTexts = ArrayList<String>()
            val foundClicks = ArrayList<String>()

            for (rv in candidates) {
                try {
                    val inflated = inflateRemoteViewsSafely(context, rv) ?: continue
                    walkViewTree(inflated, foundTexts, foundClicks) { base ->
                        if (foundBase == 0L && base > 0L) foundBase = base
                    }
                } catch (_: Exception) {
                }
            }
            return RemoteViewsInspect(foundBase, foundTexts, foundClicks)
        }

        private fun inflateRemoteViewsSafely(context: Context, rv: RemoteViews): View? {
            return try {
                val pkgCtx = try {
                    context.createPackageContext(rv.`package`, Context.CONTEXT_IGNORE_SECURITY)
                } catch (_: Exception) {
                    context
                }
                rv.apply(pkgCtx, FrameLayout(pkgCtx))
            } catch (_: Exception) {
                try {
                    rv.apply(context, FrameLayout(context))
                } catch (_: Exception) {
                    null
                }
            }
        }

        private fun walkViewTree(
            view: View,
            texts: MutableList<String>,
            clickLabels: MutableList<String>,
            onChronoBase: (Long) -> Unit
        ) {
            if (view.visibility != View.VISIBLE) return
            val desc = view.contentDescription?.toString()?.trim().orEmpty()
            if (view is Chronometer) {
                onChronoBase(view.base)
                val t = view.text?.toString()?.trim().orEmpty()
                if (t.isNotEmpty()) texts.add(t)
            } else if (view is TextView) {
                val t = view.text?.toString()?.trim().orEmpty()
                if (t.isNotEmpty()) texts.add(t)
            }
            if (desc.isNotEmpty() && (view.isClickable || hasClickableAncestor(view))) {
                clickLabels.add(desc)
            } else if (view is TextView && view.isClickable) {
                val t = view.text?.toString()?.trim().orEmpty()
                if (t.isNotEmpty()) clickLabels.add(t)
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    walkViewTree(view.getChildAt(i), texts, clickLabels, onChronoBase)
                }
            }
        }

        private fun parseTimerMatchSeconds(m: MatchResult): Long? {
            val g1 = m.groupValues.getOrNull(1)?.toLongOrNull() ?: return null
            val g2 = m.groupValues.getOrNull(2)?.toLongOrNull() ?: return null
            val g3 = m.groupValues.getOrNull(3)?.toLongOrNull()
            return if (g3 != null) {
                g1 * 3600L + g2 * 60L + g3
            } else {
                if (g1 > 12L) null else g1 * 60L + g2
            }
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
        val elapsedBase = extractConnectedElapsedBase(this, sbn) ?: return
        FloatingOverlayService.notifyCallConnectedElapsed(elapsedBase)
    }
}
