package com.callerfloat

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class FloatingOverlayService : Service() {

    companion object {
        const val PREF_UI = "overlay_ui"
        const val KEY_ENABLE_OUTGOING = "enable_outgoing"
        private const val ACTION_SHOW = "com.callerfloat.ACTION_SHOW"
        private const val ACTION_HIDE = "com.callerfloat.ACTION_HIDE"
        private const val EXTRA_NUMBER = "extra_number"
        private const val EXTRA_IS_TEST = "extra_is_test"
        private const val EXTRA_IS_OUTGOING = "extra_is_outgoing"
        private const val EXTRA_DELAY_MS = "extra_delay_ms"
        private const val KEY_Y = "overlay_y"

        fun show(context: Context, number: String, isTest: Boolean, isOutgoing: Boolean = false) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, FloatingOverlayService::class.java).apply {
                action = ACTION_SHOW
                putExtra(EXTRA_NUMBER, number)
                putExtra(EXTRA_IS_TEST, isTest)
                putExtra(EXTRA_IS_OUTGOING, isOutgoing)
            }
            context.startService(intent)
        }

        fun hideDelayed(context: Context, delayMs: Long = 3000L) {
            val intent = Intent(context, FloatingOverlayService::class.java).apply {
                action = ACTION_HIDE
                putExtra(EXTRA_DELAY_MS, delayMs)
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var lookupJob: Job? = null
    private var lastShownNumber: String? = null
    private var lastShownAt: Long = 0L

    private val hideRunnable = Runnable {
        removeOverlay()
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHOW -> {
                val number = intent.getStringExtra(EXTRA_NUMBER).orEmpty().trim()
                val isTest = intent.getBooleanExtra(EXTRA_IS_TEST, false)
                val isOutgoing = intent.getBooleanExtra(EXTRA_IS_OUTGOING, false)
                if (number.isNotEmpty()) {
                    handleShow(number, isTest, isOutgoing)
                }
            }
            ACTION_HIDE -> {
                val delay = intent.getLongExtra(EXTRA_DELAY_MS, 3000L)
                handler.removeCallbacks(hideRunnable)
                handler.postDelayed(hideRunnable, delay)
            }
        }
        return START_NOT_STICKY
    }

    private fun handleShow(rawNumber: String, isTest: Boolean, isOutgoing: Boolean) {
        if (!Settings.canDrawOverlays(this)) return
        val clean = PhoneGeoLookup.normalizeNumber(rawNumber)
        val now = System.currentTimeMillis()
        // Deduplicate if both CallScreeningService and CallStateReceiver fire within 2 seconds
        if (!isTest && clean == lastShownNumber && (now - lastShownAt) < 2000L && overlayView != null) {
            return
        }
        lastShownNumber = clean
        lastShownAt = now

        handler.removeCallbacks(hideRunnable)
        lookupJob?.cancel()

        // 1. Instant offline lookup (<5ms)
        val instant = OnlineTagLookup.lookupInstant(this, rawNumber)
        ensureOverlayView()
        renderInfo(instant, isOutgoing)

        // Auto-hide safety timer: 12s for test preview, 65s max for active call
        handler.postDelayed(hideRunnable, if (isTest) 12_000L else 65_000L)

        // 2. Async online lookup for spam/courier/enterprise tag
        if (instant.isLoadingOnline) {
            lookupJob = scope.launch {
                val enriched = OnlineTagLookup.enrichOnline(this@FloatingOverlayService, instant)
                renderInfo(enriched, isOutgoing)
                OnlineTagLookup.appendHistory(this@FloatingOverlayService, enriched, isOutgoing)
            }
        } else {
            OnlineTagLookup.appendHistory(this, instant, isOutgoing)
        }
    }

    private fun ensureOverlayView() {
        if (overlayView != null) return
        val windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        wm = windowManager

        val view = LayoutInflater.from(this).inflate(R.layout.view_caller_overlay, null)
        val savedY = getSharedPreferences(PREF_UI, MODE_PRIVATE).getInt(KEY_Y, 260)

        @Suppress("DEPRECATION")
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = savedY
        }

        view.findViewById<TextView>(R.id.btnClose).setOnClickListener {
            handler.removeCallbacks(hideRunnable)
            removeOverlay()
            stopSelf()
        }

        // Allow vertical dragging and persist user's preferred Y offset
        var initialY = 0
        var initialTouchY = 0f
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialY = params.y
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.y = (initialY + (event.rawY - initialTouchY).toInt()).coerceAtLeast(60)
                    try {
                        windowManager.updateViewLayout(view, params)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    getSharedPreferences(PREF_UI, MODE_PRIVATE).edit().putInt(KEY_Y, params.y).apply()
                    true
                }
                else -> false
            }
        }

        try {
            windowManager.addView(view, params)
            overlayView = view
            layoutParams = params
        } catch (_: Exception) {
        }
    }

    private fun renderInfo(info: CallerInfo, isOutgoing: Boolean) {
        val view = overlayView ?: return
        val root = view.findViewById<LinearLayout>(R.id.overlayRoot)
        val tvBadge = view.findViewById<TextView>(R.id.tvBadge)
        val tvSource = view.findViewById<TextView>(R.id.tvSource)
        val tvNumber = view.findViewById<TextView>(R.id.tvNumber)
        val tvLocation = view.findViewById<TextView>(R.id.tvLocation)
        val tvTagDetail = view.findViewById<TextView>(R.id.tvTagDetail)

        val dirPrefix = if (isOutgoing) "去电" else "来电"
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

        tvBadge.text = badgeLabel
        tvBadge.setTextColor(accentColor)
        (tvBadge.background?.mutate() as? GradientDrawable)?.setColor(pillBg)

        val borderStroke = (root.background?.mutate() as? GradientDrawable)
        borderStroke?.setStroke((1.5f * resources.displayMetrics.density).toInt(), pillBg)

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
    }

    override fun onDestroy() {
        handler.removeCallbacks(hideRunnable)
        lookupJob?.cancel()
        scope.cancel()
        removeOverlay()
        super.onDestroy()
    }
}
