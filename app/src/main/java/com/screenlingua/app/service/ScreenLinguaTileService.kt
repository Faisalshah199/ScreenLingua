package com.screenlingua.app.service

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import com.screenlingua.app.MainActivity

/**
 * Android Quick Settings Tile allowing 1-tap Live Screen Translation toggle directly from
 * the notification shade without keeping any floating button on screen.
 */
class ScreenLinguaTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pending = android.app.PendingIntent.getActivity(
                    this,
                    4109,
                    intent,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pending)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
            return
        }

        val status = ServiceRuntimeState.status.value
        val intent = if (!status.isServiceRunning) {
            FloatingTranslatorService.createStartAndTranslateIntent(this)
        } else {
            Intent(this, FloatingTranslatorService::class.java).apply {
                action = FloatingTranslatorService.ACTION_TOGGLE_TRANSLATE
            }
        }
        ContextCompat.startForegroundService(this, intent)
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val status = ServiceRuntimeState.status.value
        val active = status.isLiveModeActive || status.isOverlayActive
        tile.state = when {
            active -> Tile.STATE_ACTIVE
            status.isServiceRunning -> Tile.STATE_INACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = if (active) "Live Translate" else "ScreenLingua"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                status.isLiveModeActive -> "Active • Tap to restore"
                status.isServiceRunning -> "Tap to translate"
                else -> "Start & translate"
            }
        }
        tile.updateTile()
    }
}
