package com.callerfloat

import android.Manifest
import android.app.AppOpsManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

class FloatingOverlayService : Service() {

    companion object {
        const val PREF_UI = "overlay_ui"
        const val KEY_ENABLE_OUTGOING = "enable_outgoing"
        const val IN_CALL_PHASE_WAITING = 0
        const val IN_CALL_PHASE_ACTIVE = 1
        const val IN_CALL_PHASE_ENDED = 2
        private const val ACTION_SHOW = "com.callerfloat.ACTION_SHOW"
        private const val ACTION_SHOW_INCALL = "com.callerfloat.ACTION_SHOW_INCALL"
        private const val ACTION_HIDE = "com.callerfloat.ACTION_HIDE"
        private const val EXTRA_NUMBER = "extra_number"
        private const val EXTRA_IS_TEST = "extra_is_test"
        private const val EXTRA_IS_OUTGOING = "extra_is_outgoing"
        private const val EXTRA_INITIAL_PHASE = "extra_initial_phase"
        private const val EXTRA_CONNECTED_BASE = "extra_connected_base"
        private const val EXTRA_DELAY_MS = "extra_delay_ms"
        private const val KEY_Y = "overlay_y"
        private const val KEY_BUBBLE_X = "bubble_x"
        private const val KEY_BUBBLE_Y = "bubble_y"

        @Volatile
        private var activeInstance: FloatingOverlayService? = null

        fun hasUsageStatsPermission(context: Context): Boolean {
            return try {
                val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
                val mode = appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
                mode == AppOpsManager.MODE_ALLOWED
            } catch (_: Exception) {
                false
            }
        }

        fun show(context: Context, number: String, isTest: Boolean, isOutgoing: Boolean = false) {
            if (!Settings.canDrawOverlays(context)) return
            // If CallerInCallService is already driving this live call, let it remain authoritative
            if (!isTest && CallerInCallService.isManagingCall()) return
            val running = activeInstance
            if (running != null) {
                running.handler.post {
                    running.handleShow(number, isTest, isOutgoing, fromInCall = false)
                }
                return
            }
            val intent = Intent(context, FloatingOverlayService::class.java).apply {
                action = ACTION_SHOW
                putExtra(EXTRA_NUMBER, number)
                putExtra(EXTRA_IS_TEST, isTest)
                putExtra(EXTRA_IS_OUTGOING, isOutgoing)
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun showFromInCall(
            context: Context,
            number: String,
            isOutgoing: Boolean,
            initialPhase: Int,
            connectedElapsedBase: Long
        ) {
            if (!Settings.canDrawOverlays(context)) return
            val running = activeInstance
            if (running != null) {
                running.handler.post {
                    running.handleShow(
                        rawNumber = number,
                        isTest = false,
                        isOutgoing = isOutgoing,
                        fromInCall = true,
                        initialPhase = initialPhase,
                        initialConnectedBase = connectedElapsedBase
                    )
                }
                return
            }
            val intent = Intent(context, FloatingOverlayService::class.java).apply {
                action = ACTION_SHOW_INCALL
                putExtra(EXTRA_NUMBER, number)
                putExtra(EXTRA_IS_OUTGOING, isOutgoing)
                putExtra(EXTRA_INITIAL_PHASE, initialPhase)
                putExtra(EXTRA_CONNECTED_BASE, connectedElapsedBase)
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun notifyInCallState(phase: Int, connectedElapsedBase: Long) {
            val running = activeInstance ?: return
            running.handler.post {
                running.onInCallStateUpdate(phase, connectedElapsedBase)
            }
        }

        fun notifyInCallAudioChanged(isMuted: Boolean, isSpeaker: Boolean) {
            val running = activeInstance ?: return
            running.handler.post {
                running.inCallMuted = isMuted
                running.inCallSpeaker = isSpeaker
                running.updateAudioButtonsState()
            }
        }

        fun hideDelayed(context: Context, delayMs: Long = 3000L) {
            // Direct in-process call avoids Android 12+ BackgroundServiceStartNotAllowedException
            val running = activeInstance
            if (running != null) {
                running.handler.post {
                    running.onCallEnded(delayMs)
                }
                return
            }
            val intent = Intent(context, FloatingOverlayService::class.java).apply {
                action = ACTION_HIDE
                putExtra(EXTRA_DELAY_MS, delayMs)
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun notifyPhoneState(state: Int) {
            val running = activeInstance ?: return
            running.handler.post {
                running.handleExternalCallState(state)
            }
        }

        fun notifyCallConnectedElapsed(connectedElapsedBase: Long) {
            val running = activeInstance ?: return
            running.handler.post {
                running.onExactCallConnectedElapsed(connectedElapsedBase)
            }
        }
    }

    private enum class CallPhase {
        WAITING,
        ACTIVE,
        ENDED
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var lookupJob: Job? = null
    private var logoJob: Job? = null
    private var lastShownNumber: String? = null
    private var lastShownAt: Long = 0L

    private var isCollapsed: Boolean = false
    private var expandedAt: Long = 0L
    private var lastOutsideTapAt: Long = 0L
    private var currentIsTest: Boolean = false
    private var currentInfo: CallerInfo? = null
    private var currentIsOutgoing: Boolean = false

    // Active call lifecycle tracking for reliable 3s post-hangup dismissal & live timer
    private var hasSeenActiveCall: Boolean = false
    private var callEnded: Boolean = false
    private var callPhase: CallPhase = CallPhase.WAITING
    private var callStartedElapsed: Long = 0L
    private var callConnectedAt: Long = 0L
    private var finalDurationSec: Long = -1L
    private var managedByInCallService: Boolean = false
    private var inCallMuted: Boolean = false
    private var inCallSpeaker: Boolean = false
    private var isKeypadExpanded: Boolean = false
    private val dtmfBuffer = StringBuilder()
    private var testMuted: Boolean = false
    private var testSpeaker: Boolean = false
    private var idlePollsWithoutCall: Int = 0
    private var lastUsageEventTs: Long = 0L
    private var isUserOnCallUi: Boolean = true
    private val registeredCallbacks = mutableListOf<Pair<TelephonyManager, Any>>()

    private val hideRunnable = Runnable {
        stopCallMonitoring()
        stopTimerTick()
        removeOverlay()
        stopSelf()
    }

    private val timerTickRunnable = object : Runnable {
        override fun run() {
            if (overlayView == null || callPhase != CallPhase.ACTIVE) return
            renderCallPhase()
            handler.postDelayed(this, 1000L)
        }
    }

    private val testActiveRunnable = Runnable {
        if (overlayView != null && currentIsTest && callPhase == CallPhase.WAITING) {
            transitionToActive()
        }
    }

    private val testEndRunnable = Runnable {
        if (overlayView != null && currentIsTest && callPhase != CallPhase.ENDED) {
            transitionToEnded(delayMs = 3000L, allowTest = true)
        }
    }

    private val callMonitorRunnable = object : Runnable {
        override fun run() {
            if (overlayView == null || currentIsTest || callEnded) return

            // Auto-collapse into floating bubble when user leaves the call UI (e.g. Home / other app)
            checkLeftCallUiAndCollapse()
            if (!isCollapsed) {
                updateAudioButtonsState()
            }

            val state = getCurrentCallState()
            val active = state != TelephonyManager.CALL_STATE_IDLE || isCallCurrentlyActive() || CallerInCallService.isManagingCall()
            if (active) {
                hasSeenActiveCall = true
                idlePollsWithoutCall = 0
                if (!managedByInCallService && callPhase == CallPhase.WAITING) {
                    if (!currentIsOutgoing && state == TelephonyManager.CALL_STATE_OFFHOOK) {
                        // Incoming call: OFFHOOK means user just answered
                        transitionToActive()
                    } else {
                        // Outgoing call: wait for system call notification chronometer / RemoteViews timer
                        val connectedBase = CallNotificationListener.queryConnectedElapsedBase(this@FloatingOverlayService)
                        if (connectedBase != null) {
                            onExactCallConnectedElapsed(connectedBase)
                        }
                    }
                }
            } else {
                if (hasSeenActiveCall) {
                    // Call just transitioned from active/ringing/dialing -> idle
                    onCallEnded(3000L)
                    return
                } else {
                    // Never saw active call (e.g. instant hangup/cancel right after dialing)
                    idlePollsWithoutCall++
                    if (idlePollsWithoutCall >= 15) { // 6 seconds continuous idle -> close in 3s
                        onCallEnded(3000L)
                        return
                    }
                }
            }
            handler.postDelayed(this, 400L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        activeInstance = this
        when (intent?.action) {
            ACTION_SHOW -> {
                val number = intent.getStringExtra(EXTRA_NUMBER).orEmpty().trim()
                val isTest = intent.getBooleanExtra(EXTRA_IS_TEST, false)
                val isOutgoing = intent.getBooleanExtra(EXTRA_IS_OUTGOING, false)
                if (number.isNotEmpty()) {
                    handleShow(number, isTest, isOutgoing, fromInCall = false)
                }
            }
            ACTION_SHOW_INCALL -> {
                val number = intent.getStringExtra(EXTRA_NUMBER).orEmpty().trim()
                val isOutgoing = intent.getBooleanExtra(EXTRA_IS_OUTGOING, false)
                val initPhase = intent.getIntExtra(EXTRA_INITIAL_PHASE, IN_CALL_PHASE_WAITING)
                val connBase = intent.getLongExtra(EXTRA_CONNECTED_BASE, 0L)
                if (number.isNotEmpty()) {
                    handleShow(
                        rawNumber = number,
                        isTest = false,
                        isOutgoing = isOutgoing,
                        fromInCall = true,
                        initialPhase = initPhase,
                        initialConnectedBase = connBase
                    )
                }
            }
            ACTION_HIDE -> {
                val delay = intent.getLongExtra(EXTRA_DELAY_MS, 3000L)
                onCallEnded(delay)
            }
        }
        return START_NOT_STICKY
    }

    private fun handleShow(
        rawNumber: String,
        isTest: Boolean,
        isOutgoing: Boolean,
        fromInCall: Boolean = false,
        initialPhase: Int = IN_CALL_PHASE_WAITING,
        initialConnectedBase: Long = 0L
    ) {
        if (!Settings.canDrawOverlays(this)) return
        val clean = PhoneGeoLookup.normalizeNumber(rawNumber)
        val now = System.currentTimeMillis()
        // Deduplicate non-InCall triggers; allow authoritative InCallService to take over cleanly
        if (!isTest && !fromInCall && clean == lastShownNumber && (now - lastShownAt) < 2000L && overlayView != null && !callEnded) {
            return
        }
        lastShownNumber = clean
        lastShownAt = now
        currentIsTest = isTest
        currentIsOutgoing = isOutgoing
        managedByInCallService = fromInCall
        hasSeenActiveCall = fromInCall
        callEnded = false
        callPhase = when {
            fromInCall && initialPhase == IN_CALL_PHASE_ACTIVE -> CallPhase.ACTIVE
            fromInCall && initialPhase == IN_CALL_PHASE_ENDED -> CallPhase.ENDED
            else -> CallPhase.WAITING
        }
        callStartedElapsed = SystemClock.elapsedRealtime()
        callConnectedAt = if (callPhase == CallPhase.ACTIVE) {
            if (initialConnectedBase > 0L) initialConnectedBase else SystemClock.elapsedRealtime()
        } else 0L
        finalDurationSec = -1L
        inCallMuted = CallerInCallService.isMutedState
        inCallSpeaker = CallerInCallService.isSpeakerState
        isKeypadExpanded = false
        dtmfBuffer.clear()
        testMuted = false
        testSpeaker = false
        idlePollsWithoutCall = 0
        isUserOnCallUi = if (isTest || fromInCall) true else detectInitialOnCallUi()

        handler.removeCallbacks(hideRunnable)
        handler.removeCallbacks(testActiveRunnable)
        handler.removeCallbacks(testEndRunnable)
        stopTimerTick()
        stopCallMonitoring()
        lookupJob?.cancel()
        logoJob?.cancel()

        // 1. Instant offline lookup (<5ms)
        val instant = OnlineTagLookup.lookupInstant(this, rawNumber)
        currentInfo = instant
        ensureOverlayView()
        overlayView?.findViewById<LinearLayout>(R.id.dtmfKeypadContainer)?.visibility = View.GONE
        overlayView?.findViewById<TextView>(R.id.tvDtmfTyped)?.text = ""
        if (isCollapsed) {
            expandFromBubble(resetTimer = false)
        } else {
            expandedAt = SystemClock.elapsedRealtime()
            lastOutsideTapAt = 0L
            lastUsageEventTs = System.currentTimeMillis()
            updateHintText()
        }
        renderInfo(instant, isOutgoing)
        renderCallPhase()
        if (callPhase == CallPhase.ACTIVE) {
            handler.postDelayed(timerTickRunnable, 1000L)
        }

        if (isTest) {
            // Test preview: 3s waiting -> live counting -> 3s ended -> auto-close at 25s
            handler.postDelayed(testActiveRunnable, 3_000L)
            handler.postDelayed(testEndRunnable, 22_000L)
        } else {
            // Start call/foreground monitoring (for InCallService, Telecom drives exact states; monitor handles foreground auto-collapse)
            startCallMonitoring()
            handler.postDelayed(hideRunnable, 600_000L)
        }

        // 2. Async online lookup for spam/courier/enterprise tag
        if (instant.isLoadingOnline) {
            lookupJob = scope.launch {
                val enriched = OnlineTagLookup.enrichOnline(this@FloatingOverlayService, instant)
                currentInfo = enriched
                renderInfo(enriched, isOutgoing)
                OnlineTagLookup.appendHistory(this@FloatingOverlayService, enriched, isOutgoing)
            }
        } else {
            OnlineTagLookup.appendHistory(this, instant, isOutgoing)
        }
    }

    private fun onInCallStateUpdate(phase: Int, connectedElapsedBase: Long) {
        if (overlayView == null || currentIsTest) return
        managedByInCallService = true
        when (phase) {
            IN_CALL_PHASE_WAITING -> {
                if (callPhase != CallPhase.ACTIVE && !callEnded) {
                    callPhase = CallPhase.WAITING
                    renderCallPhase()
                }
            }
            IN_CALL_PHASE_ACTIVE -> {
                val base = if (connectedElapsedBase > 0L) connectedElapsedBase else SystemClock.elapsedRealtime()
                onExactCallConnectedElapsed(base)
            }
            IN_CALL_PHASE_ENDED -> {
                transitionToEnded(delayMs = 3000L, allowTest = false)
            }
        }
    }

    private fun handleExternalCallState(state: Int) {
        if (overlayView == null || currentIsTest || callEnded) return
        if (managedByInCallService) return // InCallService provides exact Telecom callbacks directly
        when (state) {
            TelephonyManager.CALL_STATE_RINGING -> {
                hasSeenActiveCall = true
                idlePollsWithoutCall = 0
                if (callPhase != CallPhase.ACTIVE) {
                    callPhase = CallPhase.WAITING
                    renderCallPhase()
                }
            }
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                hasSeenActiveCall = true
                idlePollsWithoutCall = 0
                if (callPhase == CallPhase.WAITING) {
                    if (!currentIsOutgoing) {
                        // Incoming call answered -> start counting immediately
                        transitionToActive()
                    } else {
                        // Outgoing call dialing starts in OFFHOOK; keep WAITING until remote actually answers
                        val connectedBase = CallNotificationListener.queryConnectedElapsedBase(this)
                        if (connectedBase != null) {
                            onExactCallConnectedElapsed(connectedBase)
                        }
                    }
                }
            }
            TelephonyManager.CALL_STATE_IDLE -> {
                if (hasSeenActiveCall && !isCallCurrentlyActive()) {
                    onCallEnded(3000L)
                }
            }
        }
    }

    private fun onExactCallConnectedElapsed(connectedElapsedBase: Long) {
        if (overlayView == null || currentIsTest || callEnded) return
        // Reject stale timer bases from a previous call before this call started
        if (connectedElapsedBase < callStartedElapsed - 5000L) return
        val nowElapsed = SystemClock.elapsedRealtime()
        val clampedBase = connectedElapsedBase.coerceAtMost(nowElapsed)
        if (callPhase == CallPhase.WAITING) {
            hasSeenActiveCall = true
            callPhase = CallPhase.ACTIVE
            callConnectedAt = clampedBase
            finalDurationSec = -1L
            renderCallPhase()
            stopTimerTick()
            handler.postDelayed(timerTickRunnable, 1000L)
        } else if (callPhase == CallPhase.ACTIVE) {
            // Re-sync cleanly with Samsung system chronometer
            callConnectedAt = clampedBase
            renderCallPhase()
        }
    }

    private fun transitionToActive() {
        if (callPhase == CallPhase.ACTIVE || callPhase == CallPhase.ENDED) return
        callPhase = CallPhase.ACTIVE
        callConnectedAt = SystemClock.elapsedRealtime()
        finalDurationSec = -1L
        renderCallPhase()
        stopTimerTick()
        handler.postDelayed(timerTickRunnable, 1000L)
    }

    private fun transitionToEnded(delayMs: Long, allowTest: Boolean = false) {
        if (overlayView == null) {
            stopSelf()
            return
        }
        if (currentIsTest && !allowTest) return
        if (callEnded) return
        if (callPhase == CallPhase.ACTIVE && callConnectedAt > 0L) {
            finalDurationSec = ((SystemClock.elapsedRealtime() - callConnectedAt) / 1000L).coerceAtLeast(0L)
        }
        callEnded = true
        callPhase = CallPhase.ENDED
        stopTimerTick()
        stopCallMonitoring()
        renderCallPhase()
        handler.removeCallbacks(hideRunnable)
        handler.postDelayed(hideRunnable, delayMs)
    }

    private fun stopTimerTick() {
        handler.removeCallbacks(timerTickRunnable)
    }

    private fun onCallEnded(delayMs: Long = 3000L) {
        transitionToEnded(delayMs, allowTest = false)
    }

    private fun startCallMonitoring() {
        stopCallMonitoring()
        lastUsageEventTs = System.currentTimeMillis()
        val initialState = getCurrentCallState()
        if (initialState != TelephonyManager.CALL_STATE_IDLE || isCallCurrentlyActive()) {
            hasSeenActiveCall = true
            if (!currentIsOutgoing && initialState == TelephonyManager.CALL_STATE_OFFHOOK) {
                transitionToActive()
            } else {
                CallNotificationListener.queryConnectedElapsedBase(this)?.let {
                    onExactCallConnectedElapsed(it)
                }
            }
        }
        handler.postDelayed(callMonitorRunnable, 400L)

        // Register modern TelephonyCallback on Android 12+ across default + all active SIMs
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        ) {
            val baseTm = getSystemService(TelephonyManager::class.java) ?: return
            val targets = mutableListOf(baseTm)
            try {
                val sm = getSystemService(SubscriptionManager::class.java)
                val subs = sm?.activeSubscriptionInfoList.orEmpty()
                for (sub in subs) {
                    targets.add(baseTm.createForSubscriptionId(sub.subscriptionId))
                }
            } catch (_: Exception) {
            }

            for (tm in targets) {
                try {
                    val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                        override fun onCallStateChanged(state: Int) {
                            handleExternalCallState(state)
                        }
                    }
                    tm.registerTelephonyCallback(mainExecutor, cb)
                    registeredCallbacks.add(tm to cb)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun stopCallMonitoring() {
        handler.removeCallbacks(callMonitorRunnable)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            for ((tm, cb) in registeredCallbacks) {
                try {
                    tm.unregisterTelephonyCallback(cb as TelephonyCallback)
                } catch (_: Exception) {
                }
            }
        }
        registeredCallbacks.clear()
    }

    private fun checkLeftCallUiAndCollapse() {
        if (!hasUsageStatsPermission(this)) return
        val usm = getSystemService(UsageStatsManager::class.java) ?: return
        val now = System.currentTimeMillis()
        val start = if (lastUsageEventTs > 0L) lastUsageEventTs else (now - 1500L)
        if (now <= start) return

        try {
            val events = usm.queryEvents(start, now)
            val event = UsageEvents.Event()
            var latestResumedPkg: String? = null
            var latestTs = start
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED && event.timeStamp > latestTs) {
                    latestTs = event.timeStamp
                    latestResumedPkg = event.packageName
                }
            }
            if (latestTs > lastUsageEventTs) {
                lastUsageEventTs = latestTs
            }
            if (latestResumedPkg != null && !isTransientSystemPackage(latestResumedPkg)) {
                val nowOnCallUi = isCallUiPackage(latestResumedPkg)
                isUserOnCallUi = nowOnCallUi
                if (!nowOnCallUi && !isCollapsed && (SystemClock.elapsedRealtime() - expandedAt) >= 500L) {
                    collapseToBubble()
                } else if (!isCollapsed) {
                    updateHintText()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun detectInitialOnCallUi(): Boolean {
        if (!hasUsageStatsPermission(this)) return true
        val usm = getSystemService(UsageStatsManager::class.java) ?: return true
        val now = System.currentTimeMillis()
        return try {
            val events = usm.queryEvents(now - 300_000L, now)
            val event = UsageEvents.Event()
            var latestPkg: String? = null
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED &&
                    !isTransientSystemPackage(event.packageName)
                ) {
                    latestPkg = event.packageName
                }
            }
            if (latestPkg == null) true else isCallUiPackage(latestPkg)
        } catch (_: Exception) {
            true
        }
    }

    private fun isTransientSystemPackage(pkg: String): Boolean {
        val lower = pkg.lowercase(java.util.Locale.US)
        return lower == packageName.lowercase(java.util.Locale.US) ||
            lower == "com.android.systemui" ||
            lower == "com.samsung.android.app.aodservice"
    }

    private fun isCallUiPackage(pkg: String): Boolean {
        val lower = pkg.lowercase(java.util.Locale.US)
        return lower.contains("incallui") ||
            lower.contains("dialer") ||
            lower.contains("telecom") ||
            lower == "com.samsung.android.app.contacts"
    }

    private fun openInCallScreen() {
        var opened = false
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.READ_PHONE_STATE
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            try {
                val telecom = getSystemService(TelecomManager::class.java)
                if (telecom != null && telecom.isInCall) {
                    telecom.showInCallScreen(false)
                    opened = true
                }
            } catch (_: Exception) {
            }
        }
        if (opened) {
            isUserOnCallUi = true
            lastUsageEventTs = System.currentTimeMillis()
            expandedAt = SystemClock.elapsedRealtime()
            lastOutsideTapAt = 0L
            updateHintText()
        }
    }

    private fun updateHintText() {
        val tvHint = overlayView?.findViewById<TextView>(R.id.tvOverlayHint) ?: return
        tvHint.text = when {
            currentIsTest -> "双击卡片外缩为浮窗球 · 按住可上下拖动"
            managedByInCallService -> "纯浮窗接管模式 · 双击外部或点 — 缩为浮窗球"
            !isUserOnCallUi -> "轻点卡片返回通话 · 点卡片外缩为浮窗球"
            else -> "双击卡片外缩为浮窗球 · 按住可上下拖动"
        }
    }

    private fun getCurrentCallState(): Int {
        val hasPhonePerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        var best = TelephonyManager.CALL_STATE_IDLE

        if (hasPhonePerm) {
            try {
                val baseTm = getSystemService(TelephonyManager::class.java)
                if (baseTm != null) {
                    @Suppress("DEPRECATION")
                    val s = baseTm.callState
                    if (s == TelephonyManager.CALL_STATE_OFFHOOK) return TelephonyManager.CALL_STATE_OFFHOOK
                    if (s == TelephonyManager.CALL_STATE_RINGING) best = s

                    val sm = getSystemService(SubscriptionManager::class.java)
                    for (sub in sm?.activeSubscriptionInfoList.orEmpty()) {
                        @Suppress("DEPRECATION")
                        val subState = baseTm.createForSubscriptionId(sub.subscriptionId).callState
                        if (subState == TelephonyManager.CALL_STATE_OFFHOOK) return TelephonyManager.CALL_STATE_OFFHOOK
                        if (subState == TelephonyManager.CALL_STATE_RINGING) best = subState
                    }
                }
            } catch (_: Exception) {
            }
        }

        // Permission-free AudioManager fallback
        try {
            val am = getSystemService(AudioManager::class.java)
            if (am != null) {
                when (am.mode) {
                    AudioManager.MODE_IN_CALL -> return TelephonyManager.CALL_STATE_OFFHOOK
                    AudioManager.MODE_RINGTONE -> if (best == TelephonyManager.CALL_STATE_IDLE) {
                        best = TelephonyManager.CALL_STATE_RINGING
                    }
                }
            }
        } catch (_: Exception) {
        }
        return best
    }

    private fun isCallCurrentlyActive(): Boolean {
        val hasPhonePerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED

        if (hasPhonePerm) {
            // 1. TelecomManager.isInCall covers SIM1, SIM2, VoLTE, outgoing dialing, ringing, active
            try {
                val telecom = getSystemService(TelecomManager::class.java)
                if (telecom != null && telecom.isInCall) return true
            } catch (_: Exception) {
            }

            // 2. TelephonyManager.callState across default & active SIMs
            try {
                val baseTm = getSystemService(TelephonyManager::class.java)
                if (baseTm != null) {
                    @Suppress("DEPRECATION")
                    if (baseTm.callState != TelephonyManager.CALL_STATE_IDLE) return true
                    val sm = getSystemService(SubscriptionManager::class.java)
                    for (sub in sm?.activeSubscriptionInfoList.orEmpty()) {
                        @Suppress("DEPRECATION")
                        val subState = baseTm.createForSubscriptionId(sub.subscriptionId).callState
                        if (subState != TelephonyManager.CALL_STATE_IDLE) return true
                    }
                }
            } catch (_: Exception) {
            }
        }

        // 3. Permission-free fallback via AudioManager mode
        try {
            val am = getSystemService(AudioManager::class.java)
            if (am != null) {
                val mode = am.mode
                if (mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL) {
                    return true
                }
            }
        } catch (_: Exception) {
        }

        return false
    }

    @Suppress("DEPRECATION")
    private fun expandedFlags(): Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

    @Suppress("DEPRECATION")
    private fun collapsedFlags(): Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

    private fun cardWidthPx(): Int {
        val dm = resources.displayMetrics
        return (dm.widthPixels - (28f * dm.density).toInt()).coerceAtLeast((240f * dm.density).toInt())
    }

    private fun bubbleSizePx(): Int = (56f * resources.displayMetrics.density).toInt()
    private fun edgeMarginPx(): Int = (10f * resources.displayMetrics.density).toInt()

    private fun ensureOverlayView() {
        if (overlayView != null) return
        val windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        wm = windowManager

        val view = LayoutInflater.from(this).inflate(R.layout.view_caller_overlay, null)
        val overlayRoot = view.findViewById<LinearLayout>(R.id.overlayRoot)
        val bubbleRoot = view.findViewById<LinearLayout>(R.id.bubbleRoot)
        val prefs = getSharedPreferences(PREF_UI, MODE_PRIVATE)
        val savedY = prefs.getInt(KEY_Y, 260)
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        val params = WindowManager.LayoutParams(
            cardWidthPx(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            expandedFlags(),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = savedY
        }

        // Outside-tap collapse:
        // - Outside call UI (e.g. expanded over Home/WeChat): single tap anywhere outside collapses immediately
        // - Inside call UI (or test preview): require double-tap outside so tapping speakerphone/mute won't collapse
        view.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE &&
                !isCollapsed &&
                (SystemClock.elapsedRealtime() - expandedAt) > 280L
            ) {
                if (!currentIsTest && !isUserOnCallUi) {
                    lastOutsideTapAt = 0L
                    collapseToBubble()
                } else {
                    val now = SystemClock.elapsedRealtime()
                    val delta = now - lastOutsideTapAt
                    if (lastOutsideTapAt > 0L && delta in 40L..420L) {
                        lastOutsideTapAt = 0L
                        collapseToBubble()
                    } else {
                        lastOutsideTapAt = now
                    }
                }
                true
            } else {
                false
            }
        }

        view.findViewById<TextView>(R.id.btnMinimize).setOnClickListener {
            collapseToBubble()
        }

        view.findViewById<TextView>(R.id.btnClose).setOnClickListener {
            handler.removeCallbacks(hideRunnable)
            handler.removeCallbacks(testActiveRunnable)
            handler.removeCallbacks(testEndRunnable)
            stopTimerTick()
            stopCallMonitoring()
            removeOverlay()
            stopSelf()
        }

        // Call action buttons: Answer / Speaker / Mute / Keypad / Hang Up
        view.findViewById<TextView>(R.id.btnActionAnswer).setOnClickListener {
            handleAnswerClick()
        }
        view.findViewById<TextView>(R.id.btnActionMute).setOnClickListener {
            handleMuteClick()
        }
        view.findViewById<TextView>(R.id.btnActionSpeaker).setOnClickListener {
            handleSpeakerClick()
        }
        view.findViewById<TextView>(R.id.btnActionKeypad).setOnClickListener {
            toggleDtmfKeypad()
        }
        view.findViewById<TextView>(R.id.btnActionHangup).setOnClickListener {
            handleHangupClick()
        }
        buildOverlayDtmfKeypad(view)

        // Expanded card: vertical dragging & persist preferred Y offset
        var cardInitialY = 0
        var cardInitialTouchY = 0f
        var cardMoved = false
        overlayRoot.setOnTouchListener { _, event ->
            if (isCollapsed) return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    cardInitialY = params.y
                    cardInitialTouchY = event.rawY
                    cardMoved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - cardInitialTouchY
                    if (!cardMoved && abs(dy) > touchSlop) {
                        cardMoved = true
                    }
                    if (cardMoved) {
                        val maxY = (resources.displayMetrics.heightPixels - 180).coerceAtLeast(120)
                        params.y = (cardInitialY + dy.toInt()).coerceIn(60, maxY)
                        safeUpdateLayout(view, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (cardMoved) {
                        prefs.edit().putInt(KEY_Y, params.y).apply()
                    } else if (!currentIsTest && !managedByInCallService && isCallCurrentlyActive()) {
                        openInCallScreen()
                    }
                    true
                }
                else -> false
            }
        }

        // Floating bubble: tap to expand, drag to move & snap to left/right edge
        var bubbleStartX = 0
        var bubbleStartY = 0
        var bubbleDownRawX = 0f
        var bubbleDownRawY = 0f
        var bubbleMoved = false
        bubbleRoot.setOnTouchListener { _, event ->
            if (!isCollapsed) return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    bubbleStartX = params.x
                    bubbleStartY = params.y
                    bubbleDownRawX = event.rawX
                    bubbleDownRawY = event.rawY
                    bubbleMoved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - bubbleDownRawX
                    val dy = event.rawY - bubbleDownRawY
                    if (!bubbleMoved && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        bubbleMoved = true
                    }
                    if (bubbleMoved) {
                        val dm = resources.displayMetrics
                        val size = bubbleSizePx()
                        val maxX = (dm.widthPixels - size).coerceAtLeast(0)
                        val maxY = (dm.heightPixels - size - 60).coerceAtLeast(60)
                        params.x = (bubbleStartX + dx.toInt()).coerceIn(0, maxX)
                        params.y = (bubbleStartY + dy.toInt()).coerceIn(60, maxY)
                        safeUpdateLayout(view, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!bubbleMoved) {
                        expandFromBubble(resetTimer = true)
                    } else {
                        val dm = resources.displayMetrics
                        val size = bubbleSizePx()
                        val margin = edgeMarginPx()
                        val centerX = params.x + size / 2
                        params.x = if (centerX < dm.widthPixels / 2) {
                            margin
                        } else {
                            (dm.widthPixels - size - margin).coerceAtLeast(margin)
                        }
                        safeUpdateLayout(view, params)
                        prefs.edit()
                            .putInt(KEY_BUBBLE_X, params.x)
                            .putInt(KEY_BUBBLE_Y, params.y)
                            .apply()
                    }
                    true
                }
                else -> false
            }
        }

        try {
            windowManager.addView(view, params)
            overlayView = view
            layoutParams = params
            isCollapsed = false
            expandedAt = SystemClock.elapsedRealtime()
        } catch (_: Exception) {
        }
    }

    private fun collapseToBubble() {
        val view = overlayView ?: return
        val params = layoutParams ?: return
        if (isCollapsed) return

        isCollapsed = true
        lastOutsideTapAt = 0L
        val overlayRoot = view.findViewById<LinearLayout>(R.id.overlayRoot)
        val bubbleRoot = view.findViewById<LinearLayout>(R.id.bubbleRoot)
        overlayRoot.visibility = View.GONE
        bubbleRoot.visibility = View.VISIBLE

        val dm = resources.displayMetrics
        val size = bubbleSizePx()
        val margin = edgeMarginPx()
        val prefs = getSharedPreferences(PREF_UI, MODE_PRIVATE)
        val defaultX = (dm.widthPixels - size - margin).coerceAtLeast(margin)
        val savedBubbleX = prefs.getInt(KEY_BUBBLE_X, -1)
        val savedBubbleY = prefs.getInt(KEY_BUBBLE_Y, -1)
        val cardY = prefs.getInt(KEY_Y, 260)

        params.width = WindowManager.LayoutParams.WRAP_CONTENT
        params.height = WindowManager.LayoutParams.WRAP_CONTENT
        params.gravity = Gravity.TOP or Gravity.START
        params.flags = collapsedFlags()
        params.x = if (savedBubbleX >= 0) {
            savedBubbleX.coerceIn(margin, defaultX)
        } else {
            defaultX
        }
        val maxY = (dm.heightPixels - size - 80).coerceAtLeast(60)
        params.y = (if (savedBubbleY >= 0) savedBubbleY else cardY).coerceIn(60, maxY)

        safeUpdateLayout(view, params)

        bubbleRoot.scaleX = 0.72f
        bubbleRoot.scaleY = 0.72f
        bubbleRoot.alpha = 0.7f
        bubbleRoot.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(150).start()
    }

    private fun expandFromBubble(resetTimer: Boolean) {
        val view = overlayView ?: return
        val params = layoutParams ?: return

        isCollapsed = false
        expandedAt = SystemClock.elapsedRealtime()
        lastOutsideTapAt = 0L
        lastUsageEventTs = System.currentTimeMillis()
        if (!currentIsTest) {
            isUserOnCallUi = detectInitialOnCallUi()
        }
        val overlayRoot = view.findViewById<LinearLayout>(R.id.overlayRoot)
        val bubbleRoot = view.findViewById<LinearLayout>(R.id.bubbleRoot)
        bubbleRoot.visibility = View.GONE
        overlayRoot.visibility = View.VISIBLE
        updateHintText()

        val prefs = getSharedPreferences(PREF_UI, MODE_PRIVATE)
        val savedY = prefs.getInt(KEY_Y, 260)

        params.width = cardWidthPx()
        params.height = WindowManager.LayoutParams.WRAP_CONTENT
        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        params.flags = expandedFlags()
        params.x = 0
        params.y = savedY

        safeUpdateLayout(view, params)

        overlayRoot.scaleX = 0.92f
        overlayRoot.scaleY = 0.92f
        overlayRoot.alpha = 0.8f
        overlayRoot.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(150).start()

        if (resetTimer && currentIsTest && callPhase != CallPhase.ENDED) {
            handler.removeCallbacks(testEndRunnable)
            handler.postDelayed(testEndRunnable, 20_000L)
        }
    }

    private fun renderCallPhase() {
        val view = overlayView ?: return
        val tvCallStatus = view.findViewById<TextView>(R.id.tvCallStatus)
        val tvBubblePill = view.findViewById<TextView>(R.id.tvBubbleStatusPill)
        val density = resources.displayMetrics.density

        val (cardText, bubbleText, fgColor, bgColor, strokeColor) = when (callPhase) {
            CallPhase.WAITING -> {
                val waitText = if (currentIsOutgoing) "● 呼叫等待" else "● 等待接听"
                StatusStyle(
                    waitText,
                    "等待中",
                    Color.parseColor("#FCD34D"),
                    Color.parseColor("#33F59E0B"),
                    Color.parseColor("#88F59E0B")
                )
            }
            CallPhase.ACTIVE -> {
                val sec = if (callConnectedAt > 0L) {
                    ((SystemClock.elapsedRealtime() - callConnectedAt) / 1000L).coerceAtLeast(0L)
                } else 0L
                val timeStr = formatDuration(sec)
                StatusStyle(
                    "● 通话中 $timeStr",
                    timeStr,
                    Color.parseColor("#4ADE80"),
                    Color.parseColor("#3322C55E"),
                    Color.parseColor("#9922C55E")
                )
            }
            CallPhase.ENDED -> {
                val cardEnd = if (finalDurationSec >= 0L) {
                    "● 已挂断 ${formatDuration(finalDurationSec)}"
                } else {
                    "● 已挂断"
                }
                StatusStyle(
                    cardEnd,
                    "已挂断",
                    Color.parseColor("#FCA5A5"),
                    Color.parseColor("#44EF4444"),
                    Color.parseColor("#AAEF4444")
                )
            }
        }

        tvCallStatus.text = cardText
        tvCallStatus.setTextColor(fgColor)
        (tvCallStatus.background?.mutate() as? GradientDrawable)?.setColor(bgColor)

        tvBubblePill.text = bubbleText
        tvBubblePill.setTextColor(fgColor)
        (tvBubblePill.background?.mutate() as? GradientDrawable)?.setStroke((1.1f * density).toInt(), strokeColor)

        updateCallActionButtons()
    }

    private fun updateCallActionButtons() {
        val view = overlayView ?: return
        val actionsRow = view.findViewById<LinearLayout>(R.id.callActionsRow)
        val dtmfContainer = view.findViewById<LinearLayout>(R.id.dtmfKeypadContainer)
        val btnAnswer = view.findViewById<TextView>(R.id.btnActionAnswer)
        val btnMute = view.findViewById<TextView>(R.id.btnActionMute)
        val btnSpeaker = view.findViewById<TextView>(R.id.btnActionSpeaker)
        val btnKeypad = view.findViewById<TextView>(R.id.btnActionKeypad)
        val btnHangup = view.findViewById<TextView>(R.id.btnActionHangup)

        if (callPhase == CallPhase.ENDED) {
            actionsRow.visibility = View.GONE
            dtmfContainer.visibility = View.GONE
            isKeypadExpanded = false
            return
        }
        actionsRow.visibility = View.VISIBLE

        val showAnswer = !currentIsOutgoing && callPhase == CallPhase.WAITING
        btnAnswer.visibility = if (showAnswer) View.VISIBLE else View.GONE
        (btnAnswer.background?.mutate() as? GradientDrawable)?.setColor(Color.parseColor("#16A34A"))

        btnMute.visibility = if (showAnswer) View.GONE else View.VISIBLE
        btnSpeaker.visibility = if (showAnswer) View.GONE else View.VISIBLE

        // Show inline DTMF keypad button when InCallService is active (or during test preview after answering)
        val showKeypad = !showAnswer && (managedByInCallService || currentIsTest)
        btnKeypad.visibility = if (showKeypad) View.VISIBLE else View.GONE
        if (!showKeypad) {
            dtmfContainer.visibility = View.GONE
            isKeypadExpanded = false
        }

        btnHangup.text = if (showAnswer) "拒接" else "挂断"
        (btnHangup.background?.mutate() as? GradientDrawable)?.setColor(Color.parseColor("#DC2626"))

        updateAudioButtonsState()
    }

    private fun buildOverlayDtmfKeypad(view: View) {
        val grid = view.findViewById<GridLayout>(R.id.overlayDtmfGrid) ?: return
        if (grid.childCount > 0) return
        val digits = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#")
        val dp = resources.displayMetrics.density
        for (d in digits) {
            val btn = TextView(this).apply {
                text = d
                textSize = 16f
                setTextColor(Color.parseColor("#F8FAFC"))
                setTypeface(null, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = 10f * dp
                    setColor(Color.parseColor("#1E293B"))
                }
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = (36 * dp).toInt()
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins((3 * dp).toInt(), (3 * dp).toInt(), (3 * dp).toInt(), (3 * dp).toInt())
                }
                setOnClickListener {
                    dtmfBuffer.append(d)
                    view.findViewById<TextView>(R.id.tvDtmfTyped)?.text = dtmfBuffer.toString()
                    if (!currentIsTest) {
                        CallerInCallService.playDtmf(d[0])
                    }
                }
            }
            grid.addView(btn)
        }
    }

    private fun toggleDtmfKeypad() {
        val view = overlayView ?: return
        val container = view.findViewById<LinearLayout>(R.id.dtmfKeypadContainer) ?: return
        isKeypadExpanded = !isKeypadExpanded
        container.visibility = if (isKeypadExpanded) View.VISIBLE else View.GONE
        updateAudioButtonsState()
    }

    private fun updateAudioButtonsState() {
        val view = overlayView ?: return
        val btnMute = view.findViewById<TextView>(R.id.btnActionMute)
        val btnSpeaker = view.findViewById<TextView>(R.id.btnActionSpeaker)
        val btnKeypad = view.findViewById<TextView>(R.id.btnActionKeypad)
        val am = getSystemService(AudioManager::class.java)

        val isMuted = when {
            currentIsTest -> testMuted
            managedByInCallService -> inCallMuted
            else -> try {
                am?.isMicrophoneMute == true
            } catch (_: Exception) {
                false
            }
        }
        val isSpeaker = when {
            currentIsTest -> testSpeaker
            managedByInCallService -> inCallSpeaker
            else -> isSpeakerActive(am)
        }

        btnMute.text = if (isMuted) "已静音" else "静音"
        btnMute.setTextColor(if (isMuted) Color.WHITE else Color.parseColor("#E2E8F0"))
        (btnMute.background?.mutate() as? GradientDrawable)?.setColor(
            if (isMuted) Color.parseColor("#2563EB") else Color.parseColor("#243041")
        )

        btnSpeaker.text = if (isSpeaker) "免提开" else "免提"
        btnSpeaker.setTextColor(if (isSpeaker) Color.WHITE else Color.parseColor("#E2E8F0"))
        (btnSpeaker.background?.mutate() as? GradientDrawable)?.setColor(
            if (isSpeaker) Color.parseColor("#2563EB") else Color.parseColor("#243041")
        )

        btnKeypad.setTextColor(if (isKeypadExpanded) Color.WHITE else Color.parseColor("#E2E8F0"))
        (btnKeypad.background?.mutate() as? GradientDrawable)?.setColor(
            if (isKeypadExpanded) Color.parseColor("#2563EB") else Color.parseColor("#243041")
        )
    }

    private fun isSpeakerActive(am: AudioManager?): Boolean {
        if (am == null) return false
        return try {
            val api31Speaker = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            } else false
            @Suppress("DEPRECATION")
            api31Speaker || am.isSpeakerphoneOn
        } catch (_: Exception) {
            false
        }
    }

    private fun handleAnswerClick() {
        if (currentIsTest) {
            handler.removeCallbacks(testActiveRunnable)
            transitionToActive()
            return
        }
        if (managedByInCallService && CallerInCallService.answerCall()) {
            return
        }
        var ok = false
        val hasPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ANSWER_PHONE_CALLS
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            try {
                val telecom = getSystemService(TelecomManager::class.java)
                @Suppress("DEPRECATION")
                telecom?.acceptRingingCall()
                ok = true
            } catch (_: Exception) {
            }
        }
        if (!ok) {
            ok = CallNotificationListener.triggerCallNotificationAction(listOf("接听", "应答", "answer", "accept"))
        }
        if (!ok) {
            Toast.makeText(this, "请在来电浮窗首页开启「通话/联系人权限」以支持接听", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleHangupClick() {
        if (currentIsTest) {
            handler.removeCallbacks(testActiveRunnable)
            handler.removeCallbacks(testEndRunnable)
            transitionToEnded(delayMs = 3000L, allowTest = true)
            return
        }
        if (managedByInCallService && CallerInCallService.hangupCall()) {
            return
        }
        var ok = false
        val hasPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ANSWER_PHONE_CALLS
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            try {
                val telecom = getSystemService(TelecomManager::class.java)
                @Suppress("DEPRECATION")
                ok = telecom?.endCall() == true
            } catch (_: Exception) {
            }
        }
        if (!ok) {
            ok = CallNotificationListener.triggerCallNotificationAction(
                listOf("挂断", "拒绝", "拒接", "结束", "hang up", "decline", "end", "dismiss")
            )
        }
        if (!ok) {
            Toast.makeText(this, "请在来电浮窗首页开启「通话/联系人权限」以支持挂断", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleMuteClick() {
        if (currentIsTest) {
            testMuted = !testMuted
            updateAudioButtonsState()
            return
        }
        if (managedByInCallService && CallerInCallService.toggleMute()) {
            return
        }
        // 1. Primary: trigger Samsung InCallUI's native notification mute action
        val triggeredByNotif = CallNotificationListener.triggerCallNotificationAction(
            listOf("静音", "取消静音", "麦克风", "mute", "unmute")
        )
        // 2. Fallback: AudioManager microphone mute
        if (!triggeredByNotif) {
            val am = getSystemService(AudioManager::class.java)
            try {
                if (am != null) {
                    am.isMicrophoneMute = !am.isMicrophoneMute
                }
            } catch (_: Exception) {
            }
        }
        updateAudioButtonsState()
        handler.postDelayed({ updateAudioButtonsState() }, 250L)
        handler.postDelayed({ updateAudioButtonsState() }, 550L)
    }

    private fun handleSpeakerClick() {
        if (currentIsTest) {
            testSpeaker = !testSpeaker
            updateAudioButtonsState()
            return
        }
        if (managedByInCallService && CallerInCallService.toggleSpeaker()) {
            return
        }
        // 1. Primary: trigger Samsung InCallUI's native notification Speaker / 扬声器 / 免提 action
        // (On Android 12+, Telecom/InCallUI owns cellular call audio routing, so AudioManager alone is ignored)
        val triggeredByNotif = CallNotificationListener.triggerCallNotificationAction(
            listOf("扬声器", "免提", "外放", "扩音", "听筒", "speaker", "earpiece", "audio")
        )

        var audioApiOk = false
        if (!triggeredByNotif) {
            val am = getSystemService(AudioManager::class.java)
            if (am != null) {
                val nextSpeaker = !isSpeakerActive(am)
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        audioApiOk = if (nextSpeaker) {
                            val speaker = am.availableCommunicationDevices
                                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                            if (speaker != null) am.setCommunicationDevice(speaker) else false
                        } else {
                            am.clearCommunicationDevice()
                            true
                        }
                    }
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = nextSpeaker
                } catch (_: Exception) {
                }
            }
        }

        if (!triggeredByNotif && !audioApiOk) {
            if (!CallNotificationListener.isPermissionGranted(this)) {
                Toast.makeText(this, "请先在首页开启「去电精确计时权限（通知读取）」以控制免提", Toast.LENGTH_LONG).show()
            } else {
                // Jump straight to Samsung call screen so user can toggle speaker in 1 tap
                openInCallScreen()
            }
        }

        // Re-sync button highlight after Telecom audio routing settles
        updateAudioButtonsState()
        handler.postDelayed({ updateAudioButtonsState() }, 250L)
        handler.postDelayed({ updateAudioButtonsState() }, 600L)
    }

    private data class StatusStyle(
        val cardText: String,
        val bubbleText: String,
        val fgColor: Int,
        val bgColor: Int,
        val strokeColor: Int
    )

    private fun formatDuration(totalSeconds: Long): String {
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(java.util.Locale.US, "%02d:%02d", m, s)
        }
    }

    private fun safeUpdateLayout(view: View, params: WindowManager.LayoutParams) {
        try {
            wm?.updateViewLayout(view, params)
        } catch (_: Exception) {
        }
    }

    private fun renderInfo(info: CallerInfo, isOutgoing: Boolean) {
        val view = overlayView ?: return
        val root = view.findViewById<LinearLayout>(R.id.overlayRoot)
        val bubbleCircle = view.findViewById<FrameLayout>(R.id.bubbleCircle)
        val ivOverlayLogo = view.findViewById<ImageView>(R.id.ivOverlayLogo)
        val ivBubbleLogo = view.findViewById<ImageView>(R.id.ivBubbleLogo)
        val bubbleTextGroup = view.findViewById<LinearLayout>(R.id.bubbleTextGroup)
        val tvBadge = view.findViewById<TextView>(R.id.tvBadge)
        val tvSource = view.findViewById<TextView>(R.id.tvSource)
        val tvNumber = view.findViewById<TextView>(R.id.tvNumber)
        val tvLocation = view.findViewById<TextView>(R.id.tvLocation)
        val tvTagDetail = view.findViewById<TextView>(R.id.tvTagDetail)
        val tvBubbleIcon = view.findViewById<TextView>(R.id.tvBubbleIcon)
        val tvBubbleLabel = view.findViewById<TextView>(R.id.tvBubbleLabel)

        val dirPrefix = if (isOutgoing) "去电" else "来电"
        val dirArrow = if (isOutgoing) "↗" else "↙"
        tvNumber.text = info.formattedNumber
        val locText = listOf(info.location, info.carrier).filter { it.isNotBlank() }.joinToString(" · ")
        tvLocation.text = if (locText.isNotBlank()) locText else "未知归属地"
        tvSource.text = "$dirPrefix · ${info.source}"

        val (badgeLabel, accentColor, pillBg) = when (info.risk) {
            RiskLevel.DANGER -> Triple("${dirPrefix}高危", Color.parseColor("#FCA5A5"), Color.parseColor("#44EF4444"))
            RiskLevel.WARN -> Triple("${dirPrefix}甄别", Color.parseColor("#FCD34D"), Color.parseColor("#44F59E0B"))
            RiskLevel.SERVICE -> Triple("官方/服务", Color.parseColor("#7DD3FC"), Color.parseColor("#440EA5E9"))
            RiskLevel.CUSTOM -> Triple("已存备注", Color.parseColor("#D8B4FE"), Color.parseColor("#44A855F7"))
            RiskLevel.NORMAL -> Triple("${dirPrefix}识别", Color.parseColor("#86EFAC"), Color.parseColor("#3322C55E"))
        }

        val (bubbleIcon, bubbleText) = when (info.risk) {
            RiskLevel.DANGER -> "!" to "高危"
            RiskLevel.WARN -> "?" to "甄别"
            RiskLevel.SERVICE -> "★" to "官方"
            RiskLevel.CUSTOM -> "✎" to "备注"
            RiskLevel.NORMAL -> dirArrow to dirPrefix
        }

        tvBadge.text = badgeLabel
        tvBadge.setTextColor(accentColor)
        (tvBadge.background?.mutate() as? GradientDrawable)?.setColor(pillBg)

        val density = resources.displayMetrics.density
        (root.background?.mutate() as? GradientDrawable)?.setStroke((1.5f * density).toInt(), pillBg)

        // Update floating bubble appearance simultaneously (even if currently collapsed)
        tvBubbleIcon.text = bubbleIcon
        tvBubbleIcon.setTextColor(accentColor)
        tvBubbleLabel.text = bubbleText
        tvBubbleLabel.setTextColor(Color.parseColor("#F8FAFC"))
        (bubbleCircle.background?.mutate() as? GradientDrawable)?.setStroke((2f * density).toInt(), accentColor)

        // Render company/brand logo in both expanded card AND collapsed floating bubble
        val logoPx = (56f * density).toInt().coerceAtLeast(144)
        val instantLogo = BrandLogoProvider.getLogoSync(
            context = this,
            cleanNumber = info.rawNumber,
            tagOrName = info.tag,
            logoUrl = info.logoUrl,
            domain = info.brandDomain,
            category = info.brandCategory,
            sizePx = logoPx
        )
        if (instantLogo != null) {
            ivOverlayLogo.setImageBitmap(instantLogo)
            ivOverlayLogo.visibility = View.VISIBLE
            ivBubbleLogo.setImageBitmap(instantLogo)
            ivBubbleLogo.visibility = View.VISIBLE
            bubbleTextGroup.visibility = View.GONE
        } else {
            ivOverlayLogo.visibility = View.GONE
            ivBubbleLogo.visibility = View.GONE
            bubbleTextGroup.visibility = View.VISIBLE
        }

        // Load real official HD company logo (Apple App Store CDN / favicon / custom PNG) & cache to disk
        if (ThirdPartyConfig.isCloudLogosEnabled(this) &&
            (info.logoUrl.isNotBlank() || info.brandDomain.isNotBlank() || info.tag.isNotBlank())
        ) {
            logoJob?.cancel()
            logoJob = scope.launch {
                val realBmp = BrandLogoProvider.loadRealLogoAsync(
                    context = this@FloatingOverlayService,
                    cleanNumber = info.rawNumber,
                    tagOrName = info.tag,
                    logoUrl = info.logoUrl,
                    domain = info.brandDomain,
                    sizePx = logoPx
                )
                if (realBmp != null && overlayView != null && currentInfo?.rawNumber == info.rawNumber) {
                    ivOverlayLogo.setImageBitmap(realBmp)
                    ivOverlayLogo.visibility = View.VISIBLE
                    ivBubbleLogo.setImageBitmap(realBmp)
                    ivBubbleLogo.visibility = View.VISIBLE
                    bubbleTextGroup.visibility = View.GONE
                }
            }
        }

        if (info.isLoadingOnline) {
            val baseHint = if (info.tag.isNotBlank()) "${info.tag} · " else ""
            tvTagDetail.text = "${baseHint}正在联网核查陌生号码标记..."
            tvTagDetail.setTextColor(Color.parseColor("#93C5FD"))
        } else {
            tvTagDetail.text = if (info.tag.isNotBlank()) info.tag else "暂未查到异常标记"
            tvTagDetail.setTextColor(accentColor)
        }
    }

    private fun removeOverlay() {
        val v = overlayView ?: return
        try {
            wm?.removeView(v)
        } catch (_: Exception) {
        }
        overlayView = null
        layoutParams = null
        isCollapsed = false
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        handler.removeCallbacks(hideRunnable)
        handler.removeCallbacks(testActiveRunnable)
        handler.removeCallbacks(testEndRunnable)
        stopTimerTick()
        stopCallMonitoring()
        lookupJob?.cancel()
        logoJob?.cancel()
        scope.cancel()
        removeOverlay()
        super.onDestroy()
    }
}
