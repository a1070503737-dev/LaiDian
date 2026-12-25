package com.callerfloat

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var tvPermStatus: TextView
    private lateinit var tvDbStatus: TextView
    private lateinit var tvHistory: TextView
    private lateinit var tvVersion: TextView
    private lateinit var btnCheckUpdate: Button
    private lateinit var btnUpdateDb: Button
    private lateinit var etTestNumber: EditText
    private lateinit var etCustomNumber: EditText
    private lateinit var etCustomNote: EditText

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var updateCheckJob: Job? = null
    private var dbUpdateJob: Job? = null
    private var downloadJob: Job? = null
    private var pendingInstallApk: File? = null

    private val requestPermsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshStatus() }

    private val requestRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { refreshStatus() }

    private val requestInstallPermLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val apk = pendingInstallApk
        if (apk != null && apk.exists()) {
            if (packageManager.canRequestPackageInstalls()) {
                pendingInstallApk = null
                AppUpdater.installApk(this, apk)
            } else {
                Toast.makeText(this, "请允许「安装未知应用」后再安装更新", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        WindowInsetUtils.applySystemBarInsets(this, findViewById(R.id.mainScrollRoot))

        // Preload offline phone.dat, spam_db.json and yellow_pages.json on background thread
        Thread {
            PhoneGeoLookup.ensureLoaded(applicationContext)
            SpamDatabase.ensureLoaded(applicationContext)
            YellowPagesRepository.ensureLoaded(applicationContext)
            runOnUiThread {
                refreshDbStatus()
                refreshYpEntry()
            }
        }.start()

        findViewById<android.view.View>(R.id.cardYellowPages).setOnClickListener {
            startActivity(Intent(this, YellowPagesActivity::class.java))
        }
        findViewById<Button>(R.id.btnOpenYellowPages).setOnClickListener {
            startActivity(Intent(this, YellowPagesActivity::class.java))
        }
        findViewById<Button>(R.id.btnOpenDialer).setOnClickListener {
            startActivity(Intent(this, DialerActivity::class.java))
        }

        tvPermStatus = findViewById(R.id.tvPermStatus)
        tvPermStatus.setOnLongClickListener {
            val diag = buildString {
                appendLine("通知监听绑定：${CallNotificationListener.isBound()}")
                appendLine("最近通话通知：${CallNotificationListener.lastCallNotifSummary.ifBlank { "无记录" }}")
                appendLine("标准通知按钮：${CallNotificationListener.lastCallActionsSummary.ifBlank { "无记录" }}")
                appendLine("RV可点击图标：${CallNotificationListener.lastRvClickableSummary.ifBlank { "无记录" }}")
                append("Extras关键项：${CallNotificationListener.lastExtrasSummary.ifBlank { "无记录" }}")
            }
            AlertDialog.Builder(this)
                .setTitle("通话通知诊断信息")
                .setMessage(diag)
                .setPositiveButton("确定", null)
                .show()
            true
        }
        tvDbStatus = findViewById(R.id.tvDbStatus)
        tvHistory = findViewById(R.id.tvHistory)
        tvVersion = findViewById(R.id.tvVersion)
        btnCheckUpdate = findViewById(R.id.btnCheckUpdate)
        btnUpdateDb = findViewById(R.id.btnUpdateDb)
        etTestNumber = findViewById(R.id.etTestNumber)
        etCustomNumber = findViewById(R.id.etCustomNumber)
        etCustomNote = findViewById(R.id.etCustomNote)

        val currentVersion = AppUpdater.getCurrentVersionName(this)
        tvVersion.text = "v$currentVersion"

        btnCheckUpdate.setOnClickListener {
            checkForUpdates(manual = true)
        }

        btnUpdateDb.setOnClickListener {
            updateSpamDb(manual = true)
        }

        findViewById<Button>(R.id.btnThirdPartyConfig).setOnClickListener {
            showThirdPartyConfigDialog()
        }

        // Silent background app update + 24h DB auto-sync + top real logo prewarm on launch
        checkForUpdates(manual = false)
        if (SpamDatabase.shouldAutoSync(this)) {
            updateSpamDb(manual = false)
        }
        uiScope.launch {
            BrandLogoProvider.prewarmTopLogos(applicationContext, limit = 30)
        }

        val uiPrefs = getSharedPreferences(FloatingOverlayService.PREF_UI, MODE_PRIVATE)
        val swOutgoing = findViewById<MaterialSwitch>(R.id.swOutgoing)
        swOutgoing.isChecked = uiPrefs.getBoolean(FloatingOverlayService.KEY_ENABLE_OUTGOING, true)
        swOutgoing.setOnCheckedChangeListener { _, isChecked ->
            uiPrefs.edit().putBoolean(FloatingOverlayService.KEY_ENABLE_OUTGOING, isChecked).apply()
            Toast.makeText(
                this,
                if (isChecked) "已开启：去电拨号时也会显示浮窗" else "已关闭：仅来电时显示浮窗",
                Toast.LENGTH_SHORT
            ).show()
        }

        findViewById<Button>(R.id.btnGrantOverlay).setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        findViewById<Button>(R.id.btnGrantScreening).setOnClickListener {
            val rm = getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)) {
                requestRoleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING))
            } else {
                Toast.makeText(this, "当前系统不支持 CallScreening 角色", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnGrantPhone).setOnClickListener {
            val perms = mutableListOf(
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.CALL_PHONE,
                Manifest.permission.ANSWER_PHONE_CALLS,
                Manifest.permission.READ_CALL_LOG,
                Manifest.permission.READ_CONTACTS
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            requestPermsLauncher.launch(perms.toTypedArray())
        }

        findViewById<Button>(R.id.btnGrantBattery).setOnClickListener {
            try {
                val intent = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        findViewById<Button>(R.id.btnGrantUsage).setOnClickListener {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_USAGE_ACCESS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
        }

        findViewById<Button>(R.id.btnGrantNotifListener).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "请在系统设置中搜索「通知读取权限」并开启来电浮窗", Toast.LENGTH_LONG).show()
            }
        }

        findViewById<Button>(R.id.btnGrantDefaultDialer).setOnClickListener {
            val rm = getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_DIALER)) {
                if (rm.isRoleHeld(RoleManager.ROLE_DIALER)) {
                    // Already default dialer -> open default apps settings so user can easily switch back anytime
                    AlertDialog.Builder(this)
                        .setTitle("当前已是纯浮窗接管模式")
                        .setMessage("来电浮窗已接管系统通话弹窗（支持原生免提、静音、键盘与精准读秒）。\n\n如需切回三星自带电话，可点下方前往「默认应用」切换。")
                        .setPositiveButton("前往默认应用设置") { _, _ ->
                            runCatching {
                                startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
                            }
                        }
                        .setNegativeButton("保持当前模式", null)
                        .show()
                } else {
                    requestRoleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_DIALER))
                }
            } else {
                runCatching {
                    startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
                }
            }
        }

        findViewById<Button>(R.id.btnQuick1).setOnClickListener {
            etTestNumber.setText("15231777033")
            triggerTest("15231777033")
        }
        findViewById<Button>(R.id.btnQuick2).setOnClickListener {
            etTestNumber.setText("95338")
            triggerTest("95338")
        }
        findViewById<Button>(R.id.btnQuick3).setOnClickListener {
            etTestNumber.setText("009591234567")
            triggerTest("009591234567")
        }

        findViewById<Button>(R.id.btnTestOverlay).setOnClickListener {
            val num = etTestNumber.text.toString().trim()
            if (num.isEmpty()) {
                Toast.makeText(this, "请输入测试号码", Toast.LENGTH_SHORT).show()
            } else {
                triggerTest(num)
            }
        }

        findViewById<Button>(R.id.btnSaveCustom).setOnClickListener {
            val num = etCustomNumber.text.toString().trim()
            val note = etCustomNote.text.toString().trim()
            if (num.isEmpty() || note.isEmpty()) {
                Toast.makeText(this, "号码和备注都要填写", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            OnlineTagLookup.saveCustomNote(this, num, note)
            Toast.makeText(this, "已保存备注，来电时将优先高亮显示", Toast.LENGTH_SHORT).show()
            etCustomNumber.setText("")
            etCustomNote.setText("")
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onDestroy() {
        updateCheckJob?.cancel()
        dbUpdateJob?.cancel()
        downloadJob?.cancel()
        uiScope.cancel()
        super.onDestroy()
    }

    private fun refreshYpEntry() {
        val yp = YellowPagesRepository.getStatus(this)
        findViewById<TextView>(R.id.tvYpEntryDesc).text =
            "收录 ${yp.count} 条官方热线 · 水电燃气 / 快递 / 银行 / 政务 / 汽车"
    }

    private fun refreshDbStatus() {
        val s = SpamDatabase.getStatus(this)
        tvDbStatus.text = buildString {
            appendLine("• 当前库版本：v${s.version}（更新日期 ${s.updatedAt}）")
            appendLine("• 收录规模：精确号码 ${s.exactCount} 条 · 高危/营销号段 ${s.prefixCount} 条")
            appendLine("• 数据来源：${s.sourceLabel} · 最近同步：${s.lastSyncTime}")
            append("• 第三方扩展：${ThirdPartyConfig.getSummaryLine(this@MainActivity)}")
        }
    }

    private fun showThirdPartyConfigDialog() {
        val dp = resources.displayMetrics.density
        val padH = (20 * dp).toInt()
        val padV = (12 * dp).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padV, padH, padV)
        }

        val swCloudLogos = MaterialSwitch(this).apply {
            text = "联网自动获取真实公司高清 Logo"
            isChecked = ThirdPartyConfig.isCloudLogosEnabled(this@MainActivity)
        }
        container.addView(swCloudLogos)

        fun addLabeledField(title: String, hint: String, initial: String): EditText {
            val tv = TextView(this).apply {
                text = title
                textSize = 12f
                setPadding(0, (10 * dp).toInt(), 0, (4 * dp).toInt())
            }
            val et = EditText(this).apply {
                this.hint = hint
                setText(initial)
                textSize = 13f
                isSingleLine = true
            }
            container.addView(tv)
            container.addView(et)
            return et
        }

        val etSpamUrl = addLabeledField(
            "自定义骚扰/诈骗库 URL（支持 JSON 或 号码,标签 TXT）",
            "https://.../spam.json 或 spam.txt",
            ThirdPartyConfig.getCustomSpamDbUrl(this)
        )
        val etYpUrl = addLabeledField(
            "自定义生活黄页 URL（支持 JSON 或 号码,名称,分类 TXT）",
            "https://.../yellow_pages.json",
            ThirdPartyConfig.getCustomYellowPagesUrl(this)
        )
        val etApiUrl = addLabeledField(
            "自定义在线查号 API（用 {number} 作为号码占位符）",
            "https://api.example.com/query?phone={number}",
            ThirdPartyConfig.getCustomLookupApiUrl(this)
        )

        val scroll = android.widget.ScrollView(this).apply { addView(container) }

        AlertDialog.Builder(this)
            .setTitle("第三方数据源与 API 设置")
            .setView(scroll)
            .setPositiveButton("保存并同步") { _, _ ->
                ThirdPartyConfig.save(
                    context = this,
                    spamUrl = etSpamUrl.text.toString(),
                    ypUrl = etYpUrl.text.toString(),
                    apiUrl = etApiUrl.text.toString(),
                    enableCloudLogos = swCloudLogos.isChecked
                )
                refreshDbStatus()
                updateSpamDb(manual = true)
            }
            .setNeutralButton("清除Logo缓存") { _, _ ->
                val count = ThirdPartyConfig.clearLogoCache(this)
                Toast.makeText(this, "已清除 $count 个本地缓存的公司 Logo", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun updateSpamDb(manual: Boolean) {
        if (dbUpdateJob?.isActive == true) return
        if (manual) {
            btnUpdateDb.isEnabled = false
            btnUpdateDb.text = "正在同步云端号码库..."
        }
        dbUpdateJob = uiScope.launch {
            val result = SpamDatabase.updateFromCloud(this@MainActivity, force = manual)
            // Also keep Yellow Pages cloud DB in sync
            YellowPagesRepository.updateFromCloud(this@MainActivity)
            if (manual) {
                btnUpdateDb.isEnabled = true
                btnUpdateDb.text = "更新号码库与黄页"
            }
            if (isFinishing || isDestroyed) return@launch

            refreshYpEntry()
            result.onSuccess { r ->
                refreshDbStatus()
                if (manual) {
                    val msg = if (r.updated) {
                        "号码库已升级：v${r.oldVersion} → v${r.newVersion}（${r.exactCount + r.prefixCount} 条规则 · ${r.sourceUsed}）"
                    } else {
                        "号码库已是最新 v${r.newVersion}（已同步 ${r.exactCount + r.prefixCount} 条规则 · ${r.sourceUsed}）"
                    }
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                }
            }.onFailure { err ->
                if (manual) {
                    Toast.makeText(
                        this@MainActivity,
                        "号码库更新失败：${err.message ?: "请检查网络"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun checkForUpdates(manual: Boolean) {
        if (updateCheckJob?.isActive == true) return
        if (manual) {
            btnCheckUpdate.isEnabled = false
            btnCheckUpdate.text = "检查中..."
        }
        val currentVersion = AppUpdater.getCurrentVersionName(this)
        updateCheckJob = uiScope.launch {
            val result = AppUpdater.checkLatestRelease()
            if (manual) {
                btnCheckUpdate.isEnabled = true
                btnCheckUpdate.text = "检查更新"
            }
            if (isFinishing || isDestroyed) return@launch

            result.onSuccess { release ->
                if (AppUpdater.isNewerVersion(release.versionName, currentVersion)) {
                    showUpdateAvailableDialog(release, currentVersion)
                } else if (manual) {
                    Toast.makeText(
                        this@MainActivity,
                        "当前已是最新版本 (v$currentVersion)",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }.onFailure { err ->
                if (manual) {
                    Toast.makeText(
                        this@MainActivity,
                        "检查更新失败：${err.message ?: "请检查网络"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showUpdateAvailableDialog(release: ReleaseInfo, currentVersion: String) {
        val sizeText = AppUpdater.formatFileSize(release.apkSize)
        val message = buildString {
            appendLine("当前版本：v$currentVersion  →  最新版本：${release.tagName}")
            if (sizeText.isNotEmpty()) appendLine("安装包大小：$sizeText")
            appendLine()
            append(release.notes)
        }

        AlertDialog.Builder(this)
            .setTitle("发现新版本 ${release.tagName}")
            .setMessage(message)
            .setPositiveButton("立即更新") { _, _ ->
                startDownloadAndInstall(release)
            }
            .setNeutralButton("浏览器下载") { _, _ ->
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.apkUrl)))
                }
            }
            .setNegativeButton("稍后再说", null)
            .show()
    }

    private fun startDownloadAndInstall(release: ReleaseInfo) {
        downloadJob?.cancel()

        val dp = resources.displayMetrics.density
        val padH = (22 * dp).toInt()
        val padV = (16 * dp).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padV, padH, padV / 2)
        }
        val tvProgress = TextView(this).apply {
            text = "正在连接 GitHub 下载 ${release.tagName}..."
            textSize = 14f
        }
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (12 * dp).toInt()
            }
        }
        container.addView(tvProgress)
        container.addView(progressBar)

        val dialog = AlertDialog.Builder(this)
            .setTitle("正在下载更新")
            .setView(container)
            .setCancelable(false)
            .setNegativeButton("取消") { _, _ ->
                downloadJob?.cancel()
            }
            .create()
        dialog.show()

        downloadJob = uiScope.launch {
            val result = AppUpdater.downloadApk(this@MainActivity, release.apkUrl) { downloaded, total ->
                uiScope.launch(Dispatchers.Main) {
                    if (!dialog.isShowing) return@launch
                    if (total > 0L) {
                        val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                        progressBar.isIndeterminate = false
                        progressBar.progress = pct
                        tvProgress.text = "已下载 $pct% (${AppUpdater.formatFileSize(downloaded)} / ${AppUpdater.formatFileSize(total)})"
                    } else {
                        progressBar.isIndeterminate = true
                        tvProgress.text = "已下载 ${AppUpdater.formatFileSize(downloaded)}..."
                    }
                }
            }

            withContext(Dispatchers.Main) {
                if (dialog.isShowing) dialog.dismiss()
                if (isFinishing || isDestroyed) return@withContext

                result.onSuccess { apkFile ->
                    launchInstallWithPermissionCheck(apkFile)
                }.onFailure { err ->
                    if (err is CancellationException) {
                        Toast.makeText(this@MainActivity, "已取消下载", Toast.LENGTH_SHORT).show()
                    } else {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("下载失败")
                            .setMessage("${err.message ?: "网络异常"}\n\n可以重试，或改用浏览器打开下载链接。")
                            .setPositiveButton("重试") { _, _ -> startDownloadAndInstall(release) }
                            .setNeutralButton("浏览器下载") { _, _ ->
                                runCatching {
                                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.apkUrl)))
                                }
                            }
                            .setNegativeButton("关闭", null)
                            .show()
                    }
                }
            }
        }
    }

    private fun launchInstallWithPermissionCheck(apkFile: File) {
        if (!packageManager.canRequestPackageInstalls()) {
            pendingInstallApk = apkFile
            AlertDialog.Builder(this)
                .setTitle("需要安装权限")
                .setMessage("安装包已下载完成，请允许「来电浮窗」安装未知应用，返回后将自动继续安装。")
                .setPositiveButton("去开启") { _, _ ->
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                    requestInstallPermLauncher.launch(intent)
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        AppUpdater.installApk(this, apkFile)
    }

    private fun triggerTest(number: String) {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先点击上方「悬浮窗权限」开启显示在其他应用上层", Toast.LENGTH_LONG).show()
            return
        }
        FloatingOverlayService.show(this, number, isTest = true)
        tvHistory.postDelayed({ tvHistory.text = OnlineTagLookup.getHistoryText(this) }, 800)
    }

    private fun refreshStatus() {
        val hasOverlay = Settings.canDrawOverlays(this)
        val rm = getSystemService(RoleManager::class.java)
        val hasRole = rm != null && rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
        val isDefaultDialer = rm != null && rm.isRoleHeld(RoleManager.ROLE_DIALER)
        val btnDialer = findViewById<Button>(R.id.btnGrantDefaultDialer)
        if (isDefaultDialer) {
            btnDialer.text = "✅ 已接管原生弹窗（点击可切回三星电话）"
        } else {
            btnDialer.text = "⚡ 设为默认电话（只用本浮窗，替代原生弹窗）"
        }
        val hasPhone = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        val hasAnswer = ContextCompat.checkSelfPermission(this, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
        val hasContacts = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val pm = getSystemService(PowerManager::class.java)
        val hasBattery = pm?.isIgnoringBatteryOptimizations(packageName) == true
        val hasUsage = FloatingOverlayService.hasUsageStatsPermission(this)
        val hasNotifListener = CallNotificationListener.isPermissionGranted(this)
        if (hasNotifListener && !CallNotificationListener.isBound()) {
            CallNotificationListener.ensureRebound(this)
        }
        val notifStatusText = when {
            !hasNotifListener -> "⬜ 未开启"
            CallNotificationListener.isBound() -> "✅ 已开启（监听已就绪）"
            else -> "✅ 已授权（正在绑定监听）"
        }

        val mark = { ok: Boolean -> if (ok) "✅ 已开启" else "⬜ 未开启" }
        tvPermStatus.text = buildString {
            appendLine("• 默认电话接管（纯浮窗替代原生弹窗）：${if (isDefaultDialer) "✅ 已开启（纯浮窗模式）" else "⬜ 未开启（协同模式）"}")
            appendLine("• 悬浮窗权限：${mark(hasOverlay)}")
            appendLine("• 来电识别角色（推荐）：${mark(hasRole)}")
            appendLine("• 通话控制/联系人权限（接听挂断）：${mark(hasPhone && hasAnswer && hasContacts)}")
            appendLine("• 电池不受限制（防后台被杀）：${mark(hasBattery)}")
            appendLine("• 切出通话自动变球（使用情况）：${mark(hasUsage)}")
            append("• 去电精确接通计时（通知读取）：$notifStatusText")
        }
        tvHistory.text = OnlineTagLookup.getHistoryText(this)
        refreshDbStatus()
        refreshYpEntry()
    }
}
