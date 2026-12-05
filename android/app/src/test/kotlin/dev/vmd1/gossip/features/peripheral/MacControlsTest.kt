package dev.vmd1.gossip.features.peripheral

import dev.vmd1.gossip.protocol.DeviceType
import dev.vmd1.gossip.service.GossipStatus
import dev.vmd1.gossip.transport.Connectivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MacControlsTest {
    private val mac = GossipStatus(deviceId = "m", deviceName = "MacBook", deviceType = DeviceType.MAC, reach = Connectivity.DIRECT)

    @Test fun targetsOnlyAConnectedMacWhileRunning() {
        assertEquals("m", MacControls.target(mac))
        assertNull(MacControls.target(mac.copy(reach = Connectivity.NONE)))
        assertNull(MacControls.target(mac.copy(deviceType = DeviceType.ANDROID_TABLET)))
        assertNull(MacControls.target(mac.copy(paused = true)))
        assertNull(MacControls.target(GossipStatus()))
    }
}
