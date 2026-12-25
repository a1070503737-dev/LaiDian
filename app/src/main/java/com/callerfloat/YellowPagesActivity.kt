package com.callerfloat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class YellowPagesActivity : AppCompatActivity() {

    private lateinit var tvYpSubtitle: TextView
    private lateinit var tvResultCount: TextView
    private lateinit var etSearchYp: EditText
    private lateinit var chipContainer: LinearLayout
    private lateinit var rvYellowPages: RecyclerView
    private lateinit var btnSyncYp: Button

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var syncJob: Job? = null
    private var selectedCategory: String = "全部"
    private lateinit var adapter: YellowPageAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_yellow_pages)
        WindowInsetUtils.applySystemBarInsets(this, findViewById(R.id.ypRoot))

        tvYpSubtitle = findViewById(R.id.tvYpSubtitle)
        tvResultCount = findViewById(R.id.tvResultCount)
        etSearchYp = findViewById(R.id.etSearchYp)
        chipContainer = findViewById(R.id.chipContainer)
        rvYellowPages = findViewById(R.id.rvYellowPages)
        btnSyncYp = findViewById(R.id.btnSyncYp)

        findViewById<TextView>(R.id.btnBack).setOnClickListener { finish() }

        adapter = YellowPageAdapter(
            scope = uiScope,
            onDial = { entry -> dialNumber(entry) },
            onCopy = { entry -> copyNumber(entry) }
        )
        rvYellowPages.layoutManager = LinearLayoutManager(this)
        rvYellowPages.adapter = adapter

        etSearchYp.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                refreshList()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        btnSyncYp.setOnClickListener { syncYellowPages() }

        YellowPagesRepository.ensureLoaded(this)
        rebuildCategoryChips()
        refreshHeader()
        refreshList()
    }

    override fun onDestroy() {
        syncJob?.cancel()
        uiScope.cancel()
        super.onDestroy()
    }

    private fun refreshHeader() {
        val status = YellowPagesRepository.getStatus(this)
        tvYpSubtitle.text = "共 ${status.count} 条官方热线 · 库版本 v${status.version}"
    }

    private fun rebuildCategoryChips() {
        chipContainer.removeAllViews()
        val categories = listOf("全部") + YellowPagesRepository.getStatus(this).categories
        val dp = resources.displayMetrics.density

        for (cat in categories) {
            val tv = TextView(this).apply {
                text = cat
                textSize = 13f
                setPadding((14 * dp).toInt(), (7 * dp).toInt(), (14 * dp).toInt(), (7 * dp).toInt())
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (8 * dp).toInt()
                }
                layoutParams = lp
                setOnClickListener {
                    selectedCategory = cat
                    updateChipStyles()
                    refreshList()
                }
            }
            chipContainer.addView(tv)
        }
        updateChipStyles()
    }

    private fun updateChipStyles() {
        val dp = resources.displayMetrics.density
        for (i in 0 until chipContainer.childCount) {
            val tv = chipContainer.getChildAt(i) as? TextView ?: continue
            val isSelected = tv.text.toString() == selectedCategory
            val bg = GradientDrawable().apply {
                cornerRadius = 100f * dp
                setColor(if (isSelected) Color.parseColor("#4D96FF") else Color.parseColor("#161B22"))
                setStroke(
                    (1 * dp).toInt(),
                    if (isSelected) Color.parseColor("#4D96FF") else Color.parseColor("#2A3441")
                )
            }
            tv.background = bg
            tv.setTextColor(if (isSelected) Color.WHITE else Color.parseColor("#CBD5E1"))
        }
    }

    private fun refreshList() {
        val q = etSearchYp.text?.toString().orEmpty()
        val list = YellowPagesRepository.search(this, q, selectedCategory)
        adapter.submitList(list)
        tvResultCount.text = if (q.isBlank()) {
            "当前分类「$selectedCategory」共 ${list.size} 条服务热线（点拨打直接调起拨号盘）"
        } else {
            "搜索「$q」找到 ${list.size} 条匹配热线"
        }
    }

    private fun dialNumber(entry: YellowPageEntry) {
        try {
            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${entry.number}"))
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "无法调起系统拨号盘", Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyNumber(entry: YellowPageEntry) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(entry.name, entry.number))
        Toast.makeText(this, "已复制 ${entry.display}（${entry.name}）", Toast.LENGTH_SHORT).show()
    }

    private fun syncYellowPages() {
        if (syncJob?.isActive == true) return
        btnSyncYp.isEnabled = false
        btnSyncYp.text = "同步中..."
        syncJob = uiScope.launch {
            val res = YellowPagesRepository.updateFromCloud(this@YellowPagesActivity)
            btnSyncYp.isEnabled = true
            btnSyncYp.text = "更新黄页"
            if (isFinishing || isDestroyed) return@launch

            res.onSuccess { (status, src) ->
                rebuildCategoryChips()
                refreshHeader()
                refreshList()
                Toast.makeText(
                    this@YellowPagesActivity,
                    "生活黄页已同步 v${status.version}（${status.count} 条 · $src）",
                    Toast.LENGTH_LONG
                ).show()
            }.onFailure { err ->
                Toast.makeText(
                    this@YellowPagesActivity,
                    "黄页更新失败：${err.message ?: "请检查网络"}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private class YellowPageAdapter(
        private val scope: CoroutineScope,
        private val onDial: (YellowPageEntry) -> Unit,
        private val onCopy: (YellowPageEntry) -> Unit
    ) : RecyclerView.Adapter<YellowPageAdapter.VH>() {

        private var items: List<YellowPageEntry> = emptyList()

        fun submitList(newItems: List<YellowPageEntry>) {
            items = newItems
            notifyDataSetChanged()
        }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val ivLogo: ImageView = v.findViewById(R.id.ivYpLogo)
            val tvName: TextView = v.findViewById(R.id.tvYpName)
            val tvCategory: TextView = v.findViewById(R.id.tvYpCategory)
            val tvDesc: TextView = v.findViewById(R.id.tvYpDesc)
            val tvNumber: TextView = v.findViewById(R.id.tvYpNumber)
            val btnCopy: Button = v.findViewById(R.id.btnYpCopy)
            val btnDial: Button = v.findViewById(R.id.btnYpDial)
            var boundKey: String = ""
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_yellow_page, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val ctx = holder.itemView.context
            holder.boundKey = "${item.number}_${item.name}"
            holder.tvName.text = item.name
            holder.tvCategory.text = item.category
            holder.tvDesc.text = item.desc.ifBlank { "官方服务热线" }
            holder.tvNumber.text = item.display

            val logoPx = (42f * ctx.resources.displayMetrics.density).toInt().coerceAtLeast(120)
            val bmp = BrandLogoProvider.getLogoSync(
                context = ctx,
                cleanNumber = item.number,
                tagOrName = item.name,
                logoUrl = item.logo,
                domain = item.domain,
                category = item.category,
                sizePx = logoPx
            )
            if (bmp != null) {
                holder.ivLogo.setImageBitmap(bmp)
                holder.ivLogo.visibility = View.VISIBLE
            } else {
                holder.ivLogo.visibility = View.GONE
            }

            if (ThirdPartyConfig.isCloudLogosEnabled(ctx) &&
                (item.logo.isNotBlank() || item.domain.isNotBlank() || item.name.isNotBlank())
            ) {
                val expectedKey = holder.boundKey
                scope.launch {
                    val realBmp = BrandLogoProvider.loadRealLogoAsync(
                        context = ctx,
                        cleanNumber = item.number,
                        tagOrName = item.name,
                        logoUrl = item.logo,
                        domain = item.domain,
                        sizePx = logoPx
                    )
                    if (realBmp != null && holder.boundKey == expectedKey) {
                        holder.ivLogo.setImageBitmap(realBmp)
                        holder.ivLogo.visibility = View.VISIBLE
                    }
                }
            }

            holder.btnDial.setOnClickListener { onDial(item) }
            holder.btnCopy.setOnClickListener { onCopy(item) }
            holder.itemView.setOnClickListener { onDial(item) }
        }

        override fun getItemCount(): Int = items.size
    }
}
