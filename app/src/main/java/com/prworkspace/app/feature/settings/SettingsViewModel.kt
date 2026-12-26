package com.prworkspace.app.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.prworkspace.app.BuildConfig
import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.common.Redactor
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.core.model.WorkspaceHealth
import com.prworkspace.app.data.local.PreferenceStore
import com.prworkspace.app.data.repository.PrRepository
import com.prworkspace.app.data.repository.WorkspaceRepository
import com.prworkspace.app.domain.workspace.RemoveWorkspaceUseCase
import com.prworkspace.app.domain.workspace.ReplaceWorkspaceTokenUseCase
import com.prworkspace.app.domain.workspace.friendlyWorkspaceError
import com.prworkspace.app.ui.theme.ThemeMode
import com.prworkspace.app.worker.WorkspaceRefreshWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

data class SettingsUiState(
    val workspaces: List<Workspace> = emptyList(),
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val lineWrap: Boolean = false,
    val periodicRefreshEnabled: Boolean = false,
    val replacingWorkspaceId: String? = null,
    val message: String? = null,
)

data class WorkspaceActionFeedback(
    val isBusy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val workspaceRepository: WorkspaceRepository,
    private val preferenceStore: PreferenceStore,
    private val replaceWorkspaceTokenUseCase: ReplaceWorkspaceTokenUseCase,
    private val removeWorkspaceUseCase: RemoveWorkspaceUseCase,
    private val prRepository: PrRepository,
    private val clock: Clock,
) : ViewModel() {
    private val feedback = MutableStateFlow(WorkspaceActionFeedback())

    private val prefsFlow = combine(
        preferenceStore.preferences,
        feedback,
    ) { p, f -> Pair(p, f) }

    val uiState = combine(
        workspaceRepository.observeWorkspaces(),
        prefsFlow,
    ) { workspaces, (prefs, f) ->
        SettingsUiState(
            workspaces = workspaces,
            themeMode = prefs.themeMode,
            lineWrap = prefs.lineWrap,
            periodicRefreshEnabled = prefs.periodicRefreshEnabled,
            replacingWorkspaceId = if (f.isBusy) "busy" else null,
            message = f.error ?: f.notice,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    val busyFeedback = feedback

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { preferenceStore.setThemeMode(mode) }
    }

    fun setLineWrap(enabled: Boolean) {
        viewModelScope.launch { preferenceStore.setLineWrap(enabled) }
    }

    fun setPeriodicRefresh(enabled: Boolean) {
        viewModelScope.launch {
            preferenceStore.setPeriodicRefreshEnabled(enabled)
            WorkspaceRefreshWorker.schedule(context, enabled)
        }
    }

    fun renameWorkspace(workspaceId: String, newName: String) {
        viewModelScope.launch {
            workspaceRepository.rename(workspaceId, newName)
            feedback.value = WorkspaceActionFeedback(notice = "Workspace renamed.")
        }
    }

    fun setWorkspaceEnabled(workspaceId: String, enabled: Boolean) {
        viewModelScope.launch {
            workspaceRepository.setEnabled(workspaceId, enabled)
            if (enabled) prRepository.syncWorkspace(workspaceId)
        }
    }

    fun replaceToken(workspaceId: String, newToken: CharArray, newEmail: String? = null) {
        if (feedback.value.isBusy) return
        viewModelScope.launch {
            feedback.value = WorkspaceActionFeedback(isBusy = true)
            val copyChars = newToken.copyOf()
            try {
                replaceWorkspaceTokenUseCase(workspaceId, copyChars, newEmail)
                feedback.value = WorkspaceActionFeedback(notice = "Token replaced. Syncing workspace…")
                prRepository.syncWorkspace(workspaceId)
            } catch (e: Throwable) {
                feedback.value = WorkspaceActionFeedback(error = friendlyWorkspaceError(e))
            } finally {
                copyChars.fill('\u0000')
            }
        }
    }

    fun removeWorkspace(workspaceId: String) {
        viewModelScope.launch {
            removeWorkspaceUseCase(workspaceId)
            feedback.value = WorkspaceActionFeedback(notice = "Workspace and its credentials/cache removed.")
        }
    }

    fun dismissMessage() {
        feedback.value = WorkspaceActionFeedback()
    }

    fun buildSanitizedDiagnostics(): String {
        val prefs = preferenceStore
        val workspaces = uiState.value.workspaces
        val sb = StringBuilder()
        sb.appendLine("PR Workspace diagnostics (sanitized — no tokens included)")
        sb.appendLine("App version: ${BuildConfig.VERSION_NAME} (versionCode ${BuildConfig.VERSION_CODE})")
        sb.appendLine("Android SDK: ${android.os.Build.VERSION.SDK_INT} (${android.os.Build.MODEL})")
        sb.appendLine("Update repo: ${BuildConfig.UPDATE_REPOSITORY_OWNER}/${BuildConfig.UPDATE_REPOSITORY_NAME}")
        sb.appendLine("Workspace count: ${workspaces.size}")
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        for ((index, ws) in workspaces.withIndex()) {
            sb.appendLine("[$index] provider=${ws.provider} authKind=${ws.authKind} enabled=${ws.enabled} health=${ws.health}")
            sb.appendLine("    label=${ws.displayName} accountId=${ws.accountId} providerScope=${ws.providerOwnerOrWorkspace}")
            sb.appendLine("    createdAt=${dateFormat.format(Date(ws.createdAt))} lastSync=${ws.lastSuccessfulSyncAt?.let { dateFormat.format(Date(it)) } ?: "never"}")
            ws.lastError?.let { sb.appendLine("    lastError=${Redactor.redact(it).take(240)}") }
        }
        return Redactor.redact(sb.toString())
    }
}
