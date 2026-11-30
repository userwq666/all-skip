package com.a11yskip.app.service

import android.content.Context

/**
 * Three settings, all of them boring on purpose.
 *
 * The product decision that matters: the app does nothing unless the user named the
 * package in advance, or explicitly turned on the debug switch. An accessibility tool
 * that acts on every app is an accessibility tool nobody keeps.
 */
class Settings(context: Context) {

    private val prefs = context.getSharedPreferences("a11y_skip", Context.MODE_PRIVATE)

    var debugAllApps: Boolean
        get() = prefs.getBoolean(KEY_DEBUG_ALL, DEFAULT_DEBUG_ALL)
        set(value) = prefs.edit().putBoolean(KEY_DEBUG_ALL, value).apply()

    var aiFallbackEnabled: Boolean
        get() = prefs.getBoolean(KEY_AI, DEFAULT_AI)
        set(value) = prefs.edit().putBoolean(KEY_AI, value).apply()

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER, DEFAULT_SERVER) ?: DEFAULT_SERVER
        set(value) = prefs.edit().putString(KEY_SERVER, value).apply()

    var enabledPackages: Set<String>
        get() = prefs.getStringSet(KEY_PACKAGES, DEFAULT_PACKAGES) ?: DEFAULT_PACKAGES
        set(value) = prefs.edit().putStringSet(KEY_PACKAGES, value.toSet()).apply()

    fun isEnabledFor(pkg: String): Boolean = debugAllApps || pkg in enabledPackages

    fun allow(pkg: String) {
        enabledPackages = enabledPackages + pkg
    }

    fun block(pkg: String) {
        enabledPackages = enabledPackages - pkg
    }

    companion object {
        private const val KEY_DEBUG_ALL = "debug_all_apps"
        private const val KEY_AI = "ai_fallback"
        private const val KEY_SERVER = "server_url"
        private const val KEY_PACKAGES = "enabled_packages"

        // Off by default: an accessibility tool that acts on every app is one nobody keeps.
        private const val DEFAULT_DEBUG_ALL = false
        private const val DEFAULT_AI = true
        const val DEFAULT_SERVER = "http://10.0.2.2:8000"

        /** The test harness shipped with the project; nothing else is enabled by default. */
        val DEFAULT_PACKAGES: Set<String> = setOf("com.a11yskip.demo")
    }
}
