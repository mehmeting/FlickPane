package com.flickpane.sender

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate

/** Applies the saved light/dark preference before any activity is created. */
class FlickPaneApp : Application() {

    override fun onCreate() {
        super.onCreate()
        val saved = getSharedPreferences(FlickPaneConfig.PREFS_NAME, MODE_PRIVATE)
            .getString(FlickPaneConfig.KEY_THEME_MODE, null)
        AppCompatDelegate.setDefaultNightMode(
            when (saved) {
                FlickPaneConfig.THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
                FlickPaneConfig.THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }
}
