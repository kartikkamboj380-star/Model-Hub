package com.modelhub.app.data.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** Chat persistence (brief §13/§14: chats survive closing the app). */
class ConversationTest {

    @TempDir
    lateinit var tmp: Path

    private fun conversation(
        id: String,
        updated: Long,
        title: String = "Chat",
        messages: List<StoredMessage> = listOf(StoredMessage("user", "hi"), StoredMessage("assistant", "hello")),
    ) = Conversation(id, title, "/models/m.gguf", updated - 1000, updated, messages)

    @Test
    fun jsonRoundTripPreservesEverything() {
        val c = Conversation(
            id = "abc", title = "Explain rainbows", modelPath = "/m/q4_k_m.gguf",
            createdAtMillis = 5L, updatedAtMillis = 9L,
            messages = listOf(
                StoredMessage("user", "why is the sky blue?"),
                StoredMessage("assistant", "Because air scatters light…", interrupted = true),
            ),
        )
        val restored = Conversation.fromJson(Conversation.toJson(c))
        assertEquals(c, restored)
    }

    @Test
    fun titlesComeFromTheFirstMessage() {
        // Newlines become spaces; truncation happens at a word boundary within 40 chars.
        assertEquals("Explain rainbows like I am five please", ConversationTitles.fromFirstMessage("Explain rainbows like I am five\nplease be brief"))
        assertEquals("New chat", ConversationTitles.fromFirstMessage("   "))
        assertTrue(ConversationTitles.fromFirstMessage("a b c d e f g h i j k l").length <= 40)
        assertEquals("Single", ConversationTitles.fromFirstMessage("Single"))
    }

    @Test
    fun storeSavesListsDeletesAndExports() {
        val store = ConversationCore(tmp.toFile())
        val c1 = conversation("a", 100)
        val c2 = conversation("b", 200)
        store.save(c1)
        store.save(c2)
        assertEquals(listOf("b", "a"), store.list().map { it.id })
        assertEquals(4, store.totalMessageCount())
        val removed = store.delete("a")
        assertEquals("a", removed?.id)
        assertNull(store.find("a"))
        assertTrue(store.exportJson().contains("\"id\":\"b\""))
        store.deleteAll()
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun groupsAreTodayYesterdayEarlier() {
        val now = 1_000_000_000_000L // UTC-day aligned
        val store = ConversationCore(tmp.toFile())
        store.save(conversation("t", now))
        store.save(conversation("y", now - 86_400_000L + 60_000))
        store.save(conversation("e", now - 3 * 86_400_000L))
        val groups = ConversationGroups.group(store.list(), now)
        assertEquals(listOf("t"), groups[ConversationGroups.TODAY]!!.map { it.id })
        assertEquals(listOf("y"), groups[ConversationGroups.YESTERDAY]!!.map { it.id })
        assertEquals(listOf("e"), groups[ConversationGroups.EARLIER]!!.map { it.id })
    }

    @Test
    fun atomicWriteLeavesNoTempFiles() {
        val store = ConversationCore(tmp.toFile())
        store.save(conversation("x", 5))
        val files = tmp.toFile().listFiles()!!.map { it.name }
        assertTrue(files.contains("x.json"))
        assertTrue(files.none { it.endsWith(".tmp") })
    }
}
