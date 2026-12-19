package com.shigarui.sorted.rules

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.shigarui.sorted.App

/** Quick Settings tile: "Sort now" runs every enabled rule in the background without opening the app. */
class RunRulesTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.state = Tile.STATE_INACTIVE
        tile.label = "Sort now"
        tile.subtitle = App.prefs.lastRuleRunSummary.take(40).ifBlank { "Run all rules" }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        SortScheduler.runNow(applicationContext)
        qsTile?.let {
            it.state = Tile.STATE_ACTIVE
            it.subtitle = "Running…"
            it.updateTile()
        }
        Toast.makeText(applicationContext, "Sorted: running rules", Toast.LENGTH_SHORT).show()
    }

    companion object {
        fun requestUpdate(ctx: Context) {
            runCatching { requestListeningState(ctx, ComponentName(ctx, RunRulesTileService::class.java)) }
        }
    }
}
