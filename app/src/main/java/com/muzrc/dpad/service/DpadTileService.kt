package com.muzrc.dpad.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.muzrc.dpad.R

class DpadTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        if (DpadAccessibilityService.isRunning) {
            DpadAccessibilityService.toggleOverlay()
            refreshTileState()
        } else {
            Toast.makeText(
                this,
                getString(R.string.accessibility_needed_toast),
                Toast.LENGTH_LONG
            ).show()
            openAccessibilitySettings()
        }
    }

    private fun refreshTileState() {
        val tile = qsTile ?: return
        val running = DpadAccessibilityService.isRunning
        val visible = DpadAccessibilityService.isOverlayCurrentlyVisible

        tile.state = when {
            !running -> Tile.STATE_INACTIVE
            visible -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                !running -> getString(R.string.tile_subtitle_permission)
                visible -> getString(R.string.tile_subtitle_active)
                else -> getString(R.string.tile_subtitle_inactive)
            }
        }
        tile.updateTile()
    }

    private fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                1001,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
