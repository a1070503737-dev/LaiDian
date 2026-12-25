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
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch

class MainActivity : AppCompatActivity() {

    private lateinit var tvPermStatus: TextView
    private lateinit var tvHistory: TextView
    private lateinit var etTestNumber: EditText
    private lateinit var etCustomNumber: EditText
    private lateinit var etCustomNote: EditText

    private val requestPermsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshStatus() }

    private val requestRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { refreshStatus() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Preload offline phone.dat on background thread
        Thread { PhoneGeoLookup.ensureLoaded(applicationContext) }.start()

        tvPermStatus = findViewById(R.id.tvPermStatus)
        tvHistory = findViewById(R.id.tvHistory)
        etTestNumber = findViewById(R.id.etTestNumber)
        etCustomNumber = findViewById(R.id.etCustomNumber)
        etCustomNote = findViewById(R.id.etCustomNote)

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

        findViewById<Button>(R.id.btnQuick1).setOnClickListener {
            etTestNumber.setText("15231777033")
            triggerTest("15231777033")
        }
        findViewById<Button>(R.id.btnQuick2).setOnClickListener {
            etTestNumber.setText("95338")
            triggerTest("95338")
        }
        findViewById<Button>(R.id.btnQuick3).setOnClickListener {
            etTestNumber.setText("17090012345")
            triggerTest("17090012345")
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
        val hasPhone = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        val hasContacts = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val pm = getSystemService(PowerManager::class.java)
        val hasBattery = pm?.isIgnoringBatteryOptimizations(packageName) == true

        val mark = { ok: Boolean -> if (ok) "✅ 已开启" else "⬜ 未开启" }
        tvPermStatus.text = buildString {
            appendLine("• 悬浮窗权限：${mark(hasOverlay)}")
            appendLine("• 来电识别角色（推荐）：${mark(hasRole)}")
            appendLine("• 通话状态/联系人权限：${mark(hasPhone && hasContacts)}")
            append("• 电池不受限制（防后台被杀）：${mark(hasBattery)}")
        }
        tvHistory.text = OnlineTagLookup.getHistoryText(this)
    }
}
