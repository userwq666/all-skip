package com.a11yskip.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiTiaotiaoParserTest {

    private val options = LiTiaotiaoParser.Options(pkg = "com.demo", screenWidth = 1080, screenHeight = 2400)

    @Test
    fun `splits concatenated objects that are not valid json`() {
        val raw = """
            {"keywords":["跳过"]},
            {"popup_rules":[{"id":"检测到更新","action":"以后再"}]},
        """.trimIndent()

        val chunks = LiTiaotiaoParser.splitJsonObjects(raw)

        assertEquals(2, chunks.size)
        assertTrue(chunks[0].startsWith("{\"keywords\""))
        assertTrue(chunks[1].contains("popup_rules"))
    }

    @Test
    fun `braces inside strings do not break the splitter`() {
        val raw = """{"popup_rules":[{"id":"数据{}加载","action":"关闭"}]}"""

        assertEquals(1, LiTiaotiaoParser.splitJsonObjects(raw).size)
    }

    @Test
    fun `popup rule keeps the detection as trigger and the action as target`() {
        val rules = LiTiaotiaoParser.parse(
            """{"popup_rules":[{"id":"检测到更新","action":"以后再"}]}""",
            options,
        )

        assertEquals(1, rules.size)
        val rule = rules.first()
        assertEquals(ScreenKind.POPUP, rule.kind)
        assertEquals(1, rule.triggers.size)
        assertEquals(MatchOp.CONTAINS, rule.triggers.first().op)
        assertEquals("检测到更新", rule.triggers.first().value)
        assertEquals(Target.Text(TextCond(MatchOp.CONTAINS, "以后再")), rule.target)
        assertEquals("com.demo", rule.pkg)
    }

    @Test
    fun `prefixes become match operators`() {
        val rules = LiTiaotiaoParser.parse(
            """{"popup_rules":[{"id":"+检测到&-用户体验","action":"=以后再说"}]}""",
            options,
        )

        val rule = rules.first()
        assertEquals(listOf(MatchOp.STARTS_WITH, MatchOp.ENDS_WITH), rule.triggers.map { it.op })
        assertEquals(MatchOp.EQUALS, (rule.target as Target.Text).cond.op)
    }

    @Test
    fun `global action back becomes a back rule with no target`() {
        val rules = LiTiaotiaoParser.parse(
            """{"popup_rules":[{"id":"=天天神券","action":"GLOBAL_ACTION_BACK"}]}""",
            options,
        )

        val rule = rules.first()
        assertEquals(Action.BACK, rule.action)
        assertEquals(Target.None, rule.target)
    }

    @Test
    fun `times zero is an observation rule and must not be imported as an action`() {
        val rules = LiTiaotiaoParser.parse(
            """{"popup_rules":[{"id":"还剩&秒","action":"还剩&秒","times":0},{"id":"弹窗","action":"关闭"}]}""",
            options,
        )

        assertEquals(1, rules.size)
        assertEquals("关闭", (rules.first().target as Target.Text).cond.value)
    }

    @Test
    fun `keyword that looks like bounds becomes a normalized rectangle`() {
        val rules = LiTiaotiaoParser.parse("""{"keywords":["540,120,810,240"]}""", options)

        val target = rules.first().target as Target.Bounds
        assertEquals(0.5f, target.area.l, 0.001f)
        assertEquals(0.05f, target.area.t, 0.001f)
        assertEquals(0.75f, target.area.r, 0.001f)
        assertEquals(0.1f, target.area.b, 0.001f)
    }

    @Test
    fun `keyword that looks like a view id becomes a view id target`() {
        val rules = LiTiaotiaoParser.parse("""{"keywords":["tv_close_button"]}""", options)

        assertEquals(Target.ViewId("tv_close_button"), rules.first().target)
    }

    @Test
    fun `plain keyword stays text`() {
        val rules = LiTiaotiaoParser.parse("""{"keywords":["跳过广告"]}""", options)

        val target = rules.first().target as Target.Text
        assertEquals("跳过广告", target.cond.value)
        assertEquals(MatchOp.CONTAINS, target.cond.op)
    }

    @Test
    fun `keywords and popup rules in one object both survive`() {
        val rules = LiTiaotiaoParser.parse(
            """{"keywords":["跳过"],"popup_rules":[{"id":"更新","action":"取消"}]}""",
            options,
        )

        assertEquals(2, rules.size)
        assertEquals(ScreenKind.SPLASH, rules[0].kind)
        assertEquals(ScreenKind.POPUP, rules[1].kind)
    }

    @Test
    fun `unknown keys are ignored instead of failing the whole file`() {
        val rules = LiTiaotiaoParser.parse(
            """{"delay":200,"click_way_popup":1,"keywords":["关闭广告"],"search_times_popup":5}""",
            options,
        )

        assertEquals(1, rules.size)
        assertNotNull(rules.first().target)
    }

    @Test
    fun `empty input yields no rules`() {
        assertTrue(LiTiaotiaoParser.parse("", options).isEmpty())
        assertTrue(LiTiaotiaoParser.parse("not json at all", options).isEmpty())
    }
}
