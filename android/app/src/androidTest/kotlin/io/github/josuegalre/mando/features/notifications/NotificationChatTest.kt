package io.github.josuegalre.mando.features.notifications

import android.app.Notification
import android.app.Person
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NotificationChatTest {
    private val me = Person.Builder().setName("You").build()

    private fun chat(style: Notification.MessagingStyle): NotificationRichContent.Chat {
        val notification = Notification.Builder(InstrumentationRegistry.getInstrumentation().targetContext, "chat")
            .setShortcutId("dm")
            .setStyle(style)
            .build()
        return requireNotNull(NotificationRichContent.chat(notification, "chat", null))
    }

    @Test fun explicitSelfReplyKeepsTheContactAndDirection() {
        val ana = Person.Builder().setName("Ana").build()
        val chat = chat(Notification.MessagingStyle(me)
            .addMessage("Hello", 100, ana)
            .addMessage("On my way", 1200, me))
        assertEquals(listOf(false, true), chat.messages.map { it.outgoing })
        assertEquals("Ana", chat.title)
    }

    @Test fun matchingNamesDoNotOverrideDistinctIdentitiesOrGroupTitles() {
        val local = Person.Builder().setName("Alex").setKey("local").build()
        val other = Person.Builder().setName("Alex").setKey("other").build()
        val chat = chat(Notification.MessagingStyle(local)
            .setGroupConversation(true)
            .setConversationTitle("Group")
            .addMessage("OK", 100, other)
            .addMessage("OK", 200, local)
            .addMessage("Later", 300, null as Person?))
        assertEquals(listOf(false, true, true), chat.messages.map { it.outgoing })
        assertEquals("Group", chat.title)
    }

    @Test fun contactUriIdentifiesTheSenderEvenWhenTheAppChangesTheirLabel() {
        val local = Person.Builder().setName("Tú").setUri("chat:local").build()
        val alias = Person.Builder().setName("Alex").setUri("chat:local").build()
        val other = Person.Builder().setName("Tú").setUri("chat:other").build()
        val chat = chat(Notification.MessagingStyle(local)
            .addMessage("OK", 100, other)
            .addMessage("OK", 200, alias))
        assertEquals(listOf(false, true), chat.messages.map { it.outgoing })
    }
}
