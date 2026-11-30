package com.a11yskip.app.service

import android.content.Context
import com.a11yskip.app.core.LiTiaotiaoParser
import com.a11yskip.app.core.Rule
import com.a11yskip.app.core.RuleEngine
import com.a11yskip.app.core.RuleBundle
import com.a11yskip.app.core.RuleSource
import java.io.File

/** Screen size used to normalize pixel rectangles found in rule files. */
private fun screenSize(context: Context): Pair<Int, Int> {
    val metrics = context.resources.displayMetrics
    return metrics.widthPixels to metrics.heightPixels
}

/**
 * Rules live next to the package they apply to, one file per app, exactly like the
 * community shares them: a blob of Li Tiaotiao objects per app.
 *
 * Two locations are merged: shipped rules in assets, and rules the user imported into
 * internal storage. The user copy wins on id collisions because [RuleSource.USER]
 * outranks [RuleSource.BUILTIN] in the engine.
 */
class RuleRepository(private val context: Context) {

    private var bundleLoaded = false
    private var cachedBundleText: String? = null
    private val bundleIndex = mutableMapOf<String, Map<String, String>>()
    private val bundleRules = mutableMapOf<String, List<Rule>>()

    fun rulesFor(pkg: String): List<Rule> {
        val shipped = readAsset(pkg)
        val imported = readImported(pkg)
        val bundled = readBundle(pkg)
        // A per-package file wins over the shared bundle: it was almost always written
        // later, usually by hand, for exactly this app.
        return (imported + bundled + shipped).distinctBy { it.id }
    }

    fun engineFor(pkg: String): RuleEngine = RuleEngine(rulesFor(pkg))

    /** Store an imported community bundle; [count] reports how many apps it covers. */
    fun saveBundle(raw: String): Int {
        val index = RuleBundle.index(raw)
        if (index.isEmpty()) return 0
        val dir = File(context.filesDir, "rules").apply { mkdirs() }
        File(dir, BUNDLE_FILE).writeText(raw)
        bundleLoaded = false
        cachedBundleText = null
        bundleIndex.clear()
        bundleRules.clear()
        return index.size
    }

    fun saveImported(pkg: String, raw: String): Int {
        val (width, height) = screenSize(context)
        val rules = LiTiaotiaoParser.parse(
            raw,
            LiTiaotiaoParser.Options(pkg = pkg, screenWidth = width, screenHeight = height),
        )
        if (rules.isEmpty()) return 0
        val dir = File(context.filesDir, "rules").apply { mkdirs() }
        File(dir, "$pkg.json").writeText(raw)
        return rules.size
    }

    private fun readAsset(pkg: String): List<Rule> = runCatching {
        context.assets.open("rules/$pkg.json").bufferedReader().use { it.readText() }
    }.map { raw ->
        val (width, height) = screenSize(context)
        LiTiaotiaoParser.parse(
            raw,
            LiTiaotiaoParser.Options(
                pkg = pkg,
                source = RuleSource.BUILTIN,
                screenWidth = width,
                screenHeight = height,
            ),
        )
    }.getOrDefault(emptyList())

    /**
     * Rules for this package from the shared community bundle, if one was imported.
     *
     * The bundle is one file covering hundreds of apps; entries are keyed by the package
     * name's hash code, so it is indexed from the package we happen to be looking at.
     * Parsed rules are cached per package: this runs on every accessibility event.
     */
    private fun readBundle(pkg: String): List<Rule> = runCatching {
        bundleRules.getOrPut(pkg) {
            val raw = bundleRaw() ?: return@getOrPut emptyList()
            val key = RuleBundle.keyFor(pkg)
            val text = bundleIndex.getOrPut(raw) { RuleBundle.index(raw) }[key]
                ?: return@getOrPut emptyList()
            val (width, height) = screenSize(context)
            LiTiaotiaoParser.parse(
                text,
                LiTiaotiaoParser.Options(
                    pkg = pkg,
                    source = RuleSource.USER,
                    screenWidth = width,
                    screenHeight = height,
                ),
            )
        }
    }.getOrDefault(emptyList())

    private fun bundleRaw(): String? {
        if (bundleLoaded) return cachedBundleText
        bundleLoaded = true
        cachedBundleText = runCatching {
            File(File(context.filesDir, "rules"), BUNDLE_FILE).readText()
        }.getOrNull()
        return cachedBundleText
    }

    private fun readImported(pkg: String): List<Rule> = runCatching {
        File(File(context.filesDir, "rules"), "$pkg.json").readText()
    }.map { raw ->
        val (width, height) = screenSize(context)
        LiTiaotiaoParser.parse(
            raw,
            LiTiaotiaoParser.Options(
                pkg = pkg,
                source = RuleSource.USER,
                screenWidth = width,
                screenHeight = height,
            ),
        )
    }.getOrDefault(emptyList())

    private companion object {
        /** One shared file holding every app's rules, as the community shares them. */
        const val BUNDLE_FILE = "_bundle.json"
    }
}
