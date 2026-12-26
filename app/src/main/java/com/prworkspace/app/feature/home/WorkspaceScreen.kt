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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prworkspace.app.core.common.RelativeTime
import com.prworkspace.app.core.model.PrSection
import com.prworkspace.app.core.model.WorkspaceHealth
import com.prworkspace.app.feature.settings.ConfirmRemoveWorkspaceDialog
import com.prworkspace.app.feature.settings.RenameWorkspaceDialog
import com.prworkspace.app.feature.settings.ReplaceTokenDialog
import com.prworkspace.app.ui.components.PullRequestRowCard
import com.prworkspace.app.ui.components.SectionHeader
import com.prworkspace.app.ui.components.WorkspaceHealthChip
import com.prworkspace.app.ui.components.providerLabel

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
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var filterMenuExpanded by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showReplaceToken by remember { mutableStateOf(false) }
    var showRemoveConfirm by remember { mutableStateOf(false) }

    val ws = state.workspace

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
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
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

                item(key = "ws_filter") {
                    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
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
                    }
                }

                for (section in PrSection.entries) {
                    val list = state.sections[section].orEmpty()
                    item(key = "ws_sec_${section.name}") {
                        SectionHeader(title = section.displayTitle, count = list.size)
                    }
                    if (list.isEmpty()) {
                        item(key = "ws_empty_${section.name}") {
                            Text(
                                "None",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                            )
                        }
                    } else {
                        items(items = list, key = { it.key }) { item ->
                            PullRequestRowCard(item = item, nowMillis = state.nowMillis, onClick = {
                                onOpenPr(item.pr.repositoryFullName, item.pr.number)
                            })
                        }
                    }
                }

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
