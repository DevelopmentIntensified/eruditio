package app.eruditio.intercept

import android.content.Context
import app.eruditio.core.Websites

/** User-chosen websites to intercept, and whether the local DNS filter is on. */
object WebsiteTargets {
    private const val PREFS_FILE = "website_targets"
    private const val KEY_DOMAINS = "domains"
    private const val KEY_ENABLED = "filter_enabled"

    /** Interception-log key for a website, distinct from any package id. */
    const val LOG_PREFIX = "web:"

    fun domains(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_DOMAINS, emptySet()).orEmpty().toSortedSet()

    /** Adds the normalized domain; false when [input] is not a usable hostname. */
    fun add(context: Context, input: String): Boolean {
        val d = Websites.normalize(input) ?: return false
        prefs(context).edit().putStringSet(KEY_DOMAINS, domains(context) + d).apply()
        return true
    }

    fun remove(context: Context, domain: String) {
        prefs(context).edit().putStringSet(KEY_DOMAINS, domains(context) - domain).apply()
    }

    fun filterEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setFilterEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
}
