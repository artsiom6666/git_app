package com.prworkspace.app.data.github

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class GhOrg(val login: String = "")

@Serializable
data class GhUser(
    val id: Long,
    val login: String = "",
    val name: String? = null,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("html_url") val htmlUrl: String? = null,
)

@Serializable
data class GhPermissions(
    val push: Boolean = false,
    val pull: Boolean = true,
    val admin: Boolean = false,
)

@Serializable
data class GhRepo(
    val id: Long,
    val name: String,
    @SerialName("full_name") val fullName: String,
    val owner: GhUser? = null,
    @SerialName("private") val isPrivate: Boolean = false,
    @SerialName("default_branch") val defaultBranch: String = "main",
    @SerialName("html_url") val htmlUrl: String = "",
    val archived: Boolean = false,
    @SerialName("allow_merge_commit") val allowMergeCommit: Boolean? = null,
    @SerialName("allow_squash_merge") val allowSquashMerge: Boolean? = null,
    val permissions: GhPermissions? = null,
)

@Serializable
data class GhRef(
    val ref: String = "",
    val sha: String = "",
    val repo: GhRepo? = null,
)

@Serializable
data class GhPull(
    val id: Long,
    val number: Long,
    @SerialName("node_id") val nodeId: String? = null,
    val title: String = "",
    val body: String? = null,
    val state: String = "open",
    val draft: Boolean = false,
    val user: GhUser? = null,
    val head: GhRef? = null,
    val base: GhRef? = null,
    val assignees: List<GhUser> = emptyList(),
    @SerialName("requested_reviewers") val requestedReviewers: List<GhUser> = emptyList(),
    val mergeable: Boolean? = null,
    @SerialName("mergeable_state") val mergeableState: String? = null,
    val merged: Boolean? = null,
    val additions: Int? = null,
    val deletions: Int? = null,
    @SerialName("changed_files") val changedFiles: Int? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("html_url") val htmlUrl: String = "",
)

@Serializable
data class GhReview(
    val id: Long,
    val user: GhUser? = null,
    val state: String = "COMMENTED",
    @SerialName("submitted_at") val submittedAt: String? = null,
    @SerialName("commit_id") val commitId: String? = null,
    val body: String? = null,
)

@Serializable
data class GhIssueComment(
    val id: Long,
    val user: GhUser? = null,
    val body: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("html_url") val htmlUrl: String? = null,
)

@Serializable
data class GhReviewComment(
    val id: Long,
    val user: GhUser? = null,
    val body: String? = null,
    val path: String? = null,
    val line: Int? = null,
    @SerialName("original_line") val originalLine: Int? = null,
    val position: Int? = null,
    val side: String? = null,
    @SerialName("diff_hunk") val diffHunk: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("in_reply_to_id") val replyToId: Long? = null,
    @SerialName("commit_id") val commitId: String? = null,
    @SerialName("original_commit_id") val originalCommitId: String? = null,
)

@Serializable
data class GhFile(
    val sha: String? = null,
    val filename: String,
    val status: String = "modified",
    val additions: Int = 0,
    val deletions: Int = 0,
    val changes: Int = 0,
    val patch: String? = null,
    @SerialName("previous_filename") val previousFilename: String? = null,
    @SerialName("blob_url") val blobUrl: String? = null,
)

@Serializable
data class GhCommitAuthor(
    val name: String? = null,
    val email: String? = null,
    val date: String? = null,
)

@Serializable
data class GhCommitDetails(
    val message: String = "",
    val author: GhCommitAuthor? = null,
)

@Serializable
data class GhCommit(
    val sha: String,
    @SerialName("commit") val details: GhCommitDetails? = null,
    val author: GhUser? = null,
    @SerialName("html_url") val htmlUrl: String? = null,
)

@Serializable
data class GhBranchCommit(val sha: String)

@Serializable
data class GhBranch(
    val name: String,
    val commit: GhBranchCommit,
    val protected: Boolean = false,
)

@Serializable
data class GhSearchItem(
    val id: Long,
    val number: Long,
    val title: String = "",
    val state: String = "open",
    val draft: Boolean = false,
    val user: GhUser? = null,
    @SerialName("repository_url") val repositoryUrl: String? = null,
    val assignees: List<GhUser> = emptyList(),
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("html_url") val htmlUrl: String = "",
)

@Serializable
data class GhSearchResponse(
    @SerialName("total_count") val totalCount: Int = 0,
    @SerialName("incomplete_results") val incompleteResults: Boolean = false,
    val items: List<GhSearchItem> = emptyList(),
)

@Serializable
data class GhStatusItem(
    val state: String = "",
    val context: String? = null,
)

@Serializable
data class GhCombinedStatus(
    val state: String = "unknown",
    @SerialName("total_count") val totalCount: Int = 0,
    val statuses: List<GhStatusItem> = emptyList(),
)

@Serializable
data class GhCompare(
    val status: String = "",
    @SerialName("ahead_by") val aheadBy: Int? = null,
    @SerialName("behind_by") val behindBy: Int? = null,
    @SerialName("merge_base_commit") val mergeBaseCommit: GhCommit? = null,
    val commits: List<GhCommit> = emptyList(),
    val files: List<GhFile>? = null,
)

@Serializable
data class GhCreatePrBody(
    val title: String,
    val head: String,
    val base: String,
    val body: String? = null,
    val draft: Boolean = true,
)

@Serializable
data class GhCreateReviewBody(
    val event: String,
    val body: String? = null,
)

@Serializable
data class GhInlineCommentBody(
    val body: String,
    @SerialName("commit_id") val commitId: String,
    val path: String,
    val line: Int? = null,
    val side: String? = null,
    @SerialName("in_reply_to") val inReplyTo: Long? = null,
)

@Serializable
data class GhRequestReviewersBody(val reviewers: List<String>)
