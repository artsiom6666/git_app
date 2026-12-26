package com.prworkspace.app.domain.workspace

import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.common.ProviderException
import com.prworkspace.app.core.common.Redactor
import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.core.model.WorkspaceHealth
import com.prworkspace.app.data.remote.ProviderSessionManager
import com.prworkspace.app.data.repository.WorkspaceRepository
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

class AddGitHubWorkspaceUseCase @Inject constructor(
    private val sessionManager: ProviderSessionManager,
    private val workspaceRepository: WorkspaceRepository,
    private val clock: Clock,
) {
    suspend operator fun invoke(token: CharArray, label: String, ownerLabel: String): Workspace {
        val cleanToken = token.concatToString().trim()
        require(cleanToken.isNotBlank()) { "Paste a GitHub token first." }
        Redactor.registerSecret(cleanToken)
        val id = workspaceRepository.newLocalUuid()
        val probeWorkspace = Workspace(
            id = id,
            provider = ProviderType.GITHUB,
            displayName = label.ifBlank { "GitHub" },
            providerOwnerOrWorkspace = ownerLabel.trim(),
            accountId = "",
            accountDisplayName = "",
            authKind = AuthKind.GITHUB_PAT,
            createdAt = clock.nowMillis(),
        )
        val provider = sessionManager.createForWorkspace(probeWorkspace, { cleanToken }, diffCache = null)
        val account = provider.validateWorkspace()
        val display = label.trim().ifBlank { "GitHub (${account.username})" }
        val workspace = probeWorkspace.copy(
            displayName = display,
            accountId = account.id,
            accountDisplayName = account.displayName,
            avatarUrl = account.avatarUrl,
            health = WorkspaceHealth.HEALTHY,
        )
        workspaceRepository.insert(workspace, cleanToken.toCharArray())
        return workspace
    }

}

class AddBitbucketWorkspaceUseCase @Inject constructor(
    private val sessionManager: ProviderSessionManager,
    private val workspaceRepository: WorkspaceRepository,
    private val clock: Clock,
) {
    suspend operator fun invoke(
        workspaceSlug: String,
        email: String,
        token: CharArray,
        label: String,
        authKind: AuthKind = AuthKind.BITBUCKET_PERSONAL_API_TOKEN,
    ): Workspace {
        val slug = workspaceSlug.trim()
        require(slug.isNotBlank()) { "Bitbucket workspace slug is required." }
        val cleanToken = token.concatToString().trim()
        require(cleanToken.isNotBlank()) { "Paste an API token first." }
        if (authKind == AuthKind.BITBUCKET_PERSONAL_API_TOKEN) {
            require(email.isNotBlank()) { "Atlassian account email is required for personal API token Basic auth." }
        }
        Redactor.registerSecret(cleanToken)

        val id = workspaceRepository.newLocalUuid()
        val defaultLabel = when (authKind) {
            AuthKind.BITBUCKET_PERSONAL_API_TOKEN -> "Bitbucket ($slug)"
            else -> "Bitbucket token ($slug)"
        }
        val probe = Workspace(
            id = id,
            provider = ProviderType.BITBUCKET,
            displayName = label.trim().ifBlank { defaultLabel },
            providerOwnerOrWorkspace = slug,
            accountId = "",
            accountDisplayName = "",
            authKind = authKind,
            bitbucketEmail = if (authKind == AuthKind.BITBUCKET_PERSONAL_API_TOKEN) email.trim() else null,
            createdAt = clock.nowMillis(),
        )
        val provider = sessionManager.createForWorkspace(probe, { cleanToken }, diffCache = null)
        val account = provider.validateWorkspace()
        val finalWorkspace = probe.copy(
            accountId = account.id,
            accountDisplayName = account.displayName,
            avatarUrl = account.avatarUrl,
            health = WorkspaceHealth.HEALTHY,
        )
        workspaceRepository.insert(finalWorkspace, cleanToken.toCharArray())
        return finalWorkspace
    }
}

class ReplaceWorkspaceTokenUseCase @Inject constructor(
    private val sessionManager: ProviderSessionManager,
    private val workspaceRepository: WorkspaceRepository,
) {
    suspend operator fun invoke(workspaceId: String, newToken: CharArray, newEmail: String? = null): Workspace {
        val existing = workspaceRepository.getById(workspaceId)
            ?: throw IllegalArgumentException("Workspace not found.")
        val cleanToken = newToken.concatToString().trim()
        require(cleanToken.isNotBlank()) { "New token cannot be empty." }
        Redactor.registerSecret(cleanToken)

        val effectiveEmail = newEmail?.trim()?.takeIf { it.isNotBlank() } ?: existing.bitbucketEmail
        val probe = existing.copy(bitbucketEmail = effectiveEmail)
        val provider = sessionManager.createForWorkspace(probe, { cleanToken }, diffCache = null)
        val account = provider.validateWorkspace()

        workspaceRepository.replaceToken(
            workspace = existing,
            newAccountId = account.id,
            newAccountDisplayName = account.displayName,
            newAvatarUrl = account.avatarUrl,
            newEmail = effectiveEmail,
            plaintextToken = cleanToken.toCharArray(),
        )
        return workspaceRepository.getById(workspaceId) ?: existing.copy(accountId = account.id)
    }
}

class RemoveWorkspaceUseCase @Inject constructor(
    private val workspaceRepository: WorkspaceRepository,
) {
    suspend operator fun invoke(workspaceId: String) {
        workspaceRepository.removeWorkspace(workspaceId)
    }
}

fun friendlyWorkspaceError(e: Throwable): String {
    if (e is CancellationException) throw e
    val msg = Redactor.redact(e.message ?: "Could not validate token")
    return when (e) {
        is ProviderException.UnauthorizedException -> "Authentication failed. ${msg}"
        is ProviderException.ForbiddenException -> "Permission or SSO check failed. $msg"
        is ProviderException.NotFoundException -> "Workspace or repository access not found (404). $msg"
        is ProviderException.RateLimitException -> "Provider rate limit reached. Wait a minute and try again."
        is ProviderException.OfflineException -> "No network connection to the provider. Check internet access and retry."
        else -> msg
    }
}
