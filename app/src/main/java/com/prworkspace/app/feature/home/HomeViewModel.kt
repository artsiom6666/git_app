package com.prworkspace.app.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.model.PrSection
import com.prworkspace.app.core.model.PullRequestItem
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.data.repository.PrRepository
import com.prworkspace.app.data.repository.WorkspaceRepository
import com.prworkspace.app.domain.pr.PrQueueClassifier
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class HomeUiState(
    val workspaces: List<Workspace> = emptyList(),
    val sections: Map<PrSection, List<PullRequestItem>> = emptyMap(),
    val workspaceAssignedCounts: Map<String, Int> = emptyMap(),
    val workspaceAttentionCounts: Map<String, Int> = emptyMap(),
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasCompletedInitialSync: Boolean = false,
    val repositoryFilter: String? = null,
    val repositoryOptions: List<String> = emptyList(),
    val statusBanner: String? = null,
    val nowMillis: Long = System.currentTimeMillis(),
)

private data class HomeFilters(
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasCompletedInitialSync: Boolean = false,
    val repositoryFilter: String? = null,
    val statusBanner: String? = null,
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val workspaceRepository: WorkspaceRepository,
    private val prRepository: PrRepository,
    private val clock: Clock,
) : ViewModel() {
    private val filters = MutableStateFlow(HomeFilters())
    private var refreshJob: Job? = null

    private val ticker: Flow<Long> = flow {
        while (true) {
            emit(clock.nowMillis())
            kotlinx.coroutines.delay(30_000L)
        }
    }

    private val workspacesFlow = workspaceRepository.observeWorkspaces()
    private val prsByWorkspaceFlow = prRepository.observeAllPrsByWorkspace()

    private val dataFlow = combine(workspacesFlow, prsByWorkspaceFlow, filters) { workspaces, prsMap, f ->
        Triple(workspaces, prsMap, f)
    }

    val uiState: Flow<HomeUiState> = combine(dataFlow, ticker) { triple, now ->
        val (workspaces, prsMap, f) = triple
        val grouped = PrQueueClassifier.buildForWorkspaces(workspaces, prsMap, f.repositoryFilter)

        val attentionCounts = mutableMapOf<String, Int>()
        val assignedCounts = mutableMapOf<String, Int>()
        for (ws in workspaces) {
            val wsPrs = prsMap[ws.id].orEmpty()
            val wsGroups = PrQueueClassifier.buildForWorkspace(ws, wsPrs)
            attentionCounts[ws.id] = wsGroups[PrSection.NEEDS_ATTENTION]?.size ?: 0
            assignedCounts[ws.id] = wsGroups[PrSection.ASSIGNED_TO_ME]?.size ?: 0
        }

        HomeUiState(
            workspaces = workspaces,
            sections = grouped,
            workspaceAssignedCounts = assignedCounts,
            workspaceAttentionCounts = attentionCounts,
            isRefreshing = f.isRefreshing,
            isLoadingMore = f.isLoadingMore,
            hasCompletedInitialSync = f.hasCompletedInitialSync,
            repositoryFilter = f.repositoryFilter,
            repositoryOptions = prsMap.values.flatten().map { it.repositoryFullName }.distinct().sorted(),
            statusBanner = f.statusBanner,
            nowMillis = now,
        )
    }
        .flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState(nowMillis = clock.nowMillis()))

    init {
        // Render cached Room flows immediately; refresh network right after without blocking first paint.
        refreshAll()
    }

    fun refreshAll() {
        refreshJob?.cancel()
        filters.value = filters.value.copy(isRefreshing = true)
        refreshJob = viewModelScope.launch {
            try {
                val reports = prRepository.syncAllEnabledWorkspaces()
                val failed = reports.filter { it.queueErrors.isNotEmpty() }
                val banner = when {
                    failed.isEmpty() -> null
                    reports.all { it.health == com.prworkspace.app.core.model.WorkspaceHealth.OFFLINE } ->
                        "You're offline — showing cached pull requests."
                    else -> "${failed.size} of ${reports.size} workspace(s) had sync errors. Showing available/cached results."
                }
                filters.value = filters.value.copy(
                    isRefreshing = false,
                    hasCompletedInitialSync = true,
                    statusBanner = banner,
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                filters.value = filters.value.copy(
                    isRefreshing = false,
                    hasCompletedInitialSync = true,
                    statusBanner = e.message ?: "Refresh failed.",
                )
            }
        }
    }

    fun refreshWorkspace(workspaceId: String) {
        viewModelScope.launch {
            prRepository.syncWorkspace(workspaceId, maxAssignedPages = 2, maxAllOpenPages = 0)
        }
    }

    fun setRepositoryFilter(repoFullName: String?) {
        filters.value = filters.value.copy(repositoryFilter = repoFullName)
    }

    fun dismissBanner() {
        filters.value = filters.value.copy(statusBanner = null)
    }

    fun loadMore() {
        if (filters.value.isLoadingMore) return
        viewModelScope.launch {
            filters.value = filters.value.copy(isLoadingMore = true)
            var loaded = 0
            for (ws in workspaceRepository.getAll().filter { it.enabled }) {
                if (prRepository.hasMoreQueue(ws.id, "ASSIGNED")) {
                    loaded += prRepository.loadMoreQueue(ws.id, "ASSIGNED").getOrDefault(0)
                }
                if (prRepository.hasMoreQueue(ws.id, "AUTHORED")) {
                    loaded += prRepository.loadMoreQueue(ws.id, "AUTHORED").getOrDefault(0)
                }
            }
            filters.value = filters.value.copy(
                isLoadingMore = false,
                statusBanner = if (loaded == 0) null else "Loaded $loaded additional pull requests.",
            )
        }
    }
}
