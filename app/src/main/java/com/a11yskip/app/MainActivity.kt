package com.a11yskip.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import com.a11yskip.app.service.Settings
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * The control panel.
 *
 * Two rules govern this screen. First, every control states its own purpose in words, so
 * nobody has to infer meaning from position or colour. Second, nothing important is
 * buried: the permission scope, whether the cloud is used, and whether the service is
 * actually running are all visible without scrolling past decoration.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var scopeView: TextView
    private lateinit var healthView: TextView
    private lateinit var aiSwitch: Switch
    private lateinit var serverField: EditText
    private lateinit var settings: Settings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }

        column.addView(heading("无障碍跳过助手", 26f))

        statusView = TextView(this).apply {
            textSize = 17f
            setPadding(0, dp(12), 0, dp(12))
        }
        column.addView(statusView)

        column.addView(button("打开系统无障碍设置") {
            startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        column.addView(button("刷新状态") { refresh() })

        // The panel can only take a screen reader's focus when it is an application
        // overlay, and that needs this permission. Without it the assistant still works,
        // but the reader keeps describing the page behind the panel.
        val overlayGranted = android.provider.Settings.canDrawOverlays(this)
        column.addView(TextView(this).apply {
            text = if (overlayGranted) {
                "面板可被读屏聚焦：已授权"
            } else {
                "面板可被读屏聚焦：未授权。开启“显示在其他应用上层”后，读屏才能念下面板里的按钮。"
            }
            textSize = 14f
            setTextColor(if (overlayGranted) OK else MUTED)
            setPadding(0, dp(12), 0, dp(4))
        })
        if (!overlayGranted) {
            column.addView(button("授予显示在其他应用上层") {
                startActivity(
                    Intent(
                        AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:$packageName"),
                    ),
                )
            })
        }

        column.addView(heading("应用范围", 20f).apply { setPadding(0, dp(24), 0, dp(4)) })
        scopeView = TextView(this).apply {
            textSize = 16f
            setTextColor(INK)
            setPadding(0, 0, 0, dp(8))
        }
        column.addView(scopeView)
        column.addView(button("选择应用") {
            startActivity(Intent(this, AppPickerActivity::class.java))
        })

        column.addView(heading("云服务（可选）", 20f).apply { setPadding(0, dp(24), 0, dp(4)) })
        column.addView(TextView(this).apply {
            text = "关闭后只使用本地规则：不联网、不上传截图，遇到没见过的广告只提示找不到关闭位置。"
            textSize = 15f
            setTextColor(MUTED)
            setPadding(0, 0, 0, dp(8))
        })

        aiSwitch = Switch(this).apply {
            text = "识别失败时允许上传截图"
            textSize = 16f
            isChecked = settings.aiFallbackEnabled
            contentDescription = "识别失败时允许上传当前屏幕截图到自建识别服务"
            minHeight = dp(56)
            setOnCheckedChangeListener { _, checked ->
                settings.aiFallbackEnabled = checked
                announce(if (checked) "已开启云识别" else "已关闭云识别，只使用本地规则")
                checkHealth()
            }
        }
        column.addView(aiSwitch, row(dp(56)))

        column.addView(TextView(this).apply {
            text = "识别服务地址"
            textSize = 15f
            setTextColor(MUTED)
            setPadding(0, dp(8), 0, dp(4))
        })
        serverField = EditText(this).apply {
            setText(settings.serverUrl)
            textSize = 16f
            contentDescription = "识别服务地址，例如 10.0.2.2 加端口 8000"
        }
        column.addView(serverField, row(dp(56)))

        column.addView(TextView(this).apply {
            text = "上传内容只有当前屏幕截图和页面控件清单，不含账号、输入框内容与剪贴板。"
            textSize = 14f
            setTextColor(MUTED)
            setPadding(0, dp(4), 0, dp(8))
        })

        healthView = TextView(this).apply {
            text = "服务状态：未检查"
            textSize = 15f
            setTextColor(MUTED)
            setPadding(0, dp(4), 0, dp(8))
        }
        column.addView(healthView)

        column.addView(button("保存并检查服务") {
            settings.serverUrl = serverField.text.toString().trim()
            announce("已保存服务地址，正在检查连接")
            checkHealth()
        })

        setContentView(ScrollView(this).apply { addView(column) })
        refresh()
        checkHealth()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val enabled = SkipService.isEnabled(this)
        val live = SkipService.instance != null
        statusView.text = buildString {
            append(if (enabled && live) "助手正在运行" else "助手没有运行")
            append("\n已授权无障碍：").append(if (enabled) "是" else "否")
            append("\n已连接服务：").append(if (live) "是" else "否")
        }
        statusView.setTextColor(if (enabled && live) OK else BAD)

        val count = settings.enabledPackages.size
        scopeView.text = if (count == 0) {
            "当前没有选择任何应用，助手不会出现在任何应用里。"
        } else {
            "已选择 $count 个应用，只会在这些应用里提示关闭位置。"
        }
    }

    private fun checkHealth() {
        if (!settings.aiFallbackEnabled) {
            healthView.text = "服务状态：云识别已关闭，不检查"
            return
        }
        val url = settings.serverUrl.trimEnd('/') + "/health"
        healthView.text = "服务状态：检查中"
        thread {
            val result = runCatching {
                val connection = URL(url).openConnection() as HttpURLConnection
                connection.connectTimeout = 4000
                connection.readTimeout = 4000
                connection.inputStream.bufferedReader().use { it.readText() }
                connection.disconnect()
                "可用"
            }.getOrElse { "不可用，错误类型 ${it.javaClass.simpleName}" }
            runOnUiThread {
                healthView.text = "服务状态：$result"
                healthView.announceForAccessibility("服务状态：$result")
            }
        }
    }

    private fun heading(text: String, size: Float) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(INK)
        // A heading, so a screen reader can jump between sections instead of swiping.
        ViewCompat.setAccessibilityHeading(this, true)
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        textSize = 18f
        gravity = Gravity.CENTER
        minHeight = dp(64)
        layoutParams = row(dp(64))
        setOnClickListener { onClick() }
    }

    private fun announce(message: String) {
        window.decorView.announceForAccessibility(message)
    }

    private fun row(height: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        height,
    ).apply {
        topMargin = dp(4)
        bottomMargin = dp(4)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        val INK = Color.parseColor("#212121")
        val MUTED = Color.parseColor("#5F5F5F")
        val OK = Color.parseColor("#1B5E20")
        val BAD = Color.parseColor("#B71C1C")
    }
}
