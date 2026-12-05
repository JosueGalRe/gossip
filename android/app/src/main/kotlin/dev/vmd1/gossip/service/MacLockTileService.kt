package dev.vmd1.gossip.service

import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.vmd1.gossip.R
import dev.vmd1.gossip.features.peripheral.MacControls
import dev.vmd1.gossip.protocol.DeviceType

/** Quick Settings tile that locks the connected Mac; unavailable while none is connected. Redrawn each time the shade opens. */
class MacLockTileService : TileService() {
    override fun onStartListening() {
        val tile = qsTile ?: return
        val status = GossipControl.getInstance(this).status.value
        tile.state = if (MacControls.target(status) != null) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
        tile.label = "Lock Mac"
        tile.subtitle = status.deviceName.takeIf { status.deviceType == DeviceType.MAC }
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_lock)
        tile.updateTile()
    }

    override fun onClick() {
        if (MacControls.target(GossipControl.getInstance(this).status.value) == null) return
        runCatching { MacControls.pressIntent(this, MacControls.LOCK, 40).send() }
    }
}
