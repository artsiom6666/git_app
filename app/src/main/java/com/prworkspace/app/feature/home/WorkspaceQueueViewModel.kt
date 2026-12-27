package com.prworkspace.app.feature.home

import androidx.lifecycle.ViewModel
import androidx.navigation.toRoute
import androidx.lifecycle.viewModelScope
import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.model.PrSection
import com.prworkspace.app.core.model.PullRequestItem
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.data.repository.PrRepository
import com.prworkspace.app.data.repository.WorkspaceRepository
import com.prworkspace.app.domain.pr.PrActionUseCases
import com.prworkspace.app.domain.pr.PrQueueClassifier
import com.prworkspace.app.domain.pr.WorkspaceOpenPrs
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class WorkspaceQueueUiState(
    val workspace: Workspace? = null,
    val sections: Map<PrSection, List<PullRequestItem>> = emptyMap(),
    val allOpenPrs: List<PullRequestItem> = emptyList(),
    val searchQuery: String = "",
    /** Section IDs currently expanded by the user. Defaults to empty -> all sections closed by default. */
    val expandedSections: Set<String> = emptySet(),
    val isRefreshing: Boolean = false,
    val repositoryFilter: String? = null,
    val repositoryOptions: List<String> = emptyList(),
    val banner: String? = null,
    val isLoadingMore: Boolean = false,
    val nowMillis: Long = System.currentTimeMillis(),
)

private data class WsExtras(
    val isRefreshing: Boolean = false,
    val repositoryFilter: String? = null,
    val searchQuery: String = "",
    val expandedSections: Set<String> = emptySet(),
    val banner: String? = null,
    val isLoadingMore: Boolean = false,
)

@HiltViewModel
class WorkspaceQueueViewModel @Inject constructor(
    savedStateHandle: androidx.lifecycle.SavedStateHandle,
    private val workspaceRepository: WorkspaceRepository,
    private val prRepository: PrRepository,
    private val actionUseCases: PrActionUseCases,
    private val clock: Clock,
) : ViewModel() {
    private val extras = MutableStateFlow(WsExtras())

    private val workspaceId: String = savedStateHandle.toRoute<com.prworkspace.app.WorkspaceRoute>().workspaceId

    private val workspaceFlow: Flow<Workspace?> = combine(workspaceRepository.observeWorkspaces(), kotlinx.coroutines.flow.flowOf(Unit)) { list, _ ->
        list.firstOrNull { it.id == workspaceId }
    }

    val uiState: Flow<WorkspaceQueueUiState> = combine(
        workspaceFlow,
        prRepository.observePrsForWorkspace(workspaceId),
        extras,
    ) { ws, prs, ex ->
        val sections = if (ws != null) {
            PrQueueClassifier.buildForWorkspace(ws, prs, ex.repositoryFilter)
        } else emptyMap()
        val allOpen = if (ws != null && ws.enabled) {
            WorkspaceOpenPrs.forWorkspace(prs, ws, ex.repositoryFilter)
        } else emptyList()
        WorkspaceQueueUiState(
            workspace = ws,
            sections = sections,
            allOpenPrs = allOpen,
            searchQuery = ex.searchQuery,
            expandedSections = ex.expandedSections,
            isRefreshing = ex.isRefreshing,
            repositoryFilter = ex.repositoryFilter,
            repositoryOptions = prs.map { it.repositoryFullName }.distinct().sorted(),
            banner = ex.banner,
            isLoadingMore = ex.isLoadingMore,
            nowMillis = clock.nowMillis(),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WorkspaceQueueUiState(nowMillis = clock.nowMillis()))

    init {
        refresh()
        // Resume persisted async merges if app was recreated while a merge task was polling.
        viewModelScope.launch {
            actionUseCases.resumePendingMerges(workspaceId)
        }
    }

    fun refresh() {
        viewModelScope.launch {
            extras.value = extras.value.copy(isRefreshing = true)
            // Workspace screen syncs up to 3 repository pages (300 GitHub / 150 Bitbucket repos) for All open PRs;
            // Room Flow emits results progressively as each page is cached.
            val report = prRepository.syncWorkspace(workspaceId, maxAllOpenPages = 3)
            extras.value = extras.value.copy(
                isRefreshing = false,
                banner = if (report.queueErrors.isNotEmpty()) report.queueErrors.values.joinToString("\n") else null,
            )
        }
    }

    fun setRepositoryFilter(filter: String?) {
        extras.value = extras.value.copy(repositoryFilter = filter)
    }

    fun setSearchQuery(query: String) {
        extras.value = extras.value.copy(searchQuery = query)
    }

    fun toggleSection(sectionId: String) {
        val current = extras.value.expandedSections
        val updated = if (sectionId in current) current - sectionId else current + sectionId
        extras.value = extras.value.copy(expandedSections = updated)
    }

    fun dismissBanner() {
        extras.value = extras.value.copy(banner = null)
    }

    fun loadMore() {
        viewModelScope.launch {
            extras.value = extras.value.copy(isLoadingMore = true)
            var added = 0
            // Scan up to 4 additional repository pages per tap until new PRs are found or queues are exhausted.
            repeat(4) {
                if (added > 0) return@repeat
                added += prRepository.loadMoreQueue(workspaceId, "ASSIGNED").getOrDefault(0)
                added += prRepository.loadMoreQueue(workspaceId, "AUTHORED").getOrDefault(0)
                added += prRepository.loadMoreQueue(workspaceId, "ALL_OPEN").getOrDefault(0)
            }
            val moreAvailable = prRepository.hasMoreQueue(workspaceId, "ALL_OPEN") ||
                prRepository.hasMoreQueue(workspaceId, "ASSIGNED") ||
                prRepository.hasMoreQueue(workspaceId, "AUTHORED")
            val message = when {
                added > 0 -> "Loaded $added more pull requests."
                moreAvailable -> "More repositories remain to scan — tap Load more to continue."
                else -> "All repositories scanned — no additional pull requests found."
            }
            extras.value = extras.value.copy(isLoadingMore = false, banner = message)
        }
    }
}
