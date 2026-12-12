package io.github.josuegalre.mando.features.notifications

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationOutboxTest {
    @Test fun removalWaitsForTheImageOnAnEarlierPost() = runTest {
        val outbox = NotificationOutbox(this)
        val image = CompletableDeferred<Unit>()
        val delivered = mutableListOf<String>()
        outbox.enqueue {
            image.await()
            delivered += "posted"
        }
        outbox.enqueue { delivered += "removed" }
        testScheduler.runCurrent()
        assertEquals(emptyList<String>(), delivered)
        image.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(listOf("posted", "removed"), delivered)
    }
}
