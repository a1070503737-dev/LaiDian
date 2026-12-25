package com.callerfloat

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.telecom.TelecomManager
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DialerActivity : AppCompatActivity() {

    private lateinit var tvDialInput: TextView
    private lateinit var tvDialPreview: TextView
    private lateinit var rvCallLogs: RecyclerView
    private val inputBuilder = StringBuilder()
    private var pendingCallNumber: String? = null

    private val requestCallPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        loadCallLogs()
        val num = pendingCallNumber
        if (!num.isNullOrBlank() &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        ) {
            pendingCallNumber = null
            placeCallNow(num)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_dialer)
        WindowInsetUtils.applySystemBarInsets(this, findViewById(R.id.dialerRoot))

        Thread {
            PhoneGeoLookup.ensureLoaded(applicationContext)
            YellowPagesRepository.ensureLoaded(applicationContext)
        }.start()

        tvDialInput = findViewById(R.id.tvDialInput)
        tvDialPreview = findViewById(R.id.tvDialPreview)
        rvCallLogs = findViewById(R.id.rvCallLogs)
        rvCallLogs.layoutManager = LinearLayoutManager(this)

        findViewById<TextView>(R.id.btnDialBack).setOnClickListener { finish() }
        findViewById<Button>(R.id.btnDialOpenYp).setOnClickListener {
            startActivity(Intent(this, YellowPagesActivity::class.java))
        }

        val btnBack = findViewById<TextView>(R.id.btnDialBackspace)
        btnBack.setOnClickListener {
            if (inputBuilder.isNotEmpty()) {
                inputBuilder.deleteCharAt(inputBuilder.length - 1)
                updateInputDisplay()
            }
        }
        btnBack.setOnLongClickListener {
            inputBuilder.clear()
            updateInputDisplay()
            true
        }

        buildKeypad()

        findViewById<Button>(R.id.btnPlaceCall).setOnClickListener {
            val num = inputBuilder.toString().trim()
            if (num.isEmpty()) {
                Toast.makeText(this, "请输入电话号码", Toast.LENGTH_SHORT).show()
            } else {
                placeCallWithPermission(num)
            }
        }

        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        loadCallLogs()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "tel") {
            val num = data.schemeSpecificPart.orEmpty().trim()
            if (num.isNotEmpty()) {
                inputBuilder.clear()
                inputBuilder.append(num)
                updateInputDisplay()
            }
        }
    }

    private fun buildKeypad() {
        val grid = findViewById<GridLayout>(R.id.dialKeypadGrid)
        val keys = listOf(
            "1" to "", "2" to "ABC", "3" to "DEF",
            "4" to "GHI", "5" to "JKL", "6" to "MNO",
            "7" to "PQRS", "8" to "TUV", "9" to "WXYZ",
            "*" to "", "0" to "+", "#" to ""
        )
        val dp = resources.displayMetrics.density
        for ((digit, sub) in keys) {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                val bg = GradientDrawable().apply {
                    cornerRadius = 14f * dp
                    setColor(Color.parseColor("#1E293B"))
                }
                background = bg
                val lp = GridLayout.LayoutParams().apply {
                    width = 0
                    height = (50 * dp).toInt()
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt())
                }
                layoutParams = lp
                setOnClickListener {
                    inputBuilder.append(digit)
                    updateInputDisplay()
                }
                if (digit == "0") {
                    setOnLongClickListener {
                        inputBuilder.append("+")
                        updateInputDisplay()
                        true
                    }
                }
            }
            val tvMain = TextView(this).apply {
                text = digit
                textSize = 20f
                setTextColor(Color.parseColor("#F8FAFC"))
                setTypeface(null, android.graphics.Typeface.BOLD)
                includeFontPadding = false
            }
            cell.addView(tvMain)
            if (sub.isNotEmpty()) {
                val tvSub = TextView(this).apply {
                    text = sub
                    textSize = 9f
                    setTextColor(Color.parseColor("#94A3B8"))
                    includeFontPadding = false
                }
                cell.addView(tvSub)
            }
            grid.addView(cell)
        }
    }

    private fun updateInputDisplay() {
        val raw = inputBuilder.toString()
        tvDialInput.text = raw
        if (raw.length >= 3) {
            val info = OnlineTagLookup.lookupInstant(this, raw)
            val loc = listOf(info.location, info.carrier).filter { it.isNotBlank() }.joinToString(" · ")
            val tag = if (info.tag.isNotBlank()) " · ${info.tag}" else ""
            tvDialPreview.text = "$loc$tag"
        } else {
            tvDialPreview.text = ""
        }
    }

    private fun placeCallWithPermission(number: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            pendingCallNumber = number
            requestCallPermLauncher.launch(
                arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_CALL_LOG)
            )
            return
        }
        placeCallNow(number)
    }

    private fun placeCallNow(number: String) {
        try {
            val telecom = getSystemService(TelecomManager::class.java)
            if (telecom != null) {
                telecom.placeCall(Uri.fromParts("tel", number, null), Bundle())
                return
            }
        } catch (_: Exception) {
        }
        try {
            startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(number)}")))
        } catch (_: Exception) {
            Toast.makeText(this, "拨打失败，请检查电话权限", Toast.LENGTH_SHORT).show()
        }
    }

    private data class RecentCall(
        val number: String,
        val name: String,
        val type: Int,
        val dateMs: Long,
        val durationSec: Long
    )

    private fun loadCallLogs() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            rvCallLogs.adapter = RecentCallAdapter(emptyList()) {}
            return
        }
        val list = ArrayList<RecentCall>()
        try {
            contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(
                    CallLog.Calls.NUMBER,
                    CallLog.Calls.CACHED_NAME,
                    CallLog.Calls.TYPE,
                    CallLog.Calls.DATE,
                    CallLog.Calls.DURATION
                ),
                null,
                null,
                "${CallLog.Calls.DATE} DESC"
            )?.use { c ->
                var count = 0
                while (c.moveToNext() && count < 40) {
                    val num = c.getString(0).orEmpty()
                    if (num.isBlank()) continue
                    val name = c.getString(1).orEmpty()
                    val type = c.getInt(2)
                    val dateMs = c.getLong(3)
                    val dur = c.getLong(4)
                    list.add(RecentCall(num, name, type, dateMs, dur))
                    count++
                }
            }
        } catch (_: Exception) {
        }
        rvCallLogs.adapter = RecentCallAdapter(list) { rec ->
            placeCallWithPermission(rec.number)
        }
    }

    private class RecentCallAdapter(
        private val items: List<RecentCall>,
        private val onDial: (RecentCall) -> Unit
    ) : RecyclerView.Adapter<RecentCallAdapter.VH>() {

        private val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)

        class VH(val root: LinearLayout, val tvTop: TextView, val tvSub: TextView) : RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val ctx = parent.context
            val dp = ctx.resources.displayMetrics.density
            val root = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
                val lp = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (6 * dp).toInt()
                }
                layoutParams = lp
                setBackgroundResource(R.drawable.bg_card_dark)
            }
            val tvTop = TextView(ctx).apply {
                textSize = 15f
                setTextColor(Color.parseColor("#F8FAFC"))
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val tvSub = TextView(ctx).apply {
                textSize = 12f
                setTextColor(Color.parseColor("#94A3B8"))
            }
            root.addView(tvTop)
            root.addView(tvSub)
            return VH(root, tvTop, tvSub)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val arrow = when (item.type) {
                CallLog.Calls.OUTGOING_TYPE -> "↗ "
                CallLog.Calls.MISSED_TYPE -> "✕ "
                else -> "↙ "
            }
            val title = if (item.name.isNotBlank()) "${item.name} (${item.number})" else PhoneGeoLookup.formatNumber(PhoneGeoLookup.normalizeNumber(item.number))
            holder.tvTop.text = "$arrow$title"
            holder.tvTop.setTextColor(
                if (item.type == CallLog.Calls.MISSED_TYPE) Color.parseColor("#FCA5A5") else Color.parseColor("#F8FAFC")
            )
            val durStr = if (item.durationSec > 0) " · ${item.durationSec}秒" else " · 未接通"
            holder.tvSub.text = "${fmt.format(Date(item.dateMs))}$durStr"
            holder.root.setOnClickListener { onDial(item) }
        }

        override fun getItemCount(): Int = items.size
    }
}
