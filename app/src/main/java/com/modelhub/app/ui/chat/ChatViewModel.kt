package com.modelhub.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.modelhub.app.core.compat.DeviceProfile
import com.modelhub.app.core.gguf.GgufParseException
import com.modelhub.app.core.gguf.GgufParser
import com.modelhub.app.core.gguf.MappedFileDataSource
import com.modelhub.app.core.inference.InferenceEngine
import com.modelhub.app.core.inference.ModelConfig
import com.modelhub.app.core.inference.Samplers
import com.modelhub.app.core.inference.TextGenerator
import com.modelhub.app.core.inference.UnsupportedModelException
import com.modelhub.app.core.tokenizer.ChatTemplate
import com.modelhub.app.core.tokenizer.ChatTemplateException
import com.modelhub.app.core.tokenizer.ChatTemplates
import com.modelhub.app.core.tokenizer.Tokenizer
import com.modelhub.app.core.tokenizer.UnsupportedTokenizerException
import com.modelhub.app.data.chat.Conversation
import com.modelhub.app.data.speed.SpeedTestCollector
import com.modelhub.app.data.speed.SpeedTestResult
import com.modelhub.app.data.chat.Conversation
import com.modelhub.app.data.speed.SpeedTestCollector
import com.modelhub.app.data.speed.SpeedTestResultTitles
import com.modelhub.app.data.chat.StoredMessage
import com.modelhub.app.data.storage.AppSettingsData
import com.modelhub.app.data.storage.ContextChoice
import com.modelhub.app.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

enum class ChatRole { USER, ASSISTANT }

/** Where inference runs: the bundled on-device GGUF engine or the user's own server. */
enum class ChatSource { LOCAL, CLOUD }

data class ChatUiMessage(
    val role: ChatRole,
    val content: String,
    val isStreaming: Boolean = false,
    val interrupted: Boolean = false,
)

/** Speed test (brief §7.15): measured numbers only, never a prediction. */
sealed interface SpeedTestState {
    data object Idle : SpeedTestState
    data object Running : SpeedTestState
    data class Done(val result: SpeedTestResult) : SpeedTestState
    data class Failed(val message: String) : SpeedTestState
}

sealed interface ChatLoadState {
    data object Idle : ChatLoadState
    data object Loading : ChatLoadState
    data class Ready(
        val modelDisplayName: String,
        val contextUsed: Int,
        val contextMax: Int,
        val source: ChatSource = ChatSource.LOCAL,
    ) : ChatLoadState

    data class Error(val message: String, val showTryAnyway: Boolean = false) : ChatLoadState
}

class ChatViewModel(private val container: AppContainer) : ViewModel() {

    var loadState by mutableStateOf<ChatLoadState>(ChatLoadState.Idle)
        private set

    var messages by mutableStateOf<List<ChatUiMessage>>(emptyList())
        private set

    var isGenerating by mutableStateOf(false)
        private set

    var speedTestState by mutableStateOf<SpeedTestState>(SpeedTestState.Idle)
        private set

    var loadedFile: File? = null
        private set

    private var engine: InferenceEngine? = null
    private var tokenizer: Tokenizer? = null
    private var config: ModelConfig? = null
    private var chatTemplate: String? = null

    private val cancelRequested = AtomicBoolean(false)
    private var generationJob: Job? = null

    // Chat persistence (brief §7.1/§13): conversations survive closing the
    // app and History reloads the model that produced them.
    private var conversationId: String? = null
    private var pendingRestore: List<ChatUiMessage>? = null
    private var loadStartedAtMillis: Long = 0
    private var lastLoadMillis: Long? = null

    /**
     * Cloud chat: the model runs on the user's own OpenAI-compatible server.
     * No weights are loaded on the phone; only chat text is exchanged
     * (the UI states that data leaves the device).
     */
    fun startCloud(modelId: String) {
        stopGeneration()
        closeEngine()
        loadedFile = null
        pendingRestore = null
        loadState = ChatLoadState.Ready(
            modelDisplayName = modelId.ifBlank { "Server model" },
            contextUsed = 0,
            contextMax = 0,
            source = ChatSource.CLOUD,
        )
        restoreForCurrentKey()
    }

    private var lastRequestedPath: File? = null

    fun loadModel(path: File) {
        lastRequestedPath = path
        if (loadedFile?.absolutePath == path.absolutePath && loadState is ChatLoadState.Ready) return
        // Crash-loop guard: if the previous attempt for THIS file died with the
        // process, do not auto-load it again (brief §13). One explicit retry is
        // allowed ("Try anyway") and re-arms the guard.
        if (container.loadGuard.isSuspect(path.absolutePath)) {
            loadState = ChatLoadState.Error(
                "The app closed while loading this model. It may be too large for this phone — try a smaller quantization.",
                showTryAnyway = true,
            )
            return
        }
        startLoad(path)
    }

    fun retryLoad() {
        val path = lastRequestedPath ?: return
        container.loadGuard.clear()
        startLoad(path)
    }

    private fun startLoad(path: File) {
        stopGeneration()
        closeEngine()
        loadStartedAtMillis = System.currentTimeMillis()
        loadState = ChatLoadState.Loading
        messages = emptyList()
        container.loadGuard.markLoading(path.absolutePath)
        viewModelScope.launch {
            try {
                val prepared = withContext(Dispatchers.IO) {
                    val gguf = GgufParser.parseFile(path)
                    val cfg = ModelConfig.fromGguf(gguf)
                    val tok = Tokenizer.fromMetadata(gguf.metadata)
                    val settings = container.settings.settings.first()
                    val ctx = resolveContext(cfg, settings.contextChoice, container.deviceProfile())
                    val eng = InferenceEngine(MappedFileDataSource(path), gguf, cfg, ctx)
                    Prepared(
                        engine = eng,
                        tokenizer = tok,
                        config = cfg,
                        template = gguf.metadata["tokenizer.chat_template"]?.let { runCatching { it.asString() }.getOrNull() },
                        displayName = gguf.modelName ?: path.nameWithoutExtension,
                        contextMax = ctx,
                    )
                }
                engine = prepared.engine
                tokenizer = prepared.tokenizer
                config = prepared.config
                chatTemplate = prepared.template
                loadedFile = path
                container.loadGuard.markSuccess(path.absolutePath)
                lastLoadMillis = System.currentTimeMillis() - loadStartedAtMillis
                loadState = ChatLoadState.Ready(prepared.displayName, 0, prepared.contextMax)
                restoreForCurrentKey()
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnsupportedModelException) {
                loadState = ChatLoadState.Error(e.message ?: "This model architecture is not supported.")
            } catch (e: UnsupportedTokenizerException) {
                loadState = ChatLoadState.Error(e.message ?: "This model's tokenizer is not supported.")
            } catch (e: GgufParseException) {
                loadState = ChatLoadState.Error("Not a readable GGUF file: ${e.message}")
            } catch (e: OutOfMemoryError) {
                loadState = ChatLoadState.Error(
                    "Not enough memory to load this model. Try a smaller quantization or close other apps."
                )
            } catch (e: Exception) {
                loadState = ChatLoadState.Error("Could not load model: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun send(text: String) {
        val ready = loadState as? ChatLoadState.Ready
        if (ready?.source == ChatSource.CLOUD) {
            sendCloud(text)
            return
        }
        val eng = engine ?: return
        val tok = tokenizer ?: return
        val trimmed = text.trim()
        if (trimmed.isEmpty() || isGenerating) return

        messages = messages + ChatUiMessage(ChatRole.USER, trimmed)
        generationJob = viewModelScope.launch {
            isGenerating = true
            cancelRequested.set(false)
            val placeholderIndex = messages.size
            messages = messages + ChatUiMessage(ChatRole.ASSISTANT, "", isStreaming = true)
            try {
                val settings = container.settings.settings.first()
                val history = buildList {
                    if (settings.systemPrompt.isNotBlank()) {
                        add(mapOf("role" to "system", "content" to settings.systemPrompt.trim()))
                    }
                    messages.filter { !it.isStreaming }.forEach { msg ->
                        add(
                            mapOf(
                                "role" to if (msg.role == ChatRole.USER) "user" else "assistant",
                                "content" to msg.content,
                            )
                        )
                    }
                }
                val prompt = buildPrompt(history)
                val bosString = tok.tokens.getOrNull(tok.bosId)
                val promptAlreadyHasBos = bosString != null && prompt.startsWith(bosString)
                var promptIds = tok.encode(prompt, addSpecial = !promptAlreadyHasBos)
                promptIds = truncateForContext(promptIds, eng.maxContext)
                updateContextUsed(promptIds.size)

                val sampler = Samplers.create(
                    temperature = settings.temperature,
                    topK = settings.topK,
                    topP = settings.topP,
                    seed = null,
                )
                val generator = TextGenerator(eng, tok)
                val generatedIds = ArrayList<Int>()
                // Incremental UTF-8 decoding: transient broken characters
                // (U+FFFD) can no longer appear while a multi-byte character
                // is still streaming in (brief §13).
                val streamDecoder = tok.streamDecoder()
                val streamedText = StringBuilder()
                withContext(Dispatchers.Default) {
                    generator.generate(
                        promptIds = promptIds,
                        maxNewTokens = settings.maxNewTokens,
                        sampler = sampler,
                        isCancelled = { cancelRequested.get() },
                        onToken = { tokenId, _ ->
                            if (tokenId !in tok.stopTokenIds) {
                                generatedIds.add(tokenId)
                                streamedText.append(streamDecoder.feed(tok.decodeBytes(intArrayOf(tokenId))))
                                updateAssistantMessage(placeholderIndex, streamedText.toString(), isStreaming = true)
                            }
                        },
                    )
                }
                val finalText = tok.decode(generatedIds.toIntArray())
                val wasStopped = cancelRequested.get()
                updateAssistantMessage(
                    placeholderIndex,
                    finalText.ifBlank { "(The model produced no text — it may have stopped immediately. Try a different prompt or generation settings.)" },
                    isStreaming = false,
                    interrupted = wasStopped && finalText.isNotBlank(),
                )
            } catch (e: CancellationException) {
                finalizeAssistant(placeholderIndex)
                throw e
            } catch (e: Exception) {
                updateAssistantMessage(
                    placeholderIndex,
                    "Error during generation: ${e.message ?: e.javaClass.simpleName}",
                    isStreaming = false,
                )
            } finally {
                isGenerating = false
                persistConversation()
            }
        }
    }

    private fun sendCloud(text: String) {
        val ready = loadState as? ChatLoadState.Ready ?: return
        val trimmed = text.trim()
        if (trimmed.isEmpty() || isGenerating) return
        messages = messages + ChatUiMessage(ChatRole.USER, trimmed)
        generationJob = viewModelScope.launch {
            isGenerating = true
            cancelRequested.set(false)
            val placeholderIndex = messages.size
            messages = messages + ChatUiMessage(ChatRole.ASSISTANT, "", isStreaming = true)
            val streamed = StringBuilder()
            try {
                val settings = container.settings.settings.first()
                val history = buildList {
                    if (settings.systemPrompt.isNotBlank()) {
                        add("system" to settings.systemPrompt.trim())
                    }
                    messages.filter { !it.isStreaming }.forEach { msg ->
                        add(if (msg.role == ChatRole.USER) "user" to msg.content else "assistant" to msg.content)
                    }
                }
                val reply = container.cloudClient.streamChat(
                    model = ready.modelDisplayName,
                    messages = history,
                    temperature = settings.temperature.takeIf { it > 0f },
                    maxTokens = settings.maxNewTokens,
                    isCancelled = { cancelRequested.get() },
                    onDelta = { delta ->
                        streamed.append(delta)
                        updateAssistantMessage(placeholderIndex, streamed.toString(), isStreaming = true)
                    },
                )
                updateAssistantMessage(
                    placeholderIndex,
                    reply.ifBlank { "(The server returned no text.)" },
                    isStreaming = false,
                )
            } catch (e: CancellationException) {
                finalizeAssistant(placeholderIndex)
                throw e
            } catch (e: Exception) {
                updateAssistantMessage(placeholderIndex, streamed.toString(), isStreaming = false)
                loadState = ChatLoadState.Ready(ready.modelDisplayName, ready.contextUsed, ready.contextMax, ready.source)
                messages = messages.toMutableList().apply {
                    if (last().isStreaming) {
                        val msg = last()
                        set(size - 1, msg.copy(content = msg.content.ifBlank { "Server error: ${e.message ?: e.javaClass.simpleName}" }, isStreaming = false))
                    }
                }
            } finally {
                isGenerating = false
                persistConversation()
            }
        }
    }

    fun stop() {
        cancelRequested.set(true)
    }

    // ---- Chat persistence API (brief §7.1) --------------------------------

    /** All saved conversations, newest first. */
    fun historyConversations(): List<Conversation> = container.conversations.list()

    /** Deletes one conversation; returns it so the UI can offer Undo. */
    fun deleteConversation(id: String): Conversation? = container.conversations.delete(id)

    /** Restores a conversation deleted with [deleteConversation]. */
    fun undoDeleteConversation(conversation: Conversation) = container.conversations.save(conversation)

    /**
     * Opens a saved conversation from History. If its model is already
     * loaded, the conversation swaps in; otherwise the model reloads from the
     * recorded path (brief §7.1 "reload the model"). Cloud conversations
     * reopen without loading anything.
     */
    fun openConversation(id: String) {
        val saved = container.conversations.find(id) ?: return
        if (saved.messages.isEmpty()) return
        conversationId = saved.id
        val restored = saved.messages.map { m -> toUiMessage(m) }
        val cloudModel = saved.modelPath?.takeIf { it.startsWith("cloud:") }?.removePrefix("cloud:")
        stopGeneration()
        closeEngine()
        if (cloudModel != null) {
            loadedFile = null
            messages = restored
            loadState = ChatLoadState.Ready(cloudModel, 0, 0, ChatSource.CLOUD)
            return
        }
        val path = saved.modelPath?.let(::File)
        if (path == null || !path.exists()) {
            loadedFile = null
            messages = emptyList()
            pendingRestore = null
            loadState = ChatLoadState.Error("The model for this chat is no longer on this phone.")
            return
        }
        if (loadedFile?.absolutePath == path.absolutePath && loadState is ChatLoadState.Ready) {
            messages = restored
        } else {
            pendingRestore = restored
            loadModel(path)
        }
    }

    private fun toUiMessage(m: StoredMessage): ChatUiMessage = ChatUiMessage(
        role = if (m.role == "assistant") ChatRole.ASSISTANT else ChatRole.USER,
        content = m.content,
        isStreaming = false,
        interrupted = m.interrupted,
    )

    /** Saves the current conversation atomically. Safe to call repeatedly. */
    fun persistConversation() {
        val key = modelKey() ?: return
        val msgs = messages
        if (msgs.isEmpty()) return
        // A still-streaming message here means the app is leaving mid-
        // generation: keep the partial text and mark it interrupted.
        val finalized = msgs.toMutableList()
        if (finalized.last().isStreaming) {
            finalized[finalized.lastIndex] = finalized.last().copy(isStreaming = false, interrupted = true)
            messages = finalized
        }
        val id = conversationId ?: java.util.UUID.randomUUID().toString().also { conversationId = it }
        val firstUser = finalized.firstOrNull { it.role == ChatRole.USER }?.content.orEmpty()
        val now = System.currentTimeMillis()
        container.conversations.save(
            Conversation(
                id = id,
                title = ConversationTitles.fromFirstMessage(firstUser),
                modelPath = key,
                createdAtMillis = now - 1,
                updatedAtMillis = now,
                messages = finalized.map { m -> StoredMessage(role = m.role.name.lowercase(), content = m.content, interrupted = m.interrupted) },
            ),
        )
    }

    private fun modelKey(): String? {
        loadedFile?.absolutePath?.let { return it }
        val ready = loadState as? ChatLoadState.Ready ?: return null
        if (ready.source == ChatSource.CLOUD) return "cloud:${ready.modelDisplayName}"
        return null
    }

    /**
     * After a model becomes ready: put back the conversation that was opened
     * from History, or pick up the most recent saved conversation for this
     * model ("chats survive closing the app", brief §13).
     */
    private fun restoreForCurrentKey() {
        val restore = pendingRestore
        if (restore != null) {
            messages = restore
            pendingRestore = null
            return
        }
        if (conversationId != null) return
        val key = modelKey() ?: return
        val existing = container.conversations.latestForModel(key) ?: return
        if (existing.messages.isEmpty()) return
        conversationId = existing.id
        messages = existing.messages.map { m -> toUiMessage(m) }
    }

    /**
     * Speed test (brief §7.15): generates a fixed number of tokens from a
     * fixed prompt and reports measured load, time-to-first-token and
     * tokens/s. Nothing here is predicted; the model must already be loaded.
     */
    fun runSpeedTest() {
        val eng = engine ?: run {
            speedTestState = SpeedTestState.Failed("Load a model first.")
            return
        }
        val tok = tokenizer ?: run {
            speedTestState = SpeedTestState.Failed("Load a model first.")
            return
        }
        if (isGenerating) return
        val loaded = loadedFile
        if (loaded == null) {
            speedTestState = SpeedTestState.Failed("Load a model first.")
            return
        }
        speedTestState = SpeedTestState.Running
        viewModelScope.launch {
            try {
                val settings = container.settings.settings.first()
                val collector = SpeedTestCollector()
                collector.markStart()
                // The model is already in memory: load time comes from the
                // last real load, not from this run.
                collector.markLoaded()
                val promptIds = tok.encode(SPEED_TEST_PROMPT, addSpecial = true)
                val sampler = Samplers.create(
                    temperature = settings.temperature,
                    topK = settings.topK,
                    topP = settings.topP,
                    seed = null,
                )
                val generator = TextGenerator(eng, tok)
                var tokens = 0
                withContext(Dispatchers.Default) {
                    generator.generate(
                        promptIds = promptIds,
                        maxNewTokens = SPEED_TEST_TOKENS,
                        sampler = sampler,
                        isCancelled = { false },
                        onToken = { _, _ ->
                            tokens++
                            collector.markToken()
                        },
                    )
                }
                val measured = collector.build(
                    modelName = loaded.name,
                    modelPath = loaded.absolutePath,
                    sizeBytes = loaded.length(),
                    prompt = SPEED_TEST_PROMPT,
                ) ?: run {
                    speedTestState = SpeedTestState.Failed("No tokens generated.")
                    return@launch
                }
                val result = lastLoadMillis?.let { measured.copy(loadMillis = it) } ?: measured
                container.speedTests.save(result)
                speedTestState = SpeedTestState.Done(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                speedTestState = SpeedTestState.Failed("Speed test failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun clearSpeedTest() {
        speedTestState = SpeedTestState.Idle
    }

    fun clearChat() {
        stopGeneration()
        container.conversations.delete(conversationId.orEmpty())
        conversationId = null
        pendingRestore = null
        messages = emptyList()
        val ready = loadState as? ChatLoadState.Ready
        if (ready != null) {
            loadState = ready.copy(contextUsed = 0)
        }
    }

    fun unload() {
        persistConversation()
        stopGeneration()
        closeEngine()
        loadedFile = null
        messages = emptyList()
        loadState = ChatLoadState.Idle
        conversationId = null
        pendingRestore = null
    }

    private fun stopGeneration() {
        cancelRequested.set(true)
        generationJob?.cancel()
        generationJob = null
        isGenerating = false
    }

    private fun closeEngine() {
        try {
            engine?.close()
        } catch (e: Exception) {
            // Closing an already-closed/failing source must not break unload.
        }
        engine = null
        tokenizer = null
        config = null
    }

    private fun updateAssistantMessage(index: Int, content: String, isStreaming: Boolean, interrupted: Boolean = false) {
        val current = messages
        if (index !in current.indices) return
        messages = current.toMutableList().apply {
            this[index] = this[index].copy(content = content, isStreaming = isStreaming, interrupted = interrupted)
        }
    }

    private fun finalizeAssistant(index: Int) {
        val current = messages
        if (index !in current.indices) return
        val msg = current[index]
        if (!msg.isStreaming) return
        messages = current.toMutableList().apply {
            this[index] = msg.copy(
                content = msg.content.ifBlank { "(stopped)" },
                isStreaming = false,
            )
        }
    }

    private fun updateContextUsed(used: Int) {
        val ready = loadState as? ChatLoadState.Ready ?: return
        loadState = ready.copy(contextUsed = used)
    }

    private fun buildPrompt(history: List<Map<String, String>>): String {
        val tok = tokenizer ?: error("tokenizer missing")
        val cfg = config ?: error("config missing")
        val bos = tok.tokens.getOrNull(tok.bosId)
        val eos = tok.tokens.getOrNull(tok.eosId)
        val template = chatTemplate
        if (template != null) {
            try {
                return ChatTemplate.render(template, history, true, bos, eos)
            } catch (e: Exception) {
                // The model's own template failed (unsupported Jinja construct);
                // fall through to built-in presets below.
            }
        }
        val fallback = ChatTemplates.fallbackFor(tok.tokens, cfg.architecture)
        return ChatTemplate.render(fallback, history, true, bos, eos)
    }

    /**
     * Keeps the prompt within the engine context, preserving the head (BOS +
     * system prompt region) and the tail (most recent turns).
     */
    private fun truncateForContext(ids: IntArray, maxContext: Int): IntArray {
        val cap = maxContext - 32
        if (cap <= 0 || ids.size <= cap) return ids
        val head = 64.coerceAtMost(cap)
        val tail = cap - head
        return ids.copyOf(head) + ids.copyOfRange(ids.size - tail, ids.size)
    }

    private data class Prepared(
        val engine: InferenceEngine,
        val tokenizer: Tokenizer,
        val config: ModelConfig,
        val template: String?,
        val displayName: String,
        val contextMax: Int,
    )

    override fun onCleared() {
        persistConversation()
        stopGeneration()
        closeEngine()
        super.onCleared()
    }

    companion object {
        /** Fixed speed-test prompt: short, factual, comparable across runs. */
        const val SPEED_TEST_PROMPT = "Count from one to ten, then name three colours."

        /** Fixed token budget so runs are comparable. */
        const val SPEED_TEST_TOKENS = 64

        /**
         * Effective context tokens: explicit settings win; AUTO budgets ~20% of
         * RAM for the KV cache, clamped to [512, model context] (or the model
         * context itself when smaller), rounded down to a multiple of 256.
         */
        fun resolveContext(cfg: ModelConfig, choice: ContextChoice, device: DeviceProfile): Int {
            val cap = cfg.contextLength
            choice.tokens?.let { return minOf(it, cap) }
            val kvPerToken = cfg.kvBytesPerToken().coerceAtLeast(1L)
            val budget = device.totalRamBytes / 5
            val byRam = (budget / kvPerToken).toInt()
            if (cap < 512) return cap
            val chosen = byRam.coerceIn(512, cap)
            val rounded = (chosen / 256) * 256
            return max(512, rounded).coerceAtMost(cap)
        }

        fun factory(container: AppContainer): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(ChatViewModel::class.java))
                return ChatViewModel(container) as T
            }
        }
    }
}
