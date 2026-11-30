package com.a11yskip.app.core

/**
 * Text matching rules, shaped after Li Tiaotiao's syntax.
 *
 * The syntax is tiny and that is the point: `+head`, `-tail`, `=exact`, anything else is
 * a fuzzy contains, and `&` joins several conditions with AND. Getting these four cases
 * wrong is the difference between closing an ad and tapping "install now".
 */
fun String.matches(cond: TextCond): Boolean {
    if (cond.value.isEmpty()) return false
    return when (cond.op) {
        MatchOp.CONTAINS -> contains(cond.value, ignoreCase = true)
        MatchOp.STARTS_WITH -> startsWith(cond.value, ignoreCase = true)
        MatchOp.ENDS_WITH -> endsWith(cond.value, ignoreCase = true)
        MatchOp.EQUALS -> equals(cond.value, ignoreCase = true)
    }
}

fun parseCondition(raw: String): TextCond {
    val text = raw.trim()
    return when {
        text.startsWith("+") -> TextCond(MatchOp.STARTS_WITH, text.drop(1))
        text.startsWith("-") -> TextCond(MatchOp.ENDS_WITH, text.drop(1))
        text.startsWith("=") -> TextCond(MatchOp.EQUALS, text.drop(1))
        else -> TextCond(MatchOp.CONTAINS, text)
    }
}

/** Splits Li Tiaotiao's `a&b&c` into independent conditions that must all hold. */
fun parseConditions(raw: String): List<TextCond> =
    raw.split('&')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map(::parseCondition)

/** A rule's trigger text may appear in either `text` or `contentDescription`. */
fun TextCond.matchesNode(node: UiNode): Boolean =
    node.text.matches(this) || node.desc.matches(this)

/**
 * Turns a normalized rectangle into words a person can act on: "屏幕右上角".
 * Screen reader users need position, not pixel values.
 */
fun describePlacement(rect: Rect01): String {
    if (rect.width <= 0f && rect.height <= 0f) return "当前页面"
    val horizontal = when {
        rect.centerX < 1f / 3f -> "左侧"
        rect.centerX > 2f / 3f -> "右侧"
        else -> "中间"
    }
    val vertical = when {
        rect.centerY < 1f / 3f -> "上方"
        rect.centerY > 2f / 3f -> "下方"
        else -> "中部"
    }
    return "屏幕$vertical$horizontal"
}
