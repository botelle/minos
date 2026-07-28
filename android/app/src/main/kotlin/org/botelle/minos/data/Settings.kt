package org.botelle.minos.data

import android.content.Context
import android.content.SharedPreferences

/**
 * UserDefaults equivalent — non-secret config. Keys mirror the iOS app so the
 * two Settings screens stay conceptually identical.
 */
class Settings(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("minos-settings", Context.MODE_PRIVATE)

    var proxyBaseURL: String by pref("proxyBaseURL")
    var proxyClientId: String by pref("proxyClientId")
    var forgejoBaseURL: String by pref("forgejoBaseURL")
    var forgejoRepos: String by pref("forgejoRepos")
    var forgejoLogin: String by pref("forgejoLogin")
    var githubRepos: String by pref("githubRepos")
    var githubLogin: String by pref("githubLogin")
    var mergeMethod: String by pref("mergeMethod", default = "merge")
    var upEndpoint: String by pref("upEndpoint")   // UnifiedPush endpoint URL

    /** "host" → "https://host", strip trailing slashes; null when unset. */
    fun normalizedURL(raw: String): String? {
        var s = raw.trim()
        if (s.isEmpty()) return null
        if ("://" !in s) s = "https://$s"
        return s.trimEnd('/')
    }

    fun repoList(raw: String): List<String> =
        raw.split(",").map { it.trim() }.filter { "/" in it }

    private fun pref(key: String, default: String = "") =
        object : kotlin.properties.ReadWriteProperty<Any?, String> {
            override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>): String =
                prefs.getString(key, default) ?: default
            override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: String) {
                prefs.edit().putString(key, value).apply()
            }
        }
}
