package com.prworkspace.app.feature.createpr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prworkspace.app.core.common.OperationState
import com.prworkspace.app.core.model.MergeabilityState
import com.prworkspace.app.core.model.ReviewerCandidate
import com.prworkspace.app.ui.theme.LocalSemantic

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreatePrScreen(
    state: CreatePrUiState,
    onBack: () -> Unit,
    onLoadMoreRepos: () -> Unit,
    onSelectRepo: (com.prworkspace.app.core.model.Repository) -> Unit,
    onSelectSource: (String) -> Unit,
    onSelectTarget: (String) -> Unit,
    onLoadMoreBranches: () -> Unit,
    onTitleChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onCloseSourceChange: (Boolean) -> Unit,
    onToggleReviewer: (ReviewerCandidate) -> Unit,
    onManualReviewerChange: (String) -> Unit,
    onAddManualReviewer: () -> Unit,
    onPreview: () -> Unit,
    onCreateDraft: () -> Unit,
    onRecheckConflicts: () -> Unit,
    onConflictAckChange: (Boolean) -> Unit,
    onPublish: () -> Unit,
    onRequestCancelDraft: () -> Unit,
    onDismissCancelDraft: () -> Unit,
    onConfirmCancelDraft: () -> Unit,
    onDiscardLocalDraft: () -> Unit,
    onClearMessages: () -> Unit,
    onPublishedNavigate: (repoFullName: String, number: Long) -> Unit,
    onPublishedConsumed: () -> Unit,
    onCancelledClose: () -> Unit,
) {
    LaunchedEffect(state.publishedPrKey) {
        val key = state.publishedPrKey
        if (key != null) {
            onPublishedConsumed()
            onPublishedNavigate(key.repositoryFullName, key.number)
        }
    }
    LaunchedEffect(state.closeScreenAfterCancel) {
        if (state.closeScreenAfterCancel) onCancelledClose()
    }

    var repoMenuOpen by remember { mutableStateOf(false) }
    var sourceMenuOpen by remember { mutableStateOf(false) }
    var targetMenuOpen by remember { mutableStateOf(false) }
    val running = state.operationState is OperationState.Running
    val draftCreated = state.draftPr != null

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Create pull request", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !running) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (state.errorMessage != null || state.bannerMessage != null) {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                    Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (state.errorMessage != null) Icons.Outlined.WarningAmber else Icons.Outlined.Info,
                            contentDescription = null,
                            tint = if (state.errorMessage != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(state.errorMessage ?: state.bannerMessage.orEmpty(), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = onClearMessages) { Text("OK") }
                    }
                }
            }

            if (running) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }

            // 1. Repository & branches
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("Repository and branches", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Box {
                        OutlinedButton(onClick = { repoMenuOpen = true }, enabled = !draftCreated, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                state.selectedRepo?.fullName ?: "Select repository *",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        DropdownMenu(
                            expanded = repoMenuOpen,
                            onDismissRequest = { repoMenuOpen = false },
                            modifier = Modifier.heightIn(max = 340.dp),
                        ) {
                            state.repos.forEach { repo ->
                                DropdownMenuItem(
                                    text = { Text(repo.fullName + (if (repo.isPrivate) " (private)" else "")) },
                                    onClick = { onSelectRepo(repo); repoMenuOpen = false },
                                )
                            }
                            if (state.reposHasNext) {
                                DropdownMenuItem(
                                    text = { Text(if (state.reposLoading) "Loading…" else "Load more repositories…") },
                                    enabled = !state.reposLoading,
                                    onClick = { onLoadMoreRepos() },
                                )
                            }
                        }
                    }
                    if (state.branchesLoading && state.branches.isEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) {
                            Text("Source branch", style = MaterialTheme.typography.labelSmall)
                            OutlinedButton(onClick = { sourceMenuOpen = true }, enabled = !draftCreated && state.branches.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                                Text(state.sourceBranch ?: "Choose", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            DropdownMenu(expanded = sourceMenuOpen, onDismissRequest = { sourceMenuOpen = false }, modifier = Modifier.heightIn(max = 300.dp)) {
                                state.branches.forEach { b ->
                                    DropdownMenuItem(text = { Text(b.name) }, onClick = { onSelectSource(b.name); sourceMenuOpen = false })
                                }
                                if (state.branchesHasNext) {
                                    DropdownMenuItem(text = { Text("Load more branches…") }, onClick = { onLoadMoreBranches() })
                                }
                            }
                        }
                        Text("→", modifier = Modifier.align(Alignment.CenterVertically).padding(top = 16.dp))
                        Box(Modifier.weight(1f)) {
                            Text("Target branch", style = MaterialTheme.typography.labelSmall)
                            OutlinedButton(onClick = { targetMenuOpen = true }, enabled = !draftCreated && state.branches.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                                Text(state.targetBranch ?: "Choose", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            DropdownMenu(expanded = targetMenuOpen, onDismissRequest = { targetMenuOpen = false }, modifier = Modifier.heightIn(max = 300.dp)) {
                                state.branches.forEach { b ->
                                    DropdownMenuItem(text = { Text(b.name) }, onClick = { onSelectTarget(b.name); targetMenuOpen = false })
                                }
                            }
                        }
                    }
                }
            }

            // 2. Reviewers
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("Reviewers", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (state.isGithub) "Choose from repository users or enter a GitHub username."
                        else "Choose workspace members or enter a Bitbucket account UUID (reviewers assigned by UUID).",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.selectedReviewers.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        state.selectedReviewers.forEach { r ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(r.displayName, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                TextButton(onClick = { onToggleReviewer(r) }, enabled = !draftCreated) { Text("Remove") }
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    ReviewerDropdown(
                        candidates = state.reviewerCandidates,
                        selectedIds = state.selectedReviewers.map { it.id }.toSet(),
                        onToggle = onToggleReviewer,
                        enabled = !draftCreated,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = state.manualReviewerInput,
                            onValueChange = onManualReviewerChange,
                            label = { Text(if (state.isGithub) "GitHub username" else "Reviewer UUID") },
                            singleLine = true,
                            enabled = !draftCreated,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(onClick = onAddManualReviewer, enabled = state.manualReviewerInput.isNotBlank() && !draftCreated) {
                            Text("Add")
                        }
                    }
                }
            }

            // 3. Title & description
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    OutlinedTextField(
                        value = state.title,
                        onValueChange = onTitleChange,
                        label = { Text("Title *") },
                        singleLine = true,
                        enabled = !draftCreated,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = state.description,
                        onValueChange = onDescriptionChange,
                        label = { Text("Description (Markdown)") },
                        minLines = 4,
                        enabled = !draftCreated,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Close source branch after merge", style = MaterialTheme.typography.bodySmall)
                        Switch(checked = state.closeSourceBranch, onCheckedChange = onCloseSourceChange, enabled = !draftCreated)
                    }
                    if (!draftCreated && (state.title.isNotBlank() || state.description.isNotBlank())) {
                        TextButton(onClick = onDiscardLocalDraft) { Text("Clear local unsent draft") }
                    } else if (!draftCreated) {
                        Text("Unsent title/description drafts are saved locally on this device (never tokens).", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            // 4. Read-only compare preview (never creates a PR)
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("Change preview", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text("Read-only branch comparison — never creates a pull request on the provider.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onPreview, enabled = !state.compareLoading && !running && !draftCreated, modifier = Modifier.fillMaxWidth()) {
                        Text(if (state.compareLoading) "Comparing branches…" else "Preview changes")
                    }
                    state.compareError?.let {
                        Spacer(Modifier.height(6.dp))
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    state.compareResult?.let { compare ->
                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Status: ${compare.status}  •  ahead by ${compare.aheadBy?.toString() ?: "?"}  •  behind by ${compare.behindBy?.toString() ?: "?"}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            "${compare.files.size} changed file(s) previewed, ${compare.commits.size} commit(s) previewed",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        compare.note?.let {
                            Spacer(Modifier.height(4.dp))
                            Text(it, style = MaterialTheme.typography.labelSmall, color = LocalSemantic.attention)
                        }
                        if (compare.filesTruncated) {
                            Text("File list truncated by provider compare limits — not complete.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        }
                        Spacer(Modifier.height(6.dp))
                        compare.files.take(15).forEach { f ->
                            Text("• ${f.path} (+${f.additions}/−${f.deletions})", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (compare.files.size > 15) {
                            Text("… and ${compare.files.size - 15} more files", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            // 5. Explicit draft & conflict preview
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("Conflict check & publish", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))

                    if (!draftCreated) {
                        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
                            Text(
                                "To get provider-computed merge conflicts before publishing, PR Workspace must create a visible draft pull request on the provider. It stays a draft (not open for review notifications) until you tap \"Open pull request\" below. Cancelling a draft closes/declines it on the provider — providers cannot erase PR history.",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = onCreateDraft,
                            enabled = !running,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Create draft & check conflicts")
                        }
                    } else {
                        val draft = state.draftPr!!
                        Text("Draft created: ${draft.repositoryFullName} #${draft.number}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text("${draft.sourceBranch} → ${draft.targetBranch}", style = MaterialTheme.typography.bodySmall)
                        state.draftWarning?.let {
                            Spacer(Modifier.height(4.dp))
                            Text(it, style = MaterialTheme.typography.bodySmall, color = LocalSemantic.attention)
                        }
                        Spacer(Modifier.height(10.dp))

                        when (val m = state.mergeability) {
                            null -> Text("Conflict status not checked yet.", style = MaterialTheme.typography.bodySmall)
                            else -> {
                                if (state.mergeabilityChecking || m.state == MergeabilityState.CHECKING) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        CircularProgressIndicator(modifier = Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(8.dp))
                                        Text("Checking conflicts on provider… status unknown while pending", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                                    }
                                } else {
                                    val (icon, color, headline) = when (m.state) {
                                        MergeabilityState.READY -> Triple(Icons.Outlined.CheckCircle, LocalSemantic.success, "Ready — provider reports clean merge (no Git conflicts)")
                                        MergeabilityState.CONFLICTED -> Triple(Icons.Outlined.WarningAmber, MaterialTheme.colorScheme.error, "Conflicts — Git merge conflicts detected")
                                        MergeabilityState.BLOCKED -> Triple(Icons.Outlined.WarningAmber, LocalSemantic.attention, "No Git conflicts, but blocked by repository rules/reviews")
                                        MergeabilityState.CHECKING -> Triple(Icons.Outlined.Info, MaterialTheme.colorScheme.primary, "Checking…")
                                        MergeabilityState.UNKNOWN -> Triple(Icons.Outlined.WarningAmber, LocalSemantic.attention, "Conflict status unknown — not assumed conflict-free")
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(icon, contentDescription = null, tint = color)
                                        Spacer(Modifier.width(8.dp))
                                        Text(headline, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = color)
                                    }
                                }
                                if (m.blockers.isNotEmpty() && !state.mergeabilityChecking) {
                                    Spacer(Modifier.height(4.dp))
                                    m.blockers.take(6).forEach { b ->
                                        Text("• $b", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                if (m.conflictedPaths.isNotEmpty()) {
                                    Spacer(Modifier.height(4.dp))
                                    Text("Conflicted files: " + m.conflictedPaths.take(8).joinToString(", "), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }

                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = onRecheckConflicts, enabled = !state.mergeabilityChecking && !running, modifier = Modifier.fillMaxWidth()) {
                            Text("Re-check conflict status")
                        }

                        val hasConflicts = state.mergeability?.state == MergeabilityState.CONFLICTED
                        if (hasConflicts) {
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = state.conflictAcknowledged, onCheckedChange = onConflictAckChange)
                                Text("I understand conflicts exist and still want to open this pull request for review", style = MaterialTheme.typography.bodySmall)
                            }
                        }

                        if (state.mergeability?.state == MergeabilityState.UNKNOWN || state.mergeability?.state == MergeabilityState.CHECKING) {
                            Spacer(Modifier.height(4.dp))
                            Text("Conflict status is not confirmed. You can still open the PR or wait and re-check.", style = MaterialTheme.typography.labelSmall, color = LocalSemantic.attention)
                        }

                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = onPublish,
                            enabled = !running && !state.mergeabilityChecking && (!hasConflicts || state.conflictAcknowledged),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Open pull request")
                        }
                        Spacer(Modifier.height(6.dp))
                        TextButton(onClick = onRequestCancelDraft, enabled = !running, modifier = Modifier.fillMaxWidth()) {
                            Text("Cancel draft (close on provider)", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }

    if (state.showCancelConfirm && state.draftPr != null) {
        AlertDialog(
            onDismissRequest = onDismissCancelDraft,
            title = { Text("Cancel and close draft #${state.draftPr!!.number}?") },
            text = {
                Text(
                    "This closes (GitHub) or declines (Bitbucket) draft \"${state.draftPr!!.title}\" on ${state.draftPr!!.repositoryFullName}. Providers do not offer a true 'delete PR and erase history' operation — the closed/declined PR will remain visible in provider history."
                )
            },
            confirmButton = {
                TextButton(onClick = onConfirmCancelDraft, enabled = !running) {
                    Text("Close draft on provider", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = onDismissCancelDraft, enabled = !running) { Text("Keep draft") } },
        )
    }
}

@Composable
private fun ReviewerDropdown(
    candidates: List<ReviewerCandidate>,
    selectedIds: Set<String>,
    onToggle: (ReviewerCandidate) -> Unit,
    enabled: Boolean,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = enabled) {
            Text(if (candidates.isEmpty()) "Select reviewers" else "Pick from ${candidates.size} people")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 300.dp)) {
            if (candidates.isEmpty()) {
                DropdownMenuItem(text = { Text("No list available — use field below") }, enabled = false, onClick = {})
            }
            candidates.forEach { c ->
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = selectedIds.contains(c.id), onCheckedChange = null)
                            Spacer(Modifier.width(6.dp))
                            Text(c.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    onClick = { onToggle(c) },
                )
            }
        }
    }
}
