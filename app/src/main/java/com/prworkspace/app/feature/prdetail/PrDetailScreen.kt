package com.prworkspace.app.feature.prdetail

import android.content.Intent
import androidx.activity.compose.BackHandler
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prworkspace.app.core.common.OperationState
import kotlinx.coroutines.flow.distinctUntilChanged
import com.prworkspace.app.core.common.RelativeTime
import com.prworkspace.app.core.model.ChangedFile
import com.prworkspace.app.core.model.Comment
import com.prworkspace.app.core.model.DiffLine
import com.prworkspace.app.core.model.DiffLineKind
import com.prworkspace.app.core.model.FileDiffState
import com.prworkspace.app.core.model.InlineSide
import com.prworkspace.app.core.model.InlineTarget
import com.prworkspace.app.core.model.MergeStrategy
import com.prworkspace.app.core.model.MergeabilityState
import com.prworkspace.app.core.model.ReviewEventState
import com.prworkspace.app.domain.pr.InlineCommentThread
import com.prworkspace.app.domain.pr.InlineCommentThreads
import com.prworkspace.app.feature.settings.openUrlInBrowser
import com.prworkspace.app.ui.theme.LocalSemantic

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun PrDetailScreen(
    state: PrDetailUiState,
    lineWrap: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onSelectTab: (PrDetailTab) -> Unit,
    onCommentDraftChange: (String) -> Unit,
    onPostComment: () -> Unit,
    onLoadMoreFiles: () -> Unit,
    onOpenFile: (ChangedFile) -> Unit,
    onCloseSelectedFile: () -> Unit,
    onRetryFileDiff: (ChangedFile) -> Unit,
    onShowMoreLines: (String) -> Unit,
    onExtendBudget: () -> Unit,
    onOpenInlineComment: (InlineTarget, String) -> Unit,
    onUpdateInlineBody: (String) -> Unit,
    onDismissInlineDialog: () -> Unit,
    onSubmitInlineComment: () -> Unit,
    onLoadMoreCommits: () -> Unit,
    onApprove: () -> Unit,
    onRequestChanges: () -> Unit,
    onUpdateReviewBody: (String) -> Unit,
    onDismissReviewDialog: () -> Unit,
    onConfirmReviewAction: () -> Unit,
    onOpenMergeDialog: (MergeStrategy) -> Unit,
    onUpdateMergeStrategy: (MergeStrategy) -> Unit,
    onUpdateMergeMessage: (String) -> Unit,
    onUpdateCloseSourceBranch: (Boolean) -> Unit,
    onDismissMergeDialog: () -> Unit,
    onConfirmMerge: () -> Unit,
    onRequestUpdateBranch: () -> Unit,
    onDismissUpdateBranchConfirm: () -> Unit,
    onConfirmUpdateBranch: () -> Unit,
    onClearActionFeedback: () -> Unit,
    onClearExternalUrl: () -> Unit,
    onRequestClosePr: () -> Unit = {},
    onDismissClosePrConfirm: () -> Unit = {},
    onConfirmClosePr: () -> Unit = {},
    onOpenInlineThread: (InlineCommentThread) -> Unit = {},
    onInlineScrollHandled: () -> Unit = {},
) {
    val context = LocalContext.current
    val details = state.details
    val pagerState = rememberPagerState(initialPage = state.selectedTab.ordinal, pageCount = { PrDetailTab.entries.size })
    val latestSelectedTab by rememberUpdatedState(state.selectedTab)

    BackHandler(enabled = state.selectedTab == PrDetailTab.FILES && state.selectedFilePath != null) {
        onCloseSelectedFile()
    }

    // Swipe between tabs -> sync ViewModel selectedTab (and lazy-load files when Files becomes current).
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }
            .distinctUntilChanged()
            .collect { page ->
                if (page != latestSelectedTab.ordinal) {
                    onSelectTab(PrDetailTab.entries[page])
                }
            }
    }

    // Tab tap or programmatic change -> animate pager to that page (never fight an in-progress swipe).
    LaunchedEffect(state.selectedTab, pagerState) {
        if (!pagerState.isScrollInProgress && pagerState.currentPage != state.selectedTab.ordinal) {
            pagerState.animateScrollToPage(state.selectedTab.ordinal)
        }
    }

    LaunchedEffect(state.externalUrlToOpen) {
        val url = state.externalUrlToOpen
        if (url != null) {
            openUrlInBrowser(context, url)
            onClearExternalUrl()
        }
    }

    val viewingFilePath = if (state.selectedTab == PrDetailTab.FILES) state.selectedFilePath else null

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            if (viewingFilePath != null) viewingFilePath.substringAfterLast('/')
                            else details?.let { "${it.pr.repositoryFullName} #${it.pr.number}" } ?: "Pull request",
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (details != null) {
                            Text(
                                details.pr.title,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { if (viewingFilePath != null) onCloseSelectedFile() else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh pull request")
                    }
                    details?.let { d ->
                        IconButton(onClick = { openUrlInBrowser(context, d.pr.htmlUrl) }) {
                            Icon(Icons.Outlined.OpenInNew, contentDescription = "Open in provider")
                        }
                    }
                },
            )
        },
        bottomBar = {
            Column {
                HorizontalDivider()
                if (state.actionState is OperationState.Running) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.width(14.dp).height(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Working on provider — duplicate actions disabled…", style = MaterialTheme.typography.labelSmall)
                    }
                }

                if (state.actionFeedback != null) {
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Info, contentDescription = null, modifier = Modifier.width(16.dp).height(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(state.actionFeedback, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = onClearActionFeedback) { Text("Dismiss") }
                        }
                    }
                }

                val caps = details?.capabilities
                val running = state.actionState is OperationState.Running
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    OutlinedButton(onClick = { onSelectTab(PrDetailTab.CONVERSATION) }, enabled = !running) { Text("Comment") }
                    OutlinedButton(onClick = onApprove, enabled = !running && (caps?.canApprove != false)) { Text("Approve") }
                    OutlinedButton(onClick = onRequestChanges, enabled = !running && (caps?.canRequestChanges != false)) { Text("Request changes") }
                    Button(onClick = { onOpenMergeDialog(MergeStrategy.MERGE_COMMIT) }, enabled = !running) { Text("Merge") }
                    OutlinedButton(onClick = { onOpenMergeDialog(MergeStrategy.SQUASH) }, enabled = !running && (caps?.canSquash != false)) { Text("Squash and merge") }
                    UpdateBranchButton(state, onRequestUpdateBranch, running)
                    if (details?.pr?.isOpen == true) {
                        OutlinedButton(
                            onClick = onRequestClosePr,
                            enabled = !running,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.testTag("close_pr_button"),
                        ) { Text("Close PR") }
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            TabRow(selectedTabIndex = pagerState.currentPage) {
                PrDetailTab.entries.forEach { tab ->
                    Tab(
                        selected = pagerState.currentPage == tab.ordinal,
                        onClick = { onSelectTab(tab) },
                        text = { Text(tab.title, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }

            if (state.isStale || state.errorMessage != null) {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                    Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.WarningAmber, contentDescription = null, modifier = Modifier.width(16.dp).height(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            state.errorMessage ?: "Showing cached details (offline or not yet synced).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onRefresh) { Text("Retry") }
                    }
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    details == null && state.isLoading -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                    details == null -> {
                        Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Text(state.errorMessage ?: "Could not load this pull request.", style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(12.dp))
                            Button(onClick = onRefresh) { Text("Retry") }
                        }
                    }
                    else -> {
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize().testTag("pr_detail_pager"),
                            beyondViewportPageCount = 1,
                        ) { page ->
                            when (PrDetailTab.entries[page]) {
                                PrDetailTab.CONVERSATION -> {
                                    ConversationTab(
                                        state = state,
                                        nowMillis = System.currentTimeMillis(),
                                        onCommentDraftChange = onCommentDraftChange,
                                        onPostComment = onPostComment,
                                        onOpenInlineThread = onOpenInlineThread,
                                    )
                                }
                                PrDetailTab.FILES -> {
                                    if (state.selectedFilePath == null) {
                                        FilesListTab(state = state, onOpenFile = onOpenFile, onLoadMoreFiles = onLoadMoreFiles)
                                    } else {
                                        val file = state.files.firstOrNull { it.path == state.selectedFilePath }
                                        val selectedPath = state.selectedFilePath!!
                                        val fileThreads = remember(details.inlineComments, selectedPath, file?.previousPath) {
                                            InlineCommentThreads.group(details.inlineComments).filter { t ->
                                                t.anchorPath == selectedPath ||
                                                    (file?.previousPath != null && t.anchorPath == file.previousPath)
                                            }
                                        }
                                        FileDiffTab(
                                            filePath = selectedPath,
                                            file = file,
                                            diffState = state.fileDiffs[selectedPath] ?: FileDiffState.NotLoaded,
                                            renderedCount = state.renderedLineCounts[selectedPath] ?: 1000,
                                            threads = fileThreads,
                                            highlightedInlineThreadId = state.highlightedInlineThreadId,
                                            scrollToInlineThreadId = state.scrollToInlineThreadId,
                                            onInlineScrollHandled = onInlineScrollHandled,
                                            supportsInline = details.capabilities.supportsInlineComments,
                                            lineWrap = lineWrap,
                                            state = state,
                                            onBackToFiles = onCloseSelectedFile,
                                            onRetry = { if (file != null) onRetryFileDiff(file) },
                                            onShowMoreLines = { onShowMoreLines(selectedPath) },
                                            onExtendBudget = onExtendBudget,
                                            onOpenInlineComment = onOpenInlineComment,
                                        )
                                    }
                                }
                                PrDetailTab.COMMITS -> {
                                    CommitsTab(state = state, onLoadMore = onLoadMoreCommits)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Inline comment composer dialog
    state.inlineTarget?.let { target ->
        AlertDialog(
            onDismissRequest = onDismissInlineDialog,
            title = { Text("Inline comment") },
            text = {
                Column {
                    Text(
                        "${target.path}\nLine ${target.line} (${if (target.side == InlineSide.NEW) "new/right side" else "old/left side"})",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(6.dp))
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                        Text(state.inlineLineText, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), modifier = Modifier.padding(8.dp), maxLines = 4, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = state.inlineBody,
                        onValueChange = onUpdateInlineBody,
                        label = { Text("Comment") },
                        minLines = 3,
                        enabled = !state.isPostingInline,
                    )
                    state.inlineError?.let {
                        Spacer(Modifier.height(6.dp))
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onSubmitInlineComment, enabled = !state.isPostingInline && state.inlineBody.isNotBlank()) {
                    Text(if (state.isPostingInline) "Posting…" else "Post inline comment")
                }
            },
            dismissButton = { TextButton(onClick = onDismissInlineDialog, enabled = !state.isPostingInline) { Text("Cancel") } },
        )
    }

    // Approve / Request changes dialog with identity
    state.reviewDialogMode?.let { mode ->
        val pr = details?.pr
        val running = state.actionState is OperationState.Running
        AlertDialog(
            onDismissRequest = onDismissReviewDialog,
            title = { Text(if (mode == ReviewDialogMode.APPROVE) "Approve pull request" else "Request changes") },
            text = {
                Column {
                    if (pr != null) {
                        Text("${pr.repositoryFullName} #${pr.number}\n${pr.title}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(8.dp))
                    }
                    OutlinedTextField(
                        value = state.reviewBody,
                        onValueChange = onUpdateReviewBody,
                        label = { Text(if (mode == ReviewDialogMode.APPROVE) "Approval note (optional)" else "Summary of requested changes (optional)") },
                        minLines = 3,
                        enabled = !running,
                    )
                    if (mode == ReviewDialogMode.REQUEST_CHANGES) {
                        Spacer(Modifier.height(6.dp))
                        Text("The author will see this PR move to 'Needs attention' until you approve or resolve it.", style = MaterialTheme.typography.labelSmall)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onConfirmReviewAction, enabled = !running) {
                    Text(if (mode == ReviewDialogMode.APPROVE) "Approve" else "Request changes")
                }
            },
            dismissButton = { TextButton(onClick = onDismissReviewDialog, enabled = !running) { Text("Cancel") } },
        )
    }

    // Merge confirmation dialog
    if (state.showMergeDialog && details != null) {
        val pr = details.pr
        val caps = details.capabilities
        val running = state.actionState is OperationState.Running
        val chosenAllowed = if (state.mergeStrategy == MergeStrategy.MERGE_COMMIT) caps.canMerge else caps.canSquash
        val blockedReason = caps.mergeBlockedReason

        AlertDialog(
            onDismissRequest = onDismissMergeDialog,
            title = { Text(if (state.mergeStrategy == MergeStrategy.MERGE_COMMIT) "Merge pull request" else "Squash and merge") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("${pr.repositoryFullName} #${pr.number}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(pr.title, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    Text("Expected head SHA:", style = MaterialTheme.typography.labelSmall)
                    SelectionContainer {
                        Text(pr.sourceSha ?: "unknown (refresh PR)", style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Allowed merge strategies", style = MaterialTheme.typography.labelMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth().height(44.dp).selectable(
                            selected = state.mergeStrategy == MergeStrategy.MERGE_COMMIT,
                            onClick = { onUpdateMergeStrategy(MergeStrategy.MERGE_COMMIT) },
                            enabled = caps.canMerge && !running,
                            role = androidx.compose.ui.semantics.Role.RadioButton,
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = state.mergeStrategy == MergeStrategy.MERGE_COMMIT, onClick = null, enabled = caps.canMerge)
                        Spacer(Modifier.width(6.dp))
                        Text("Merge commit", color = if (caps.canMerge) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().height(44.dp).selectable(
                            selected = state.mergeStrategy == MergeStrategy.SQUASH,
                            onClick = { onUpdateMergeStrategy(MergeStrategy.SQUASH) },
                            enabled = caps.canSquash && !running,
                            role = androidx.compose.ui.semantics.Role.RadioButton,
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = state.mergeStrategy == MergeStrategy.SQUASH, onClick = null, enabled = caps.canSquash)
                        Spacer(Modifier.width(6.dp))
                        Text("Squash and merge", color = if (caps.canSquash) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = state.mergeMessage,
                        onValueChange = onUpdateMergeMessage,
                        label = { Text("Commit message (optional)") },
                        enabled = !running,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = state.closeSourceBranch, onCheckedChange = onUpdateCloseSourceBranch, enabled = !running)
                        Text("Close/delete source branch after merge", style = MaterialTheme.typography.bodySmall)
                    }
                    blockedReason?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (!chosenAllowed) {
                        Text("Selected strategy is not allowed by repository settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (state.actionFeedback != null && !running) {
                        Spacer(Modifier.height(6.dp))
                        Text(state.actionFeedback, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = onConfirmMerge,
                    enabled = !running && chosenAllowed && blockedReason == null && pr.isOpen && !pr.isDraft,
                ) {
                    Text(if (state.mergeStrategy == MergeStrategy.MERGE_COMMIT) "Confirm merge" else "Confirm squash")
                }
            },
            dismissButton = { TextButton(onClick = onDismissMergeDialog, enabled = !running) { Text("Cancel") } },
        )
    }

    // Update branch / Bitbucket Sync now confirmation
    if (state.showUpdateBranchConfirm && details != null) {
        val canInApp = details.capabilities.canUpdateBranchInApp
        AlertDialog(
            onDismissRequest = onDismissUpdateBranchConfirm,
            title = { Text(if (canInApp) "Update source branch" else "Sync branch in Bitbucket") },
            text = {
                Column {
                    Text("${details.pr.repositoryFullName} #${details.pr.number}", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    if (canInApp) {
                        Text("GitHub will merge target branch '${details.pr.targetBranch}' into source branch '${details.pr.sourceBranch}' via GitHub's update-branch API. If GitHub returns a conflict or changed head SHA, we'll refresh instead of retrying blindly.")
                    } else {
                        Text("Bitbucket does not provide a public API for branch sync. This opens the pull request in Bitbucket's web UI, where you can use the native \"Sync now\" button on the source branch. Nothing is changed until you confirm in Bitbucket.")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onConfirmUpdateBranch, enabled = state.actionState !is OperationState.Running) {
                    Text(if (canInApp) "Update branch" else "Open Bitbucket for Sync now")
                }
            },
            dismissButton = { TextButton(onClick = onDismissUpdateBranchConfirm) { Text("Cancel") } },
        )
    }

    // Close PR confirmation dialog
    if (state.showClosePrConfirm && details != null) {
        val pr = details.pr
        val running = state.actionState is OperationState.Running
        AlertDialog(
            onDismissRequest = onDismissClosePrConfirm,
            title = { Text("Close pull request #${pr.number}?") },
            text = {
                Column {
                    Text("${pr.repositoryFullName} #${pr.number}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    Text(pr.title, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "This closes (or on Bitbucket declines) the pull request on the provider without merging. The source branch '${pr.sourceBranch}' is kept.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (state.actionFeedback != null && !running) {
                        Spacer(Modifier.height(6.dp))
                        Text(state.actionFeedback, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmClosePr,
                    enabled = !running && pr.isOpen,
                    modifier = Modifier.testTag("confirm_close_pr_button"),
                ) {
                    Text(if (running) "Closing…" else "Close PR", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = onDismissClosePrConfirm, enabled = !running) { Text("Cancel") } },
        )
    }
}

@Composable
private fun UpdateBranchButton(state: PrDetailUiState, onClick: () -> Unit, running: Boolean) {
    val isGithub = state.details?.capabilities?.canUpdateBranchInApp ?: true
    OutlinedButton(onClick = onClick, enabled = !running) {
        Text(if (isGithub) "Update branch" else "Sync now")
    }
}

@Composable
private fun ConversationTab(
    state: PrDetailUiState,
    nowMillis: Long,
    onCommentDraftChange: (String) -> Unit,
    onPostComment: () -> Unit,
    onOpenInlineThread: (InlineCommentThread) -> Unit,
) {
    val details = state.details ?: return
    val pr = details.pr

    data class TimelineEntry(
        val timestamp: Long,
        val kind: String,
        val comment: Comment? = null,
        val review: com.prworkspace.app.core.model.ReviewEvent? = null,
        val inlineThread: InlineCommentThread? = null,
    )

    val inlineThreads = remember(details.inlineComments) { InlineCommentThreads.group(details.inlineComments) }
    val timeline = mutableListOf<TimelineEntry>()
    details.comments.forEach { timeline.add(TimelineEntry(it.createdAt, "general", comment = it)) }
    details.reviews.filter { !it.body.isNullOrBlank() }.forEach { timeline.add(TimelineEntry(it.submittedAt, "review", review = it)) }
    inlineThreads.forEach { timeline.add(TimelineEntry(it.root.createdAt, "inline", inlineThread = it)) }
    timeline.sortBy { it.timestamp }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "pr_meta_card") {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(pr.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "${pr.sourceBranch} → ${pr.targetBranch}  •  by ${pr.authorLogin}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("State: ${pr.state.name}", style = MaterialTheme.typography.labelSmall)
                        if (pr.isDraft) Text("DRAFT", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text(
                            when (pr.mergeability) {
                                MergeabilityState.CONFLICTED -> "Conflicts detected"
                                MergeabilityState.READY -> "Mergeable (no Git conflicts)"
                                MergeabilityState.CHECKING -> "Conflict check pending"
                                MergeabilityState.BLOCKED -> "Blocked by rules/reviews"
                                MergeabilityState.UNKNOWN -> "Mergeability unknown"
                            },
                            style = MaterialTheme.typography.labelSmall,
                        )
                        pr.reviewSummary?.let { rs ->
                            Text("Approvals: ${rs.approvals} • Changes req: ${rs.changesRequested}", style = MaterialTheme.typography.labelSmall)
                        }
                        pr.checkSummary?.let { cs ->
                            Text("Commit status: ${cs.state}", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (pr.mergeability == MergeabilityState.CONFLICTED) {
                        Spacer(Modifier.height(6.dp))
                        Text("This branch has merge conflicts with ${pr.targetBranch}. Update the branch or resolve conflicts before merging.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (!pr.description.isNullOrBlank()) {
                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(8.dp))
                        SafeMarkdownView(pr.description!!)
                    }
                }
            }
        }

        item(key = "conversation_header") {
            Column {
                Text("Conversation (${timeline.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                if (inlineThreads.isNotEmpty()) {
                    Text(
                        "Includes ${inlineThreads.size} inline review thread${if (inlineThreads.size == 1) "" else "s"} (${details.inlineComments.size} comment${if (details.inlineComments.size == 1) "" else "s"})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        items(
            items = timeline,
            key = { entry ->
                when (entry.kind) {
                    "review" -> "rev_" + entry.review?.id
                    "inline" -> "inline_" + entry.inlineThread?.root?.id
                    else -> "com_" + entry.comment?.id
                }
            },
        ) { entry ->
            if (entry.inlineThread != null) {
                val thread = entry.inlineThread
                InlineCommentThreadCard(
                    thread = thread,
                    nowMillis = nowMillis,
                    showHunk = true,
                    showLocation = true,
                    highlighted = false,
                    tagPrefix = "conversation_inline_thread",
                    onOpenInDiff = { onOpenInlineThread(thread) },
                    providerUrl = providerCommentUrl(pr.htmlUrl, thread.root),
                )
            } else {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(entry.comment?.authorName ?: entry.review?.reviewerLogin.orEmpty(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            Text(RelativeTime.format(entry.timestamp, nowMillis), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (entry.review != null) {
                            Spacer(Modifier.height(4.dp))
                            val label = when (entry.review.state) {
                                ReviewEventState.APPROVED -> "Approved these changes"
                                ReviewEventState.CHANGES_REQUESTED -> "Requested changes"
                                ReviewEventState.COMMENTED -> "Reviewed (commented)"
                                ReviewEventState.DISMISSED -> "Dismissed review"
                                ReviewEventState.PENDING -> "Pending review"
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    if (entry.review.state == ReviewEventState.CHANGES_REQUESTED) Icons.Outlined.WarningAmber else Icons.Outlined.Check,
                                    contentDescription = null,
                                    modifier = Modifier.width(14.dp).height(14.dp),
                                    tint = if (entry.review.state == ReviewEventState.CHANGES_REQUESTED) LocalSemantic.attention else MaterialTheme.colorScheme.primary,
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        SafeMarkdownView(entry.comment?.body ?: entry.review?.body.orEmpty())
                    }
                }
            }
        }

        item(key = "comment_composer") {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("Write a comment", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = state.commentDraft,
                        onValueChange = onCommentDraftChange,
                        placeholder = { Text("Leave a general comment (Markdown supported). Drafts saved locally.") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = onPostComment,
                        enabled = state.commentDraft.isNotBlank() && !state.isPostingComment,
                    ) {
                        Text(if (state.isPostingComment) "Posting…" else "Comment")
                    }
                }
            }
        }
    }
}

private fun providerCommentUrl(prHtmlUrl: String, comment: Comment): String =
    if (prHtmlUrl.contains("github")) "${prHtmlUrl}#discussion_r${comment.id}" else prHtmlUrl

@Composable
private fun FilesListTab(state: PrDetailUiState, onOpenFile: (ChangedFile) -> Unit, onLoadMoreFiles: () -> Unit) {
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item("files_summary") {
            Column {
                Text(
                    "Changed files (${state.files.size} loaded) — tap View or a file to open its diff",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Patches are streamed only on demand with per-file and session memory budgets.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (state.filesTruncated || state.filesLimitNote != null) {
            item("files_limit_banner") {
                Surface(color = LocalSemantic.attentionContainer, shape = MaterialTheme.shapes.small) {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = LocalSemantic.attention)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            state.filesLimitNote ?: "File list is not complete.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        item("files_budget") {
            Text(
                "Session patch data used: ${state.sessionBudgetSpentBytes / (1024 * 1024)} MiB (limit ${state.sessionBudgetLimitBytes / (1024 * 1024)} MiB)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (state.filesLoadingMore && state.files.isEmpty()) {
            item("files_loading") {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
        }

        items(items = state.files, key = { it.path }) { file ->
            Card(
                onClick = { onOpenFile(file) },
                modifier = Modifier.fillMaxWidth().testTag("file_card_${file.path}"),
            ) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(file.path, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                        Spacer(Modifier.height(2.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(file.status.name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("+${file.additions}", style = MaterialTheme.typography.labelSmall, color = LocalSemantic.success)
                            Text("−${file.deletions}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                            if (file.isBinary) Text("Binary", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (file.isGenerated) Text("Generated", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    TextButton(
                        onClick = { onOpenFile(file) },
                        modifier = Modifier.testTag("file_view_button_${file.path}"),
                    ) {
                        Text("View")
                    }
                }
            }
        }

        item("files_more_btn") {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.Center) {
                if (state.filesLoadingMore && state.files.isNotEmpty()) {
                    CircularProgressIndicator(modifier = Modifier.width(24.dp).height(24.dp))
                } else if (state.filesHasNext) {
                    OutlinedButton(onClick = onLoadMoreFiles) { Text("Load more files") }
                } else if (!state.filesTruncated && state.filesLoadedOnce) {
                    Text("End of complete file list", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun FileDiffTab(
    filePath: String,
    file: ChangedFile?,
    diffState: FileDiffState,
    renderedCount: Int,
    threads: List<InlineCommentThread>,
    highlightedInlineThreadId: String?,
    scrollToInlineThreadId: String?,
    onInlineScrollHandled: () -> Unit,
    supportsInline: Boolean,
    lineWrap: Boolean,
    state: PrDetailUiState,
    onBackToFiles: () -> Unit,
    onRetry: () -> Unit,
    onShowMoreLines: () -> Unit,
    onExtendBudget: () -> Unit,
    onOpenInlineComment: (InlineTarget, String) -> Unit,
) {
    val semantic = LocalSemantic
    val ctx = LocalContext.current
    val listState = rememberLazyListState()

    val loadedDiff = diffState as? FileDiffState.Loaded
    val allLines = loadedDiff?.lines.orEmpty()
    val visible = remember(allLines, renderedCount) { allLines.take(renderedCount) }
    val showTruncation = loadedDiff?.let { it.isLocallyTruncated || it.isProviderTruncated || it.truncationReason != null } ?: false
    val showBudget = loadedDiff != null && state.sessionBudgetSpentBytes >= state.sessionBudgetLimitBytes - 1 * 1024 * 1024
    val precedingItemCount = 1 + (if (showTruncation) 1 else 0) + (if (showBudget) 1 else 0)
    val matchedByLineKey = remember(visible, threads) {
        val map = LinkedHashMap<Int, MutableList<InlineCommentThread>>()
        for (t in threads) {
            val idx = InlineCommentThreads.findAnchorLineIndex(visible, t)
            if (idx != null) map.getOrPut(visible[idx].index) { mutableListOf() }.add(t)
        }
        map
    }
    val unmatched = remember(visible, threads) {
        threads.filter { t -> InlineCommentThreads.findAnchorLineIndex(visible, t) == null }
    }

    LaunchedEffect(scrollToInlineThreadId, renderedCount, diffState) {
        val targetId = scrollToInlineThreadId ?: return@LaunchedEffect
        val thread = threads.firstOrNull { it.root.id == targetId } ?: return@LaunchedEffect
        if (loadedDiff == null) return@LaunchedEffect
        val idxInVisible = InlineCommentThreads.findAnchorLineIndex(visible, thread)
        if (idxInVisible != null) {
            listState.animateScrollToItem(precedingItemCount + idxInVisible)
            onInlineScrollHandled()
        } else {
            val fullIdx = InlineCommentThreads.findAnchorLineIndex(allLines, thread)
            if (fullIdx != null && fullIdx >= visible.size) {
                onShowMoreLines()
            } else {
                val unmatchedIdx = unmatched.indexOfFirst { it.root.id == targetId }
                val pos = if (unmatchedIdx >= 0) {
                    precedingItemCount + visible.size + 2 + unmatchedIdx
                } else {
                    precedingItemCount
                }
                listState.animateScrollToItem(pos.coerceAtLeast(0))
                onInlineScrollHandled()
            }
        }
    }

    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        item("diff_header") {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                Column(Modifier.fillMaxWidth().padding(10.dp)) {
                    Text(filePath, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onBackToFiles, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("< All files") }
                        val html = file?.webUrl ?: state.details?.pr?.htmlUrl
                        if (html != null) {
                            TextButton(onClick = { openUrlInBrowser(ctx, html) }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                                Text("Open in provider")
                            }
                        }
                    }
                }
            }
        }

        when (diffState) {
            FileDiffState.NotLoaded -> {
                item("not_loaded") {
                    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Diff not loaded yet.")
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = onRetry) { Text("Load diff") }
                    }
                }
            }
            FileDiffState.Loading -> {
                item("loading") {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(8.dp))
                            Text("Streaming diff with byte budgets…", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            is FileDiffState.Unavailable -> {
                item("unavailable") {
                    Card(Modifier.fillMaxWidth().padding(12.dp)) {
                        Column(Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Info, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    when (diffState.reason) {
                                        com.prworkspace.app.core.model.DiffUnavailableReason.BINARY -> "Binary file"
                                        com.prworkspace.app.core.model.DiffUnavailableReason.NOT_FOUND -> "File patch not found in diff"
                                        com.prworkspace.app.core.model.DiffUnavailableReason.OVERSIZED -> "Diff too large to preview"
                                        com.prworkspace.app.core.model.DiffUnavailableReason.GENERATED_TOO_LARGE -> "Generated file too large"
                                        com.prworkspace.app.core.model.DiffUnavailableReason.BUDGET_EXHAUSTED -> "Session download budget reached"
                                        com.prworkspace.app.core.model.DiffUnavailableReason.MISSING_PROVIDER_PATCH -> "Provider did not include patch"
                                        com.prworkspace.app.core.model.DiffUnavailableReason.PROVIDER_TRUNCATED -> "Provider diff was truncated"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(diffState.message, style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(8.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (diffState.reason != com.prworkspace.app.core.model.DiffUnavailableReason.BINARY) {
                                    TextButton(onClick = onRetry) { Text("Retry") }
                                }
                                val html = file?.webUrl ?: state.details?.pr?.htmlUrl
                                if (html != null) {
                                    OutlinedButton(onClick = { openUrlInBrowser(ctx, html) }) { Text("Open in provider") }
                                }
                                if (diffState.reason == com.prworkspace.app.core.model.DiffUnavailableReason.BUDGET_EXHAUSTED) {
                                    Button(onClick = onExtendBudget) { Text("Extend budget") }
                                }
                            }
                        }
                    }
                }
            }
            is FileDiffState.Error -> {
                item("error") {
                    Card(Modifier.fillMaxWidth().padding(12.dp)) {
                        Column(Modifier.padding(12.dp)) {
                            Text("Could not load diff", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(4.dp))
                            Text(diffState.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = onRetry) { Text("Retry") }
                                val html = file?.webUrl ?: state.details?.pr?.htmlUrl
                                if (html != null) {
                                    OutlinedButton(onClick = { openUrlInBrowser(ctx, html) }) { Text("Open in provider") }
                                }
                            }
                        }
                    }
                }
            }
            is FileDiffState.Loaded -> {
                if (showTruncation) {
                    item("truncation_banner") {
                        Surface(color = LocalSemantic.attentionContainer) {
                            Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = LocalSemantic.attention)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "Truncated — this diff is NOT complete. ${diffState.truncationReason.orEmpty()} Inline comments are disabled on truncated/incomplete hunks.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
                if (showBudget) {
                    item("budget_notice") {
                        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Session download budget low (${state.sessionBudgetSpentBytes / (1024 * 1024)} MiB used).", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = onExtendBudget) { Text("Load more budget") }
                        }
                    }
                }

                items(items = visible, key = { it.index }) { line ->
                    Column {
                        DiffLineRow(
                            line = line,
                            lineWrap = lineWrap,
                            supportsInline = supportsInline,
                            onCommentClick = if (line.commentable && line.inlineTarget != null) {
                                { onOpenInlineComment(line.inlineTarget!!, line.text) }
                            } else null,
                        )
                        matchedByLineKey[line.index].orEmpty().forEach { thread ->
                            InlineCommentThreadCard(
                                thread = thread,
                                nowMillis = System.currentTimeMillis(),
                                showHunk = false,
                                showLocation = false,
                                highlighted = thread.root.id == highlightedInlineThreadId,
                                tagPrefix = "diff_inline_thread",
                                onOpenInDiff = null,
                                providerUrl = state.details?.pr?.htmlUrl?.let { providerCommentUrl(it, thread.root) },
                            )
                        }
                    }
                }

                item("more_lines") {
                    Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            "Showing ${visible.size} of ${allLines.size} parsed lines (total file lines tracked: ${diffState.totalParsedLines})",
                            style = MaterialTheme.typography.labelSmall,
                        )
                        if (visible.size < allLines.size) {
                            Spacer(Modifier.height(6.dp))
                            OutlinedButton(onClick = onShowMoreLines) {
                                Text("Load ${minOf(1000, allLines.size - visible.size)} more lines")
                            }
                        }
                    }
                }

                if (unmatched.isNotEmpty()) {
                    item("unmatched_header") {
                        Text("Other inline comments on this file (outdated or outside shown hunks)", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(12.dp), fontWeight = FontWeight.SemiBold)
                    }
                    items(items = unmatched, key = { "unmatched_" + it.root.id }) { thread ->
                        InlineCommentThreadCard(
                            thread = thread,
                            nowMillis = System.currentTimeMillis(),
                            showHunk = true,
                            showLocation = true,
                            highlighted = thread.root.id == highlightedInlineThreadId,
                            tagPrefix = "diff_inline_thread",
                            onOpenInDiff = null,
                            providerUrl = state.details?.pr?.htmlUrl?.let { providerCommentUrl(it, thread.root) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiffLineRow(
    line: DiffLine,
    lineWrap: Boolean,
    supportsInline: Boolean,
    onCommentClick: (() -> Unit)?,
) {
    val semantic = LocalSemantic
    val bg = when (line.kind) {
        DiffLineKind.ADDITION -> semantic.diffAddBg
        DiffLineKind.DELETION -> semantic.diffDelBg
        DiffLineKind.HUNK_HEADER -> semantic.diffHunkBg
        else -> MaterialTheme.colorScheme.surface
    }
    Row(
        modifier = Modifier.fillMaxWidth().background(bg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = line.oldLineNumber?.toString() ?: "",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontSize = 10.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(28.dp).padding(start = 2.dp),
        )
        Text(
            text = line.newLineNumber?.toString() ?: "",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontSize = 10.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(28.dp),
        )
        if (line.kind == DiffLineKind.ADDITION || line.kind == DiffLineKind.DELETION || line.kind == DiffLineKind.CONTEXT) {
            Text(
                text = when (line.kind) {
                    DiffLineKind.ADDITION -> "+"
                    DiffLineKind.DELETION -> "-"
                    else -> " "
                },
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(14.dp),
            )
        }
        Text(
            text = line.text,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = if (line.kind == DiffLineKind.HUNK_HEADER) semantic.diffHunkText else MaterialTheme.colorScheme.onSurface),
            maxLines = if (lineWrap) Int.MAX_VALUE else 1,
            softWrap = lineWrap,
            overflow = TextOverflow.Clip,
            modifier = Modifier.weight(1f).then(if (!lineWrap) Modifier.horizontalScroll(rememberScrollState()) else Modifier).padding(vertical = 1.dp),
        )
        if (supportsInline) {
            if (onCommentClick != null) {
                IconButton(onClick = onCommentClick, modifier = Modifier.width(40.dp).height(40.dp)) {
                    Icon(Icons.Outlined.AddComment, contentDescription = "Comment on line ${line.newLineNumber ?: line.oldLineNumber}", modifier = Modifier.width(16.dp).height(16.dp))
                }
            } else if (line.kind == DiffLineKind.ADDITION || line.kind == DiffLineKind.DELETION || line.kind == DiffLineKind.CONTEXT) {
                // Non-commentable code line (e.g. long line truncated) — no button to tap.
                Spacer(Modifier.width(40.dp))
            } else {
                Spacer(Modifier.width(40.dp))
            }
        }
    }
}

@Composable
private fun InlineCommentThreadCard(
    thread: InlineCommentThread,
    nowMillis: Long,
    showHunk: Boolean,
    showLocation: Boolean,
    highlighted: Boolean,
    tagPrefix: String,
    onOpenInDiff: (() -> Unit)?,
    providerUrl: String?,
) {
    val ctx = LocalContext.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = if (tagPrefix.startsWith("conversation")) 0.dp else 16.dp, vertical = 4.dp)
            .testTag("${tagPrefix}_${thread.root.id}"),
        border = if (highlighted) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        colors = CardDefaults.cardColors(
            containerColor = if (tagPrefix.startsWith("conversation")) MaterialTheme.colorScheme.surface
            else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(thread.root.authorName, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Text(RelativeTime.format(thread.root.createdAt, nowMillis), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (showLocation) {
                Spacer(Modifier.height(6.dp))
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
                    Text(
                        buildString {
                            append(thread.anchorPath ?: "Unknown file")
                            append("  •  ")
                            append(InlineCommentThreads.anchorLabel(thread))
                            if (thread.root.isResolved) append("  •  Resolved")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            if (showHunk && !thread.diffHunk.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                    SelectionContainer {
                        Text(
                            thread.diffHunk.orEmpty(),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                            maxLines = 16,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().padding(8.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            SafeMarkdownView(thread.root.body)
            thread.replies.forEach { reply ->
                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(reply.authorName, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    Text(RelativeTime.format(reply.createdAt, nowMillis), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(2.dp))
                SafeMarkdownView(reply.body)
            }
            if (onOpenInDiff != null || providerUrl != null) {
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onOpenInDiff != null) {
                        TextButton(
                            onClick = onOpenInDiff,
                            contentPadding = PaddingValues(horizontal = 8.dp),
                            modifier = Modifier.testTag("open_inline_diff_${thread.root.id}"),
                        ) {
                            Text("View lines in diff")
                        }
                    }
                    if (providerUrl != null) {
                        TextButton(
                            onClick = { openUrlInBrowser(ctx, providerUrl) },
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) {
                            Text("Open in provider")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommitsTab(state: PrDetailUiState, onLoadMore: () -> Unit) {
    val commits = state.details?.commits.orEmpty()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (commits.isEmpty()) {
            item("empty_commits") { Text("No commits loaded.", style = MaterialTheme.typography.bodySmall) }
        }
        items(items = commits, key = { it.sha }) { c ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(c.message, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(4.dp))
                    Text("${c.sha.take(10)} • ${c.authorName}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (state.details?.commitsTruncated == true) {
            item("more_commits") {
                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                    OutlinedButton(onClick = onLoadMore, enabled = !state.commitsLoadingMore) {
                        Text(if (state.commitsLoadingMore) "Loading…" else "Load more commits")
                    }
                }
            }
        }
    }
}
