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

data class ChatUiMessage(
    val role: ChatRole,
    val content: String,
    val isStreaming: Boolean = false,
)

sealed interface ChatLoadState {
    data object Idle : ChatLoadState
    data object Loading : ChatLoadState
    data class Ready(
        val modelDisplayName: String,
        val contextUsed: Int,
        val contextMax: Int,
    ) : ChatLoadState

    data class Error(val message: String) : ChatLoadState
}

class ChatViewModel(private val container: AppContainer) : ViewModel() {

    var loadState by mutableStateOf<ChatLoadState>(ChatLoadState.Idle)
        private set

    var messages by mutableStateOf<List<ChatUiMessage>>(emptyList())
        private set

    var isGenerating by mutableStateOf(false)
        private set

    var loadedFile: File? = null
        private set

    private var engine: InferenceEngine? = null
    private var tokenizer: Tokenizer? = null
    private var config: ModelConfig? = null
    private var chatTemplate: String? = null

    private val cancelRequested = AtomicBoolean(false)
    private var generationJob: Job? = null

    fun loadModel(path: File) {
        if (loadedFile?.absolutePath == path.absolutePath && loadState is ChatLoadState.Ready) return
        stopGeneration()
        closeEngine()
        loadState = ChatLoadState.Loading
        messages = emptyList()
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
                loadState = ChatLoadState.Ready(prepared.displayName, 0, prepared.contextMax)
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
                withContext(Dispatchers.Default) {
                    generator.generate(
                        promptIds = promptIds,
                        maxNewTokens = settings.maxNewTokens,
                        sampler = sampler,
                        isCancelled = { cancelRequested.get() },
                        onToken = { tokenId, _ ->
                            if (tokenId !in tok.stopTokenIds) {
                                generatedIds.add(tokenId)
                                val textSoFar = tok.decode(generatedIds.toIntArray())
                                updateAssistantMessage(placeholderIndex, textSoFar, isStreaming = true)
                            }
                        },
                    )
                }
                val finalText = tok.decode(generatedIds.toIntArray())
                updateAssistantMessage(
                    placeholderIndex,
                    finalText.ifBlank { "(The model produced no text — it may have stopped immediately. Try a different prompt or generation settings.)" },
                    isStreaming = false,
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
            }
        }
    }

    fun stop() {
        cancelRequested.set(true)
    }

    fun clearChat() {
        stopGeneration()
        messages = emptyList()
        val ready = loadState as? ChatLoadState.Ready
        if (ready != null) {
            loadState = ready.copy(contextUsed = 0)
        }
    }

    fun unload() {
        stopGeneration()
        closeEngine()
        loadedFile = null
        messages = emptyList()
        loadState = ChatLoadState.Idle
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

    private fun updateAssistantMessage(index: Int, content: String, isStreaming: Boolean) {
        val current = messages
        if (index !in current.indices) return
        messages = current.toMutableList().apply {
            this[index] = this[index].copy(content = content, isStreaming = isStreaming)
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
        stopGeneration()
        closeEngine()
        super.onCleared()
    }

    companion object {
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
