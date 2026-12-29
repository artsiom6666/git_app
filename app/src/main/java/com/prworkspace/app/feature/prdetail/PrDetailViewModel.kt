package com.prworkspace.app.feature.prdetail

import androidx.lifecycle.ViewModel
import androidx.navigation.toRoute
import androidx.lifecycle.viewModelScope
import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.common.OperationState
import com.prworkspace.app.core.common.Redactor
import com.prworkspace.app.core.model.ChangedFile
import com.prworkspace.app.core.model.Comment
import com.prworkspace.app.core.model.FileChangeStatus
import com.prworkspace.app.core.model.FileDiffState
import com.prworkspace.app.core.model.InlineTarget
import com.prworkspace.app.core.model.MergeStrategy
import com.prworkspace.app.core.model.PrKey
import com.prworkspace.app.core.model.PullRequestDetails
import com.prworkspace.app.core.model.ReviewEvent
import com.prworkspace.app.data.local.DraftEntity
import com.prworkspace.app.data.repository.PrRepository
import com.prworkspace.app.domain.pr.DiffBudgetConfig
import com.prworkspace.app.domain.pr.InlineCommentThread
import com.prworkspace.app.domain.pr.InlineCommentThreads
import com.prworkspace.app.domain.pr.PrActionUseCases
import com.prworkspace.app.domain.pr.SessionDiffBudget
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import java.util.LinkedHashMap

enum class PrDetailTab(val title: String) { CONVERSATION("Conversation"), FILES("Files"), COMMITS("Commits") }

data class PrDetailUiState(
    val isLoading: Boolean = true,
    val details: PullRequestDetails? = null,
    val isStale: Boolean = false,
    val errorMessage: String? = null,
    val selectedTab: PrDetailTab = PrDetailTab.CONVERSATION,
    // Files & diffs
    val files: List<ChangedFile> = emptyList(),
    val filesNextPage: Int = 2,
    val filesHasNext: Boolean = true,
    val filesTruncated: Boolean = false,
    val filesLimitNote: String? = null,
    val filesLoadingMore: Boolean = false,
    val filesLoadedOnce: Boolean = false,
    val selectedFilePath: String? = null,
    val fileDiffs: Map<String, FileDiffState> = emptyMap(),
    val renderedLineCounts: Map<String, Int> = emptyMap(),
    val sessionBudgetSpentBytes: Long = 0L,
    val sessionBudgetLimitBytes: Long = 20L * 1024 * 1024,
    // Commits
    val commitsNextPage: Int = 2,
    val commitsLoadingMore: Boolean = false,
    // Comments & drafts
    val commentDraft: String = "",
    val isPostingComment: Boolean = false,
    // Inline comment dialog
    val inlineTarget: InlineTarget? = null,
    val inlineLineText: String = "",
    val inlineBody: String = "",
    val isPostingInline: Boolean = false,
    val inlineError: String? = null,
    val isOpeningInlineComment: Boolean = false,
    val highlightedInlineThreadId: String? = null,
    val scrollToInlineThreadId: String? = null,
    // Operation state machine for actions
    val actionState: OperationState<Any> = OperationState.Idle,
    val actionFeedback: String? = null,
    // Review dialog
    val reviewDialogMode: ReviewDialogMode? = null,
    val reviewBody: String = "",
    // Merge dialog
    val showMergeDialog: Boolean = false,
    val mergeStrategy: MergeStrategy = MergeStrategy.MERGE_COMMIT,
    val mergeMessage: String = "",
    val closeSourceBranch: Boolean = false,
    // Confirm update branch
    val showUpdateBranchConfirm: Boolean = false,
    // Confirm close PR
    val showClosePrConfirm: Boolean = false,
    // External URL to open (Bitbucket Sync now fallback or Open in provider)
    val externalUrlToOpen: String? = null,
)

enum class ReviewDialogMode { APPROVE, REQUEST_CHANGES }

@HiltViewModel
class PrDetailViewModel @javax.inject.Inject constructor(
    savedStateHandle: androidx.lifecycle.SavedStateHandle,
    private val prRepository: PrRepository,
    private val actionUseCases: PrActionUseCases,
    private val clock: Clock,
    private val sessionManager: com.prworkspace.app.data.remote.ProviderSessionManager,
) : ViewModel() {
    private val config = DiffBudgetConfig()
    private val sessionBudget = SessionDiffBudget(config)
    private val lruDiffOrder = LinkedHashMap<String, Long>(LinkedHashMap(16, 0.75f, true))
    private val maxCachedFileDiffsInMemory = 6
    private var detailLoadJob: Job? = null

    private val route: com.prworkspace.app.PrDetailRoute = savedStateHandle.toRoute()
    private val workspaceId: String get() = route.workspaceId
    private val prKey: PrKey get() = PrKey(route.repositoryFullName, route.prNumber)

    private val _uiState = MutableStateFlow(PrDetailUiState(sessionBudgetLimitBytes = config.maxSessionDownloadBytes))
    val uiState: StateFlow<PrDetailUiState> = _uiState.asStateFlow()

    private val draftKey get() = "comment:$workspaceId:${prKey.repositoryFullName}:${prKey.number}"

    init {
        viewModelScope.launch {
            prRepository.getDraft(draftKey)?.let { d ->
                if (d.body.isNotEmpty()) _uiState.value = _uiState.value.copy(commentDraft = d.body)
            }
        }
        loadDetails(forceRefresh = true)
    }

    private fun draftIsStaleValue() = Unit

    fun loadDetails(forceRefresh: Boolean = true) {
        detailLoadJob?.cancel()
        detailLoadJob = viewModelScope.launch {
            if (_uiState.value.details == null) _uiState.value = _uiState.value.copy(isLoading = true)
            val snap = prRepository.getPrDetails(workspaceId, prKey, forceRefresh = forceRefresh)
            _uiState.value = _uiState.value.copy(
                isLoading = false,
                details = snap.details ?: _uiState.value.details,
                isStale = snap.isStale,
                errorMessage = if (snap.details == null) snap.errorMessage else (snap.errorMessage?.let { "Showing cached data: $it" }),
                commentDraft = _uiState.value.commentDraft,
            )
        }
    }

    fun selectTab(tab: PrDetailTab) {
        _uiState.value = _uiState.value.copy(selectedTab = tab)
        if (tab == PrDetailTab.FILES && !_uiState.value.filesLoadedOnce) {
            loadInitialFiles()
        }
    }

    fun onCommentDraftChange(text: String) {
        if (text.length > 50_000) return
        _uiState.value = _uiState.value.copy(commentDraft = text)
        viewModelScope.launch {
            kotlinx.coroutines.delay(500L)
            if (_uiState.value.commentDraft == text) persistCommentDraft(text)
        }
    }

    private suspend fun persistCommentDraft(text: String) {
        if (text.isBlank()) {
            prRepository.deleteDraft(draftKey)
        } else {
            prRepository.saveDraft(
                DraftEntity(
                    draftKey = draftKey,
                    workspaceId = workspaceId,
                    kind = "comment",
                    title = "",
                    body = text,
                    repoFullName = prKey.repositoryFullName,
                    sourceBranch = null,
                    targetBranch = null,
                    reviewerIdsJson = "[]",
                    extraJson = "{}",
                    updatedAt = clock.nowMillis(),
                )
            )
        }
    }

    fun postComment() {
        val body = _uiState.value.commentDraft
        if (body.isBlank() || _uiState.value.isPostingComment) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isPostingComment = true, actionState = OperationState.Running)
            val result = actionUseCases.postGeneralComment(workspaceId, prKey, body)
            when (result) {
                is OperationState.Success -> {
                    persistCommentDraft("")
                    _uiState.value = _uiState.value.copy(
                        commentDraft = "",
                        isPostingComment = false,
                        actionState = OperationState.Success("Comment posted."),
                        actionFeedback = "Comment posted.",
                    )
                    loadDetails(forceRefresh = true)
                }
                is OperationState.PermissionError -> _uiState.value = _uiState.value.copy(isPostingComment = false, actionState = result, actionFeedback = result.message)
                is OperationState.RetryableError -> _uiState.value = _uiState.value.copy(isPostingComment = false, actionState = result, actionFeedback = result.message)
                is OperationState.StaleHead -> _uiState.value = _uiState.value.copy(isPostingComment = false, actionState = result, actionFeedback = result.message)
                is OperationState.Conflicted -> _uiState.value = _uiState.value.copy(isPostingComment = false, actionState = result, actionFeedback = result.message)
                is OperationState.UnknownRefreshRequired -> _uiState.value = _uiState.value.copy(isPostingComment = false, actionState = result, actionFeedback = result.message)
                else -> _uiState.value = _uiState.value.copy(isPostingComment = false)
            }
        }
    }

    // ---- Files & diffs ----

    private fun loadInitialFiles() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(filesLoadingMore = true, errorMessage = null)
            try {
                val page = prRepository.refreshChangedFilesPage(workspaceId, prKey, page = 1, previousLoadedCount = 0)
                _uiState.value = _uiState.value.copy(
                    files = page.files,
                    filesNextPage = 2,
                    filesHasNext = page.hasNext,
                    filesTruncated = page.isListTruncatedByProvider,
                    filesLimitNote = page.providerLimitNote,
                    filesLoadingMore = false,
                    filesLoadedOnce = true,
                )
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _uiState.value = _uiState.value.copy(
                    filesLoadingMore = false,
                    filesLoadedOnce = true,
                    filesLimitNote = null,
                    errorMessage = Redactor.redact(e.message ?: "Failed to load file list"),
                )
            }
        }
    }

    fun loadMoreFiles() {
        if (_uiState.value.filesLoadingMore || !_uiState.value.filesHasNext) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(filesLoadingMore = true)
            try {
                val nextPageNum = _uiState.value.filesNextPage
                val page = prRepository.refreshChangedFilesPage(workspaceId, prKey, page = nextPageNum, previousLoadedCount = _uiState.value.files.size)
                val merged = (_uiState.value.files + page.files).distinctBy { it.path }
                _uiState.value = _uiState.value.copy(
                    files = merged,
                    filesNextPage = page.page + 1,
                    filesHasNext = page.hasNext,
                    filesTruncated = _uiState.value.filesTruncated || page.isListTruncatedByProvider,
                    filesLimitNote = page.providerLimitNote ?: _uiState.value.filesLimitNote,
                    filesLoadingMore = false,
                )
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _uiState.value = _uiState.value.copy(filesLoadingMore = false, actionFeedback = "Could not load more files: ${Redactor.redact(e.message)}")
            }
        }
    }

    fun openFile(file: ChangedFile) {
        _uiState.value = _uiState.value.copy(selectedFilePath = file.path, selectedTab = PrDetailTab.FILES)
        loadFileDiffIfNeeded(file)
    }

    fun closeSelectedFile() {
        _uiState.value = _uiState.value.copy(
            selectedFilePath = null,
            highlightedInlineThreadId = null,
            scrollToInlineThreadId = null,
        )
    }

    fun loadFileDiffIfNeeded(file: ChangedFile, forceReload: Boolean = false) {
        val existing = _uiState.value.fileDiffs[file.path]
        if (!forceReload && (existing is FileDiffState.Loaded || existing is FileDiffState.Loading || existing is FileDiffState.Unavailable)) return
        viewModelScope.launch {
            loadFileDiffNow(file, forceReload, ensureThread = null)
        }
    }

    private suspend fun loadFileDiffNow(
        file: ChangedFile,
        forceReload: Boolean,
        ensureThread: InlineCommentThread?,
    ) {
        val existing = _uiState.value.fileDiffs[file.path]
        if (!forceReload && (existing is FileDiffState.Loaded || existing is FileDiffState.Loading || existing is FileDiffState.Unavailable)) {
            if (existing is FileDiffState.Loaded && ensureThread != null) {
                ensureRenderedLinesForThread(file.path, existing, ensureThread)
            }
            return
        }
        val pr = _uiState.value.details?.pr ?: prRepository.getCachedPr(workspaceId, prKey) ?: return
        lruDiffOrder[file.path] = System.nanoTime()
        _uiState.value = _uiState.value.copy(fileDiffs = _uiState.value.fileDiffs + (file.path to FileDiffState.Loading))

        val state = loadDiffViaProvider(pr, file)
        lruDiffOrder[file.path] = System.nanoTime()
        val updatedMap = LinkedHashMap(_uiState.value.fileDiffs)
        updatedMap[file.path] = state
        while (updatedMap.size > maxCachedFileDiffsInMemory) {
            val eldest = lruDiffOrder.keys.firstOrNull { it != file.path && it != (_uiState.value.selectedFilePath ?: "") }
            if (eldest != null) {
                updatedMap.remove(eldest)
                lruDiffOrder.remove(eldest)
            } else break
        }
        var nextRendered = maxOf(_uiState.value.renderedLineCounts[file.path] ?: 0, config.initialRenderedLines)
        if (ensureThread != null && state is FileDiffState.Loaded) {
            val idx = InlineCommentThreads.findAnchorLineIndex(state.lines, ensureThread)
            if (idx != null && idx >= nextRendered) nextRendered = idx + 25
        }
        _uiState.value = _uiState.value.copy(
            fileDiffs = updatedMap,
            renderedLineCounts = _uiState.value.renderedLineCounts + (file.path to nextRendered),
            sessionBudgetSpentBytes = sessionBudget.spentBytes(),
            sessionBudgetLimitBytes = sessionBudget.limitBytes(),
        )
    }

    private fun ensureRenderedLinesForThread(path: String, loaded: FileDiffState.Loaded, thread: InlineCommentThread) {
        val idx = InlineCommentThreads.findAnchorLineIndex(loaded.lines, thread) ?: return
        val current = _uiState.value.renderedLineCounts[path] ?: config.initialRenderedLines
        if (idx >= current) {
            _uiState.value = _uiState.value.copy(
                renderedLineCounts = _uiState.value.renderedLineCounts + (path to (idx + 25))
            )
        }
    }

    private suspend fun loadDiffViaProvider(pr: com.prworkspace.app.core.model.PullRequestSummary, file: ChangedFile): FileDiffState {
        return try {
            val p = diffProvider()
            p.loadFileDiff(pr, file, sessionBudget, config)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            FileDiffState.Error(Redactor.redact(e.message ?: e.javaClass.simpleName ?: "Failed to load diff"))
        }
    }

    private suspend fun diffProvider() = sessionManager.providerFor(workspaceId)

    fun showMoreLines(filePath: String) {
        val current = _uiState.value.renderedLineCounts[filePath] ?: config.initialRenderedLines
        _uiState.value = _uiState.value.copy(
            renderedLineCounts = _uiState.value.renderedLineCounts + (filePath to (current + config.renderChunkSize))
        )
    }

    fun extendSessionBudget() {
        sessionBudget.extendBudget(config.maxSessionDownloadBytes)
        _uiState.value = _uiState.value.copy(sessionBudgetLimitBytes = sessionBudget.limitBytes())
    }

    // ---- Inline comments ----

    fun openInlineCommentDialog(target: InlineTarget, lineText: String) {
        _uiState.value = _uiState.value.copy(inlineTarget = target, inlineLineText = lineText.take(200), inlineBody = "", inlineError = null)
    }

    fun updateInlineBody(text: String) {
        _uiState.value = _uiState.value.copy(inlineBody = text, inlineError = null)
    }

    fun dismissInlineDialog() {
        if (_uiState.value.isPostingInline) return
        _uiState.value = _uiState.value.copy(inlineTarget = null, inlineBody = "", inlineError = null)
    }

    /** Opens an inline review comment's file diff from the Conversation timeline and scrolls to its line. */
    fun openInlineThread(thread: InlineCommentThread) {
        val path = thread.anchorPath
        if (path.isNullOrBlank()) {
            _uiState.value = _uiState.value.copy(actionFeedback = "This comment has no file path to open in the diff.")
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                selectedTab = PrDetailTab.FILES,
                selectedFilePath = path,
                highlightedInlineThreadId = thread.root.id,
                scrollToInlineThreadId = thread.root.id,
                isOpeningInlineComment = true,
            )
            try {
                var file = _uiState.value.files.firstOrNull { it.path == path || it.previousPath == path }
                if (file == null) {
                    var pageNum = if (_uiState.value.filesLoadedOnce) _uiState.value.filesNextPage else 1
                    var previousCount = if (_uiState.value.filesLoadedOnce) _uiState.value.files.size else 0
                    var hasMore = true
                    var guard = 0
                    while (file == null && hasMore && guard < 30) {
                        guard++
                        val page = try {
                            prRepository.refreshChangedFilesPage(workspaceId, prKey, pageNum, previousCount)
                        } catch (c: kotlinx.coroutines.CancellationException) {
                            throw c
                        } catch (_: Exception) {
                            null
                        } ?: break
                        val merged = (_uiState.value.files + page.files).distinctBy { it.path }
                        previousCount = merged.size
                        pageNum = page.page + 1
                        hasMore = page.hasNext
                        _uiState.value = _uiState.value.copy(
                            files = merged,
                            filesNextPage = pageNum,
                            filesHasNext = hasMore,
                            filesLoadedOnce = true,
                            filesTruncated = _uiState.value.filesTruncated || page.isListTruncatedByProvider,
                            filesLimitNote = page.providerLimitNote ?: _uiState.value.filesLimitNote,
                        )
                        file = merged.firstOrNull { it.path == path || it.previousPath == path }
                    }
                }
                val targetFile = file ?: ChangedFile(
                    path = path,
                    status = FileChangeStatus.MODIFIED,
                    hasPatch = null,
                )
                if (targetFile.path != _uiState.value.selectedFilePath) {
                    _uiState.value = _uiState.value.copy(selectedFilePath = targetFile.path)
                }
                loadFileDiffNow(targetFile, forceReload = false, ensureThread = thread)
            } finally {
                _uiState.value = _uiState.value.copy(isOpeningInlineComment = false)
            }
        }
    }

    fun onInlineScrollHandled() {
        _uiState.value = _uiState.value.copy(scrollToInlineThreadId = null)
    }

    fun submitInlineComment() {
        val target = _uiState.value.inlineTarget ?: return
        val body = _uiState.value.inlineBody
        if (body.isBlank() || _uiState.value.isPostingInline) return
        val headSha = _uiState.value.details?.pr?.sourceSha ?: run {
            _uiState.value = _uiState.value.copy(inlineError = "Head SHA is unavailable — refresh PR before commenting inline.")
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isPostingInline = true, inlineError = null)
            val result = actionUseCases.postInlineComment(workspaceId, prKey, target, body, headSha)
            when (result) {
                is OperationState.Success -> {
                    _uiState.value = _uiState.value.copy(inlineTarget = null, isPostingInline = false, actionFeedback = "Inline comment posted.")
                    loadDetails(forceRefresh = true)
                }
                is OperationState.PermissionError -> _uiState.value = _uiState.value.copy(isPostingInline = false, inlineError = result.message)
                is OperationState.RetryableError -> _uiState.value = _uiState.value.copy(isPostingInline = false, inlineError = result.message)
                is OperationState.StaleHead -> _uiState.value = _uiState.value.copy(isPostingInline = false, inlineError = result.message)
                is OperationState.Conflicted -> _uiState.value = _uiState.value.copy(isPostingInline = false, inlineError = result.message)
                is OperationState.UnknownRefreshRequired -> _uiState.value = _uiState.value.copy(isPostingInline = false, inlineError = result.message)
                else -> _uiState.value = _uiState.value.copy(isPostingInline = false)
            }
        }
    }

    // ---- Commits ----

    fun loadMoreCommits() {
        if (_uiState.value.commitsLoadingMore) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(commitsLoadingMore = true)
            val pageNum = _uiState.value.commitsNextPage
            val res = runCatching { prRepository.getCommitsPage(workspaceId, prKey, pageNum) }.getOrNull()
            if (res != null) {
                val d = _uiState.value.details
                val newCommits = ((d?.commits.orEmpty()) + res.items).distinctBy { it.sha }
                _uiState.value = _uiState.value.copy(
                    details = d?.copy(commits = newCommits, commitsTruncated = res.hasNext),
                    commitsNextPage = pageNum + 1,
                    commitsLoadingMore = false,
                )
            } else {
                _uiState.value = _uiState.value.copy(commitsLoadingMore = false)
            }
        }
    }

    // ---- Review / Merge / Update branch actions ----

    fun requestApprove() { _uiState.value = _uiState.value.copy(reviewDialogMode = ReviewDialogMode.APPROVE, reviewBody = "") }
    fun requestChanges() { _uiState.value = _uiState.value.copy(reviewDialogMode = ReviewDialogMode.REQUEST_CHANGES, reviewBody = "") }
    fun updateReviewBody(text: String) { _uiState.value = _uiState.value.copy(reviewBody = text) }
    fun dismissReviewDialog() {
        if (_uiState.value.actionState is OperationState.Running) return
        _uiState.value = _uiState.value.copy(reviewDialogMode = null)
    }

    fun confirmReviewAction() {
        val mode = _uiState.value.reviewDialogMode ?: return
        if (_uiState.value.actionState is OperationState.Running) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(actionState = OperationState.Running, reviewBody = _uiState.value.reviewBody)
            val body = _uiState.value.reviewBody
            val result = when (mode) {
                ReviewDialogMode.APPROVE -> actionUseCases.approve(workspaceId, prKey, body)
                ReviewDialogMode.REQUEST_CHANGES -> actionUseCases.requestChanges(workspaceId, prKey, body)
            }
            handleActionResult(result, closeDialogs = true)
        }
    }

    fun openMergeDialog(preferred: MergeStrategy = MergeStrategy.MERGE_COMMIT) {
        val details = _uiState.value.details ?: return
        val caps = details.capabilities
        val chosen = when (preferred) {
            MergeStrategy.MERGE_COMMIT -> if (caps.canMerge) MergeStrategy.MERGE_COMMIT else MergeStrategy.SQUASH
            MergeStrategy.SQUASH -> if (caps.canSquash) MergeStrategy.SQUASH else MergeStrategy.MERGE_COMMIT
        }
        _uiState.value = _uiState.value.copy(
            showMergeDialog = true,
            mergeStrategy = chosen,
            mergeMessage = "",
            closeSourceBranch = false,
        )
    }

    fun updateMergeStrategy(s: MergeStrategy) { _uiState.value = _uiState.value.copy(mergeStrategy = s) }
    fun updateMergeMessage(t: String) { _uiState.value = _uiState.value.copy(mergeMessage = t) }
    fun updateCloseSourceBranch(v: Boolean) { _uiState.value = _uiState.value.copy(closeSourceBranch = v) }
    fun dismissMergeDialog() {
        if (_uiState.value.actionState is OperationState.Running) return
        _uiState.value = _uiState.value.copy(showMergeDialog = false)
    }

    fun confirmMerge() {
        val pr = _uiState.value.details?.pr ?: return
        if (_uiState.value.actionState is OperationState.Running) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(actionState = OperationState.Running)
            val result = actionUseCases.merge(
                workspaceId = workspaceId,
                pr = pr,
                strategy = _uiState.value.mergeStrategy,
                message = _uiState.value.mergeMessage,
                closeSourceBranch = _uiState.value.closeSourceBranch,
            )
            handleActionResult(result, closeDialogs = true)
        }
    }

    fun requestClosePr() {
        val pr = _uiState.value.details?.pr ?: return
        if (!pr.isOpen || _uiState.value.actionState is OperationState.Running) return
        _uiState.value = _uiState.value.copy(showClosePrConfirm = true)
    }

    fun dismissClosePrConfirm() {
        if (_uiState.value.actionState is OperationState.Running) return
        _uiState.value = _uiState.value.copy(showClosePrConfirm = false)
    }

    fun confirmClosePr() {
        val pr = _uiState.value.details?.pr ?: return
        if (_uiState.value.actionState is OperationState.Running) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(actionState = OperationState.Running)
            val result = actionUseCases.closePullRequest(workspaceId, pr)
            handleActionResult(result, closeDialogs = true)
        }
    }

    fun requestUpdateBranch() { _uiState.value = _uiState.value.copy(showUpdateBranchConfirm = true) }
    fun dismissUpdateBranchConfirm() {
        if (_uiState.value.actionState is OperationState.Running) return
        _uiState.value = _uiState.value.copy(showUpdateBranchConfirm = false)
    }

    fun confirmUpdateBranch() {
        val pr = _uiState.value.details?.pr ?: return
        if (_uiState.value.actionState is OperationState.Running) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(actionState = OperationState.Running)
            val result = actionUseCases.updateBranch(workspaceId, pr)
            when (result) {
                is OperationState.Success -> {
                    _uiState.value = _uiState.value.copy(
                        showUpdateBranchConfirm = false,
                        actionState = OperationState.Success(result.value.message),
                        actionFeedback = result.value.message,
                        externalUrlToOpen = result.value.externalUrl,
                    )
                    loadDetails(forceRefresh = true)
                }
                else -> {
                    val msg = operationMessage(result) ?: "Branch update failed."
                    _uiState.value = _uiState.value.copy(actionState = result, actionFeedback = msg)
                }
            }
        }
    }

    fun clearExternalUrlToOpen() { _uiState.value = _uiState.value.copy(externalUrlToOpen = null) }
    fun clearActionFeedback() {
        _uiState.value = _uiState.value.copy(actionFeedback = null, actionState = OperationState.Idle, errorMessage = null)
    }

    private fun handleActionResult(result: OperationState<Any>, closeDialogs: Boolean) {
        when (result) {
            is OperationState.Success -> {
                _uiState.value = _uiState.value.copy(
                    actionState = OperationState.Success(result.value.toString()),
                    actionFeedback = result.value.toString(),
                    reviewDialogMode = if (closeDialogs) null else _uiState.value.reviewDialogMode,
                    showMergeDialog = false,
                    showClosePrConfirm = if (closeDialogs) false else _uiState.value.showClosePrConfirm,
                )
                loadDetails(forceRefresh = true)
            }
            else -> {
                val msg = operationMessage(result) ?: "Action failed."
                _uiState.value = _uiState.value.copy(actionState = result, actionFeedback = msg)
                if (result is OperationState.StaleHead) loadDetails(forceRefresh = true)
            }
        }
    }

    private fun operationMessage(state: OperationState<*>): String? = when (state) {
        is OperationState.RetryableError -> state.message
        is OperationState.PermissionError -> state.message
        is OperationState.StaleHead -> "Head branch changed on provider — refreshed. ${state.message}"
        is OperationState.Conflicted -> state.message
        is OperationState.UnknownRefreshRequired -> state.message
        is OperationState.Success -> "Done."
        else -> null
    }

    fun openInProviderUrl(): String? = _uiState.value.details?.pr?.htmlUrl
}
