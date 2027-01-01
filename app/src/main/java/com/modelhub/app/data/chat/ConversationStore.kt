package com.modelhub.app.data.chat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One persisted chat message ("user"/"assistant", + interrupted flag). */
data class StoredMessage(
    val role: String,
    val content: String,
    val interrupted: Boolean = false,
)

/**
 * A conversation that survives closing the app (brief §13/§14). JSON on disk
 * (atomic tmp+rename, same pattern as the download registry). [modelPath]
 * records which installed model produced it so History can reload it.
 */
data class Conversation(
    val id: String,
    val title: String,
    val modelPath: String?,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val messages: List<StoredMessage>,
) {
    companion object {
        fun toJson(c: Conversation): JSONObject = JSONObject().apply {
            put("id", c.id)
            put("title", c.title)
            put("modelPath", c.modelPath ?: JSONObject.NULL)
            put("createdAtMillis", c.createdAtMillis)
            put("updatedAtMillis", c.updatedAtMillis)
            val arr = JSONArray()
            c.messages.forEach { m ->
                arr.put(
                    JSONObject()
                        .put("role", m.role)
                        .put("content", m.content)
                        .put("interrupted", m.interrupted),
                )
            }
            put("messages", arr)
        }

        fun fromJson(o: JSONObject): Conversation = Conversation(
            id = o.getString("id"),
            title = o.optString("title", "Chat"),
            modelPath = if (o.isNull("modelPath")) null else o.optString("modelPath").ifBlank { null },
            createdAtMillis = o.optLong("createdAtMillis"),
            updatedAtMillis = o.optLong("updatedAtMillis"),
            messages = (0 until o.optJSONArray("messages")?.length().let { n -> if (n == null) 0 else n }).mapNotNull { i ->
                val m = o.optJSONArray("messages")!!.optJSONObject(i) ?: return@mapNotNull null
                StoredMessage(
                    role = m.optString("role", "user"),
                    content = m.optString("content"),
                    interrupted = m.optBoolean("interrupted", false),
                )
            },
        )
    }
}

/** Pure title derivation (brief §7.5: title comes from the first message). */
object ConversationTitles {
    private val cutoff = Regex("\\s+")

    fun fromFirstMessage(firstUserMessage: String): String {
        val clean = firstUserMessage.replace('\n', ' ').trim()
        if (clean.isEmpty()) return "New chat"
        val words = clean.split(cutoff)
        val title = StringBuilder()
        for (w in words) {
            if (title.length + w.length + 1 > 40) break
            if (title.isNotEmpty()) title.append(' ')
            title.append(w)
        }
        return if (title.isEmpty()) clean.take(40) else title.toString()
    }
}

/**
 * Groups conversations for the History screen (brief §7.5): Today,
 * Yesterday, Earlier — with an injectable [nowMillis] so it is testable.
 */
object ConversationGroups {
    const val TODAY = "Today"
    const val YESTERDAY = "Yesterday"
    const val EARLIER = "Earlier"

    fun dayStartMillis(nowMillis: Long): Long {
        // UTC day boundaries keep this testable; the app shows the same three
        // relative buckets either way.
        return nowMillis - (nowMillis % 86_400_000L)
    }

    fun group(conversations: List<Conversation>, nowMillis: Long): Map<String, List<Conversation>> {
        val todayStart = dayStartMillis(nowMillis)
        val yesterdayStart = todayStart - 86_400_000L
        val out = LinkedHashMap<String, List<Conversation>>()
        val today = ArrayList<Conversation>()
        val yesterday = ArrayList<Conversation>()
        val earlier = ArrayList<Conversation>()
        for (c in conversations.sortedByDescending { it.updatedAtMillis }) {
            when {
                c.updatedAtMillis >= todayStart -> today.add(c)
                c.updatedAtMillis >= yesterdayStart -> yesterday.add(c)
                else -> earlier.add(c)
            }
        }
        if (today.isNotEmpty()) out[TODAY] = today
        if (yesterday.isNotEmpty()) out[YESTERDAY] = yesterday
        if (earlier.isNotEmpty()) out[EARLIER] = earlier
        return out
    }
}

/**
 * Pure disk-backed conversation core: one JSON file per chat. All writes are
 * atomic (tmp + rename). [ConversationStore] is the thin Android wrapper so
 * this logic is unit-testable with a plain temp directory.
 */
open class ConversationCore(private val dir: File) {

    fun list(): List<Conversation> =
        dir.listFiles { f -> f.name.endsWith(".json") }?.mapNotNull { f ->
            runCatching { Conversation.fromJson(JSONObject(f.readText())) }.getOrNull()
        }?.sortedByDescending { it.updatedAtMillis } ?: emptyList()

    fun find(id: String): Conversation? = list().firstOrNull { it.id == id }

    /** The most recently updated conversation produced by this model path. */
    fun latestForModel(modelPath: String): Conversation? =
        list().filter { it.modelPath == modelPath }.maxByOrNull { it.updatedAtMillis }

    fun save(conversation: Conversation) {
        val file = File(dir, "${conversation.id}.json")
        val tmp = File(dir, "${conversation.id}.json.tmp")
        tmp.writeText(Conversation.toJson(conversation).toString())
        if (!tmp.renameTo(file)) {
            file.writeText(Conversation.toJson(conversation).toString())
            tmp.delete()
        }
    }

    /** Deletes and returns the conversation so the UI can offer Undo. */
    fun delete(id: String): Conversation? {
        val existing = find(id) ?: return null
        File(dir, "$id.json").delete()
        File(dir, "$id.json.tmp").delete()
        return existing
    }

    fun deleteAll() {
        dir.listFiles { f -> f.name.endsWith(".json") }?.forEach { it.delete() }
    }

    /** Export for "Privacy and data → export chats" (brief §7.16). */
    fun exportJson(): String {
        val arr = JSONArray()
        list().forEach { arr.put(Conversation.toJson(it)) }
        return arr.toString()
    }

    fun totalMessageCount(): Int = list().sumOf { it.messages.size }
}

/**
 * Android store: conversations live in filesDir/conversations and therefore
 * stay inside app-private storage ("chats stay on this phone").
 */
class ConversationStore(context: Context) :
    ConversationCore(androidDir(context))


private fun androidDir(context: android.content.Context): java.io.File {
    val dir = java.io.File(context.getApplicationContext().getFilesDir(), "conversations")
    dir.mkdirs()
    return dir
}
