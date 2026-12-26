package com.prworkspace.app.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.ui.components.providerLabel
import com.prworkspace.app.ui.theme.ThemeMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    updateState: com.prworkspace.app.feature.settings.UpdateUiState,
    onBack: () -> Unit,
    onAddWorkspace: () -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetLineWrap: (Boolean) -> Unit,
    onSetPeriodicRefresh: (Boolean) -> Unit,
    onRename: (String, String) -> Unit,
    onToggleEnabled: (String, Boolean) -> Unit,
    onReplaceToken: (String, CharArray, String?) -> Unit,
    onRemove: (String) -> Unit,
    onCheckForUpdate: () -> Unit,
    onOpenUpdatePrompt: () -> Unit,
    onDismissMessage: () -> Unit,
    onGetDiagnostics: () -> String,
) {
    var renaming by remember { mutableStateOf<Workspace?>(null) }
    var replacing by remember { mutableStateOf<Workspace?>(null) }
    var removing by remember { mutableStateOf<Workspace?>(null) }
    var copiedNotice by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val ctx = androidx.compose.ui.platform.LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (state.message != null) {
                item("settings_msg") {
                    Card {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(state.message, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = onDismissMessage) { Text("OK") }
                        }
                    }
                }
            }

            item("workspaces_header") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Workspaces", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Button(onClick = onAddWorkspace) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.width(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add")
                    }
                }
            }

            if (state.workspaces.isEmpty()) {
                item("no_ws") {
                    Text("No workspaces yet. Each added token becomes an independent workspace.", style = MaterialTheme.typography.bodySmall)
                }
            }

            items(state.workspaces, key = { it.id }) { ws ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(ws.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${providerLabel(ws.provider)} • ${ws.accountDisplayName} • ${ws.authKind.name}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Enabled", style = MaterialTheme.typography.bodyMedium)
                            Switch(checked = ws.enabled, onCheckedChange = { onToggleEnabled(ws.id, it) })
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(onClick = { renaming = ws }) { Text("Rename") }
                            TextButton(onClick = { replacing = ws }) { Text("Replace token") }
                            TextButton(onClick = { removing = ws }) {
                                Text("Remove", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }

            item("appearance") {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("Appearance & background refresh", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = state.themeMode == ThemeMode.SYSTEM, onClick = { onSetThemeMode(ThemeMode.SYSTEM) }, label = { Text("System") })
                            FilterChip(selected = state.themeMode == ThemeMode.LIGHT, onClick = { onSetThemeMode(ThemeMode.LIGHT) }, label = { Text("Light") })
                            FilterChip(selected = state.themeMode == ThemeMode.DARK, onClick = { onSetThemeMode(ThemeMode.DARK) }, label = { Text("Dark") })
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Wrap long diff lines", style = MaterialTheme.typography.bodyMedium)
                                Text("Off preserves line alignment for review.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = state.lineWrap, onCheckedChange = onSetLineWrap)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Periodic background refresh", style = MaterialTheme.typography.bodyMedium)
                                Text("Optional bounded refresh every ~6 hours via WorkManager.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = state.periodicRefreshEnabled, onCheckedChange = onSetPeriodicRefresh)
                        }
                    }
                }
            }

            item("updates") {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("App updates", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text("Installed: ${updateState.installedVersionLabel}", style = MaterialTheme.typography.bodySmall)
                        Text(
                            "Checks public GitHub releases anonymously at most every 6 hours on launch. Updates never install silently — Android will ask for confirmation.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        updateState.statusMessage?.let { msg ->
                            Spacer(Modifier.height(6.dp))
                            Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = onCheckForUpdate, enabled = !updateState.isChecking) {
                                Icon(Icons.Outlined.SystemUpdate, contentDescription = null, modifier = Modifier.width(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (updateState.isChecking) "Checking…" else "Check for update")
                            }
                            if (updateState.availableUpdate != null) {
                                TextButton(onClick = onOpenUpdatePrompt) { Text("Update info") }
                            }
                        }
                    }
                }
            }

            item("diagnostics") {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("Diagnostics (sanitized)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Local diagnostics without tokens or credentials. Use this to share error details safely.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = {
                            clipboard.setText(AnnotatedString(onGetDiagnostics()))
                            copiedNotice = true
                        }) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.width(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy sanitized details")
                        }
                        if (copiedNotice) {
                            Spacer(Modifier.height(4.dp))
                            Text("Copied to clipboard.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }

            item("provider_docs") {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("Provider token setup help", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        TextButton(onClick = { openUrlInBrowser(ctx, "https://github.com/settings/personal-access-tokens/new") }) {
                            Text("GitHub: fine-grained tokens")
                        }
                        TextButton(onClick = { openUrlInBrowser(ctx, "https://bitbucket.org/account/settings/api-tokens/") }) {
                            Text("Bitbucket: personal API tokens")
                        }
                    }
                }
            }
        }
    }

    renaming?.let { ws ->
        RenameWorkspaceDialog(ws, onDismiss = { renaming = null }, onConfirm = { onRename(ws.id, it); renaming = null })
    }
    replacing?.let { ws ->
        ReplaceTokenDialog(ws, onDismiss = { replacing = null }, onConfirm = { c, e -> onReplaceToken(ws.id, c, e); replacing = null })
    }
    removing?.let { ws ->
        ConfirmRemoveWorkspaceDialog(ws, onDismiss = { removing = null }, onConfirm = { onRemove(ws.id); removing = null })
    }
}
