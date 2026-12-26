package com.prworkspace.app.data.bitbucket

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class BbHref(val href: String? = null)

@Serializable
data class BbUser(
    val uuid: String? = null,
    @SerialName("account_id") val accountId: String? = null,
    @SerialName("display_name") val displayName: String? = null,
    val nickname: String? = null,
    val links: Map<String, BbHref> = emptyMap(),
)

@Serializable
data class BbPaginated<T>(
    val values: List<T> = emptyList(),
    val next: String? = null,
    val previous: String? = null,
    val page: Int? = null,
    val size: Int? = null,
    val pagelen: Int? = null,
)

@Serializable
data class BbParticipant(
    val user: BbUser? = null,
    val role: String? = null,
    val approved: Boolean = false,
    val state: String? = null,
    @SerialName("participated_on") val participatedOn: String? = null,
)

@Serializable
data class BbBranchRef(
    val name: String? = null,
    @SerialName("merge_strategies") val mergeStrategies: List<String>? = null,
    @SerialName("default_merge_strategy") val defaultMergeStrategy: String? = null,
)

@Serializable
data class BbCommitRef(val hash: String? = null)

@Serializable
data class BbRepoRef(
    val uuid: String? = null,
    @SerialName("full_name") val fullName: String? = null,
    val name: String? = null,
    val slug: String? = null,
    val links: Map<String, BbHref> = emptyMap(),
)

@Serializable
data class BbEndpoint(
    val branch: BbBranchRef? = null,
    val commit: BbCommitRef? = null,
    val repository: BbRepoRef? = null,
)

@Serializable
data class BbContent(
    val raw: String? = null,
    val markup: String? = null,
)

@Serializable
data class BbPr(
    val id: Long = 0,
    val title: String = "",
    val description: String? = null,
    val summary: BbContent? = null,
    val state: String = "OPEN",
    val draft: Boolean = false,
    @SerialName("close_source_branch") val closeSourceBranch: Boolean? = null,
    val author: BbUser? = null,
    val reviewers: List<BbUser> = emptyList(),
    val participants: List<BbParticipant> = emptyList(),
    val assignees: List<BbUser>? = null,
    val source: BbEndpoint? = null,
    val destination: BbEndpoint? = null,
    val links: Map<String, BbHref> = emptyMap(),
    @SerialName("created_on") val createdOn: String? = null,
    @SerialName("updated_on") val updatedOn: String? = null,
    @SerialName("comment_count") val commentCount: Int = 0,
)

@Serializable
data class BbBranchName(val name: String? = null)

@Serializable
data class BbRepo(
    val uuid: String? = null,
    val name: String? = null,
    @SerialName("full_name") val fullName: String? = null,
    val slug: String? = null,
    @SerialName("is_private") val isPrivate: Boolean = false,
    val mainbranch: BbBranchName? = null,
    val links: Map<String, BbHref> = emptyMap(),
)

@Serializable
data class BbBranch(
    val name: String? = null,
    val target: BbCommitRef? = null,
)

@Serializable
data class BbDiffFile(
    val path: String? = null,
    val attributes: List<String> = emptyList(),
    @SerialName("escaped_path") val escapedPath: String? = null,
)

@Serializable
data class BbDiffstat(
    val status: String = "modified",
    @SerialName("lines_added") val linesAdded: Int = 0,
    @SerialName("lines_removed") val linesRemoved: Int = 0,
    val old: BbDiffFile? = null,
    val new: BbDiffFile? = null,
)

@Serializable
data class BbInline(
    val path: String? = null,
    val from: Int? = null,
    val to: Int? = null,
    @SerialName("start_from") val startFrom: Int? = null,
    @SerialName("start_to") val startTo: Int? = null,
)

@Serializable
data class BbParent(val id: Long? = null)

@Serializable
data class BbComment(
    val id: Long = 0,
    val content: BbContent? = null,
    val user: BbUser? = null,
    @SerialName("created_on") val createdOn: String? = null,
    @SerialName("updated_on") val updatedOn: String? = null,
    val inline: BbInline? = null,
    val parent: BbParent? = null,
    val deleted: Boolean = false,
    val resolution: JsonObject? = null,
)

@Serializable
data class BbCommitUser(
    val raw: String? = null,
    @SerialName("display_name") val displayName: String? = null,
    val uuid: String? = null,
    val links: Map<String, BbHref> = emptyMap(),
)

@Serializable
data class BbCommit(
    val hash: String = "",
    val message: String = "",
    val date: String? = null,
    val author: BbCommitUser? = null,
    val links: Map<String, BbHref> = emptyMap(),
)

@Serializable
data class BbMergeabilityCheck(
    val type: String = "",
    val status: String = "UNKNOWN",
    val required: Boolean = false,
    val blocking: Boolean = false,
    val reason: String? = null,
)

@Serializable
data class BbMergeabilityResponse(
    val values: List<BbMergeabilityCheck> = emptyList(),
)

@Serializable
data class BbBranchInBody(val name: String)

@Serializable
data class BbPrSourceBody(val branch: BbBranchInBody)

@Serializable
data class BbReviewerBody(val uuid: String)

@Serializable
data class BbCreatePrBody(
    val title: String,
    val description: String? = null,
    val source: BbPrSourceBody,
    val destination: BbPrSourceBody,
    val reviewers: List<BbReviewerBody>? = null,
    val draft: Boolean = true,
    @SerialName("close_source_branch") val closeSourceBranch: Boolean = false,
)
