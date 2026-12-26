package com.screenlingua.app.util

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.screenlingua.app.accessibility.AccessibilityBridge
import com.screenlingua.app.accessibility.ScreenLinguaAccessibilityService

data class PermissionStatus(
    val overlayGranted: Boolean = false,
    val accessibilityRunning: Boolean = false,
    val accessibilityEnabledInSettings: Boolean = false,
    val notificationsGranted: Boolean = false
) {
    /** True only when the AccessibilityService is genuinely bound and running live. */
    val accessibilityEnabled: Boolean
        get() = accessibilityRunning

    /** True when Android Settings still lists the service (e.g. after APK upgrade) but it is unbound. */
    val accessibilityNeedsRestart: Boolean
        get() = accessibilityEnabledInSettings && !accessibilityRunning

    val allCoreGranted: Boolean
        get() = overlayGranted && accessibilityRunning && notificationsGranted
}

/**
 * Checks runtime & special Android system permissions and constructs direct system Settings intents.
 */
object PermissionHelper {

    fun checkStatus(context: Context): PermissionStatus {
        val isRunning = AccessibilityBridge.isConnected.value
        val inSettings = isAccessibilityListedInSettings(context)
        return PermissionStatus(
            overlayGranted = hasOverlayPermission(context),
            accessibilityRunning = isRunning,
            accessibilityEnabledInSettings = inSettings || isRunning,
            notificationsGranted = areNotificationsGranted(context)
        )
    }

    fun hasOverlayPermission(context: Context): Boolean =
        Settings.canDrawOverlays(context)

    fun isAccessibilityListedInSettings(context: Context): Boolean {
        val expectedComponent = ComponentName(context, ScreenLinguaAccessibilityService::class.java)
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        return enabledServices
            .split(':')
            .mapNotNull { ComponentName.unflattenFromString(it.trim()) }
            .any { it == expectedComponent }
    }

    fun areNotificationsGranted(context: Context): Boolean {
        val systemEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        if (!systemEnabled) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun createOverlaySettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun createAccessibilitySettingsIntent(): Intent {
        return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Opens ScreenLingua's App Info screen so Android 13–15 sideloaded users can tap
     * "⋮ → Allow restricted settings" before enabling the Accessibility Service.
     */
    fun createAppInfoSettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun createNotificationSettingsIntent(context: Context): Intent {
        return Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
