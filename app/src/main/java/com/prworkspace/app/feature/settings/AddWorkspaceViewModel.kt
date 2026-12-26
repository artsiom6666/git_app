package com.prworkspace.app.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.domain.workspace.AddBitbucketWorkspaceUseCase
import com.prworkspace.app.domain.workspace.AddGitHubWorkspaceUseCase
import com.prworkspace.app.domain.workspace.friendlyWorkspaceError
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class AddWorkspaceUiState(
    val provider: ProviderType = ProviderType.GITHUB,
    val authKind: AuthKind = AuthKind.GITHUB_PAT,
    val label: String = "",
    val githubOwnerLabel: String = "",
    val bitbucketSlug: String = "",
    val bitbucketEmail: String = "",
    val tokenField: String = "", // obscured in UI; cleared immediately after submit attempt
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null,
    val createdWorkspace: Workspace? = null,
)

@HiltViewModel
class AddWorkspaceViewModel @Inject constructor(
    private val addGitHubWorkspace: AddGitHubWorkspaceUseCase,
    private val addBitbucketWorkspace: AddBitbucketWorkspaceUseCase,
) : ViewModel() {
    private val _state = MutableStateFlow(AddWorkspaceUiState())
    val state: StateFlow<AddWorkspaceUiState> = _state.asStateFlow()

    fun setProvider(provider: ProviderType) {
        _state.value = _state.value.copy(
            provider = provider,
            authKind = if (provider == ProviderType.GITHUB) AuthKind.GITHUB_PAT else AuthKind.BITBUCKET_PERSONAL_API_TOKEN,
            tokenField = "",
            errorMessage = null,
        )
    }

    fun setBitbucketAuthKind(kind: AuthKind) {
        if (kind != AuthKind.BITBUCKET_PERSONAL_API_TOKEN && kind != AuthKind.BITBUCKET_ACCESS_TOKEN) return
        _state.value = _state.value.copy(authKind = kind, tokenField = "", errorMessage = null)
    }

    fun updateLabel(value: String) { _state.value = _state.value.copy(label = value) }
    fun updateGithubOwner(value: String) { _state.value = _state.value.copy(githubOwnerLabel = value) }
    fun updateBitbucketSlug(value: String) { _state.value = _state.value.copy(bitbucketSlug = value) }
    fun updateBitbucketEmail(value: String) { _state.value = _state.value.copy(bitbucketEmail = value) }
    fun updateTokenField(value: String) {
        if (_state.value.isSubmitting) return
        _state.value = _state.value.copy(tokenField = value, errorMessage = null)
    }

    fun submit() {
        val s = _state.value
        if (s.isSubmitting) return
        val rawToken = s.tokenField.trim()
        if (rawToken.isEmpty()) {
            _state.value = s.copy(errorMessage = "Token cannot be empty.")
            return
        }
        // Clear plaintext token from UI state immediately; keep a CharArray copy for the validation call only.
        val chars = rawToken.toCharArray()
        _state.value = s.copy(tokenField = "", isSubmitting = true, errorMessage = null)

        viewModelScope.launch {
            try {
                val ws = when (s.provider) {
                    ProviderType.GITHUB -> addGitHubWorkspace(chars, s.label, s.githubOwnerLabel)
                    ProviderType.BITBUCKET -> addBitbucketWorkspace(
                        workspaceSlug = s.bitbucketSlug,
                        email = s.bitbucketEmail,
                        token = chars,
                        label = s.label,
                        authKind = s.authKind,
                    )
                }
                _state.value = _state.value.copy(isSubmitting = false, createdWorkspace = ws)
            } catch (e: Throwable) {
                _state.value = _state.value.copy(
                    isSubmitting = false,
                    errorMessage = friendlyWorkspaceError(e),
                )
            } finally {
                chars.fill('\u0000')
            }
        }
    }

    fun onCreatedConsumed() {
        _state.value = _state.value.copy(createdWorkspace = null)
    }
}
