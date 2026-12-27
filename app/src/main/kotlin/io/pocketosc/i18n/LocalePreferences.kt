package io.pocketosc.i18n

import android.annotation.SuppressLint
import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.core.content.edit
import io.pocketosc.R
import java.util.Locale

/** The OS owns the preference on Android 13+. Earlier releases use a context override. */
internal object LocalePreferences {
    private const val KEY = "language"
    val choices = mapOf(
        "zh-Hans" to "简体中文",
        "en" to "English",
        "ja" to "日本語",
        "ko" to "한국어",
    )

    fun options(context: Context) = linkedMapOf("" to localized(context).getString(R.string.locale_system)) + choices

    internal fun legacyPreferences(context: Context) =
        context.getSharedPreferences("pocketosc.language", Context.MODE_PRIVATE)

    fun selected(context: Context): String {
        if (Build.VERSION.SDK_INT < 33) return legacyPreferences(context).getString(KEY, "")
            ?.takeIf(choices::containsKey).orEmpty()
        val locales = context.getSystemService(LocaleManager::class.java).applicationLocales
        if (locales.isEmpty) return ""
        return when (val language = locales[0].language) {
            "zh" -> "zh-Hans"
            else -> language.takeIf(choices::containsKey).orEmpty()
        }
    }

    /** Run once after a phone upgrades from Android 12, respecting any system choice. */
    @JvmStatic fun migrate(context: Context) {
        if (Build.VERSION.SDK_INT < 33) return
        val prefs = legacyPreferences(context)
        if (!prefs.contains(KEY)) return
        val previous = prefs.getString(KEY, "")
        val manager = context.getSystemService(LocaleManager::class.java)
        if (manager.applicationLocales.isEmpty && previous in choices)
            manager.applicationLocales = LocaleList.forLanguageTags(previous)
        prefs.edit { remove(KEY) }
    }

    fun select(activity: Activity, tag: String) {
        require(tag.isEmpty() || tag in choices)
        if (selected(activity) == tag) return
        if (Build.VERSION.SDK_INT >= 33) {
            activity.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
        } else {
            legacyPreferences(activity).edit {
                if (tag.isEmpty()) remove(KEY) else putString(KEY, tag)
            }
            activity.recreate()
        }
    }

    /** Leave orientation, display size, density, theme and font scale under system control. */
    @JvmStatic fun localized(context: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return context
        val tag = selected(context)
        return if (tag.isEmpty()) context else forLanguage(context, tag)
    }

    // app/build.gradle disables language splits so the controller can use any bundled locale offline.
    @SuppressLint("AppBundleLocaleChanges")
    @JvmStatic fun forLanguage(context: Context, tag: String): Context {
        val locale = Locale.forLanguageTag(tag)
        val current = context.resources.configuration.locales
        if (current.size() == 1 && current[0] == locale) return context
        return context.createConfigurationContext(Configuration().apply { setLocale(locale) })
    }

    fun language(context: Context): String {
        val locales = localized(context).resources.configuration.locales
        for (i in 0 until locales.size()) {
            val language = locales[i].language
            if (language == "zh" || language in choices) return language
        }
        return "zh"
    }
}
