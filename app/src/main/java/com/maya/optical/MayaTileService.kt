package com.maya.optical

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class MayaTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_ACTIVE
            label = "Maya"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        MayaOverlayService.start(this)
        val i = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivityAndCollapse(i)
    }
}
