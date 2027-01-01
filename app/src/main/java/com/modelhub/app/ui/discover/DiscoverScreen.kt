package com.modelhub.app.ui.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ModalBottomSheetItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.modelhub.app.data.hf.HfModelSummary
import com.modelhub.app.core.compat.CompatibilityEngine
import com.modelhub.app.ui.discover.DiscoverViewModel.FitFilter
import com.modelhub.app.data.hf.HfRepository
import com.modelhub.app.core.compat.CompatibilityEngine
import com.modelhub.app.ui.InfoPill
import com.modelhub.app.ui.PremiumProgress
import com.modelhub.app.ui.SectionHeader
import com.modelhub.app.ui.SkeletonList
import com.modelhub.app.ui.EmptyState
import com.modelhub.app.ui.ErrorState
import com.modelhub.app.ui.LoadingState
import com.modelhub.app.ui.AppLogo
import com.modelhub.app.ui.ModelMonogram
import com.modelhub.app.ui.formatCompactCount

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DiscoverScreen(
    viewModel: DiscoverViewModel,
    onOpenModel: (String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showFilters by remember { mutableStateOf(false) }
    val filtersActive = state.fitFilter != FitFilter.ANY || state.maxSizeBytes != null

    Scaffold(
        topBar = {}
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // Brand hero band
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color(0xFF0B2536), Color(0xFF0A1220), Color(0xFF0F3D3A))
                        )
                    )
                    .padding(horizontal = 20.dp, vertical = 18.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    AppLogo(size = 54.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "Model Hub",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        Text(
                            "Download & run AI models, right on your phone",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFB6C6D8),
                        )
                    }
                }
            }

            OutlinedTextField(
                value = state.query,
                onValueChange = viewModel::onQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                label = { Text("Search Hugging Face") },
                placeholder = { Text("e.g. qwen2.5, llama3, phi-3") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Search") },
                singleLine = true,
            )
            // Task categories (real Hub pipeline tags)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TaskCategory.entries.forEach { task ->
                    FilterChip(
                        selected = state.task == task,
                        onClick = { viewModel.onTaskChange(task) },
                        label = { Text(task.label) },
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.weight(1f))
                AssistChip(
                    onClick = { showFilters = true },
                    label = { Text(if (filtersActive) "Filters · on" else "Filters") },
                    leadingIcon = {
                        Icon(
                            Icons.Filled.Tune,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
                Spacer(Modifier.width(8.dp))
                SortMenu(
                    current = state.sort,
                    onSelect = viewModel::onSortChange,
                )
            }

            // Device capability card (real values from this phone)
            state.device?.let { device ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            Icons.Filled.Memory,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(device.deviceName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${CompatibilityEngine.formatBytes(device.totalRamBytes)} RAM · " +
                                    "${CompatibilityEngine.formatBytes(device.freeStorageBytes)} free storage · " +
                                    "${device.cpuCores} cores",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // "For your phone": real recommendations with device-fit reasons
            SectionHeader(
                title = "Recommended for your phone",
                subtitle = if (state.recommendationsLoading) "Checking what fits…" else "Based on your device's RAM and free storage",
                modifier = Modifier.padding(top = 8.dp),
            )
            if (state.recommendationsLoading && state.recommendations.isEmpty()) {
                SkeletonList(rows = 2)
            } else if (state.recommendations.isEmpty()) {
                Text(
                    "No on-device recommendations right now — search below for any model.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    state.recommendations.take(3).forEach { rec ->
                        Card(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { onOpenModel(rec.summary.id) },
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                ModelMonogram(rec.summary.id, size = 38.dp)
                                Text(
                                    rec.summary.id.substringAfter('/'),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                InfoPill(
                                    if (rec.fitLevel != null) rec.fitLevel.name.lowercase().replaceFirstChar { it.uppercase() } else "Fits"
                                )
                                rec.totalBytes?.let {
                                    Text(
                                        "~${CompatibilityEngine.formatBytes(it)} · ${formatCompactCount(rec.summary.downloads)} downloads",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            SectionHeader(title = "Browse models", modifier = Modifier.padding(top = 6.dp))

            when {
                state.isLoading -> LoadingState("Searching Hugging Face…")
                state.error != null && state.models.isEmpty() -> ErrorState(state.error!!) { viewModel.refresh() }
                state.models.isEmpty() -> EmptyState(
                    title = "No models found",
                    message = "Try a different search or category.",
                )
                else -> {
                    val gridState = rememberLazyGridState()
                    LaunchedEffect(gridState) {
                        snapshotFlow {
                            gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                        }.collect { lastVisible ->
                            val current = viewModel.state.value
                            if (!current.endReached && !current.isLoadingMore && !current.isLoading &&
                                current.models.isNotEmpty() &&
                                lastVisible >= current.models.size - 6
                            ) {
                                viewModel.loadMore()
                            }
                        }
                    }
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(minSize = 160.dp),
                        contentPadding = PaddingValues(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(state.models, key = { it.id }) { model ->
                            ModelCard(model = model, onClick = { onOpenModel(model.id) })
                        }
                        if (state.isLoadingMore) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (showFilters) {

        FiltersSheet(
            currentFit = state.fitFilter,
            currentMaxBytes = state.maxSizeBytes,
            onFit = { viewModel.onFitFilterChange(it) },
            onMaxBytes = { viewModel.onMaxSizeChange(it) },
            onDismiss = { showFilters = false },
        )
    }
}


/**
 * Filters sheet (brief section 7.3). Fit and size filters apply to the
 * "for this phone" recommendations, where every item has a real size from
 * Hugging Face; plain search results are checked on the model page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FiltersSheet(
    currentFit: FitFilter,
    currentMaxBytes: Long?,
    onFit: (FitFilter) -> Unit,
    onMaxBytes: (Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Text("Filters", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            Text("Does it run on this phone?", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FitFilter.entries.forEach { option ->
                    FilterChip(
                        selected = currentFit == option,
                        onClick = { onFit(option) },
                        label = { Text(option.label) },
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("Biggest file I'll download", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    null to "Any",
                    1L * 1024 * 1024 * 1024 to "1 GB",
                    2L * 1024 * 1024 * 1024 to "2 GB",
                    4L * 1024 * 1024 * 1024 to "4 GB",
                ).forEach { (bytes, label) ->
                    FilterChip(
                        selected = currentMaxBytes == bytes,
                        onClick = { onMaxBytes(bytes) },
                        label = { Text(label) },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "These filters apply to the "for this phone" list below, where every model has a real file size. " +
                    "Search results are checked on the model page.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SortMenu(current: HfRepository.Sort, onSelect: (HfRepository.Sort) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) {
            Text(current.label)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            HfRepository.Sort.entries.forEach { sort ->
                DropdownMenuItem(
                    text = { Text(sort.label) },
                    onClick = {
                        expanded = false
                        onSelect(sort)
                    },
                )
            }
        }
    }
}

@Composable
private fun ModelCard(model: HfModelSummary, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ModelMonogram(model.id, size = 46.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = model.id.substringAfter('/'),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = model.id,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Icon(
                        Icons.Filled.Download,
                        contentDescription = "Downloads",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        formatCompactCount(model.downloads),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Icon(
                        Icons.Filled.Favorite,
                        contentDescription = "Likes",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        formatCompactCount(model.likes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (model.likelyGguf) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip(onClick = {}, label = { Text("GGUF") })
                    model.license?.let { AssistChip(onClick = {}, label = { Text(it) }) }
                }
            }
        }
    }
}
