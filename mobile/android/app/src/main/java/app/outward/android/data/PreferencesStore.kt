package app.outward.android.data

import android.content.Context
import app.outward.core.DnsOptions

data class AppPreferences(val theme: String = "system", val language: String = "ru", val dns: String = "")

class PreferencesStore(context: Context) {
    private val prefs = context.getSharedPreferences("preferences-v1", Context.MODE_PRIVATE)
    fun load() = AppPreferences(
        prefs.getString("theme", "system").takeIf { it in setOf("system", "light", "dark") } ?: "system",
        prefs.getString("language", "ru").takeIf { it in setOf("ru", "en") } ?: "ru",
        prefs.getString("dns", "").orEmpty(),
    )
    fun save(value: AppPreferences) {
        check(value.theme in setOf("system", "light", "dark") && value.language in setOf("ru", "en"))
        DnsOptions.parse(value.dns)
        check(prefs.edit().putString("theme", value.theme).putString("language", value.language).putString("dns", value.dns).commit()) { "STORAGE_WRITE_FAILED" }
    }
}
