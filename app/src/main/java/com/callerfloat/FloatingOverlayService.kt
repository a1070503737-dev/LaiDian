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
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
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
        private const val ACTION_SHOW = "com.callerfloat.ACTION_SHOW"
        private const val ACTION_HIDE = "com.callerfloat.ACTION_HIDE"
        private const val EXTRA_NUMBER = "extra_number"
        private const val EXTRA_IS_TEST = "extra_is_test"
        private const val EXTRA_IS_OUTGOING = "extra_is_outgoing"
        private const val EXTRA_DELAY_MS = "extra_delay_ms"
        private const val KEY_Y = "overlay_y"
        private const val KEY_BUBBLE_X = "bubble_x"
        private const val KEY_BUBBLE_Y = "bubble_y"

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

    private var isCollapsed: Boolean = false
    private var expandedAt: Long = 0L
    private var currentIsTest: Boolean = false
    private var currentInfo: CallerInfo? = null
    private var currentIsOutgoing: Boolean = false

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
        currentIsTest = isTest
        currentIsOutgoing = isOutgoing

        handler.removeCallbacks(hideRunnable)
        lookupJob?.cancel()

        // 1. Instant offline lookup (<5ms)
        val instant = OnlineTagLookup.lookupInstant(this, rawNumber)
        currentInfo = instant
        ensureOverlayView()
        if (isCollapsed) {
            expandFromBubble(resetTimer = false)
        } else {
            expandedAt = SystemClock.elapsedRealtime()
        }
        renderInfo(instant, isOutgoing)

        // Auto-hide safety timer: 25s for test preview (enough time to try bubble toggle), 65s max for active call
        handler.postDelayed(hideRunnable, if (isTest) 25_000L else 65_000L)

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

        // Tap outside the expanded card -> collapse into floating bubble
        view.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE &&
                !isCollapsed &&
                (SystemClock.elapsedRealtime() - expandedAt) > 280L
            ) {
                collapseToBubble()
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
            removeOverlay()
            stopSelf()
        }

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
        val overlayRoot = view.findViewById<LinearLayout>(R.id.overlayRoot)
        val bubbleRoot = view.findViewById<LinearLayout>(R.id.bubbleRoot)
        bubbleRoot.visibility = View.GONE
        overlayRoot.visibility = View.VISIBLE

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

        if (resetTimer) {
            handler.removeCallbacks(hideRunnable)
            handler.postDelayed(hideRunnable, if (currentIsTest) 25_000L else 65_000L)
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
        val bubbleRoot = view.findViewById<LinearLayout>(R.id.bubbleRoot)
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
        (bubbleRoot.background?.mutate() as? GradientDrawable)?.setStroke((2f * density).toInt(), accentColor)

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
        handler.removeCallbacks(hideRunnable)
        lookupJob?.cancel()
        scope.cancel()
        removeOverlay()
        super.onDestroy()
    }
}
