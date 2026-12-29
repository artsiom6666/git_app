package com.prworkspace.app.domain.pr

import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.common.OperationState
import com.prworkspace.app.core.common.Redactor
import com.prworkspace.app.core.common.toOperationState
import com.prworkspace.app.core.model.Comment
import com.prworkspace.app.core.model.CreatePrInput
import com.prworkspace.app.core.model.InlineTarget
import com.prworkspace.app.core.model.MergeResultInfo
import com.prworkspace.app.core.model.MergeStatus
import com.prworkspace.app.core.model.MergeStrategy
import com.prworkspace.app.core.model.PrKey
import com.prworkspace.app.core.model.PrState
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.ReviewerCandidate
import com.prworkspace.app.data.local.AsyncOperationEntity
import com.prworkspace.app.data.remote.ProviderSessionManager
import com.prworkspace.app.data.repository.PrRepository
import com.prworkspace.app.domain.workspace.friendlyWorkspaceError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import javax.inject.Inject

/**
 * Coordinates review, merge, and branch-update mutations through the common OperationState machine.
 * Rules preserved:
 * - Never report merge success before provider confirmation.
 * - Stale head refreshes PR state instead of retrying blindly.
 * - Bitbucket async merge task references are persisted and survive recreation.
 * - After every successful mutation affected PR & queues are refreshed.
 */
class PrActionUseCases @Inject constructor(
    private val sessionManager: ProviderSessionManager,
    private val prRepository: PrRepository,
    private val clock: Clock,
) {
    suspend fun postGeneralComment(workspaceId: String, prKey: PrKey, body: String): OperationState<Comment> {
        if (body.isBlank()) return OperationState.RetryableError("Comment cannot be empty.")
        return runMutation(workspaceId) {
            val created = provider(sessionManager, workspaceId).addGeneralComment(prKey, body)
            prRepository.deleteDraft("comment:$workspaceId:${prKey.repositoryFullName}:${prKey.number}")
            created
        }
    }

    suspend fun postInlineComment(
        workspaceId: String,
        prKey: PrKey,
        target: InlineTarget,
        body: String,
        headSha: String,
    ): OperationState<Comment> {
        if (body.isBlank()) return OperationState.RetryableError("Inline comment cannot be empty.")
        return runMutation(workspaceId) {
            val provider = provider(sessionManager, workspaceId)
            val caps = runCatching { provider.getCapabilities(prRepository.getCachedPr(workspaceId, prKey) ?: provider.getPullRequest(prKey)) }.getOrNull()
            if (caps != null && !caps.supportsInlineComments) {
                throw com.prworkspace.app.core.common.ProviderException.ForbiddenException("Inline comments are not supported on this pull request.")
            }
            provider.addInlineComment(prKey, target, body, headSha)
        }
    }

    suspend fun approve(workspaceId: String, prKey: PrKey, body: String?): OperationState<String> {
        return runMutation(workspaceId) {
            val provider = provider(sessionManager, workspaceId)
            provider.approve(prKey, body)
            afterSuccessfulMutation(workspaceId, prKey)
            "Approved pull request #${prKey.number}."
        }
    }

    suspend fun requestChanges(workspaceId: String, prKey: PrKey, body: String?): OperationState<String> {
        return runMutation(workspaceId) {
            val provider = provider(sessionManager, workspaceId)
            val cached = prRepository.getCachedPr(workspaceId, prKey)
            if (cached != null) {
                val caps = runCatching { provider.getCapabilities(cached) }.getOrNull()
                if (caps != null && !caps.canRequestChanges) {
                    throw com.prworkspace.app.core.common.ProviderException.ForbiddenException(
                        "Request changes is unavailable (you cannot request changes on your own pull request or it is a draft)."
                    )
                }
            }
            provider.requestChanges(prKey, body)
            afterSuccessfulMutation(workspaceId, prKey)
            "Requested changes on pull request #${prKey.number}."
        }
    }

    suspend fun merge(
        workspaceId: String,
        pr: PullRequestSummary,
        strategy: MergeStrategy,
        message: String?,
        closeSourceBranch: Boolean,
    ): OperationState<String> {
        if (!pr.isOpen) return OperationState.PermissionError("Pull request is no longer open.")
        if (pr.isDraft) return OperationState.PermissionError("Publish this draft pull request before merging.")

        return try {
            val provider = provider(sessionManager, workspaceId)
            val result = provider.merge(pr, strategy, message, closeSourceBranch)
            when (result.status) {
                MergeStatus.MERGED -> {
                    afterSuccessfulMutation(workspaceId, pr.prKey())
                    OperationState.Success(result.message.ifBlank { "Merged successfully." })
                }
                MergeStatus.ASYNC_PENDING -> {
                    handleAsyncMerge(workspaceId, pr, strategy, result.taskUrl)
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Throwable) {
            val state = e.toOperationState(isMutation = true)
            // Stale head: refresh PR instead of retrying blindly.
            if (state is OperationState.StaleHead) {
                prRepository.refreshPrSummary(workspaceId, pr.prKey())
            }
            state
        }
    }

    private suspend fun handleAsyncMerge(
        workspaceId: String,
        pr: PullRequestSummary,
        strategy: MergeStrategy,
        taskUrl: String?,
    ): OperationState<String> {
        val opId = asyncOpId(workspaceId, pr)
        if (!taskUrl.isNullOrBlank()) {
            prRepository.recordAsyncOperation(
                AsyncOperationEntity(
                    id = opId,
                    workspaceId = workspaceId,
                    repoId = pr.repositoryId,
                    prId = pr.id,
                    kind = "merge",
                    taskUrl = taskUrl,
                    expectedHeadSha = pr.sourceSha,
                    strategy = strategy.name,
                    createdAt = clock.nowMillis(),
                    status = "RUNNING",
                )
            )
        }

        val deadlineMs = clock.nowMillis() + 120_000L
        var attempt = 0
        while (clock.nowMillis() < deadlineMs) {
            attempt++
            if (!taskUrl.isNullOrBlank()) {
                val pollState = provider(sessionManager, workspaceId).pollMergeTask(pr, taskUrl)
                when (pollState) {
                    is OperationState.Running -> { /* keep polling */ }
                    is OperationState.Success -> {
                        prRepository.updateAsyncStatus(opId, "SUCCEEDED")
                        afterSuccessfulMutation(workspaceId, pr.prKey())
                        return OperationState.Success(pollState.value.message.ifBlank { "Merged successfully on Bitbucket." })
                    }
                    else -> {
                        // Before failing, check whether the PR actually merged (race with queue/task state).
                        val fresh = prRepository.refreshPrSummary(workspaceId, pr.prKey())
                        if (fresh?.state == PrState.MERGED) {
                            prRepository.updateAsyncStatus(opId, "SUCCEEDED")
                            afterSuccessfulMutation(workspaceId, pr.prKey())
                            return OperationState.Success("Pull request confirmed merged.")
                        }
                        prRepository.updateAsyncStatus(opId, "FAILED")
                        return when (pollState) {
                            is OperationState.StaleHead -> OperationState.StaleHead(pollState.message)
                            is OperationState.PermissionError -> OperationState.PermissionError(pollState.message)
                            is OperationState.Conflicted -> OperationState.Conflicted(pollState.message)
                            is OperationState.RetryableError -> OperationState.RetryableError(pollState.message)
                            is OperationState.UnknownRefreshRequired -> OperationState.UnknownRefreshRequired(pollState.message)
                            else -> OperationState.UnknownRefreshRequired("Merge task state unknown — refreshed pull request.")
                        }
                    }
                }
            } else {
                val fresh = prRepository.refreshPrSummary(workspaceId, pr.prKey())
                if (fresh?.state == PrState.MERGED) {
                    afterSuccessfulMutation(workspaceId, pr.prKey())
                    return OperationState.Success("Pull request confirmed merged.")
                }
            }
            val delayMs = minOf(1000L + attempt * 300L, 4000L)
            delay(delayMs)
        }

        prRepository.updateAsyncStatus(opId, "UNKNOWN_TIMEOUT")
        val fresh = prRepository.refreshPrSummary(workspaceId, pr.prKey())
        if (fresh?.state == PrState.MERGED) {
            return OperationState.Success("Pull request confirmed merged after background task timeout.")
        }
        return OperationState.UnknownRefreshRequired(
            "Merge task is still running on the provider. We refreshed the pull request, but it is not confirmed merged yet."
        )
    }

    /** Resumes persisted running async merges after app recreation (best-effort, bounded attempts). */
    suspend fun resumePendingMerges(workspaceId: String) {
        val running = prRepository.getRunningAsyncOperations()
            .filter { it.workspaceId == workspaceId && clock.nowMillis() - it.createdAt < 15 * 60_000L }
        for (op in running) {
            try {
                val pr = prRepository.getCachedPr(workspaceId, PrKey(op.repoId, op.prId.toLongOrNull() ?: continue))
                    ?: continue
                val provider = provider(sessionManager, workspaceId)
                var attempts = 0
                while (attempts < 10) {
                    attempts++
                    val st = provider.pollMergeTask(pr, op.taskUrl)
                    if (st is OperationState.Running) {
                        delay(2000L)
                        continue
                    }
                    if (st is OperationState.Success) {
                        prRepository.updateAsyncStatus(op.id, "SUCCEEDED")
                        afterSuccessfulMutation(workspaceId, pr.prKey())
                    } else {
                        prRepository.updateAsyncStatus(op.id, "FINISHED_NEEDS_CHECK")
                    }
                    break
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                // Ignore resume failures — user can refresh manually.
            }
        }
    }

    suspend fun updateBranch(workspaceId: String, pr: PullRequestSummary): OperationState<com.prworkspace.app.domain.pr.UpdateBranchResult> {
        if (!pr.isOpen) return OperationState.PermissionError("Pull request is not open.")
        return try {
            val provider = provider(sessionManager, workspaceId)
            val result = provider.updateBranch(pr)
            if (result.started) {
                delay(2000L) // GitHub branch update is asynchronous — allow a moment before refresh.
                prRepository.refreshPrSummary(workspaceId, pr.prKey())
            }
            OperationState.Success(result)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Throwable) {
            e.toOperationState(isMutation = true)
        }
    }

    suspend fun publishDraft(workspaceId: String, pr: PullRequestSummary): OperationState<PullRequestSummary> {
        return runMutation(workspaceId) {
            val updated = provider(sessionManager, workspaceId).publishPullRequest(pr)
            prRepository.refreshPrSummary(workspaceId, pr.prKey())
            updated
        }
    }

    suspend fun cancelDraft(workspaceId: String, pr: PullRequestSummary): OperationState<PullRequestSummary> {
        return runMutation(workspaceId) {
            val closed = provider(sessionManager, workspaceId).cancelPullRequest(pr)
            prRepository.refreshPrSummary(workspaceId, pr.prKey())
            closed
        }
    }

    /** Closes (GitHub state=closed) or declines (Bitbucket /decline) an open pull request without merging. */
    suspend fun closePullRequest(workspaceId: String, pr: PullRequestSummary): OperationState<String> {
        if (!pr.isOpen) return OperationState.PermissionError("Pull request is already closed or merged.")
        return runMutation(workspaceId) {
            provider(sessionManager, workspaceId).cancelPullRequest(pr)
            afterSuccessfulMutation(workspaceId, pr.prKey())
            "Closed pull request #${pr.number}."
        }
    }

    suspend fun createDraftAndReviewers(
        workspaceId: String,
        input: CreatePrInput,
        reviewers: List<ReviewerCandidate>,
    ): OperationState<Pair<com.prworkspace.app.core.model.CreatedDraft, String?>> {
        if (input.title.isBlank()) return OperationState.RetryableError("Title is required.")
        if (input.sourceBranch.isBlank() || input.targetBranch.isBlank()) return OperationState.RetryableError("Source and target branches are required.")
        if (input.sourceBranch == input.targetBranch) return OperationState.RetryableError("Source and target branches must differ.")

        return try {
            val provider = provider(sessionManager, workspaceId)
            val draft = provider.createDraftPullRequest(input)
            var warning: String? = null
            try {
                if (reviewers.isNotEmpty()) {
                    provider.assignReviewers(draft.pr, reviewers)
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Throwable) {
                warning = "Draft #${draft.pr.number} was created, but assigning reviewers failed: ${Redactor.redact(e.message ?: "error")}"
            }
            prRepository.refreshPrSummary(workspaceId, prKeyOfDraft(draft))
            OperationState.Success(draft to warning)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Throwable) {
            e.toOperationState(isMutation = true)
        }
    }

    private fun prKeyOfDraft(draft: com.prworkspace.app.core.model.CreatedDraft): PrKey =
        PrKey(draft.pr.repositoryFullName, draft.pr.number)

    private suspend fun afterSuccessfulMutation(workspaceId: String, prKey: PrKey) {
        prRepository.refreshPrSummary(workspaceId, prKey)
        // Refresh queues asynchronously-ish (bounded) so Home attention/assigned membership updates promptly.
        try {
            prRepository.syncWorkspace(workspaceId, maxPagesPerQueue = 2)
        } catch (_: Exception) {
        }
    }

    private fun asyncOpId(workspaceId: String, pr: PullRequestSummary): String =
        "$workspaceId:${pr.repositoryId}:${pr.id}:merge"

    private suspend fun provider(sm: ProviderSessionManager, workspaceId: String) = sm.providerFor(workspaceId)

    private fun PullRequestSummary.prKey(): PrKey = PrKey(repositoryFullName, number)

    private suspend fun <T> runMutation(workspaceId: String, block: suspend () -> T): OperationState<T> {
        return try {
            OperationState.Success(block())
        } catch (c: CancellationException) {
            throw c
        } catch (e: Throwable) {
            e.toOperationState(isMutation = true)
        }
    }
}
