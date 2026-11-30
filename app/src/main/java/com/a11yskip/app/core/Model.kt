package com.a11yskip.app.core

import kotlin.math.max

/**
 * A rectangle in normalized screen coordinates (0..1), origin at the top-left.
 *
 * Everything upstream of the engine converts pixels to this form immediately. Absolute
 * pixels in a rule file are useless the moment the device rotates or the DPI changes,
 * and a rule that fires on the wrong pixel is worse than a rule that does not fire.
 */
data class Rect01(val l: Float, val t: Float, val r: Float, val b: Float) {

    val width: Float get() = max(0f, r - l)
    val height: Float get() = max(0f, b - t)
    val area: Float get() = width * height
    val centerX: Float get() = (l + r) / 2f
    val centerY: Float get() = (t + b) / 2f
    val isSane: Boolean get() = width > 0f && height > 0f && area >= MIN_AREA

    fun intersection(other: Rect01): Float {
        val w = minOf(r, other.r) - maxOf(l, other.l)
        val h = minOf(b, other.b) - maxOf(t, other.t)
        return if (w <= 0f || h <= 0f) 0f else w * h
    }

    fun iou(other: Rect01): Float {
        val inter = intersection(other)
        val union = area + other.area - inter
        return if (union <= 0f) 0f else inter / union
    }

    companion object {
        /** Anything smaller than this is invisible to a user and unsafe to tap. */
        const val MIN_AREA = 0.0004f
    }
}

/** One node of a flattened accessibility window, stripped down to what rules can use. */
data class UiNode(
    val text: String = "",
    val desc: String = "",
    val viewId: String = "",
    val className: String = "",
    val bounds: Rect01 = Rect01(0f, 0f, 0f, 0f),
    val clickable: Boolean = false,
    /** True when the view has no children: only leaves can be "the ad image itself". */
    val leaf: Boolean = false,
    val depth: Int = 0,
) {
    /** What a screen reader would announce, and what text rules match against. */
    val readable: String get() = if (text.isNotBlank()) text else desc

    val redactedId: String get() = viewId.substringAfterLast('/')
}

/** Splash ads and in-app popups fail in different ways, so the engine treats them separately. */
enum class ScreenKind { SPLASH, POPUP, ANY }

/** User rules outrank generated ones outrank shipped ones. */
enum class RuleSource(val priority: Int) {
    USER(3),
    GENERATED(2),
    BUILTIN(1),
}

enum class MatchOp { CONTAINS, STARTS_WITH, ENDS_WITH, EQUALS }

data class TextCond(val op: MatchOp, val value: String)

enum class Action { CLICK, BACK }

/**
 * How a rule finds the control to act on.
 *
 * Bounds is the fallback for the image-only buttons that make up most real ad SDKs:
 * they expose no text, no description and often no id, but the tree still carries a
 * rectangle, and that rectangle is the only handle available.
 */
sealed interface Target {
    data class Text(val cond: TextCond) : Target
    data class ViewId(val value: String) : Target
    data class Bounds(val area: Rect01) : Target

    /** Used by BACK rules: the action is a system gesture, there is nothing to target. */
    data object None : Target
}

/**
 * @param triggers all conditions must hold on the *same* node (Li Tiaotiao's `&`).
 *                 Empty means "no trigger": the rule acts as soon as its target exists.
 */
data class Rule(
    val id: String,
    val source: RuleSource,
    val kind: ScreenKind = ScreenKind.ANY,
    val pkg: String? = null,
    val triggers: List<TextCond> = emptyList(),
    val target: Target,
    val action: Action = Action.CLICK,
    val speak: String = "",
    val confidence: Float = 1f,
    val failCount: Int = 0,
    val stale: Boolean = false,
)

/** A resolved hit: what to tap, and the rule that produced it. */
data class Match(
    val rule: Rule,
    val bounds: Rect01,
    val node: UiNode?,
    val score: Float,
)
