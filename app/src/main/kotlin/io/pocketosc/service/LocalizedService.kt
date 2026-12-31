package io.pocketosc.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import androidx.annotation.StringRes
import io.pocketosc.i18n.LocalePreferences

/** Refresh the channel and ongoing notification without restarting the work it represents. */
abstract class LocalizedService(
    private val channelId: String,
    @StringRes private val channelName: Int,
    private val notificationId: Int,
) : Service() {
    protected lateinit var messages: Context
        private set
    private var language = ""
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshLanguage() }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT < 33)
            LocalePreferences.legacyPreferences(this).registerOnSharedPreferenceChangeListener(listener)
        refreshLanguage()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshLanguage()
    }

    protected abstract fun currentNotification(): Notification?

    private fun refreshLanguage() {
        val next = LocalePreferences.language(this)
        if (language == next) return
        val update = language.isNotEmpty()
        language = next
        messages = LocalePreferences.localized(this)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channelId, messages.getString(channelName),
            NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        if (update) refreshNotification()
    }

    protected fun refreshNotification() {
        if (Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            currentNotification()?.let { getSystemService(NotificationManager::class.java).notify(notificationId, it) }
        }
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT < 33)
            LocalePreferences.legacyPreferences(this).unregisterOnSharedPreferenceChangeListener(listener)
        super.onDestroy()
    }
}
