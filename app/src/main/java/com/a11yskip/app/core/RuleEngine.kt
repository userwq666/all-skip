package com.a11yskip.app.core

/**
 * Pure matching logic. No Android types, no I/O, no coroutines.
 *
 * Everything the engine needs arrives as a list of [UiNode]s, which is what makes the
 * whole decision path unit-testable on the JVM in milliseconds instead of requiring an
 * emulator run for every change.
 *
 * Ordering rules, in priority order:
 *   1. user rules beat generated rules beat shipped rules
 *   2. higher confidence first
 *   3. smaller control first - a full-screen container is never the close button
 */
class RuleEngine(rules: List<Rule>) {

    private val byPackage: Map<String?, List<Rule>> = rules.groupBy { it.pkg }

    /**
     * All usable rules for a package.
     *
     * Kind is deliberately *not* a filter here. A splash ad fires CONTENT_CHANGED events
     * every second while its countdown ticks, so treating the event type as "this must be
     * a popup" silently hides every splash rule. Kind only breaks ties (see [scoreOf]) and
     * decides how success is verified.
     */
    fun rulesFor(pkg: String, kind: ScreenKind): List<Rule> =
        (byPackage[pkg].orEmpty() + byPackage[null].orEmpty()).filter { !it.stale }

    /**
     * How many rules matched their trigger but were refused because the target was
     * unsafe. A non-zero count still proves the page is an ad page, which is exactly the
     * signal the fallback needs when no rule may be used.
     */
    var refusedTargets: Int = 0
        private set

    fun match(
        pkg: String,
        nodes: List<UiNode>,
        kind: ScreenKind,
        skip: (String) -> Boolean = { false },
    ): Match? {
        refusedTargets = 0
        var best: Match? = null
        for (rule in rulesFor(pkg, kind)) {
            // A rule that just failed must not be offered again; otherwise the same wrong
            // button gets tapped in a loop between two screens.
            if (skip(rule.id)) continue
            val hit = tryMatch(rule, nodes, kind) ?: continue
            if (best == null || hit.score > best.score) best = hit
        }
        return best
    }

    private fun tryMatch(rule: Rule, nodes: List<UiNode>, pageKind: ScreenKind): Match? {
        val trigger: UiNode? = if (rule.triggers.isEmpty()) {
            null
        } else {
            nodes.firstOrNull { node -> rule.triggers.all { it.matchesNode(node) } } ?: return null
        }

        if (rule.action == Action.BACK) {
            return Match(rule, Rect01(0f, 0f, 0f, 0f), null, scoreOf(rule, 1f, pageKind))
        }

        return when (val target = rule.target) {
            Target.None -> null

            is Target.Text -> {
                val hit = candidates(nodes, trigger)
                    .filter { it.readable.matches(target.cond) }
                    // Never treat a call to action as the way out. For a user who cannot
                    // see the screen, tapping "立即开通" is the worst possible outcome,
                    // so a rule that says so is wrong by definition.
                    .filter { !isCallToAction(it.readable) }
                    // A skip or close control is a short label. Long copy that happens to
                    // contain "跳过" is a sentence, and on a normal page it is often a
                    // button describing an ad, not the way out of one.
                    .filter { it.readable.length <= MAX_TARGET_TEXT }
                    .minByOrNull { it.bounds.area }
                    ?: return unusable()
                Match(rule, hit.bounds, hit, scoreOf(rule, hit.bounds.area, pageKind))
            }

            is Target.ViewId -> {
                val hit = candidates(nodes, trigger)
                    .firstOrNull { it.viewId.endsWith(target.value) || it.redactedId.equals(target.value, true) }
                    ?: return unusable()
                // A view id can point at a purchase button just as easily as at a cross.
                if (isCallToAction(hit.readable)) {
                    refusedTargets++
                    return null
                }
                Match(rule, hit.bounds, hit, scoreOf(rule, hit.bounds.area, pageKind))
            }

            is Target.Bounds -> {
                val best = candidates(nodes, trigger).maxByOrNull { it.bounds.iou(target.area) }
                val overlap = best?.bounds?.iou(target.area) ?: 0f
                // Below this the stored rectangle no longer describes anything on screen;
                // tapping the center of the old region is still better than nothing,
                // but it has to be honest about the confidence drop.
                // A stale rectangle can drift onto the call to action. Refusing beats
                // tapping it: being sent to a landing page is worse than being told
                // "not found", because the user has to find their way back as well.
                if (best != null && isCallToAction(best.readable)) {
                    refusedTargets++
                    return null
                }

                if (best != null && overlap >= BOUNDS_OVERLAP_MIN) {
                    Match(rule, best.bounds, best, scoreOf(rule, best.bounds.area, pageKind))
                } else {
                    Match(rule, target.area, null, scoreOf(rule, 1f, pageKind) * 0.8f)
                }
            }
        }
    }

    /**
     * Controls a rule may tap. The trigger node is excluded: matching "检测到更新" must
     * never be satisfied by tapping the words "检测到更新".
     */
    /**
     * The trigger matched but no usable target exists. The page is still an ad page — the
     * copy is right there — so this counts as evidence for the fallback, not as "nothing
     * here". A rule whose target text no longer exists is the most common way rules rot.
     */
    private fun unusable(): Nothing? {
        refusedTargets++
        return null
    }

    /**
     * Does this label sell something rather than dismiss it?
     *
     * A close control may say "立即关闭"; a purchase button never says "关闭". Cancelling
     * words win, so "立即关闭" stays usable while "立即开通" is refused.
     */
    private fun isCallToAction(text: String): Boolean {
        if (text.isEmpty()) return false
        if (CANCEL_WORDS.any { text.contains(it) }) return false
        return CTA_WORDS.any { text.contains(it) }
    }

    private fun candidates(nodes: List<UiNode>, trigger: UiNode?): List<UiNode> =
        nodes.asSequence()
            .filter { it !== trigger }
            .filter { it.bounds.isSane }
            .filter { it.bounds.area <= MAX_TARGET_AREA }
            .filter { it.clickable }
            .ifEmpty {
                // Some ads expose the close control on a non-clickable node; a coordinate
                // tap still works there, so fall back rather than give up.
                nodes.asSequence()
                    .filter { it !== trigger }
                    .filter { it.bounds.isSane }
                    .filter { it.bounds.area <= MAX_TARGET_AREA }
            }
            .toList()

    /**
     * Priority first, then confidence, then the smaller control. A rule whose declared
     * kind matches the page wins ties: a splash rule on a splash page should beat an
     * equally scored popup rule.
     */
    private fun scoreOf(rule: Rule, area: Float, pageKind: ScreenKind): Float {
        val kindBonus = when {
            rule.kind == pageKind -> 50f
            rule.kind == ScreenKind.ANY -> 25f
            else -> 0f
        }
        return rule.source.priority * 1000f + rule.confidence * 100f + kindBonus + (1f - area) * 10f
    }

    companion object {
        /** A control bigger than half the screen is a container, not a close button. */
        private const val MAX_TARGET_AREA = 0.5f

        /**
         * Longest text still accepted as a close control. "跳过 5" and "关闭广告" qualify;
         * a sentence that merely mentions skipping does not.
         */
        private const val MAX_TARGET_TEXT = 12

        private const val BOUNDS_OVERLAP_MIN = 0.15f

        /** Words that mean "this dismisses something", which outrank CTA words. */
        private val CANCEL_WORDS = listOf("关闭", "跳过", "取消", "退出", "知道了", "暂不")

        /** Words that mean "this takes you somewhere you did not ask to go". */
        private val CTA_WORDS = listOf(
            "立即", "马上", "开通", "领取", "下载", "安装", "购买", "去开通",
            "查看详情", "了解详情", "查看更多", "去看看",
        )
    }
}