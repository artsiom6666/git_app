package com.prworkspace.app.feature.createpr

import androidx.lifecycle.ViewModel
import androidx.navigation.toRoute
import androidx.lifecycle.viewModelScope
import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.common.OperationState
import com.prworkspace.app.core.common.Redactor
import com.prworkspace.app.core.model.BranchInfo
import com.prworkspace.app.core.model.CompareResult
import com.prworkspace.app.core.model.CreatePrInput
import com.prworkspace.app.core.model.MergeabilityResult
import com.prworkspace.app.core.model.MergeabilityState
import com.prworkspace.app.core.model.PrKey
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.Repository
import com.prworkspace.app.core.model.ReviewerCandidate
import com.prworkspace.app.data.local.DraftEntity
import com.prworkspace.app.data.remote.AppJson
import com.prworkspace.app.data.remote.ProviderSessionManager
import com.prworkspace.app.data.repository.PrRepository
import com.prworkspace.app.domain.pr.PrActionUseCases
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

data class CreatePrUiState(
    val repos: List<Repository> = emptyList(),
    val reposLoading: Boolean = false,
    val reposPage: Int = 1,
    val reposHasNext: Boolean = true,
    val selectedRepo: Repository? = null,
    val branches: List<BranchInfo> = emptyList(),
    val branchesLoading: Boolean = false,
    val branchesPage: Int = 1,
    val branchesHasNext: Boolean = false,
    val sourceBranch: String? = null,
    val targetBranch: String? = null,
    val title: String = "",
    val description: String = "",
    val closeSourceBranch: Boolean = false,
    val reviewerCandidates: List<ReviewerCandidate> = emptyList(),
    val reviewersLoading: Boolean = false,
    val selectedReviewers: List<ReviewerCandidate> = emptyList(),
    val manualReviewerInput: String = "",
    val compareResult: CompareResult? = null,
    val compareLoading: Boolean = false,
    val compareError: String? = null,
    val draftPr: PullRequestSummary? = null,
    val draftWarning: String? = null,
    val mergeability: MergeabilityResult? = null,
    val mergeabilityChecking: Boolean = false,
    val conflictAcknowledged: Boolean = false,
    val operationState: OperationState<Any> = OperationState.Idle,
    val bannerMessage: String? = null,
    val errorMessage: String? = null,
    val showCancelConfirm: Boolean = false,
    val publishedPrKey: PrKey? = null,
    val closeScreenAfterCancel: Boolean = false,
    val isGithub: Boolean = true,
)

@HiltViewModel
class CreatePrViewModel @Inject constructor(
    savedStateHandle: androidx.lifecycle.SavedStateHandle,
    private val sessionManager: ProviderSessionManager,
    private val prRepository: PrRepository,
    private val actionUseCases: PrActionUseCases,
    private val clock: Clock,
) : ViewModel() {
    private val draftKey get() = "create:$workspaceId"
    private val _uiState = MutableStateFlow(CreatePrUiState())
    val uiState: StateFlow<CreatePrUiState> = _uiState.asStateFlow()

    private var draftSaveJob: Job? = null
    private var mergePollJob: Job? = null
    
    private val workspaceId: String = savedStateHandle.toRoute<com.prworkspace.app.CreatePrRoute>().workspaceId

    init {
        viewModelScope.launch {
            val cachedRepos = prRepositoryCachedRepos()
            if (cachedRepos.isNotEmpty()) {
                _uiState.value = _uiState.value.copy(repos = cachedRepos)
            }
            loadRepositories(reset = true)
            restoreLocalDraft()
        }
    }

    private suspend fun prRepositoryCachedRepos(): List<Repository> = prRepository.getCachedRepositories(workspaceId)

    private fun serializeReviewerIds(list: List<ReviewerCandidate>): String =
        AppJson.encodeToString(ListSerializer(String.serializer()), list.map { "${it.id}\n${it.login}" })

    private fun parseReviewerCandidates(raw: String): List<ReviewerCandidate> =
        runCatching {
            AppJson.decodeFromString(ListSerializer(String.serializer()), raw).mapNotNull { line ->
                val parts = line.split('\n', limit = 2)
                if (parts.size == 2) ReviewerCandidate(id = parts[0], login = parts[1], displayName = parts[1]) else null
            }
        }.getOrDefault(emptyList())

    private suspend fun restoreLocalDraft() {
        val d = prRepository.getDraft(draftKey) ?: return
        val restoredReviewers = parseReviewerCandidates(d.reviewerIdsJson)
        _uiState.value = _uiState.value.copy(
            title = d.title,
            description = d.body,
            sourceBranch = d.sourceBranch,
            targetBranch = d.targetBranch,
            selectedReviewers = restoredReviewers,
        )
        if (!d.repoFullName.isNullOrBlank()) {
            val match = _uiState.value.repos.firstOrNull { it.fullName == d.repoFullName }
                ?: Repository(d.repoFullName, d.repoFullName, d.repoFullName.substringAfter('/'), d.repoFullName.substringBefore('/'), false, d.targetBranch ?: "main", "")
            _uiState.value = _uiState.value.copy(selectedRepo = match)
            loadBranchesFor(match.fullName, keepRestoredBranches = true)
            loadReviewers(match.fullName)
        }
    }

    fun loadRepositories(reset: Boolean) {
        if (_uiState.value.reposLoading) return
        viewModelScope.launch {
            val page = if (reset) 1 else _uiState.value.reposPage
            _uiState.value = _uiState.value.copy(reposLoading = true)
            try {
                val provider = sessionManager.providerFor(workspaceId)
                _uiState.value = _uiState.value.copy(isGithub = provider.providerType == ProviderType.GITHUB)
                val res = provider.listRepositories(page, 50)
                val merged = if (reset) res.items else (_uiState.value.repos + res.items).distinctBy { it.id }
                _uiState.value = _uiState.value.copy(
                    repos = merged,
                    reposLoading = false,
                    reposPage = page + 1,
                    reposHasNext = res.hasNext,
                )
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _uiState.value = _uiState.value.copy(reposLoading = false, errorMessage = "Could not load repositories: ${Redactor.redact(e.message)}")
            }
        }
    }

    fun selectRepository(repo: Repository) {
        if (_uiState.value.draftPr != null) {
            _uiState.value = _uiState.value.copy(bannerMessage = "A draft PR is already created. Cancel it before changing repository/branches.")
            return
        }
        _uiState.value = _uiState.value.copy(
            selectedRepo = repo,
            sourceBranch = null,
            targetBranch = null,
            branches = emptyList(),
            compareResult = null,
            mergeability = null,
            selectedReviewers = emptyList(),
            errorMessage = null,
        )
        loadBranchesFor(repo.fullName, keepRestoredBranches = false)
        loadReviewers(repo.fullName)
        scheduleDraftSave()
    }

    private fun loadBranchesFor(repoFullName: String, keepRestoredBranches: Boolean) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(branchesLoading = true)
            try {
                val provider = sessionManager.providerFor(workspaceId)
                val res = provider.listBranches(repoFullName, page = 1, perPage = 100)
                val repo = _uiState.value.selectedRepo
                val target = _uiState.value.targetBranch?.takeIf { keepRestoredBranches }
                    ?: res.items.firstOrNull { it.isDefault }?.name
                    ?: repo?.defaultBranch
                    ?: res.items.firstOrNull()?.name
                val source = _uiState.value.sourceBranch?.takeIf { keepRestoredBranches }
                    ?: res.items.firstOrNull { it.name != target }?.name
                _uiState.value = _uiState.value.copy(
                    branches = res.items,
                    branchesLoading = false,
                    branchesPage = 2,
                    branchesHasNext = res.hasNext,
                    sourceBranch = source,
                    targetBranch = target,
                )
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _uiState.value = _uiState.value.copy(branchesLoading = false, errorMessage = "Could not load branches: ${Redactor.redact(e.message)}")
            }
        }
    }

    fun loadMoreBranches() {
        val repo = _uiState.value.selectedRepo ?: return
        if (_uiState.value.branchesLoading || !_uiState.value.branchesHasNext) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(branchesLoading = true)
            try {
                val provider = sessionManager.providerFor(workspaceId)
                val res = provider.listBranches(repo.fullName, page = _uiState.value.branchesPage, perPage = 100)
                _uiState.value = _uiState.value.copy(
                    branches = (_uiState.value.branches + res.items).distinctBy { it.name },
                    branchesLoading = false,
                    branchesPage = _uiState.value.branchesPage + 1,
                    branchesHasNext = res.hasNext,
                )
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _uiState.value = _uiState.value.copy(branchesLoading = false)
            }
        }
    }

    private fun loadReviewers(repoFullName: String) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(reviewersLoading = true)
            try {
                val provider = sessionManager.providerFor(workspaceId)
                val list = provider.listReviewerCandidates(repoFullName, "")
                _uiState.value = _uiState.value.copy(reviewerCandidates = list, reviewersLoading = false)
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _uiState.value = _uiState.value.copy(reviewersLoading = false)
            }
        }
    }

    fun selectSourceBranch(name: String) { _uiState.value = _uiState.value.copy(sourceBranch = name, compareResult = null); scheduleDraftSave() }
    fun selectTargetBranch(name: String) { _uiState.value = _uiState.value.copy(targetBranch = name, compareResult = null); scheduleDraftSave() }
    fun updateTitle(text: String) { if (text.length <= 256) { _uiState.value = _uiState.value.copy(title = text); scheduleDraftSave() } }
    fun updateDescription(text: String) { if (text.length <= 60_000) { _uiState.value = _uiState.value.copy(description = text); scheduleDraftSave() } }
    fun updateCloseSourceBranch(v: Boolean) { _uiState.value = _uiState.value.copy(closeSourceBranch = v) }
    fun updateManualReviewer(text: String) { _uiState.value = _uiState.value.copy(manualReviewerInput = text) }
    fun setConflictAcknowledged(v: Boolean) { _uiState.value = _uiState.value.copy(conflictAcknowledged = v) }

    fun toggleReviewer(c: ReviewerCandidate) {
        val selected = _uiState.value.selectedReviewers
        val exists = selected.any { it.id == c.id }
        val next = if (exists) selected.filterNot { it.id == c.id } else selected + c
        _uiState.value = _uiState.value.copy(selectedReviewers = next)
        scheduleDraftSave()
    }

    fun addManualReviewer() {
        val input = _uiState.value.manualReviewerInput.trim()
        if (input.isBlank()) return
        val isGithub = _uiState.value.isGithub
        val c = if (isGithub) {
            ReviewerCandidate(id = input, login = input.removePrefix("@"), displayName = input.removePrefix("@"))
        } else {
            val uuid = if (input.startsWith("{") && input.endsWith("}")) input else "{${input.trim('{', '}')}}"
            ReviewerCandidate(id = uuid, login = uuid, displayName = uuid)
        }
        toggleReviewer(c)
        _uiState.value = _uiState.value.copy(manualReviewerInput = "")
    }

    private fun scheduleDraftSave() {
        draftSaveJob?.cancel()
        val snapshot = _uiState.value
        draftSaveJob = viewModelScope.launch {
            delay(500L)
            // Never save drafts once a provider PR already exists.
            if (_uiState.value.draftPr != null) return@launch
            prRepository.saveDraft(
                DraftEntity(
                    draftKey = draftKey,
                    workspaceId = workspaceId,
                    kind = "create",
                    title = snapshot.title,
                    body = snapshot.description,
                    repoFullName = snapshot.selectedRepo?.fullName,
                    sourceBranch = snapshot.sourceBranch,
                    targetBranch = snapshot.targetBranch,
                    reviewerIdsJson = serializeReviewerIds(snapshot.selectedReviewers),
                    extraJson = "{}",
                    updatedAt = clock.nowMillis(),
                )
            )
        }
    }

    /** Read-only compare summary before any provider PR object is created. */
    fun previewChanges() {
        val repo = _uiState.value.selectedRepo ?: return
        val target = _uiState.value.targetBranch ?: return
        val source = _uiState.value.sourceBranch ?: return
        if (target == source) {
            _uiState.value = _uiState.value.copy(compareError = "Source and target branches must be different.")
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(compareLoading = true, compareError = null)
            try {
                val provider = sessionManager.providerFor(workspaceId)
                val res = provider.compareBranches(repo.fullName, target, source)
                _uiState.value = _uiState.value.copy(compareResult = res, compareLoading = false)
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _uiState.value = _uiState.value.copy(compareLoading = false, compareError = Redactor.redact(e.message ?: "Compare failed"))
            }
        }
    }

    /** Explicit draft creation — user tapped 'Create draft & check conflicts' after seeing provider visibility copy. */
    fun createDraftAndCheckConflicts() {
        if (_uiState.value.draftPr != null || _uiState.value.operationState is OperationState.Running) return
        val repo = _uiState.value.selectedRepo ?: run { _uiState.value = _uiState.value.copy(errorMessage = "Select a repository first."); return }
        val source = _uiState.value.sourceBranch ?: run { _uiState.value = _uiState.value.copy(errorMessage = "Select a source branch."); return }
        val target = _uiState.value.targetBranch ?: run { _uiState.value = _uiState.value.copy(errorMessage = "Select a target branch."); return }
        val title = _uiState.value.title.trim()
        if (title.isBlank()) { _uiState.value = _uiState.value.copy(errorMessage = "Enter a pull request title."); return }
        if (source == target) { _uiState.value = _uiState.value.copy(errorMessage = "Source and target must differ."); return }

        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(operationState = OperationState.Running, errorMessage = null)
            val github = isGithubProvider()
            val input = CreatePrInput(
                repositoryId = repo.id,
                repositoryFullName = repo.fullName,
                ownerOrWorkspace = repo.owner,
                repoSlug = repo.fullName.substringAfter('/'),
                sourceBranch = source,
                targetBranch = target,
                title = title,
                description = _uiState.value.description,
                reviewerIds = if (!github) _uiState.value.selectedReviewers.map { it.id } else emptyList(),
                reviewerLogins = if (github) _uiState.value.selectedReviewers.map { it.login } else emptyList(),
                closeSourceBranch = _uiState.value.closeSourceBranch,
            )
            val res = actionUseCases.createDraftAndReviewers(workspaceId, input, _uiState.value.selectedReviewers)
            when (res) {
                is OperationState.Success -> {
                    val (draft, warn) = res.value
                    prRepository.deleteDraft(draftKey)
                    _uiState.value = _uiState.value.copy(
                        draftPr = draft.pr,
                        draftWarning = warn,
                        operationState = OperationState.Success("Draft created."),
                        conflictAcknowledged = false,
                        compareResult = _uiState.value.compareResult,
                    )
                    pollMergeabilityInternal(draft.pr)
                }
                else -> {
                    _uiState.value = _uiState.value.copy(
                        operationState = res,
                        errorMessage = when (res) {
                            is OperationState.RetryableError -> res.message
                            is OperationState.PermissionError -> res.message
                            is OperationState.StaleHead -> res.message
                            is OperationState.Conflicted -> res.message
                            is OperationState.UnknownRefreshRequired -> res.message
                            else -> "Draft creation failed."
                        },
                    )
                }
            }
        }
    }

    private suspend fun isGithubProvider(): Boolean = sessionManager.providerFor(workspaceId).providerType == ProviderType.GITHUB

    fun recheckConflicts() {
        val draft = _uiState.value.draftPr ?: return
        mergePollJob?.cancel()
        mergePollJob = viewModelScope.launch { pollMergeabilityInternal(draft) }
    }

    private suspend fun pollMergeabilityInternal(pr: PullRequestSummary) {
        _uiState.value = _uiState.value.copy(
            mergeabilityChecking = true,
            mergeability = MergeabilityResult(MergeabilityState.CHECKING, gitConflictFree = null, blockers = listOf("Computing mergeability…")),
        )
        val delays = listOf(1500L, 2000L, 3000L, 4000L, 5000L, 5000L, 5000L)
        var lastResult: MergeabilityResult = MergeabilityResult(MergeabilityState.CHECKING, gitConflictFree = null, blockers = emptyList())
        try {
            val provider = sessionManager.providerFor(workspaceId)
            for (d in delays) {
                delay(d)
                lastResult = try {
                    provider.checkMergeability(pr)
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    MergeabilityResult(MergeabilityState.UNKNOWN, gitConflictFree = null, blockers = listOf(Redactor.redact(e.message ?: "Mergeability check failed")))
                }
                _uiState.value = _uiState.value.copy(mergeability = lastResult)
                if (lastResult.state != MergeabilityState.CHECKING) {
                    _uiState.value = _uiState.value.copy(mergeabilityChecking = false)
                    return
                }
            }
            // Bounded budget exhausted while still checking — NEVER report no-conflicts!
            _uiState.value = _uiState.value.copy(
                mergeabilityChecking = false,
                mergeability = MergeabilityResult(
                    state = MergeabilityState.UNKNOWN,
                    gitConflictFree = null,
                    blockers = listOf("Provider conflict status is still pending after bounded polling — unknown, not assumed conflict-free") + lastResult.blockers,
                ),
            )
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        }
    }

    fun publishOpenPullRequest() {
        val draft = _uiState.value.draftPr ?: return
        if (_uiState.value.operationState is OperationState.Running) return
        val mergeState = _uiState.value.mergeability?.state
        if (mergeState == MergeabilityState.CONFLICTED && !_uiState.value.conflictAcknowledged) {
            _uiState.value = _uiState.value.copy(errorMessage = "This draft has conflicts. Check the explicit acknowledgment checkbox to open it anyway.")
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(operationState = OperationState.Running, errorMessage = null)
            val res = actionUseCases.publishDraft(workspaceId, draft)
            when (res) {
                is OperationState.Success -> {
                    _uiState.value = _uiState.value.copy(
                        operationState = OperationState.Success("Pull request opened."),
                        publishedPrKey = PrKey(res.value.repositoryFullName, res.value.number),
                        draftPr = res.value,
                    )
                }
                else -> {
                    _uiState.value = _uiState.value.copy(
                        operationState = res,
                        errorMessage = (res as? OperationState.RetryableError)?.message
                            ?: (res as? OperationState.PermissionError)?.message
                            ?: (res as? OperationState.Conflicted)?.message
                            ?: "Could not publish draft.",
                    )
                }
            }
        }
    }

    fun requestCancelDraft() { _uiState.value = _uiState.value.copy(showCancelConfirm = true) }
    fun dismissCancelDraft() { _uiState.value = _uiState.value.copy(showCancelConfirm = false) }

    fun confirmCancelDraft() {
        val draft = _uiState.value.draftPr ?: return
        if (_uiState.value.operationState is OperationState.Running) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(operationState = OperationState.Running, showCancelConfirm = false)
            val res = actionUseCases.cancelDraft(workspaceId, draft)
            when (res) {
                is OperationState.Success -> {
                    prRepository.deleteDraft(draftKey)
                    _uiState.value = _uiState.value.copy(
                        operationState = OperationState.Success("Draft closed/declined."),
                        closeScreenAfterCancel = true,
                        draftPr = null,
                    )
                }
                else -> {
                    _uiState.value = _uiState.value.copy(
                        operationState = res,
                        errorMessage = "Could not close draft on provider — check pull request status in the provider.",
                    )
                }
            }
        }
    }

    fun discardLocalUnsentDraft() {
        viewModelScope.launch {
            prRepository.deleteDraft(draftKey)
            _uiState.value = _uiState.value.copy(title = "", description = "", selectedReviewers = emptyList(), bannerMessage = "Local unsent draft cleared.")
        }
    }

    fun clearMessages() { _uiState.value = _uiState.value.copy(errorMessage = null, bannerMessage = null) }
    fun onPublishedConsumed() { _uiState.value = _uiState.value.copy(publishedPrKey = null) }
}
