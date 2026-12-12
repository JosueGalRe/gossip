package io.github.josuegalre.mando.service

import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.josuegalre.mando.R
import io.github.josuegalre.mando.features.peripheral.MacControls
import io.github.josuegalre.mando.protocol.DeviceType

/** Quick Settings tile that locks the connected Mac; unavailable while none is connected. Redrawn each time the shade opens. */
class MacLockTileService : TileService() {
    override fun onStartListening() {
        val tile = qsTile ?: return
        val status = MandoControl.getInstance(this).status.value
        tile.state = if (MacControls.target(status) != null) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
        tile.label = "Lock Mac"
        tile.subtitle = status.deviceName.takeIf { status.deviceType == DeviceType.MAC }
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_lock)
        tile.updateTile()
    }

    override fun onClick() {
        if (MacControls.target(MandoControl.getInstance(this).status.value) == null) return
        runCatching { MacControls.pressIntent(this, MacControls.LOCK, 40).send() }
    }
}
