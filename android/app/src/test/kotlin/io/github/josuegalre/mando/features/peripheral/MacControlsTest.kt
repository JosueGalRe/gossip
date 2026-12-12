package io.github.josuegalre.mando.features.peripheral

import io.github.josuegalre.mando.protocol.DeviceType
import io.github.josuegalre.mando.service.MandoStatus
import io.github.josuegalre.mando.transport.Connectivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MacControlsTest {
    private val mac = MandoStatus(deviceId = "m", deviceName = "MacBook", deviceType = DeviceType.MAC, reach = Connectivity.DIRECT)

    @Test fun targetsOnlyAConnectedMacWhileRunning() {
        assertEquals("m", MacControls.target(mac))
        assertNull(MacControls.target(mac.copy(reach = Connectivity.NONE)))
        assertNull(MacControls.target(mac.copy(deviceType = DeviceType.ANDROID_TABLET)))
        assertNull(MacControls.target(mac.copy(paused = true)))
        assertNull(MacControls.target(MandoStatus()))
    }
}
