package io.github.josuegalre.mando.transport

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket

class ListenPortTest {
    @Test
    fun `Mando can listen alongside an existing Gossip install`() = runTest {
        ServerSocket(0).use { gossip ->
            TransportManager.bindServerSocket(gossip.localPort).use { mando ->
                assertNotEquals(gossip.localPort, mando.localPort)
                assertTrue(mando.isBound && !mando.isClosed)
            }
        }
    }

    @Test
    fun `a service restart recovers the original port when it becomes available`() = runTest {
        ServerSocket(0).use { previous ->
            val port = previous.localPort
            launch { previous.close() }
            TransportManager.bindServerSocket(port).use { assertEquals(port, it.localPort) }
        }
    }
}
