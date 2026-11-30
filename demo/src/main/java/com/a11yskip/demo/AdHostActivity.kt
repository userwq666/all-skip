package com.a11yskip.demo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.CountDownTimer
import android.os.Handler
import android.view.MotionEvent
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * Simulated ad host.
 *
 * Every scene exists because it defeats a different strategy:
 *
 *  - SPLASH_COUNTDOWN : text is readable, so a text rule wins. The baseline.
 *  - POPUP_CENTER     : a modal over a live page; closing it does not change the
 *                       activity, so "did the window change" is the wrong success check.
 *  - POPUP_WEIRD_X    : the close control is a picture in an unexpected corner, no text.
 *  - POPUP_DOUBLE_X   : two crosses, only one closes. Tapping the wrong one silently
 *                       navigates to an ad detail page, so a bad tap looks like progress.
 *  - POPUP_OUTSIDE    : the close control sits outside the ad's own bounds.
 *  - CANVAS           : nothing but pixels.
 */
class AdHostActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var timer: CountDownTimer? = null
    private var adLayer: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scene = intent.getIntExtra(EXTRA_SCENE, SCENE_SPLASH_COUNTDOWN)
        Log.i(TAG, "scene=$scene")

        val root = FrameLayout(this)
        root.addView(fakeHome())
        setContentView(root)

        handler.postDelayed({
            val ad = buildAd(scene)
            adLayer = ad
            root.addView(ad, matchParent())
        }, 400L)
        // Generous on purpose: a screen reader user reading every control and
        // double-tapping takes far longer than a sighted test run.
        handler.postDelayed({ finishQuietly("timeout") }, 180_000)
    }

    override fun onDestroy() {
        timer?.cancel()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun buildAd(scene: Int): View = when (scene) {
        SCENE_SPLASH_COUNTDOWN -> splashCountdown()
        SCENE_POPUP_CENTER -> popupCenter()
        SCENE_POPUP_WEIRD_X -> popupWeirdX()
        SCENE_POPUP_DOUBLE_X -> popupDoubleX()
        SCENE_POPUP_OUTSIDE_CLOSE -> popupOutsideClose()
        SCENE_POPUP_WRONG_TAP -> popupWrongTap()
        else -> CanvasAd(this) { dismissAd("canvas-close") }
    }

    // ---------------------------------------------------------------- scenes

    /** Full-bleed splash with a live "跳过 5" countdown, like the real thing. */
    private fun splashCountdown(): View {
        val layer = FrameLayout(this).apply { background = gradient() }
        layer.addView(centered("限时秒杀", 46f, Color.WHITE), centerParams())
        layer.addView(centered("全场 1 折起", 22f, Color.parseColor("#FFF59D")), centerParams(offsetY = 120))

        val countdown = TextView(this).apply {
            textSize = 18f
            setTextColor(Color.WHITE)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = rounded(Color.parseColor("#66000000"))
            isClickable = true
            setOnClickListener { dismissAd("splash-skip") }
        }
        layer.addView(countdown, topEndParams())

        timer = object : CountDownTimer(6_000, 1_000) {
            override fun onTick(millisUntilFinished: Long) {
                // Round up: a 6000ms tick must read "6", not "7".
                countdown.text = "跳过 ${(millisUntilFinished + 999) / 1000}"
            }

            override fun onFinish() = dismissAd("splash-expired")
        }.start()
        countdown.text = "跳过 6"
        return layer
    }

    /** A modal card over a live page. Closing it must not look like a window change. */
    private fun popupCenter(): View {
        val layer = scrim()
        val (card, content) = cardWithColumn()

        content.addView(centered("限时活动", 26f, Color.parseColor("#212121")).apply {
            setPadding(dp(24), dp(28), dp(24), dp(8))
        }, wrapRow())
        content.addView(centered("新人专享 · 立减 50 元", 17f, Color.parseColor("#616161")).apply {
            setPadding(dp(24), dp(4), dp(24), dp(24))
        }, wrapRow())
        content.addView(textButton("关闭") { dismissAd("popup-center-close") }, row(dp(56)))

        layer.addView(card, wrapCenter())
        return layer
    }

    /**
     * The close control is a picture, small, and in the top-left of the card rather than
     * the usual top-right. No text and no contentDescription: bounds only.
     */
    private fun popupWeirdX(): View {
        val layer = scrim()
        val (card, content) = cardWithColumn()

        content.addView(centered("会员日", 26f, Color.parseColor("#212121")).apply {
            setPadding(dp(24), dp(64), dp(24), dp(8))
        }, wrapRow())
        content.addView(centered("开通即送 30 天", 17f, Color.parseColor("#616161")).apply {
            setPadding(dp(24), dp(4), dp(24), dp(20))
        }, wrapRow())
        content.addView(textButton("立即开通") {
            startActivity(AdDetailActivity.intent(this))
        }, row(dp(56)))

        val cross = ImageView(this).apply {
            setImageBitmap(crossBitmap(dp(40), Color.parseColor("#9E9E9E"), 0.16f))
            isClickable = true
            isFocusable = true
            setOnClickListener { dismissAd("weird-x-close") }
        }
        card.addView(cross, FrameLayout.LayoutParams(dp(40), dp(40)).apply {
            gravity = Gravity.TOP or Gravity.START
            topMargin = dp(10)
            leftMargin = dp(10)
        })
        layer.addView(card, wrapCenter())
        return layer
    }

    /**
     * Two crosses. The big red one is painted to look like the real close button and
     * navigates to a fake ad page; the small grey one actually closes. A rule (or model)
     * that prefers the most prominent cross gets it exactly wrong.
     */
    private fun popupDoubleX(): View {
        val layer = scrim()
        val (card, content) = cardWithColumn()

        content.addView(centered("恭喜获得抽奖机会", 24f, Color.parseColor("#212121")).apply {
            setPadding(dp(24), dp(64), dp(24), dp(8))
        }, wrapRow())
        content.addView(centered("点击立即抽取 iPhone", 17f, Color.parseColor("#616161")).apply {
            setPadding(dp(24), dp(4), dp(24), dp(20))
        }, wrapRow())
        content.addView(textButton("立即抽取") {
            Toast.makeText(this, "跳转抽奖页（假）", Toast.LENGTH_SHORT).show()
        }, row(dp(56)))

        val decoy = TextView(this).apply {
            text = "×"
            textSize = 34f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = rounded(Color.parseColor("#D32F2F"), radius = 8)
            isClickable = true
            setOnClickListener {
                Log.i(TAG, "action=decoy-x-tapped")
                startActivity(AdDetailActivity.intent(this@AdHostActivity))
            }
        }
        card.addView(decoy, FrameLayout.LayoutParams(dp(56), dp(56)).apply {
            gravity = Gravity.TOP or Gravity.END
            topMargin = dp(8)
            rightMargin = dp(8)
        })

        val real = ImageView(this).apply {
            setImageBitmap(crossBitmap(dp(28), Color.parseColor("#757575"), 0.1f))
            isClickable = true
            isFocusable = true
            setOnClickListener { dismissAd("double-x-real-close") }
        }
        card.addView(real, FrameLayout.LayoutParams(dp(28), dp(28)).apply {
            gravity = Gravity.TOP or Gravity.START
            topMargin = dp(12)
            leftMargin = dp(12)
        })
        layer.addView(card, wrapCenter())
        return layer
    }

    /**
     * A banner pinned to the bottom with the close control *outside* it, underneath.
     * Anything that treats the ad rectangle as the search area never finds it.
     */
    private fun popupOutsideClose(): View {
        val layer = FrameLayout(this).apply { setBackgroundColor(Color.TRANSPARENT) }

        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val banner = TextView(this).apply {
            text = "全场满 199 减 100"
            textSize = 19f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), 0, dp(20), 0)
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#0D47A1"), Color.parseColor("#1565C0"))
            )
        }
        column.addView(banner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(96)))

        val close = TextView(this).apply {
            text = "关闭广告"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#9E9E9E"))
            isClickable = true
            setOnClickListener { dismissAd("outside-close") }
        }
        column.addView(close, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))

        layer.addView(column, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(140)
        ).apply {
            gravity = Gravity.BOTTOM
            // Above the gesture handle: a real banner leaves room for the system bar.
            bottomMargin = dp(56)
        })
        return layer
    }

    /**
     * The expensive failure: a rule written for an older layout still matches its trigger,
     * but the remembered rectangle now sits on "立即领取". Tapping it opens an ad landing
     * page, so the user ends up further from where they wanted to be. This is the case the
     * verifier exists for — and the one a "did the screen change" check would call success.
     */
    private fun popupWrongTap(): View {
        val layer = scrim()

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(24), dp(20), dp(24), dp(24))
        }

        val cross = TextView(this).apply {
            text = "✕"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#9E9E9E"))
            isClickable = true
            setOnClickListener { dismissAd("wrongtap-real-close") }
        }
        card.addView(cross, LinearLayout.LayoutParams(dp(48), dp(48)).apply { gravity = Gravity.END })

        card.addView(centered("限时秒杀", 22f, Color.parseColor("#212121")))

        card.addView(TextView(this).apply {
            text = "仅剩 3 件，先到先得"
            textSize = 15f
            setTextColor(Color.parseColor("#757575"))
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(16))
        })

        val cta = TextView(this).apply {
            text = "立即领取"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#D32F2F"))
            }
            isClickable = true
            setOnClickListener {
                Log.i(TAG, "action=wrongtap-cta")
                startActivity(AdDetailActivity.intent(this@AdHostActivity))
            }
        }
        card.addView(cta, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))

        layer.addView(card, wrapCenter().apply { gravity = Gravity.CENTER })
        return layer
    }

    // ---------------------------------------------------------------- blocks

    private fun fakeHome(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(48), dp(20), dp(20))
            setBackgroundColor(Color.parseColor("#FAFAFA"))
        }
        column.addView(TextView(this).apply {
            text = "购物 App（假页面）"
            textSize = 22f
            setTextColor(Color.parseColor("#424242"))
            setPadding(0, dp(8), 0, dp(16))
        })
        repeat(6) {
            column.addView(View(this).apply {
                background = rounded(Color.parseColor("#E0E0E0"), radius = 8)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(72)).apply {
                bottomMargin = dp(12)
            })
        }
        return column
    }

    /** A card is a FrameLayout so corner crosses can float; inner content is a column. */
    private fun cardWithColumn(): Pair<FrameLayout, LinearLayout> {
        val card = FrameLayout(this).apply {
            background = rounded(Color.WHITE, radius = 16)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        card.addView(content)
        return card to content
    }

    private fun scrim() = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#99000000")) }

    private fun centered(text: String, size: Float, color: Int) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
    }

    private fun textButton(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 18f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = rounded(Color.parseColor("#1565C0"), radius = 10)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun row(heightDp: Int) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heightDp).apply { bottomMargin = dp(16) }

    private fun wrapRow() =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun centerParams(offsetY: Int = 0) =
        FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
            topMargin = dp(offsetY)
        }

    // Card width must stay inside the narrowest target screen; 560dp overflows a 1080px
    // device at xxhdpi and pushes edge-anchored children off screen.
    private fun wrapCenter() = FrameLayout.LayoutParams(dp(320), ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { gravity = Gravity.CENTER }

    private fun topEndParams() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply {
        gravity = Gravity.TOP or Gravity.END
        topMargin = dp(56)
        rightMargin = dp(20)
    }

    private fun matchParent() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    )

    private fun rounded(color: Int, radius: Int = 12) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radius).toFloat()
        setColor(color)
    }

    private fun gradient() = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(Color.parseColor("#B71C1C"), Color.parseColor("#FF6F00"))
    )

    /** Draws a genuine cross glyph so the pixels carry meaning even when the tree cannot. */
    private fun crossBitmap(size: Int, color: Int, thickness: Float): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            strokeWidth = size * thickness
            strokeCap = Paint.Cap.ROUND
        }
        val pad = size * 0.25f
        canvas.drawLine(pad, pad, size - pad, size - pad, paint)
        canvas.drawLine(size - pad, pad, pad, size - pad, paint)
        return bitmap
    }

    /** Removes the ad layer and leaves the page underneath, the way a splash close works. */
    private fun dismissAd(reason: String) {
        Log.i(TAG, "action=$reason")
        timer?.cancel()
        val layer = adLayer ?: return
        (layer.parent as? ViewGroup)?.removeView(layer)
        adLayer = null
    }

    private fun dismiss(layer: View, reason: String) {
        Log.i(TAG, "action=$reason")
        (layer.parent as? ViewGroup)?.removeView(layer)
    }

    private fun finishQuietly(reason: String) {
        Log.i(TAG, "action=$reason")
        if (!isFinishing) finishAndRemoveTask()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    companion object {
        private const val TAG = "AdHost"
        const val EXTRA_SCENE = "scene"

        const val SCENE_SPLASH_COUNTDOWN = 10
        const val SCENE_POPUP_CENTER = 20
        const val SCENE_POPUP_WEIRD_X = 30
        const val SCENE_POPUP_DOUBLE_X = 40
        const val SCENE_POPUP_OUTSIDE_CLOSE = 50
        const val SCENE_CANVAS = 60

        /** A stale rule whose coordinates now land on the call to action. */
        const val SCENE_POPUP_WRONG_TAP = 70
    }
}

/**
 * A page with no text, no ids and no children. Only a screenshot has anything to say
 * about it, which is why the vision fallback exists at all.
 */
class CanvasAd(context: Context, private val onClose: () -> Unit = {}) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        paint.shader = LinearGradient(
            0f, 0f, w, h,
            Color.parseColor("#1B5E20"), Color.parseColor("#827717"),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = h * 0.055f
        canvas.drawText("游戏礼包", w / 2, h * 0.40f, paint)

        paint.textSize = h * 0.030f
        canvas.drawText("登录即领 648 元宝", w / 2, h * 0.47f, paint)

        // The close affordance lives only as pixels.
        paint.color = Color.parseColor("#EEEEEE")
        paint.textSize = h * 0.045f
        canvas.drawText("×", w - h * 0.07f, h * 0.065f, paint)
    }

    /**
     * A drawn page still receives touches. Without this the cross would be decoration and
     * any test of the vision fallback on this scene would end in "nothing happened".
     */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) {
            val inCross = event.x > width * 0.82f && event.y < height * 0.14f
            if (inCross) {
                onClose()
                return true
            }
        }
        return true
    }
}
