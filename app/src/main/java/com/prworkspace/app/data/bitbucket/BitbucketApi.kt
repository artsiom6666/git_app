package com.prworkspace.app.data.bitbucket

import kotlinx.serialization.json.JsonObject
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming
import retrofit2.http.Url

/**
 * Lightweight list payload for queues that do not need Bitbucket's expensive `participants` expansion
 * (participants/reviewers are excluded from /pullrequests collections by default for performance reasons)
 * nor full PR descriptions (`description`/`summary.raw`). Descriptions and review summaries are merged from
 * cache via PrSummaryMerger or loaded by the detail endpoint.
 */
const val BB_PR_LIST_FIELDS =
    "values.id,values.title,values.state,values.draft," +
        "values.author.uuid,values.author.display_name,values.author.nickname,values.author.account_id,values.author.links.avatar.href," +
        "values.reviewers.uuid,values.source.branch.name,values.source.commit.hash," +
        "values.destination.branch.name,values.destination.commit.hash,values.destination.branch.merge_strategies," +
        "values.destination.repository.full_name,values.destination.repository.uuid," +
        "values.links.html.href,values.created_on,values.updated_on,values.comment_count,next,page,pagelen,size"

/** Authored queue keeps `participants` so requested-changes / approvals power the Needs attention section. */
const val BB_PR_AUTHORED_FIELDS = BB_PR_LIST_FIELDS +
    ",values.participants.user.uuid,values.participants.state,values.participants.approved"

const val BB_COMMENT_FIELDS =
    "values.id,values.content.raw,values.user.uuid,values.user.display_name,values.user.links.avatar.href," +
        "values.created_on,values.updated_on,values.inline.path,values.inline.from,values.inline.to,values.inline.start_from,values.inline.start_to," +
        "values.parent.id,values.deleted,values.resolution.type,next,page"

const val BB_DIFFSTAT_FIELDS =
    "values.status,values.lines_added,values.lines_removed,values.old.path,values.old.attributes,values.new.path,values.new.attributes,next,page"

const val BB_REPO_FIELDS =
    "values.uuid,values.name,values.full_name,values.slug,values.is_private,values.mainbranch.name,values.links.html.href,next,page,size"

interface BitbucketApi {
    @GET("user")
    suspend fun currentUser(): Response<BbUser>

    @GET("workspaces/{workspace}")
    suspend fun getWorkspace(@Path("workspace") workspace: String): Response<JsonObject>

    @GET("repositories/{workspace}")
    suspend fun listRepos(
        @Path("workspace") workspace: String,
        @Query("pagelen") pagelen: Int = 50,
        @Query("page") page: Int = 1,
        @Query("sort") sort: String? = "-updated_on",
        @Query("fields") fields: String = BB_REPO_FIELDS,
    ): Response<BbPaginated<BbRepo>>

    @GET
    suspend fun nextRepoPage(@Url url: String): Response<BbPaginated<BbRepo>>

    @GET("workspaces/{workspace}/pullrequests/{selectedUser}")
    suspend fun listAuthoredByUser(
        @Path("workspace") workspace: String,
        @Path("selectedUser") selectedUser: String,
        @Query("state") state: String = "OPEN",
        @Query("pagelen") pagelen: Int = 50,
        @Query("sort") sort: String? = "-updated_on",
        @Query("q") q: String? = null,
        @Query("fields") fields: String = BB_PR_AUTHORED_FIELDS,
    ): Response<BbPaginated<BbPr>>

    @GET("repositories/{workspace}/{repoSlug}/pullrequests")
    suspend fun listRepoPulls(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Query("state") states: List<String> = listOf("OPEN"),
        @Query("pagelen") pagelen: Int = 50,
        @Query("page") page: Int = 1,
        @Query("q") q: String? = null,
        @Query("sort") sort: String? = "-updated_on",
        @Query("fields") fields: String = BB_PR_LIST_FIELDS,
    ): Response<BbPaginated<BbPr>>

    @GET("workspaces/{workspace}/pullrequests")
    suspend fun listWorkspacePullRequests(
        @Path("workspace") workspace: String,
        @Query("state") state: String = "OPEN",
        @Query("pagelen") pagelen: Int = 1,
        @Query("page") page: Int = 1,
        @Query("q") q: String? = null,
        @Query("fields") fields: String = "size",
    ): Response<BbPaginated<BbPr>>

    @GET
    suspend fun nextPrPage(@Url url: String): Response<BbPaginated<BbPr>>

    @GET
    suspend fun nextPrCommentsPage(@Url url: String): Response<BbPaginated<BbComment>>

    @GET
    suspend fun getMembersByUrl(@Url url: String): Response<JsonObject>

    @GET("repositories/{workspace}/{repoSlug}/pullrequests/{id}")
    suspend fun getPull(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Path("id") id: Long,
    ): Response<BbPr>

    @PUT("repositories/{workspace}/{repoSlug}/pullrequests/{id}")
    suspend fun updatePull(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Path("id") id: Long,
        @Body body: JsonObject,
    ): Response<BbPr>

    @POST("repositories/{workspace}/{repoSlug}/pullrequests")
    suspend fun createPull(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Body body: BbCreatePrBody,
    ): Response<BbPr>

    @POST("repositories/{workspace}/{repoSlug}/pullrequests/{id}/decline")
    suspend fun declinePull(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Path("id") id: Long,
    ): Response<BbPr>

    @GET("repositories/{workspace}/{repoSlug}/pullrequests/{id}/mergeability/checks")
    suspend fun getMergeabilityChecks(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Path("id") id: Long,
        @Query("fields") fields: String = "values.type,values.status,values.required,values.blocking,values.reason",
    ): Response<BbMergeabilityResponse>

    @GET("repositories/{workspace}/{repoSlug}/pullrequests/{id}/conflicts")
    suspend fun getConflicts(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Path("id") id: Long,
    ): Response<JsonObject>

    @POST("repositories/{workspace}/{repoSlug}/pullrequests/{id}/approve")
    suspend fun approve(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Path("id") id: Long,
    ): Response<JsonObject>

    @POST("repositories/{workspace}/{repoSlug}/pullrequests/{id}/request-changes")
    suspend fun requestChanges(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Path("id") id: Long,
    ): Response<JsonObject>

    @GET("repositories/{workspace}/{repoSlug}/pullrequests/{id}/comments")
    suspend fun listComments(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Path("id") id: Long,
        @Query("pagelen") pagelen: Int = 50,
        @Query("page") page: Int = 1,
        @Query("fields") fields: String = BB_COMMENT_FIELDS
    ): Response<BbPaginated<BbComment>>

    @POST("repositories/{workspace}/{repoSlug}/pullrequests/{id}/comments")
    suspend fun createComment(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Path("id") id: Long,
        @Body body: JsonObject,
    ): Response<BbComment>

    @GET("repositories/{workspace}/{repoSlug}/pullrequests/{id}/commits")
    suspend fun listPullCommits(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Path("id") id: Long,
        @Query("pagelen") pagelen: Int = 50,
        @Query("page") page: Int = 1,
    ): Response<BbPaginated<BbCommit>>

    @GET("repositories/{workspace}/{repoSlug}/pullrequests/{id}/diffstat")
    suspend fun listPullDiffstat(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Path("id") id: Long,
        @Query("pagelen") pagelen: Int = 100,
        @Query("page") page: Int = 1,
        @Query("fields") fields: String = BB_DIFFSTAT_FIELDS,
    ): Response<BbPaginated<BbDiffstat>>

    @Streaming
    @GET("repositories/{workspace}/{repoSlug}/pullrequests/{id}/diff")
    suspend fun getPullPathDiff(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Path("id") id: Long,
        @Query("path") path: String,
        @Query("binary") binary: Boolean = true,
    ): Response<ResponseBody>

    @Streaming
    @GET("repositories/{workspace}/{repoSlug}/diff/{spec}")
    suspend fun getPathDiff(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Path("spec") spec: String,
        @Query("path") path: String,
        @Query("topic") topic: Boolean = true,
        @Query("binary") binary: Boolean = true,
    ): Response<ResponseBody>

    @POST("repositories/{workspace}/{repoSlug}/pullrequests/{id}/merge")
    suspend fun mergePull(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Path("id") id: Long,
        @Body body: JsonObject,
    ): Response<ResponseBody>

    @GET
    suspend fun getTaskStatus(@Url url: String): Response<ResponseBody>

    @GET("repositories/{workspace}/{repoSlug}/refs/branches")
    suspend fun listBranches(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Query("pagelen") pagelen: Int = 100,
        @Query("page") page: Int = 1,
        @Query("q") q: String? = null,
    ): Response<BbPaginated<BbBranch>>

    @GET("repositories/{workspace}/{repoSlug}/refs/branches/{name}")
    suspend fun getBranch(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Path("name") name: String,
    ): Response<BbBranch>

    @GET("workspaces/{workspace}/members")
    suspend fun listWorkspaceMembers(
        @Path("workspace") workspace: String,
        @Query("pagelen") pagelen: Int = 50,
        @Query("page") page: Int = 1,
        @Query("fields") fields: String = "values.user.uuid,values.user.display_name,values.user.links.avatar.href,values.uuid,values.display_name,values.links.avatar.href,next",
    ): Response<JsonObject>

    @GET("repositories/{workspace}/{repoSlug}/diffstat/{spec}")
    suspend fun compareDiffstat(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Path("spec") spec: String,
        @Query("topic") topic: Boolean = true,
        @Query("pagelen") pagelen: Int = 100,
        @Query("page") page: Int = 1,
        @Query("fields") fields: String = BB_DIFFSTAT_FIELDS,
    ): Response<BbPaginated<BbDiffstat>>

    @GET("repositories/{workspace}/{repoSlug}/commits")
    suspend fun listCommitsRange(
        @Path("workspace") workspace: String,
        @Path("repoSlug") repoSlug: String,
        @Query("include") include: String? = null,
        @Query("exclude") exclude: String? = null,
        @Query("pagelen") pagelen: Int = 50,
        @Query("page") page: Int = 1,
        @Query("fields") fields: String = "size,values.hash,values.message,values.date,values.author.raw,values.author.display_name,values.author.uuid,values.links.html.href,next",
    ): Response<BbPaginated<BbCommit>>

}
