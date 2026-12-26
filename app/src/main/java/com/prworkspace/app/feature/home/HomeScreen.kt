package com.prworkspace.app.feature.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prworkspace.app.core.model.PrSection
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.core.model.WorkspaceHealth
import com.prworkspace.app.domain.pr.PrQueueClassifier
import com.prworkspace.app.feature.settings.RenameWorkspaceDialog
import com.prworkspace.app.feature.settings.ReplaceTokenDialog
import com.prworkspace.app.feature.settings.openUrlInBrowser
import com.prworkspace.app.ui.components.PullRequestRowCard
import com.prworkspace.app.ui.components.SectionHeader
import com.prworkspace.app.ui.components.WorkspaceHealthChip
import com.prworkspace.app.ui.components.providerLabel
import com.prworkspace.app.ui.theme.LocalSemantic

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: HomeUiState,
    hasAvailableUpdate: Boolean,
    onRefreshAll: () -> Unit,
    onRefreshWorkspace: (String) -> Unit,
    onOpenWorkspace: (String) -> Unit,
    onOpenPr: (workspaceId: String, repoFullName: String, number: Long) -> Unit,
    onAddWorkspace: () -> Unit,
    onOpenSettings: () -> Unit,
    onSetRepoFilter: (String?) -> Unit,
    onLoadMore: () -> Unit,
    onDismissBanner: () -> Unit,
    onRenameWorkspace: (String, String) -> Unit,
    onReplaceToken: (String, CharArray, String?) -> Unit,
) {
    val context = LocalContext.current
    var renamingWorkspace by remember { mutableStateOf<Workspace?>(null) }
    var replacingTokenWorkspace by remember { mutableStateOf<Workspace?>(null) }
    var filterMenuExpanded by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text("PR Workspace", fontWeight = FontWeight.SemiBold)
                },
                actions = {
                    if (hasAvailableUpdate) {
                        IconButton(onClick = onOpenSettings) {
                            BadgedBox(badge = { Badge { Text("1") } }) {
                                Icon(Icons.Outlined.SystemUpdate, contentDescription = "Update available")
                            }
                        }
                    }
                    IconButton(onClick = onRefreshAll, enabled = !state.isRefreshing) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh all workspaces")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Outlined.Settings, contentDescription = "Settings")
                    }
                },
            )
        },
        floatingActionButton = {
            if (state.workspaces.isNotEmpty()) {
                androidx.compose.material3.FloatingActionButton(onClick = onAddWorkspace) {
                    Icon(Icons.Default.Add, contentDescription = "Add workspace")
                }
            }
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = onRefreshAll,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            if (state.workspaces.isEmpty()) {
                FirstLaunchEmptyState(
                    isSyncing = state.isRefreshing,
                    onAddWorkspace = onAddWorkspace,
                    onOpenGitHubTokenDocs = { openUrlInBrowser(context, "https://github.com/settings/personal-access-tokens/new") },
                    onOpenBitbucketTokenDocs = { openUrlInBrowser(context, "https://support.atlassian.com/bitbucket-cloud/docs/api-tokens/") },
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().testTag("home_pr_list"),
                    contentPadding = PaddingValues(bottom = 88.dp),
                ) {
                    if (state.statusBanner != null) {
                        item(key = "global_banner") {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                                shape = MaterialTheme.shapes.small,
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Outlined.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(state.statusBanner, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    TextButton(onClick = onDismissBanner) { Text("Dismiss") }
                                }
                            }
                        }
                    }

                    item(key = "ws_strip_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Workspaces (${state.workspaces.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            TextButton(onClick = onOpenSettings) { Text("Manage") }
                        }
                    }

                    item(key = "ws_strip") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(state.workspaces, key = { it.id }) { ws ->
                                WorkspaceSummaryCard(
                                    workspace = ws,
                                    assignedCount = state.workspaceAssignedCounts[ws.id] ?: 0,
                                    attentionCount = state.workspaceAttentionCounts[ws.id] ?: 0,
                                    onClick = { onOpenWorkspace(ws.id) },
                                    onRename = { renamingWorkspace = ws },
                                )
                            }
                        }
                    }

                    // Non-blocking per-workspace error/health banners
                    items(
                        items = state.workspaces.filter { it.health in setOf(WorkspaceHealth.TOKEN_EXPIRED, WorkspaceHealth.NO_PERMISSION, WorkspaceHealth.OFFLINE, WorkspaceHealth.STALE, WorkspaceHealth.ERROR) },
                        key = { "err_" + it.id },
                    ) { ws ->
                        WorkspaceHealthBanner(
                            workspace = ws,
                            onRefresh = { onRefreshWorkspace(ws.id) },
                            onReplaceToken = { replacingTokenWorkspace = ws },
                            onOpen = { onOpenWorkspace(ws.id) },
                        )
                    }

                    // Optional repository filter — never alters section priority or sort order.
                    item(key = "repo_filter") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box {
                                FilterChip(
                                    selected = state.repositoryFilter != null,
                                    onClick = { filterMenuExpanded = true },
                                    label = {
                                        Text(
                                            state.repositoryFilter ?: "Filter by repository (all)",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                                DropdownMenu(expanded = filterMenuExpanded, onDismissRequest = { filterMenuExpanded = false }) {
                                    DropdownMenuItem(
                                        text = { Text("All repositories") },
                                        onClick = { onSetRepoFilter(null); filterMenuExpanded = false },
                                    )
                                    state.repositoryOptions.forEach { repoName ->
                                        DropdownMenuItem(
                                            text = { Text(repoName) },
                                            onClick = { onSetRepoFilter(repoName); filterMenuExpanded = false },
                                        )
                                    }
                                }
                            }
                            if (state.repositoryFilter != null) {
                                TextButton(onClick = { onSetRepoFilter(null) }) { Text("Clear") }
                            }
                        }
                    }

                    // Aggregated sections in exact contract order.
                    for (section in PrSection.entries) {
                        val list = state.sections[section].orEmpty()
                        item(key = "section_${section.name}") {
                            SectionHeader(title = section.displayTitle, count = list.size)
                        }
                        if (list.isEmpty()) {
                            item(key = "empty_${section.name}") {
                                Text(
                                    text = when (section) {
                                        PrSection.NEEDS_ATTENTION -> "No pull requests waiting on your changes."
                                        PrSection.ASSIGNED_TO_ME -> "No open pull requests assigned for review."
                                        PrSection.MY_OPEN_PRS -> "No other open pull requests authored by you."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                )
                            }
                        } else {
                            items(items = list, key = { it.key }) { item ->
                                PullRequestRowCard(
                                    item = item,
                                    nowMillis = state.nowMillis,
                                    onClick = {
                                        onOpenPr(item.workspace.id, item.pr.repositoryFullName, item.pr.number)
                                    },
                                )
                            }
                        }
                    }

                    item(key = "load_more") {
                        Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            OutlinedButton(onClick = onLoadMore, enabled = !state.isLoadingMore) {
                                Text(if (state.isLoadingMore) "Loading more…" else "Load more pull requests")
                            }
                        }
                    }
                }
            }
        }
    }

    renamingWorkspace?.let { ws ->
        RenameWorkspaceDialog(
            workspace = ws,
            onDismiss = { renamingWorkspace = null },
            onConfirm = { name ->
                onRenameWorkspace(ws.id, name)
                renamingWorkspace = null
            },
        )
    }

    replacingTokenWorkspace?.let { ws ->
        ReplaceTokenDialog(
            workspace = ws,
            onDismiss = { replacingTokenWorkspace = null },
            onConfirm = { chars, email ->
                onReplaceToken(ws.id, chars, email)
                replacingTokenWorkspace = null
            },
        )
    }
}

@Composable
private fun FirstLaunchEmptyState(
    isSyncing: Boolean,
    onAddWorkspace: () -> Unit,
    onOpenGitHubTokenDocs: () -> Unit,
    onOpenBitbucketTokenDocs: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Outlined.AccountCircle,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(16.dp))
        Text("Your pull request workspace", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text(
            "Each token you add becomes an independent local workspace. PR Workspace aggregates review work directly from GitHub Cloud and Bitbucket Cloud — no backend server required.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onAddWorkspace, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Add workspace")
        }
        Spacer(Modifier.height(20.dp))
        Text("Need a token?", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = onOpenGitHubTokenDocs) { Text("Create a GitHub personal access token") }
        TextButton(onClick = onOpenBitbucketTokenDocs) { Text("Create a Bitbucket personal API token") }
        if (isSyncing) {
            Spacer(Modifier.height(8.dp))
            Text("Refreshing…", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun WorkspaceSummaryCard(
    workspace: Workspace,
    assignedCount: Int,
    attentionCount: Int,
    onClick: () -> Unit,
    onRename: () -> Unit,
) {
    val semantic = LocalSemantic
    Card(
        modifier = Modifier.width(240.dp).clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.extraSmall,
                ) {
                    Text(
                        if (workspace.provider == ProviderType.GITHUB) "GH" else "BB",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = workspace.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "Edit",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable(onClick = onRename).padding(4.dp),
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                providerLabel(workspace.provider) + " • " + workspace.accountDisplayName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            WorkspaceHealthChip(workspace.health)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (attentionCount > 0) {
                    Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = semantic.attention, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("$attentionCount attention", style = MaterialTheme.typography.labelSmall, color = semantic.attention)
                    Spacer(Modifier.width(10.dp))
                }
                Text("$assignedCount assigned", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun WorkspaceHealthBanner(
    workspace: Workspace,
    onRefresh: () -> Unit,
    onReplaceToken: () -> Unit,
    onOpen: () -> Unit,
) {
    val (title, detail) = when (workspace.health) {
        WorkspaceHealth.TOKEN_EXPIRED -> "Token expired or revoked: ${workspace.displayName}" to (workspace.lastError ?: "Replace the token to resume syncing this workspace.")
        WorkspaceHealth.NO_PERMISSION -> "Permission issue: ${workspace.displayName}" to (workspace.lastError ?: "Token scopes may be insufficient.")
        WorkspaceHealth.OFFLINE -> "Offline — showing cached data" to (workspace.displayName + " could not reach its provider.")
        WorkspaceHealth.STALE -> "Partial sync — showing stale cache for ${workspace.displayName}" to (workspace.lastError ?: "Some queues failed to refresh.")
        else -> "Sync issue: ${workspace.displayName}" to (workspace.lastError ?: "Workspace failed to refresh.")
    }
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.WarningAmber, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(4.dp))
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Row {
                if (workspace.health == WorkspaceHealth.TOKEN_EXPIRED || workspace.health == WorkspaceHealth.NO_PERMISSION) {
                    TextButton(onClick = onReplaceToken) { Text("Replace token") }
                }
                TextButton(onClick = onRefresh) { Text("Retry sync") }
                TextButton(onClick = onOpen) { Text("Open workspace") }
            }
        }
    }
}
