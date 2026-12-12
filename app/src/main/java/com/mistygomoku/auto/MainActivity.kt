package com.mistygomoku.auto

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.os.Build
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var thinkValue: TextView
    private lateinit var threadValue: TextView
    private lateinit var hashValue: TextView
    private lateinit var enableButton: Button
    private lateinit var permissionStatus: TextView
    private lateinit var statusText: TextView

    private val preferences by lazy {
        getSharedPreferences(GomokuAccessibilityService.PREFERENCES, Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        createSettingsView()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_PERMISSION_REQUEST)
        }
    }

    override fun onResume() {
        super.onResume()
        updatePermissionStatus()
        updateRunningStatus()
    }

    private fun createSettingsView() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(22), dp(24), dp(20))
            setBackgroundColor(0xFFF4F6F5.toInt())
        }

        page.addView(TextView(this).apply {
            text = "欢乐五子棋助手"
            textSize = 27f
            setTextColor(0xFF172624.toInt())
        })
        page.addView(TextView(this).apply {
            text = "Rapfi · 自由规则 15×15 · 读取右下角棋色并处理下方玩家回合"
            textSize = 14f
            setTextColor(0xFF52615E.toInt())
            setPadding(0, dp(8), 0, dp(16))
        })

        permissionStatus = TextView(this)
        page.addView(permissionStatus)
        page.addView(Button(this).apply {
            text = "打开辅助功能设置"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })

        thinkValue = addSeekSetting(page, "每步思考时长", 1, 25, preferences.getInt(THINK_SECONDS, 25)) {
            preferences.edit().putInt(THINK_SECONDS, it).apply()
        }
        threadValue = addSeekSetting(page, "搜索线程数", 1, 8, preferences.getInt(THREAD_COUNT, 8)) {
            preferences.edit().putInt(THREAD_COUNT, it).apply()
        }
        hashValue = addSeekSetting(page, "哈希内存", 128, 1024, preferences.getInt(HASH_MB, 1024), 128) {
            preferences.edit().putInt(HASH_MB, it).apply()
        }

        page.addView(TextView(this).apply {
            text = "思考时长是固定上限，不读取对局倒计时。设置较长时间会减少对手的响应余量。暂停手动落子后，只要棋盘仍可识别，程序会从当前完整局面继续。"
            textSize = 14f
            setTextColor(0xFF52615E.toInt())
            setPadding(0, dp(4), 0, dp(16))
        })

        enableButton = Button(this)
        enableButton.setOnClickListener {
            if (!isAccessibilityEnabled()) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } else {
                val enableAutomation = !preferences.getBoolean(AUTO_ENABLED, true)
                preferences.edit().putBoolean(AUTO_ENABLED, enableAutomation).apply()
                startService(
                    Intent(this, GomokuAccessibilityService::class.java).apply {
                        action = if (enableAutomation) {
                            GomokuAccessibilityService.ACTION_RESUME
                        } else {
                            GomokuAccessibilityService.ACTION_PAUSE
                        }
                    }
                )
                updateRunningStatus()
            }
        }
        page.addView(enableButton)

        statusText = TextView(this).apply {
            textSize = 14f
            setTextColor(0xFF52615E.toInt())
            setPadding(0, dp(14), 0, 0)
        }
        page.addView(statusText)

        page.addView(Button(this).apply {
            text = "复制最近诊断日志"
            setOnClickListener {
                val log = preferences.getString(GomokuAccessibilityService.DIAGNOSTIC_LOG, "").orEmpty()
                if (log.isBlank()) {
                    Toast.makeText(this@MainActivity, "暂时没有诊断日志", Toast.LENGTH_SHORT).show()
                } else {
                    val clipboard = getSystemService(ClipboardManager::class.java)
                    clipboard.setPrimaryClip(ClipData.newPlainText("五子棋助手诊断日志", log))
                    Toast.makeText(this@MainActivity, "日志已复制，可以粘贴发送给我", Toast.LENGTH_LONG).show()
                }
            }
        })

        setContentView(page)
        updatePermissionStatus()
        updateRunningStatus()
    }

    private fun addSeekSetting(
        page: LinearLayout,
        label: String,
        min: Int,
        max: Int,
        initial: Int,
        step: Int = 1,
        persist: (Int) -> Unit,
    ): TextView {
        val valueLabel = TextView(this).apply {
            textSize = 16f
            setTextColor(0xFF172624.toInt())
            setPadding(0, dp(12), 0, 0)
        }
        page.addView(valueLabel)
        val slider = SeekBar(this).apply {
            this.max = (max - min) / step
            progress = ((initial.coerceIn(min, max) - min) / step)
        }
        fun displayValue(): Int = min + slider.progress * step
        fun refresh() {
            val value = displayValue()
            valueLabel.text = "$label    $value${if (step == 1 && max <= 25) " 秒" else if (max == 8) " 线程" else " MB"}"
            persist(value)
        }
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = refresh()
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        page.addView(slider)
        refresh()
        return valueLabel
    }

    private fun updatePermissionStatus() {
        val enabled = isAccessibilityEnabled()
        permissionStatus.text = if (enabled) {
            "辅助功能已开启。应用会在本机读取棋盘并进行落子计算。"
        } else {
            "请开启辅助功能，授权读取屏幕和发送棋盘点击。"
        }
        permissionStatus.setTextColor(if (enabled) 0xFF176B58.toInt() else 0xFF97511D.toInt())
    }

    private fun updateRunningStatus() {
        val enabled = preferences.getBoolean(AUTO_ENABLED, true)
        enableButton.text = if (enabled) "自动运行已开启，点此暂停" else "继续自动识别与落子"
        statusText.text = if (enabled) {
            "对局中如需亲自落子，可用通知中的‘暂停落子’。之后识别到棋盘稳定且轮到下方玩家时，会依据最新局面继续。"
        } else {
            "已暂停。识别到棋盘稳定且轮到下方玩家时，恢复后会从当前局面继续。"
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val manager = getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager
        return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.resolveInfo.serviceInfo.packageName == packageName }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        private const val NOTIFICATION_PERMISSION_REQUEST = 101
        internal const val THINK_SECONDS = "think_seconds"
        internal const val THREAD_COUNT = "thread_count"
        internal const val HASH_MB = "hash_mb"
        internal const val AUTO_ENABLED = "auto_enabled"
    }
}
