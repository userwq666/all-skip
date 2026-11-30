package com.a11yskip.app.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A Li Tiaotiao rule *bundle*: the whole community file, in one piece.
 *
 * The format is what Li Tiaotiao itself exports and what every community repository
 * shares: a JSON array of single-entry objects, each keyed by the decimal
 * `String.hashCode()` of the package name, with the rules as an escaped JSON string.
 *
 * Hash codes cannot be reversed, so the bundle is indexed the other way round: for a
 * package we are actually looking at, compute its hash and ask whether the bundle has an
 * entry. Rules for apps that are not installed simply never match anything.
 */
object RuleBundle {

    /** Parse the outer array into `hashCode -> rules text`. Tolerant of shape, not of junk. */
    fun index(raw: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return result
        val items = runCatching { root.jsonArray }.getOrNull() ?: return result

        for (item in items) {
            val entry: JsonObject = runCatching { item.jsonObject }.getOrNull() ?: continue
            for ((key, value) in entry) {
                val text = runCatching { value.jsonPrimitive.content }.getOrNull() ?: continue
                if (text.isNotBlank()) result[key] = text
            }
        }
        return result
    }

    /** The key a bundle uses for this package: Java's String.hashCode, as a string. */
    fun keyFor(pkg: String): String {
        var hash = 0
        for (ch in pkg) {
            hash = 31 * hash + ch.code
        }
        return hash.toString()
    }
}
