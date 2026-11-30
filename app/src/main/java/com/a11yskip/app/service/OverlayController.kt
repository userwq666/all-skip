package com.a11yskip.app.service

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.util.Log
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The only surface the user touches.
 *
 * Added as TYPE_ACCESSIBILITY_OVERLAY, which an accessibility service may create without
 * the "display over other apps" permission. Every control is a real TextView with text,
 * so a screen reader has something to announce; there is no icon-only button anywhere.
 */
class OverlayController(private val service: AccessibilityService) {

    /**
     * TYPE_ACCESSIBILITY_OVERLAY needs a window token that only a display-bound context
     * carries. `getSystemService` on the service alone yields "token null is not valid",
     * so the WindowManager has to come from createDisplayContext.
     */
    private val windowManager: WindowManager by lazy {
        val displayManager = service.getSystemService(DisplayManager::class.java)
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
        service.createDisplayContext(display).getSystemService(WindowManager::class.java)
    }
    private var root: View? = null

    /** The answer this panel is waiting for, so a hardware key can deliver it. */
    private var panelAction: (() -> Unit)? = null
    private var panelDismiss: (() -> Unit)? = null

    /** Called whenever the panel leaves the screen, however that happens. */
    var onHide: (() -> Unit)? = null
    private var flashView: View? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    fun show(
        message: String,
        actionLabel: String,
        onAction: () -> Unit,
        onDismiss: () -> Unit,
        extraLabel: String? = null,
        onExtra: (() -> Unit)? = null,
    ) {
        internalHide(notify = false)
        panelAction = onAction
        panelDismiss = onDismiss
        // A window, not an activity: an activity would take the foreground away from the
        // page under it, and there is no public API to put the exact same screen back.
        val column = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#E6000000"))
            }
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        androidx.core.view.ViewCompat.setAccessibilityPaneTitle(column, message)

        column.addView(TextView(service).apply {
            // The hardware-key route is spelled out here because it is the only route a
            // blind user has: the panel itself cannot take a screen reader's focus.
            text = message
            textSize = 19f
            setTextColor(Color.WHITE)
            setPadding(0, dp(4), 0, dp(16))
        })

        column.addView(button(actionLabel, "#1565C0") {
            hide()
            onAction()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(76)).apply {
            bottomMargin = dp(10)
        })

        val actionView = column.getChildAt(1) as TextView

        var extraView: TextView? = null
        if (extraLabel != null && onExtra != null) {
            // Offered only when the page has nothing a click could reach and a screen
            // reader is running: the user starts this themselves, and it is undone after.
            extraView = button(extraLabel, "#6A1B9A") {
                hide()
                onExtra()
            }
            column.addView(extraView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)).apply {
                bottomMargin = dp(10)
            })
        }

        column.addView(button("取消，不操作", "#424242") {
            hide()
            onDismiss()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(60)))

        // Accessibility overlay, deliberately non-focusable.
        //
        // Measured, not assumed: a focusable window type (application overlay) does let a
        // screen reader into the panel, but it also puts this app in front, so removing
        // the panel lands the user on the launcher instead of the page they were reading.
        // Staying on the page wins — it is the promise the whole feature rests on.
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM
            // The window title is what a screen reader uses to describe this surface.
            // Without it the window shows up as title=null and swipe navigation has
            // nothing to announce when the user reaches the panel.
            title = message.lineSequence().first().take(60)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }

        try {
            windowManager.addView(column, params)
            Log.i(TAG, "panel window type=accessibility-overlay")
            root = column
            handler.postDelayed({ if (root === column) hide() }, PANEL_TIMEOUT_MS)
            column.post {
                column.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
                actionView.performAccessibilityAction(
                    AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS,
                    null,
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    service.getSystemService(AccessibilityManager::class.java)?.interrupt()
                }
                extraView?.let { view ->
                    val spot = IntArray(2)
                    view.getLocationOnScreen(spot)
                    Log.i(TAG, "extra-center=${spot[0] + view.width / 2},${spot[1] + view.height / 2}")
                }
                val location = IntArray(2)
                actionView.getLocationOnScreen(location)
                Log.i(
                    TAG,
                    "action-center=${location[0] + actionView.width / 2},${location[1] + actionView.height / 2}",
                )
            }
        } catch (exc: Exception) {
            Log.e(TAG, "overlay add failed", exc)
        }
    }

    fun hide() {
        internalHide(notify = true)
    }

    private fun internalHide(notify: Boolean) {
        val view = root
        if (view == null) {
            if (notify) onHide?.invoke()
            return
        }
        root = null
        if (notify) onHide?.invoke()
        try {
            windowManager.removeView(view)
        } catch (exc: Exception) {
            Log.w(TAG, "overlay remove failed: ${exc.message}")
        }
    }

    fun isShowing(): Boolean = root != null

    /** Deliver the panel's answer as if the button had been pressed. */
    fun confirmFromKey(): Boolean {
        val action = panelAction ?: return false
        panelAction = null
        panelDismiss = null
        hide()
        action()
        return true
    }

    fun dismissFromKey(): Boolean {
        val dismiss = panelDismiss ?: return false
        panelAction = null
        panelDismiss = null
        hide()
        dismiss()
        return true
    }

    /**
     * Short confirmation that disappears on its own.
     *
     * A spoken "已跳过" can be missed while the screen reader is mid-sentence, and a
     * sighted low-vision user gets nothing from speech alone. This is the visual half:
     * one line, high contrast, gone before it becomes clutter.
     */
    fun flash(text: String) {
        // Views must be built on the main thread; callers are coroutines.
        handler.post { showFlash(text) }
    }

    private fun showFlash(text: String) {
        handler.removeCallbacksAndMessages(null)
        hideFlash()

        val pill = TextView(service).apply {
            this.text = text
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(28), dp(14), dp(28), dp(14))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(26).toFloat()
                setColor(Color.parseColor("#1B5E20"))
            }
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            // Window params use y (gravity-relative offset), not a margin.
            y = dp(120)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }

        try {
            windowManager.addView(pill, params)
            flashView = pill
            handler.postDelayed({ hideFlash() }, FLASH_MS)
        } catch (exc: Exception) {
            Log.w(TAG, "flash failed: ${exc.message}")
        }
    }

    private fun hideFlash() {
        val view = flashView ?: return
        flashView = null
        runCatching { windowManager.removeView(view) }
    }

    private fun button(label: String, color: String, onClick: () -> Unit) =
        TextView(service).apply {
            text = label
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor(color))
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        service.resources.displayMetrics
    ).toInt()

    private companion object {
        const val TAG = "Overlay"
        const val PANEL_TIMEOUT_MS = 60_000L
        const val FLASH_MS = 1400L
    }
}
