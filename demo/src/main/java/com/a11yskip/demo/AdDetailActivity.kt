package com.a11yskip.demo

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * Fake ad landing page.
 *
 * A wrong tap on a real ad opens something like this, and that is the whole reason a
 * simple "did the screen change" check is not enough: the screen did change, the user is
 * now further from where they wanted to be. The app has to notice, come back, and try
 * again — this page exists so that behaviour can be exercised instead of imagined.
 */
class AdDetailActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(40), dp(28), dp(40))
            setBackgroundColor(Color.parseColor("#FFF8E1"))
        }

        column.addView(TextView(this).apply {
            text = "广告详情页（假）"
            textSize = 26f
            setTextColor(Color.parseColor("#E65100"))
            gravity = Gravity.CENTER
        })

        column.addView(TextView(this).apply {
            text = "你点到的不是关闭按钮"
            textSize = 19f
            setTextColor(Color.parseColor("#424242"))
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(8))
        })

        column.addView(TextView(this).apply {
            text = "返回后，助手会换一个位置再试一次"
            textSize = 16f
            setTextColor(Color.parseColor("#616161"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(28))
        })

        column.addView(Button(this).apply {
            text = "返回上一页"
            textSize = 18f
            minHeight = dp(64)
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#E65100"))
            }
            setTextColor(Color.WHITE)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)))

        setContentView(column)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    companion object {
        fun intent(context: Context): Intent = Intent(context, AdDetailActivity::class.java)
    }
}
