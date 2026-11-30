package com.a11yskip.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleEngineTest {

    private fun node(
        text: String = "",
        desc: String = "",
        viewId: String = "",
        l: Float = 0f,
        t: Float = 0f,
        r: Float = 0.1f,
        b: Float = 0.1f,
        clickable: Boolean = true,
    ) = UiNode(
        text = text,
        desc = desc,
        viewId = viewId,
        bounds = Rect01(l, t, r, b),
        clickable = clickable,
    )

    private fun textRule(
        source: RuleSource = RuleSource.USER,
        triggers: List<TextCond> = emptyList(),
        target: Target = Target.Text(TextCond(MatchOp.CONTAINS, "跳过")),
        stale: Boolean = false,
        confidence: Float = 1f,
    ) = Rule(
        id = "r",
        source = source,
        kind = ScreenKind.ANY,
        pkg = "com.demo",
        triggers = triggers,
        target = target,
        stale = stale,
        confidence = confidence,
    )

    @Test
    fun `text target is found and its bounds returned`() {
        val nodes = listOf(
            node(text = "限时特惠", l = 0f, t = 0f, r = 1f, b = 0.2f),
            node(text = "跳过 3", l = 0.8f, t = 0.02f, r = 0.95f, b = 0.06f),
        )

        val hit = RuleEngine(listOf(textRule())).match("com.demo", nodes, ScreenKind.SPLASH)

        assertNotNull(hit)
        assertEquals(0.8f, hit!!.bounds.l, 0.001f)
        assertEquals("跳过 3", hit.node?.text)
    }

    @Test
    fun `rule without trigger requires only the target`() {
        val nodes = listOf(node(text = "关闭广告"))

        val hit = RuleEngine(listOf(textRule(target = Target.Text(TextCond(MatchOp.CONTAINS, "关闭")))))
            .match("com.demo", nodes, ScreenKind.SPLASH)

        assertNotNull(hit)
    }

    @Test
    fun `missing trigger text means no match`() {
        val nodes = listOf(node(text = "跳过"))
        val rule = textRule(triggers = listOf(TextCond(MatchOp.CONTAINS, "检测到更新")))

        assertNull(RuleEngine(listOf(rule)).match("com.demo", nodes, ScreenKind.POPUP))
    }

    @Test
    fun `trigger node is never used as the tap target`() {
        // The words "跳过" are the trigger; the tap must land on the sibling button.
        val trigger = node(text = "检测到更新?", l = 0.1f, t = 0.5f, r = 0.9f, b = 0.6f)
        val button = node(text = "跳过", l = 0.8f, t = 0.02f, r = 0.95f, b = 0.06f)
        val nodes = listOf(trigger, button)

        val rule = textRule(
            triggers = listOf(TextCond(MatchOp.CONTAINS, "检测到更新")),
            target = Target.Text(TextCond(MatchOp.EQUALS, "跳过")),
        )

        val hit = RuleEngine(listOf(rule)).match("com.demo", nodes, ScreenKind.POPUP)

        assertNotNull(hit)
        assertEquals(0.8f, hit!!.bounds.l, 0.001f)
    }

    @Test
    fun `biggest and smallest candidates lose to the actual control`() {
        val page = node(text = "广告", l = 0f, t = 0f, r = 1f, b = 1f)
        val close = node(text = "跳过", l = 0.85f, t = 0.03f, r = 0.93f, b = 0.05f)
        val bigCallToAction = node(text = "立即领取", l = 0.2f, t = 0.7f, r = 0.8f, b = 0.8f)

        val hit = RuleEngine(listOf(textRule())).match("com.demo", listOf(page, close, bigCallToAction), ScreenKind.SPLASH)

        assertNotNull(hit)
        assertEquals("跳过", hit!!.node?.text)
    }

    @Test
    fun `bounds target snaps to the overlapping node`() {
        val candidate = node(desc = "", l = 0.7f, t = 0.02f, r = 0.95f, b = 0.08f)
        val rule = textRule(target = Target.Bounds(Rect01(0.72f, 0.03f, 0.94f, 0.07f)))

        val hit = RuleEngine(listOf(rule)).match("com.demo", listOf(candidate), ScreenKind.ANY)

        assertNotNull(hit)
        assertEquals(candidate.bounds, hit!!.bounds)
    }

    @Test
    fun `bounds target with no overlap falls back to stored rectangle with lower score`() {
        val farAway = node(l = 0.1f, t = 0.8f, r = 0.2f, b = 0.9f)
        val rule = textRule(target = Target.Bounds(Rect01(0.7f, 0.02f, 0.95f, 0.08f)))

        val hit = RuleEngine(listOf(rule)).match("com.demo", listOf(farAway), ScreenKind.ANY)

        assertNotNull(hit)
        assertEquals(0.7f, hit!!.bounds.l, 0.001f)
        assertNull(hit.node)
    }

    @Test
    fun `user rule beats generated rule beats builtin rule`() {
        val nodes = listOf(
            node(text = "跳过", l = 0.8f, t = 0.02f, r = 0.9f, b = 0.05f),
            node(text = "跳过", l = 0.1f, t = 0.5f, r = 0.2f, b = 0.55f),
        )
        val builtin = textRule(source = RuleSource.BUILTIN, target = Target.Text(TextCond(MatchOp.EQUALS, "跳过")))
        val user = textRule(source = RuleSource.USER, target = Target.Text(TextCond(MatchOp.EQUALS, "跳过")))

        val hit = RuleEngine(listOf(builtin, user)).match("com.demo", nodes, ScreenKind.ANY)

        assertEquals(RuleSource.USER, hit!!.rule.source)
    }

    @Test
    fun `stale rules are skipped`() {
        val nodes = listOf(node(text = "跳过"))
        val rule = textRule(stale = true)

        assertNull(RuleEngine(listOf(rule)).match("com.demo", nodes, ScreenKind.ANY))
    }

    @Test
    fun `rule scoped to another package does not fire`() {
        val nodes = listOf(node(text = "跳过"))

        assertNull(RuleEngine(listOf(textRule())).match("com.other", nodes, ScreenKind.ANY))
    }

    @Test
    fun `full screen container is not treated as a close button`() {
        val fullScreen = node(text = "跳过", l = 0f, t = 0f, r = 1f, b = 1f)

        val hit = RuleEngine(listOf(textRule())).match("com.demo", listOf(fullScreen), ScreenKind.ANY)

        assertNull(hit)
    }

    @Test
    fun `view id target matches the trailing resource name`() {
        val candidate = node(viewId = "com.demo:id/tv_close_button", l = 0.8f, t = 0.02f, r = 0.9f, b = 0.05f)
        val rule = textRule(target = Target.ViewId("tv_close_button"))

        val hit = RuleEngine(listOf(rule)).match("com.demo", listOf(candidate), ScreenKind.ANY)

        assertNotNull(hit)
        assertEquals(candidate.bounds, hit!!.bounds)
    }

    @Test
    fun `back rule produces a match without any target node`() {
        val rule = textRule(
            triggers = listOf(TextCond(MatchOp.EQUALS, "天天神券")),
        ).copy(action = Action.BACK, target = Target.None)

        val hit = RuleEngine(listOf(rule)).match("com.demo", listOf(node(text = "天天神券")), ScreenKind.POPUP)

        assertNotNull(hit)
        assertEquals(Action.BACK, hit!!.rule.action)
        assertNull(hit.node)
    }

    @Test
    fun `placement is described in words rather than pixels`() {
        assertEquals("屏幕上方右侧", describePlacement(Rect01(0.8f, 0.02f, 0.95f, 0.06f)))
        assertEquals("屏幕下方中间", describePlacement(Rect01(0.4f, 0.8f, 0.6f, 0.9f)))
        assertTrue(describePlacement(Rect01(0f, 0f, 0f, 0f)).isNotEmpty())
    }
}
