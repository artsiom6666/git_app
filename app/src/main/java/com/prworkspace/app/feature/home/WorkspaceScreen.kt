package com.prworkspace.app.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prworkspace.app.core.common.RelativeTime
import com.prworkspace.app.core.model.PrSection
import com.prworkspace.app.core.model.PullRequestItem
import com.prworkspace.app.domain.pr.WorkspaceOpenPrs
import com.prworkspace.app.ui.components.CollapsibleSectionHeader
import com.prworkspace.app.ui.components.PullRequestRowCard
import com.prworkspace.app.ui.components.WorkspaceHealthChip
import com.prworkspace.app.ui.components.providerLabel
import com.prworkspace.app.feature.settings.ConfirmRemoveWorkspaceDialog
import com.prworkspace.app.feature.settings.RenameWorkspaceDialog
import com.prworkspace.app.feature.settings.ReplaceTokenDialog

private data class WsSectionSpec(
    val id: String,
    val title: String,
    val items: List<PullRequestItem>,
    val countOverride: Int? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceScreen(
    state: WorkspaceQueueUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onCreatePr: () -> Unit,
    onOpenPr: (repoFullName: String, number: Long) -> Unit,
    onSetRepoFilter: (String?) -> Unit,
    onLoadMore: () -> Unit,
    onDismissBanner: () -> Unit,
    onRename: (String) -> Unit,
    onReplaceToken: (CharArray, String?) -> Unit,
    onRemoveWorkspace: () -> Unit,
    onSearchChange: (String) -> Unit = {},
    onToggleSection: (String) -> Unit = {},
    onRefreshAllOpenCount: () -> Unit = {},
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var filterMenuExpanded by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showReplaceToken by remember { mutableStateOf(false) }
    var showRemoveConfirm by remember { mutableStateOf(false) }

    val ws = state.workspace
    val focusManager = LocalFocusManager.current
    val searching = state.searchQuery.isNotBlank()

    val sectionSpecs = listOf(
        WsSectionSpec(PrSection.NEEDS_ATTENTION.name, PrSection.NEEDS_ATTENTION.displayTitle, state.sections[PrSection.NEEDS_ATTENTION].orEmpty()),
        WsSectionSpec(PrSection.ASSIGNED_TO_ME.name, PrSection.ASSIGNED_TO_ME.displayTitle, state.sections[PrSection.ASSIGNED_TO_ME].orEmpty()),
        WsSectionSpec(PrSection.MY_OPEN_PRS.name, PrSection.MY_OPEN_PRS.displayTitle, state.sections[PrSection.MY_OPEN_PRS].orEmpty()),
        WsSectionSpec(
            WorkspaceOpenPrs.ALL_OPEN_SECTION_ID,
            WorkspaceOpenPrs.ALL_OPEN_SECTION_TITLE,
            state.allOpenPrs,
            countOverride = state.allOpenTotalCount,
        ),
    )
    val visibleSpecs = sectionSpecs
        .map { spec ->
            val filtered = if (searching) {
                spec.items.filter { WorkspaceOpenPrs.matchesQuery(it.pr, state.searchQuery) }
            } else {
                spec.items
            }
            val effectiveCount = if (searching) filtered.size else (spec.countOverride ?: filtered.size)
            spec.copy(items = filtered, countOverride = effectiveCount)
        }
        .let { list -> if (searching) list.filter { it.items.isNotEmpty() } else list }

    // Refresh the cheap total count when returning to this screen (e.g. after closing a PR).
    androidx.compose.runtime.LaunchedEffect(ws?.id) {
        if (ws?.enabled == true) onRefreshAllOpenCount()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        ws?.displayName ?: "Workspace",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh, enabled = !state.isRefreshing) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh workspace")
                    }
                    Box {
                        IconButton(onClick = { menuExpanded = true }) {
                            Icon(Icons.Outlined.MoreVert, contentDescription = "Workspace actions")
                        }
                        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                            DropdownMenuItem(text = { Text("Rename workspace") }, onClick = { menuExpanded = false; showRename = true })
                            DropdownMenuItem(text = { Text("Replace token") }, onClick = { menuExpanded = false; showReplaceToken = true })
                            DropdownMenuItem(
                                text = { Text("Remove workspace") },
                                onClick = { menuExpanded = false; showRemoveConfirm = true },
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = onRefresh,
            modifier = Modifier.fillMaxSize().padding(padding).imePadding(),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("ws_sections_list"),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                item(key = "header") {
                    if (ws != null) {
                        Card(Modifier.fillMaxWidth().padding(12.dp)) {
                            Column(Modifier.padding(12.dp)) {
                                Text(
                                    "${providerLabel(ws.provider)} • ${ws.accountDisplayName}" +
                                        if (ws.providerOwnerOrWorkspace.isNotBlank()) " • ${ws.providerOwnerOrWorkspace}" else "",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(Modifier.height(4.dp))
                                WorkspaceHealthChip(ws.health)
                                if (ws.lastSuccessfulSyncAt != null) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        "Last successful sync: ${RelativeTime.format(ws.lastSuccessfulSyncAt, state.nowMillis)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (!ws.enabled) {
                                    Spacer(Modifier.height(4.dp))
                                    Text("Workspace is disabled.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                }
                                Spacer(Modifier.height(10.dp))
                                Button(onClick = onCreatePr, enabled = ws.enabled, modifier = Modifier.fillMaxWidth()) {
                                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
                                    Text("Create PR")
                                }
                            }
                        }
                    }
                }

                if (state.banner != null) {
                    item(key = "ws_banner") {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Info, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
                                Text(state.banner, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                TextButton(onClick = onDismissBanner) { Text("OK") }
                            }
                        }
                    }
                }

                item(key = "ws_search") {
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = onSearchChange,
                        label = { Text("Search PRs") },
                        placeholder = { Text("Title, repo, #number, author…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                        trailingIcon = {
                            if (state.searchQuery.isNotEmpty()) {
                                IconButton(onClick = { onSearchChange("") }) {
                                    Icon(Icons.Outlined.Close, contentDescription = "Clear PR search")
                                }
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus(force = true) }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                            .testTag("ws_search_input"),
                    )
                }

                item(key = "ws_filter") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Box {
                            FilterChip(
                                selected = state.repositoryFilter != null,
                                onClick = { filterMenuExpanded = true },
                                label = { Text(state.repositoryFilter ?: "Repository: all", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                            DropdownMenu(expanded = filterMenuExpanded, onDismissRequest = { filterMenuExpanded = false }) {
                                DropdownMenuItem(text = { Text("All repositories") }, onClick = { onSetRepoFilter(null); filterMenuExpanded = false })
                                state.repositoryOptions.forEach { name ->
                                    DropdownMenuItem(text = { Text(name) }, onClick = { onSetRepoFilter(name); filterMenuExpanded = false })
                                }
                            }
                        }
                        if (searching) {
                            val matchCount = visibleSpecs.sumOf { it.items.size }
                            Text(
                                "$matchCount match${if (matchCount == 1) "" else "es"}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("ws_search_match_count"),
                            )
                        }
                    }
                }

                if (searching && visibleSpecs.isEmpty()) {
                    item(key = "ws_search_empty") {
                        Column(
                            Modifier.fillMaxWidth().padding(24.dp).testTag("ws_search_empty"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                "No pull requests match \"${state.searchQuery.trim()}\"",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Try another title, repository, or #number.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = { onSearchChange("") }) { Text("Clear search") }
                        }
                    }
                } else {
                    for (spec in visibleSpecs) {
                        // Sections default to closed; non-empty search auto-expands matching sections.
                        val expanded = searching || state.expandedSections.contains(spec.id)
                        item(key = "ws_sec_${spec.id}") {
                            CollapsibleSectionHeader(
                                title = spec.title,
                                count = spec.countOverride ?: spec.items.size,
                                expanded = expanded,
                                onToggle = { onToggleSection(spec.id) },
                                testTag = "ws_section_header_${spec.id}",
                            )
                        }
                        if (expanded) {
                            if (spec.id == WorkspaceOpenPrs.ALL_OPEN_SECTION_ID) {
                                item(key = "ws_all_open_status") {
                                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                                        if (state.allOpenTotalCount != null) {
                                            Text(
                                                "${state.allOpenTotalCount} open on provider • ${state.allOpenPrs.size} loaded locally",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        if (state.isAllOpenLoading) {
                                            Text(
                                                "Loading All open PRs…",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                }
                            }
                            if (spec.items.isEmpty()) {
                                item(key = "ws_empty_${spec.id}") {
                                    Text(
                                        if (spec.id == WorkspaceOpenPrs.ALL_OPEN_SECTION_ID && (state.isAllOpenLoading || !state.allOpenLoadedOnce)) {
                                            "Loading…"
                                        } else {
                                            "None"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                                    )
                                }
                            } else {
                                // Prefix keys with section id: a PR may legitimately appear in both a priority
                                // section and "All open PRs" at once (duplicate LazyColumn keys would crash).
                                items(items = spec.items, key = { item -> "${spec.id}:${item.key}" }) { item ->
                                    PullRequestRowCard(
                                        item = item,
                                        nowMillis = state.nowMillis,
                                        sectionTitleOverride = spec.title,
                                        onClick = { onOpenPr(item.pr.repositoryFullName, item.pr.number) },
                                    )
                                }
                            }
                        }
                    }
                }

                if (!searching && state.expandedSections.isNotEmpty()) {
                    item(key = "ws_more") {
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            OutlinedButton(onClick = onLoadMore, enabled = !state.isLoadingMore) {
                                Text(if (state.isLoadingMore) "Loading…" else "Load more")
                            }
                        }
                    }
                }
            }
        }
    }

    if (ws != null) {
        if (showRename) {
            RenameWorkspaceDialog(ws, onDismiss = { showRename = false }, onConfirm = { onRename(it); showRename = false })
        }
        if (showReplaceToken) {
            ReplaceTokenDialog(ws, onDismiss = { showReplaceToken = false }, onConfirm = { c, e -> onReplaceToken(c, e); showReplaceToken = false })
        }
        if (showRemoveConfirm) {
            ConfirmRemoveWorkspaceDialog(ws, onDismiss = { showRemoveConfirm = false }, onConfirm = {
                showRemoveConfirm = false
                onRemoveWorkspace()
                onBack()
            })
        }
    }
}
