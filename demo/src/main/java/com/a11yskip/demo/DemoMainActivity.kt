package com.a11yskip.demo

import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * Scene picker for the ad host.
 *
 * The list is ordered by how hard each shape is for a rule engine, not by how it looks.
 * Entry one is the cold-start splash, because that is the scene every recording starts with.
 */
class DemoMainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(32), dp(24), dp(32))
        }

        column.addView(TextView(this).apply {
            text = "广告测试宿主"
            textSize = 26f
            setPadding(0, 0, 0, dp(16))
            // Kept as a heading: a screen reader announces the screen by name, and the
            // scenario list alone would leave it unnamed.
            androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
        })

        SCENES.forEach { scene ->
            column.addView(Button(this).apply {
                text = scene.label
                textSize = 17f
                minHeight = dp(68)
                isAllCaps = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(12) }
                setOnClickListener {
                    startActivity(
                        Intent(this@DemoMainActivity, AdHostActivity::class.java)
                            .putExtra(AdHostActivity.EXTRA_SCENE, scene.id)
                    )
                }
            })
        }

        setContentView(ScrollView(this).apply { addView(column) })
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        val SCENES = listOf(
            Scene(AdHostActivity.SCENE_SPLASH_COUNTDOWN, "1 · 开屏广告（倒计时文字跳过）"),
            Scene(AdHostActivity.SCENE_POPUP_CENTER, "2 · 普通居中弹窗（文字关闭）"),
            Scene(AdHostActivity.SCENE_POPUP_WEIRD_X, "3 · 异形 ×弹窗（图片×，位置反常）"),
            Scene(AdHostActivity.SCENE_POPUP_DOUBLE_X, "4 · 双 × 迷惑广告（大 × 是假的）"),
            Scene(AdHostActivity.SCENE_POPUP_OUTSIDE_CLOSE, "5 · 广告外关闭（关闭在广告外面）"),
            Scene(AdHostActivity.SCENE_CANVAS, "6 · Canvas 自绘（完全无节点）"),
        Scene(AdHostActivity.SCENE_POPUP_WRONG_TAP, "7 · 跳转失败（旧坐标点到 CTA）"),
        )
    }

    data class Scene(val id: Int, val label: String)
}
