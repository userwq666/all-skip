package com.a11yskip.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.a11yskip.app.core.Rect01
import com.a11yskip.app.core.ScreenKind

/**
 * How the assistant presses things, and how it judges the result.
 *
 * Two mechanisms, in this order:
 *  1. [clickAt] — ask the node itself to perform ACTION_CLICK. Semantic, instant, and it
 *     keeps working while another screen reader (TalkBack) owns the touch stream.
 *  2. [gesture] — inject a tap. Fallback only: with touch exploration enabled, injected
 *     gestures are unreliable, and the target has to be an actual touchable view.
 *
 * The order matters. A gesture tap on a row that looks disabled but is clickable does
 * nothing, while ACTION_CLICK either works or reports false.
 */
object Actions {

    /** Tap by whichever mechanism the target actually supports. */
    fun tap(service: AccessibilityService, bounds: Rect01, screenWidth: Int, screenHeight: Int): Boolean =
        clickAt(service, bounds, screenWidth, screenHeight) ||
            gesture(service, bounds, screenWidth, screenHeight)

    /** Press the smallest clickable node containing the rectangle's centre. */
    fun clickAt(service: AccessibilityService, bounds: Rect01, screenWidth: Int, screenHeight: Int): Boolean {
        val root = service.rootInActiveWindow ?: return false
        val x = (bounds.centerX * screenWidth).toInt()
        val y = (bounds.centerY * screenHeight).toInt()
        val target = findClickable(root, x, y) ?: return false
        return try {
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } finally {
            // The node came from a search; not recycling it leaks a node per attempt.
            @Suppress("DEPRECATION")
            target.recycle()
        }
    }

    /** Smallest clickable node whose screen bounds contain the point, or null. */
    private fun findClickable(node: AccessibilityNodeInfo, x: Int, y: Int): AccessibilityNodeInfo? {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!rect.contains(x, y)) return null

        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            val hit = findClickable(child, x, y)
            if (hit != null) return hit
            @Suppress("DEPRECATION")
            child.recycle()
        }
        if (!node.isClickable) return null
        // A copy: the caller recycles it, and recycling the live tree node would corrupt
        // the accessibility cache for later queries.
        @Suppress("DEPRECATION")
        val copy = AccessibilityNodeInfo.obtain(node)
        return copy
    }

    /** Injected tap, used only when no clickable node covers the point. */
    fun gesture(service: AccessibilityService, bounds: Rect01, screenWidth: Int, screenHeight: Int): Boolean {
        // Keep the tap out of the system bars. A close control pinned to the very bottom
        // of the screen sits under the gesture handle, and tapping there can dismiss the
        // app instead of the ad — the user asked to stay on the page, so never aim there.
        val x = (bounds.centerX.coerceIn(SAFE_MIN_X, SAFE_MAX_X) * screenWidth).toInt().toFloat()
        val rawY = (bounds.centerY.coerceIn(SAFE_MIN_Y, SAFE_MAX_Y) * screenHeight).toInt().toFloat()
        val y = if (rawY < 1f) 1f else rawY
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return service.dispatchGesture(gesture, null, null)
    }

    private const val SAFE_MIN_X = 0.02f
    private const val SAFE_MAX_X = 0.98f
    // A tap inside the status bar never reaches the app: the system window swallows it.
    // On a tall 2K screen that band is ~5% of the height, so the top margin has to clear it.
    private const val SAFE_MIN_Y = 0.075f
    private const val SAFE_MAX_Y = 0.94f
}

/** What the screen looked like before the tap, in the terms needed to judge the result. */
data class PreState(
    val pkg: String,
    val activity: String,
    val kind: ScreenKind,
    /** Texts that must be gone for the ad to count as closed (trigger text, button text). */
    val anchors: List<String>,
    /** Every readable text before the tap; used when no precise anchor is available. */
    val texts: List<String> = emptyList(),
    /** A full-bleed textless layer was on screen: the ad drew itself. */
    val selfDrawn: Boolean = false,
    /** Active accessibility window id; a new activity means a new window. */
    val windowId: Int = -1,
)

/** What the screen looks like afterwards. */
data class NowState(
    val pkg: String,
    val activity: String,
    val texts: List<String>,
    val selfDrawn: Boolean = false,
    val windowId: Int = -1,
)

enum class Outcome {
    /** The ad or popup is gone and we are still where we were. */
    CLOSED,

    /** We ended up somewhere else. For a blind user that is a mis-tap, not progress. */
    NAVIGATED,

    /** Nothing changed: the tap landed on the wrong thing or the control is not live. */
    STILL_THERE,

    UNKNOWN,
}

/**
 * Judge a tap by what the screen became, not by whether the gesture was dispatched.
 *
 * The two ad shapes need different evidence:
 *  - a splash ad is gone when the foreground activity is no longer the ad;
 *  - an in-app popup is gone when its trigger text disappears, because the activity
 *    never changes in that case.
 *
 * Navigation is reported separately from success on purpose: tapping the decoy cross in
 * a two-cross ad opens an ad detail page, which *is* a screen change but must never be
 * counted as closing anything.
 */
object Verifier {

    fun classify(pre: PreState, now: NowState): Outcome {
        // No window at all is a transition, not evidence of anything.
        if (now.pkg.isEmpty() || now.texts.isEmpty()) return Outcome.UNKNOWN

        // Self-drawn ads leave no text behind to check, only a full-screen layer.
        if (pre.selfDrawn && !now.selfDrawn) return Outcome.CLOSED

        val stillPresent = { text: String -> now.texts.any { it.contains(text, ignoreCase = true) } }

        val anchorsGone = when {
            pre.anchors.isNotEmpty() -> pre.anchors.none(stillPresent)
            // No anchor: fall back to "something that was on screen is now gone". Weak,
            // but far better than declaring success on time alone.
            pre.texts.isNotEmpty() -> pre.texts.any { text -> !stillPresent(text) }
            else -> false
        }

        // A different activity inside the same app is navigation, not a close: ad landing
        // pages live in the same package and would otherwise look like success.
        val windowChanged = pre.windowId != -1 && now.windowId != -1 && pre.windowId != now.windowId
        val activityChanged = windowChanged || (pre.activity.isNotEmpty() &&
            now.activity.isNotEmpty() &&
            now.activity != pre.activity)

        return when (pre.kind) {
            // A splash ad sits on top of whatever launched it, so closing it *returns* to
            // a different package. That is success, not a mis-tap. Only a popup, which
            // lives inside one app, can navigate somewhere it should not.
            ScreenKind.SPLASH -> when {
                activityChanged && anchorsGone -> Outcome.NAVIGATED
                anchorsGone -> Outcome.CLOSED
                now.pkg != pre.pkg -> Outcome.CLOSED
                else -> Outcome.STILL_THERE
            }

            ScreenKind.POPUP -> when {
                activityChanged -> Outcome.NAVIGATED
                now.pkg != pre.pkg -> Outcome.NAVIGATED
                anchorsGone -> Outcome.CLOSED
                else -> Outcome.STILL_THERE
            }

            ScreenKind.ANY -> if (anchorsGone) Outcome.CLOSED else Outcome.STILL_THERE
        }
    }
}
