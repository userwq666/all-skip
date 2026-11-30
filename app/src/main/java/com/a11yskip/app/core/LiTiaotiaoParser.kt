package com.a11yskip.app.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Importer for Li Tiaotiao rule files.
 *
 * Two things about those files drive this implementation:
 *
 * 1. They are not valid JSON. The official template asks users to put one object per
 *    line separated by commas, so the whole file parses as neither an object nor an
 *    array. We split on balanced braces first.
 * 2. `id` is the *detection* text, and `action` is what gets tapped. It reads backwards
 *    every time, and getting it backwards means tapping the ad instead of closing it.
 *
 * Only the action-bearing parts are imported. Presentation knobs (`delay`,
 * `click_way_popup`, `search_times_popup`, `unite_popup_rules`) are deliberately dropped:
 * the app has its own timing policy, and inheriting someone else's would make failures
 * untraceable.
 */
object LiTiaotiaoParser {

    data class Options(
        val pkg: String? = null,
        val source: RuleSource = RuleSource.USER,
        /** Li Tiaotiao stores absolute pixels; the community mostly writes for 1080x2340. */
        val screenWidth: Int = 1080,
        val screenHeight: Int = 2340,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val boundsPattern = Regex("""^\d+\s*,\s*\d+\s*,\s*\d+\s*,\s*\d+(\s*,\s*[01])?$""")
    private val identifierPattern = Regex("""^[A-Za-z0-9_.]+$""")

    fun parse(raw: String, options: Options = Options()): List<Rule> =
        splitJsonObjects(raw)
            .mapNotNull { chunk -> runCatching { json.parseToJsonElement(chunk).jsonObject }.getOrNull() }
            .flatMap { obj -> rulesFrom(obj, options) }
            .distinctBy { it.id }

    private fun rulesFrom(obj: JsonObject, options: Options): List<Rule> {
        val rules = mutableListOf<Rule>()
        val prefix = options.pkg.orEmpty()

        obj["keywords"].asStringList().forEachIndexed { index, keyword ->
            rules += Rule(
                id = "lt:kw:$prefix:$index:$keyword",
                source = options.source,
                kind = ScreenKind.SPLASH,
                pkg = options.pkg,
                target = classify(keyword, options),
            )
        }

        obj["keywords_append"].asStringList().forEachIndexed { index, keyword ->
            rules += Rule(
                id = "lt:kw+:${prefix}:$index:$keyword",
                source = options.source,
                kind = ScreenKind.SPLASH,
                pkg = options.pkg,
                target = classify(keyword, options),
            )
        }

        obj["popup_rules"]?.jsonArray?.forEachIndexed { index, element ->
            val entry = runCatching { element.jsonObject }.getOrNull() ?: return@forEachIndexed
            val times = entry["times"]?.jsonPrimitive?.content?.toIntOrNull() ?: 1
            // times = 0 marks an intermediate state in "unite" rules: it observes, it does
            // not tap. Importing it as a real action would produce phantom taps.
            if (times == 0) return@forEachIndexed

            val detection = entry["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                ?: return@forEachIndexed
            val action = entry["action"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                ?: return@forEachIndexed

            val isBack = action.trim().equals("GLOBAL_ACTION_BACK", ignoreCase = true)
            rules += Rule(
                id = "lt:popup:$prefix:$index:$detection->$action",
                source = options.source,
                kind = ScreenKind.POPUP,
                pkg = options.pkg,
                triggers = parseConditions(detection),
                target = if (isBack) Target.None else classify(action, options),
                action = if (isBack) Action.BACK else Action.CLICK,
            )
        }

        return rules
    }

    /**
     * Li Tiaotiao overloads one string field with three meanings; bounds and control ids
     * are told apart by shape, everything else is text.
     */
    internal fun classify(raw: String, options: Options): Target {
        val value = raw.trim()
        return when {
            boundsPattern.matches(value) -> Target.Bounds(parseBounds(value, options))
            identifierPattern.matches(value) && (value.contains('_') || value.contains('.')) ->
                Target.ViewId(value)
            else -> Target.Text(parseCondition(value))
        }
    }

    private fun parseBounds(raw: String, options: Options): Rect01 {
        val numbers = raw.split(',')
            .map { it.trim() }
            .mapNotNull { it.toFloatOrNull() }
        if (numbers.size < 4) return Rect01(0f, 0f, 0f, 0f)
        val width = options.screenWidth.toFloat().coerceAtLeast(1f)
        val height = options.screenHeight.toFloat().coerceAtLeast(1f)
        return Rect01(
            numbers[0] / width,
            numbers[1] / height,
            numbers[2] / width,
            numbers[3] / height,
        )
    }

    /** Splits `{...},{...},` into individual objects, honouring braces inside strings. */
    internal fun splitJsonObjects(raw: String): List<String> {
        val chunks = mutableListOf<String>()
        var depth = 0
        var start = -1
        var inString = false
        var escaped = false

        for (index in raw.indices) {
            val ch = raw[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 0) start = index
                    depth++
                }
                '}' -> {
                    depth--
                    if (depth == 0 && start >= 0) {
                        chunks += raw.substring(start, index + 1)
                        start = -1
                    }
                }
            }
        }
        return chunks
    }

    private fun kotlinx.serialization.json.JsonElement?.asStringList(): List<String> {
        val array = runCatching { this?.jsonArray }.getOrNull() ?: return emptyList()
        return array.mapNotNull { element -> runCatching { element.jsonPrimitive.content }.getOrNull() }
    }
}
