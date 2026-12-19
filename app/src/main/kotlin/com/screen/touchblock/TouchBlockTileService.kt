package com.screen.touchblock

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast

class TouchBlockTileService : TileService() {

    override fun onClick() {
        super.onClick()
        val tile = qsTile ?: return

        if (!Settings.canDrawOverlays(this)) {
            runCatching {
                Toast.makeText(
                    this,
                    "Please open Touch Block and grant overlay permission first",
                    Toast.LENGTH_LONG
                ).show()
            }
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            openAppFromTile(intent)
            return
        }

        try {
            if (TouchBlockService.isRunning) {
                TouchBlockService.stop(this)
                updateTileUi(tile, active = false, locked = false)
            } else {
                TouchBlockService.start(this)
                updateTileUi(tile, active = true, locked = false)
            }
        } catch (e: Exception) {
            updateTileUi(tile, active = false, locked = false)
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        updateTileUi(
            tile = tile,
            active = TouchBlockService.isRunning,
            locked = TouchBlockService.isLocked
        )
    }

    private fun updateTileUi(tile: Tile, active: Boolean, locked: Boolean) {
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                !active -> "Off"
                locked -> "Locked"
                else -> "Unlocked"
            }
        }
        tile.updateTile()
    }

    private fun openAppFromTile(intent: Intent) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pendingIntent = PendingIntent.getActivity(
                    this,
                    0,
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
}
