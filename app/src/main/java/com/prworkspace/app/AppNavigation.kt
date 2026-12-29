package com.prworkspace.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.toRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.prworkspace.app.core.model.PrKey
import com.prworkspace.app.feature.createpr.CreatePrScreen
import com.prworkspace.app.feature.createpr.CreatePrViewModel
import com.prworkspace.app.feature.home.HomeScreen
import com.prworkspace.app.feature.home.HomeViewModel
import com.prworkspace.app.feature.home.WorkspaceQueueViewModel
import com.prworkspace.app.feature.home.WorkspaceScreen
import com.prworkspace.app.feature.prdetail.PrDetailScreen
import com.prworkspace.app.feature.prdetail.PrDetailViewModel
import com.prworkspace.app.feature.settings.AddWorkspaceScreen
import com.prworkspace.app.feature.settings.AddWorkspaceViewModel
import com.prworkspace.app.feature.settings.AppUpdateDialogHost
import com.prworkspace.app.feature.settings.AppUpdateViewModel
import com.prworkspace.app.feature.settings.SettingsScreen
import com.prworkspace.app.feature.settings.SettingsViewModel

@Composable
fun PrWorkspaceNavHost(lineWrap: Boolean) {
    val navController = rememberNavController()
    val appUpdateViewModel: AppUpdateViewModel = hiltViewModel()
    val updateState by appUpdateViewModel.state.collectAsState()
    val sharedSettingsViewModel: SettingsViewModel = hiltViewModel()

    androidx.compose.foundation.layout.Box {
        NavHost(navController = navController, startDestination = HomeRoute) {
            composable<HomeRoute> {
                val vm: HomeViewModel = hiltViewModel()
                val state by vm.uiState.collectAsState(initial = com.prworkspace.app.feature.home.HomeUiState())
                HomeScreen(
                    state = state,
                    hasAvailableUpdate = updateState.availableUpdate != null,
                    onRefreshAll = vm::refreshAll,
                    onRefreshWorkspace = vm::refreshWorkspace,
                    onOpenWorkspace = { id -> navController.navigate(WorkspaceRoute(id)) },
                    onOpenPr = { wsId, repo, num -> navController.navigate(PrDetailRoute(wsId, repo, num)) },
                    onAddWorkspace = { navController.navigate(AddWorkspaceRoute) },
                    onOpenSettings = { navController.navigate(SettingsRoute) },
                    onSetRepoFilter = vm::setRepositoryFilter,
                    onLoadMore = vm::loadMore,
                    onDismissBanner = vm::dismissBanner,
                    onRenameWorkspace = { id, name -> sharedSettingsViewModel.renameWorkspace(id, name) },
                    onReplaceToken = { id, chars, email -> sharedSettingsViewModel.replaceToken(id, chars, email) },
                )
            }

            composable<WorkspaceRoute> {
                val vm: WorkspaceQueueViewModel = hiltViewModel()
                val state by vm.uiState.collectAsState(initial = com.prworkspace.app.feature.home.WorkspaceQueueUiState())
                val wsId = state.workspace?.id
                WorkspaceScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onRefresh = vm::refresh,
                    onCreatePr = { wsId?.let { id -> navController.navigate(CreatePrRoute(id)) } },
                    onOpenPr = { repo, num -> wsId?.let { id -> navController.navigate(PrDetailRoute(id, repo, num)) } },
                    onSetRepoFilter = vm::setRepositoryFilter,
                    onSearchChange = vm::setSearchQuery,
                    onToggleSection = vm::toggleSection,
                    onRefreshAllOpenCount = vm::onRefreshAllOpenCount,
                    onLoadMore = vm::loadMore,
                    onDismissBanner = vm::dismissBanner,
                    onRename = { name -> wsId?.let { sharedSettingsViewModel.renameWorkspace(it, name) } },
                    onReplaceToken = { chars, email -> wsId?.let { sharedSettingsViewModel.replaceToken(it, chars, email) } },
                    onRemoveWorkspace = { wsId?.let { sharedSettingsViewModel.removeWorkspace(it) } },
                )
            }

            composable<PrDetailRoute> {
                val vm: PrDetailViewModel = hiltViewModel()
                val state by vm.uiState.collectAsState()
                PrDetailScreen(
                    state = state,
                    lineWrap = lineWrap,
                    onBack = { navController.popBackStack() },
                    onRefresh = { vm.loadDetails(forceRefresh = true) },
                    onSelectTab = vm::selectTab,
                    onCommentDraftChange = vm::onCommentDraftChange,
                    onPostComment = vm::postComment,
                    onLoadMoreFiles = vm::loadMoreFiles,
                    onOpenFile = vm::openFile,
                    onCloseSelectedFile = vm::closeSelectedFile,
                    onRetryFileDiff = { file -> vm.loadFileDiffIfNeeded(file, forceReload = true) },
                    onShowMoreLines = vm::showMoreLines,
                    onExtendBudget = vm::extendSessionBudget,
                    onOpenInlineComment = vm::openInlineCommentDialog,
                    onUpdateInlineBody = vm::updateInlineBody,
                    onDismissInlineDialog = vm::dismissInlineDialog,
                    onSubmitInlineComment = vm::submitInlineComment,
                    onLoadMoreCommits = vm::loadMoreCommits,
                    onApprove = vm::requestApprove,
                    onRequestChanges = vm::requestChanges,
                    onUpdateReviewBody = vm::updateReviewBody,
                    onDismissReviewDialog = vm::dismissReviewDialog,
                    onConfirmReviewAction = vm::confirmReviewAction,
                    onOpenMergeDialog = vm::openMergeDialog,
                    onUpdateMergeStrategy = vm::updateMergeStrategy,
                    onUpdateMergeMessage = vm::updateMergeMessage,
                    onUpdateCloseSourceBranch = vm::updateCloseSourceBranch,
                    onDismissMergeDialog = vm::dismissMergeDialog,
                    onConfirmMerge = vm::confirmMerge,
                    onRequestUpdateBranch = vm::requestUpdateBranch,
                    onDismissUpdateBranchConfirm = vm::dismissUpdateBranchConfirm,
                    onConfirmUpdateBranch = vm::confirmUpdateBranch,
                    onClearActionFeedback = vm::clearActionFeedback,
                    onClearExternalUrl = vm::clearExternalUrlToOpen,
                    onRequestClosePr = vm::requestClosePr,
                    onDismissClosePrConfirm = vm::dismissClosePrConfirm,
                    onConfirmClosePr = vm::confirmClosePr,
                    onOpenInlineThread = vm::openInlineThread,
                    onInlineScrollHandled = vm::onInlineScrollHandled,
                )
            }

            composable<CreatePrRoute> { backStackEntry ->
                val createRoute = backStackEntry.toRoute<CreatePrRoute>()
                val vm: CreatePrViewModel = hiltViewModel()
                val state by vm.uiState.collectAsState()
                CreatePrScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onLoadMoreRepos = { vm.loadRepositories(reset = false) },
                    onSelectRepo = vm::selectRepository,
                    onSelectSource = vm::selectSourceBranch,
                    onSelectTarget = vm::selectTargetBranch,
                    onLoadMoreBranches = vm::loadMoreBranches,
                    onTitleChange = vm::updateTitle,
                    onDescriptionChange = vm::updateDescription,
                    onCloseSourceChange = vm::updateCloseSourceBranch,
                    onToggleReviewer = vm::toggleReviewer,
                    onManualReviewerChange = vm::updateManualReviewer,
                    onAddManualReviewer = vm::addManualReviewer,
                    onPreview = vm::previewChanges,
                    onCreateDraft = vm::createDraftAndCheckConflicts,
                    onRecheckConflicts = vm::recheckConflicts,
                    onConflictAckChange = vm::setConflictAcknowledged,
                    onPublish = vm::publishOpenPullRequest,
                    onRequestCancelDraft = vm::requestCancelDraft,
                    onDismissCancelDraft = vm::dismissCancelDraft,
                    onConfirmCancelDraft = vm::confirmCancelDraft,
                    onDiscardLocalDraft = vm::discardLocalUnsentDraft,
                    onClearMessages = vm::clearMessages,
                    onPublishedNavigate = { repo, num ->
                        navController.navigate(PrDetailRoute(createRoute.workspaceId, repo, num)) {
                            popUpTo(HomeRoute)
                        }
                    },
                    onPublishedConsumed = vm::onPublishedConsumed,
                    onCancelledClose = { navController.popBackStack() },
                )
            }

            composable<AddWorkspaceRoute> {
                val vm: AddWorkspaceViewModel = hiltViewModel()
                val state by vm.state.collectAsState()
                AddWorkspaceScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onSetProvider = vm::setProvider,
                    onSetAuthKind = vm::setBitbucketAuthKind,
                    onLabelChange = vm::updateLabel,
                    onOwnerLabelChange = vm::updateGithubOwner,
                    onSlugChange = vm::updateBitbucketSlug,
                    onEmailChange = vm::updateBitbucketEmail,
                    onTokenChange = vm::updateTokenField,
                    onSubmit = vm::submit,
                    onCreatedConsumed = vm::onCreatedConsumed,
                    onCreatedNavigate = { newWorkspaceId ->
                        navController.navigate(WorkspaceRoute(newWorkspaceId)) {
                            popUpTo(HomeRoute)
                        }
                    },
                )
            }

            composable<SettingsRoute> {
                val state by sharedSettingsViewModel.uiState.collectAsState()
                SettingsScreen(
                    state = state,
                    updateState = updateState,
                    onBack = { navController.popBackStack() },
                    onAddWorkspace = { navController.navigate(AddWorkspaceRoute) },
                    onSetThemeMode = sharedSettingsViewModel::setThemeMode,
                    onSetLineWrap = sharedSettingsViewModel::setLineWrap,
                    onSetPeriodicRefresh = sharedSettingsViewModel::setPeriodicRefresh,
                    onRename = sharedSettingsViewModel::renameWorkspace,
                    onToggleEnabled = sharedSettingsViewModel::setWorkspaceEnabled,
                    onReplaceToken = sharedSettingsViewModel::replaceToken,
                    onRemove = sharedSettingsViewModel::removeWorkspace,
                    onCheckForUpdate = appUpdateViewModel::checkManual,
                    onOpenUpdatePrompt = appUpdateViewModel::openUpdateDialogManually,
                    onDismissMessage = sharedSettingsViewModel::dismissMessage,
                    onGetDiagnostics = sharedSettingsViewModel::buildSanitizedDiagnostics,
                )
            }
        }

        AppUpdateDialogHost(appUpdateViewModel)
    }
}
