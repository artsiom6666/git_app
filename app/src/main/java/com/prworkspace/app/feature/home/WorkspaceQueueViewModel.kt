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
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class WorkspaceQueueUiState(
    val workspace: Workspace? = null,
    val sections: Map<PrSection, List<PullRequestItem>> = emptyMap(),
    val allOpenPrs: List<PullRequestItem> = emptyList(),
    /** Provider-reported total of All open PRs (fetched via a count-only call, independent of loaded items). */
    val allOpenTotalCount: Int? = null,
    val isAllOpenLoading: Boolean = false,
    val allOpenLoadedOnce: Boolean = false,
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
    val allOpenTotalCount: Int? = null,
    val isAllOpenLoading: Boolean = false,
    val allOpenLoadedOnce: Boolean = false,
    val allOpenLastLoadedAt: Long = 0L,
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
    private var allOpenLoadJob: Job? = null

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
            allOpenTotalCount = ex.allOpenTotalCount,
            isAllOpenLoading = ex.isAllOpenLoading,
            allOpenLoadedOnce = ex.allOpenLoadedOnce,
            searchQuery = ex.searchQuery,
            expandedSections = ex.expandedSections,
            isRefreshing = ex.isRefreshing,
            repositoryFilter = ex.repositoryFilter,
            repositoryOptions = prs.map { it.repositoryFullName }.distinct().sorted(),
            banner = ex.banner,
            isLoadingMore = ex.isLoadingMore,
            nowMillis = clock.nowMillis(),
        )
    }
        .flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WorkspaceQueueUiState(nowMillis = clock.nowMillis()))

    init {
        viewModelScope.launch {
            val ws = workspaceRepository.getById(workspaceId)
            val lastSync = ws?.lastSuccessfulSyncAt
            val recentlySynced = ws != null && lastSync != null &&
                (clock.nowMillis() - lastSync) in 0 until INITIAL_REFRESH_FRESH_WINDOW_MS
            val syncAlreadyInFlight = ws?.health == com.prworkspace.app.core.model.WorkspaceHealth.SYNCING
            // Cached Room flows already emit immediately; avoid kicking off a second heavy repo scan
            // when Home just synced this workspace or is currently syncing it.
            if (!recentlySynced && !syncAlreadyInFlight) {
                performRefresh()
            }
        }
        // Fetch only the All open total count on open — never fan out to load All open PR items here.
        viewModelScope.launch {
            if (workspaceRepository.getById(workspaceId)?.enabled == true) {
                refreshAllOpenCountNow()
            }
        }
        // Resume persisted async merges if app was recreated while a merge task was polling.
        viewModelScope.launch {
            actionUseCases.resumePendingMerges(workspaceId)
        }
    }

    fun refresh() {
        viewModelScope.launch {
            performRefresh()
        }
    }

    private suspend fun performRefresh() {
        extras.value = extras.value.copy(isRefreshing = true)
        // Sync Assigned/Authored queues; All open items are only fetched below if the user expanded that section.
        val report = prRepository.syncWorkspace(workspaceId, maxPagesPerQueue = 2, maxAllOpenPages = 0)
        refreshAllOpenCountNow()
        if (WorkspaceOpenPrs.ALL_OPEN_SECTION_ID in extras.value.expandedSections) {
            loadAllOpenItemsNow()
        }
        extras.value = extras.value.copy(
            isRefreshing = false,
            banner = if (report.queueErrors.isNotEmpty()) report.queueErrors.values.joinToString("\n") else extras.value.banner,
        )
    }

    @Volatile
    private var lastScreenCountRefreshAt: Long = 0L

    fun onRefreshAllOpenCount() {
        val now = clock.nowMillis()
        if (now - lastScreenCountRefreshAt < 10_000L) return
        lastScreenCountRefreshAt = now
        viewModelScope.launch {
            if (workspaceRepository.getById(workspaceId)?.enabled == true) {
                refreshAllOpenCountNow()
            }
        }
    }

    private suspend fun refreshAllOpenCountNow() {
        val count = prRepository.refreshAllOpenCount(workspaceId)
        if (count != null) {
            extras.value = extras.value.copy(allOpenTotalCount = count)
        }
    }

    companion object {
        internal const val INITIAL_REFRESH_FRESH_WINDOW_MS = 45_000L
        internal const val ALL_OPEN_REFRESH_FRESH_WINDOW_MS = 60_000L
    }

    fun setRepositoryFilter(filter: String?) {
        extras.value = extras.value.copy(repositoryFilter = filter)
    }

    fun setSearchQuery(query: String) {
        extras.value = extras.value.copy(searchQuery = query)
    }

    fun toggleSection(sectionId: String) {
        val current = extras.value.expandedSections
        val expanding = sectionId !in current
        val updated = if (expanding) current + sectionId else current - sectionId
        extras.value = extras.value.copy(expandedSections = updated)
        if (expanding && sectionId == WorkspaceOpenPrs.ALL_OPEN_SECTION_ID) {
            onAllOpenSectionExpanded()
        }
    }

    private fun onAllOpenSectionExpanded() {
        if (allOpenLoadJob?.isActive == true) return
        allOpenLoadJob = viewModelScope.launch {
            refreshAllOpenCountNow()
            val lastLoaded = extras.value.allOpenLastLoadedAt
            val staleOrUnloaded = !extras.value.allOpenLoadedOnce ||
                (clock.nowMillis() - lastLoaded) !in 0 until ALL_OPEN_REFRESH_FRESH_WINDOW_MS
            if (staleOrUnloaded) {
                loadAllOpenItemsNow()
            }
        }
    }

    private suspend fun loadAllOpenItemsNow() {
        extras.value = extras.value.copy(isAllOpenLoading = true)
        val result = prRepository.refreshAllOpenQueue(workspaceId, maxPages = 3)
        extras.value = extras.value.copy(
            isAllOpenLoading = false,
            allOpenLoadedOnce = true,
            allOpenLastLoadedAt = clock.nowMillis(),
            banner = result.fold(
                onSuccess = { extras.value.banner },
                onFailure = { it.message ?: "Failed to load All open PRs." },
            ),
        )
    }

    fun dismissBanner() {
        extras.value = extras.value.copy(banner = null)
    }

    fun loadMore() {
        if (extras.value.isLoadingMore) return
        viewModelScope.launch {
            extras.value = extras.value.copy(isLoadingMore = true)
            var added = 0
            val allOpenExpanded = WorkspaceOpenPrs.ALL_OPEN_SECTION_ID in extras.value.expandedSections
            // Scan up to 4 additional repository pages per tap until new PRs are found or queues are exhausted.
            repeat(4) {
                if (added > 0) return@repeat
                added += prRepository.loadMoreQueue(workspaceId, "ASSIGNED").getOrDefault(0)
                added += prRepository.loadMoreQueue(workspaceId, "AUTHORED").getOrDefault(0)
                if (allOpenExpanded) {
                    added += prRepository.loadMoreQueue(workspaceId, "ALL_OPEN").getOrDefault(0)
                }
            }
            val moreAvailable = (allOpenExpanded && prRepository.hasMoreQueue(workspaceId, "ALL_OPEN")) ||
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
