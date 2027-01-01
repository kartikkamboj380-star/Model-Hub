package com.modelhub.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.modelhub.app.core.prompts.PromptTemplate
import com.modelhub.app.core.prompts.PromptTemplateId
import com.modelhub.app.core.prompts.PromptTemplates
import com.modelhub.app.data.chat.Conversation
import com.modelhub.app.data.chat.ConversationGroups
import com.modelhub.app.data.speed.SpeedTestResult
import com.modelhub.app.data.speed.SpeedTestState
import com.modelhub.app.ui.ModelMonogram
import com.modelhub.app.ui.LoadingState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    var showHistory by remember { mutableStateOf(false) }
    var showPromptHelper by remember { mutableStateOf(false) }
    var showSpeedTest by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val loadState = viewModel.loadState
    val messages = viewModel.messages
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size, messages.lastOrNull()?.content) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) { data -> Snackbar(data) } },
        topBar = {
            TopAppBar(
                title = {
                    val ready = loadState as? ChatLoadState.Ready
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        ModelMonogram(ready?.modelDisplayName ?: "Model Hub", size = 38.dp)
                        Column {
                            Text(ready?.modelDisplayName ?: "Chat", fontWeight = FontWeight.SemiBold, maxLines = 1)
                            if (ready != null) {
                                Text(
                                    "context ${ready.contextUsed}/${ready.contextMax}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { showSpeedTest = true }) {
                        Icon(Icons.Filled.Speed, contentDescription = "Speed test")
                    }
                    IconButton(onClick = { showHistory = true }) {
                        Icon(Icons.Filled.History, contentDescription = "Chat history")
                    }
                    if (loadState is ChatLoadState.Ready) {
                        IconButton(onClick = { viewModel.clearChat() }) {
                            Icon(Icons.Filled.Clear, contentDescription = "Clear chat")
                        }
                    }
                },
            )
        },
    ) { padding ->
        if (showHistory) {
            HistorySheet(
                viewModel = viewModel,
                onOpen = { id ->
                    showHistory = false
                    input = ""
                    viewModel.openConversation(id)
                },
                onNewChat = {
                    showHistory = false
                    viewModel.clearChat()
                },
                onDelete = { deleted ->
                    scope.launch {
                        val result = snackbarHostState.showSnackbar(
                            message = "Chat deleted",
                            actionLabel = "Undo",
                        )
                        if (result == SnackbarResult.ActionPerformed) {
                            viewModel.undoDeleteConversation(deleted)
                        }
                    }
                },
                onDismiss = { showHistory = false },
            )
        }
        if (showSpeedTest) {
            SpeedTestSheet(
                viewModel = viewModel,
                onDismiss = { showSpeedTest = false },
            )
        }
        if (showPromptHelper) {
            PromptHelperSheet(
                onUse = { prompt ->
                    showPromptHelper = false
                    input = prompt
                },
                onDismiss = { showPromptHelper = false },
            )
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when (val state = loadState) {
                ChatLoadState.Idle -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                        "No model loaded yet. Pick a model in My models or Discover, then tap Chat.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                    }
                }
                ChatLoadState.Loading -> LoadingState("Loading model into memory…")
                is ChatLoadState.Error -> {
                    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                state.message,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.error,
                            )
                            OutlinedButton(onClick = onBack) { Text("Back to library") }
                            if (state.showTryAnyway) {
                                Button(onClick = { viewModel.retryLoad() }) { Text("Try anyway") }
                            }
                        }
                    }
                }
                is ChatLoadState.Ready -> {
                    if (state.source == ChatSource.CLOUD) {
                        androidx.compose.material3.Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Text(
                                "\u2601 Running on your own server — your messages leave this phone and are processed by " +
                                    "\u0022${state.modelDisplayName}\u0022 there.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                    if (messages.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "Start chatting with ${state.modelDisplayName}",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    if (state.source == ChatSource.CLOUD) {
                                        "Served by your configured OpenAI-compatible endpoint."
                                    } else {
                                        "Everything runs on this device — no account or internet needed after the model is downloaded."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .weight(1f)
                                .padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            item { Spacer(Modifier.height(4.dp)) }
                            items(messages, key = { "${it.role}-${messages.indexOf(it)}-${it.content.hashCode()}" }) { message ->
                                MessageBubble(message)
                            }
                            item { Spacer(Modifier.height(4.dp)) }
                        }
                    }

                    Surface(
                        tonalElevation = 2.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            IconButton(onClick = { showPromptHelper = true }) {
                                Icon(Icons.Filled.EditNote, contentDescription = "Prompt helper")
                            }
                            OutlinedTextField(
                                value = input,
                                onValueChange = { input = it },
                                modifier = Modifier.weight(1f),
                                placeholder = { Text("Message…") },
                                maxLines = 4,
                            )
                            if (viewModel.isGenerating) {
                                Button(
                                    onClick = { viewModel.stop() },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(Icons.Filled.Stop, contentDescription = "Stop generating")
                                }
                                CircularProgressIndicator(modifier = Modifier.size(20.dp))
                            } else {
                                Button(
                                    onClick = {
                                        val text = input
                                        input = ""
                                        viewModel.send(text)
                                    },
                                    enabled = input.isNotBlank(),
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(message: ChatUiMessage) {
    val isUser = message.role == ChatRole.USER
    val shape = RoundedCornerShape(
        topStart = 22.dp,
        topEnd = 22.dp,
        bottomStart = if (isUser) 22.dp else 6.dp,
        bottomEnd = if (isUser) 6.dp else 22.dp,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        if (isUser) Spacer(Modifier.width(56.dp))
        Box(
            modifier = Modifier
                .weight(1f, fill = false)
                .clip(shape)
                .background(
                    if (isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
                )
                .padding(horizontal = 15.dp, vertical = 11.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    if (isUser) "You" else "Assistant",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isUser) {
                        MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.75f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    message.content.ifBlank { if (message.isStreaming) "\u2026" else "" },
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (isUser) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                )
                if (message.interrupted) {
                    Text(
                        "Stopped",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isUser) {
                            MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                if (message.isStreaming) {
                    Text(
                        "Generating\u2026",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isUser) {
                            MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                }
            }
        }
        if (!isUser) Spacer(Modifier.width(56.dp))
    }
}


/**
 * Speed test (brief section 7.15): one measured run — load, time to first
 * token, tokens/s. The rating bands are defaults, not calibrated yet, and the
 * sheet says so.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpeedTestSheet(
    viewModel: ChatViewModel,
    onDismiss: () -> Unit,
) {
    val state = viewModel.speedTestState
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Speed test", style = MaterialTheme.typography.titleLarge)
            Text(
                "Generates ${ChatViewModel.SPEED_TEST_TOKENS} tokens from a fixed prompt and measures real timings on this phone. Nothing is predicted.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            when (state) {
                SpeedTestState.Running -> Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp))
                    Text("Testing…", style = MaterialTheme.typography.bodyLarge)
                }
                is SpeedTestState.Done -> {
                    ResultRow("Load time", "${state.result.loadMillis} ms")
                    ResultRow("Time to first token", "${state.result.timeToFirstTokenMillis} ms")
                    ResultRow("Generation speed", String.format("%.1f tokens/s", state.result.tokensPerSecond))
                    ResultRow("Tokens generated", "${state.result.totalTokens}")
                    ResultRow("Rating (default bands)", state.result.rating())
                    Text(
                        "Ratings are placeholder bands, not calibrated on real hardware yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                is SpeedTestState.Failed -> Text(
                    state.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                SpeedTestState.Idle -> Unit
            }
            if (state !is SpeedTestState.Running) {
                Button(
                    onClick = { viewModel.runSpeedTest() },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = viewModel.loadState is ChatLoadState.Ready &&
                        (viewModel.loadState as ChatLoadState.Ready).source == ChatSource.LOCAL,
                ) { Text(if (state is SpeedTestState.Done) "Run again" else "Run speed test") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ResultRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * Prompt helper (brief section 7.4): eight task templates. Fill the fields,
 * see exactly what will be sent, then put it into the chat box. Optional
 * fields stay blank without blocking.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PromptHelperSheet(
    onUse: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by remember { mutableStateOf<PromptTemplate?>(null) }
    var values by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        val template = selected
        if (template == null) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Text("What do you want to do?", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                LazyColumn {
                    PromptTemplates.all.forEach { t ->
                        item(key = t.id.name) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { selected = t },
                                ) {
                                    Text(t.title, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        t.fields.joinToString(", ") { it.label } +
                                            (if (t.fields.any { it.optional }) " (optional fields skipped)" else ""),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(onClick = { selected = null; values = emptyMap() }) { Text("All templates") }
                Text(template.title, style = MaterialTheme.typography.titleLarge)
                template.fields.forEach { field ->
                    OutlinedTextField(
                        value = values[field.key] ?: "",
                        onValueChange = { values = values + (field.key to it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(field.label + if (field.optional) " (optional)" else "") },
                        placeholder = { Text(field.hint) },
                        minLines = if (field.key == "text" || field.key == "points" || field.key == "code") 3 else 1,
                    )
                }
                val built = runCatching { PromptTemplates.build(template.id, values) }.getOrNull()
                if (built == null) {
                    val missing = template.fields.filter { !it.optional && values[it.key].isNullOrBlank() }
                    Text(
                        "Fill in: " + missing.joinToString(", ") { it.label },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        "This is what will be sent:",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            built,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                    Button(onClick = { onUse(built) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Use this prompt")
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/**
 * Chat history (brief section 7.1): all saved conversations grouped into
 * Today / Yesterday / Earlier, one tap opens the chat (its model reloads),
 * delete with Undo, plus a way to start a new chat.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistorySheet(
    viewModel: ChatViewModel,
    onOpen: (String) -> Unit,
    onNewChat: () -> Unit,
    onDelete: (Conversation) -> Unit,
    onDismiss: () -> Unit,
) {
    var items by remember { mutableStateOf(viewModel.historyConversations()) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Chat history", style = MaterialTheme.typography.titleLarge)
                Button(onClick = onNewChat) { Text("New chat") }
            }
            Spacer(Modifier.height(12.dp))
            if (items.isEmpty()) {
                Text(
                    "No saved chats yet. Chats are kept on this phone and appear here.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            } else {
                LazyColumn {
                    val groups = ConversationGroups.group(items, System.currentTimeMillis())
                    listOf(
                        ConversationGroups.TODAY,
                        ConversationGroups.YESTERDAY,
                        ConversationGroups.EARLIER,
                    ).forEach { label ->
                        val groupItems = groups[label].orEmpty()
                        if (groupItems.isNotEmpty()) {
                            item(key = "header-$label") {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                            items(groupItems, key = { it.id }) { conversation ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(vertical = 8.dp),
                                    ) {
                                        Text(
                                            conversation.title,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            subtitleFor(conversation),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(onClick = {
                                        items = items.filterNot { it.id == conversation.id }
                                        viewModel.deleteConversation(conversation.id)
                                        onDelete(conversation)
                                    }) {
                                        Icon(
                                            Icons.Filled.DeleteOutline,
                                            contentDescription = "Delete chat: ${conversation.title}",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }
}

private fun subtitleFor(conversation: Conversation): String {
    val path = conversation.modelPath ?: return "Chat"
    if (path.startsWith("cloud:")) {
        val model = path.removePrefix("cloud:")
        return "Your own server \u00b7 $model"
    }
    return path.substringAfterLast('/').substringBeforeLast('.')
}
