package com.flickpane.sender

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Live reads of the permissions FlickPane needs. Nothing is cached; the UI polls these. */
object PermissionChecks {

    fun hasOverlayPermission(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val powerManager = context.getSystemService(PowerManager::class.java) ?: return false
        return powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Prerequisites that must be granted before the Start button can open Android's screen
     * capture consent dialog. The MediaProjection approval itself is requested on Start.
     */
    fun canStart(context: Context): Boolean =
        hasOverlayPermission(context) &&
            isIgnoringBatteryOptimizations(context)
}
