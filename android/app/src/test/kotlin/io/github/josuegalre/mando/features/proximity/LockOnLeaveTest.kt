package io.github.josuegalre.mando.features.proximity

import io.github.josuegalre.mando.crypto.FakeSharedPreferences
import io.github.josuegalre.mando.crypto.TrustedDevice
import io.github.josuegalre.mando.crypto.TrustedDevicesStore
import io.github.josuegalre.mando.protocol.DeviceType
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.gossip_ffi.lockOnLeaveIsArmedFor

class LockOnLeaveTest {
    @Test
    fun `the device sheet and the shared Mac config follow edits without rebinding`() = runTest {
        val prefs = FakeSharedPreferences()
        val initial = TrustedDevicesStore(prefs)
        initial.addDevice(TrustedDevice("one", byteArrayOf(1), "First", DeviceType.MAC, 1L))
        initial.addDevice(TrustedDevice("two", byteArrayOf(2), "Second", DeviceType.MAC, 2L, lockOnLeaveEnabled = true))

        val phone = TrustedDevicesStore(prefs)
        val devices = phone.devices
        val configs = mutableListOf<String>()
        phone.lockOnLeaveConfigs().onEach { configs.add(it.toString()) }.launchIn(backgroundScope)
        suspend fun checkArmed(vararg ids: String) {
            yield()
            assertEquals(ids.toList(), devices.value.filter { it.lockOnLeaveEnabled }.map { it.deviceId })
            assertEquals(ids.toList(), listOf("one", "two").filter { lockOnLeaveIsArmedFor(configs.last(), it) })
        }

        checkArmed("two")
        phone.setLockOnLeaveEnabled("one", true)
        checkArmed("one", "two")
        phone.setLockOnLeaveEnabled("two", false)
        checkArmed("one")
        phone.setFallbackHost("one", "192.168.1.2")
        checkArmed("one")
        phone.revoke("one")
        checkArmed()
        assertEquals(4, configs.size)
    }
}
