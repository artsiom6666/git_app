package com.prworkspace.app.data.github

import kotlinx.serialization.json.JsonObject
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming

interface GitHubApi {
    @GET("user")
    suspend fun currentUser(): Response<GhUser>

    @GET("user/orgs")
    suspend fun listUserOrgs(
        @Query("per_page") perPage: Int = 100,
        @Query("page") page: Int = 1,
    ): Response<List<GhOrg>>

    @GET("user/repos")
    suspend fun listUserRepos(
        @Query("per_page") perPage: Int = 50,
        @Query("page") page: Int = 1,
        @Query("sort") sort: String = "pushed",
        @Query("affiliation") affiliation: String = "owner,collaborator,organization_member",
    ): Response<List<GhRepo>>

    @GET("repos/{owner}/{repo}")
    suspend fun getRepo(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
    ): Response<GhRepo>

    @GET("repos/{owner}/{repo}/pulls/{number}")
    suspend fun getPull(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("number") number: Long,
    ): Response<GhPull>

    @Streaming
    @GET("repos/{owner}/{repo}/pulls/{number}")
    suspend fun getPullDiff(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("number") number: Long,
        @Header("Accept") accept: String = "application/vnd.github.diff",
    ): Response<ResponseBody>

    @GET("search/issues")
    suspend fun searchIssues(
        @Query("q") query: String,
        @Query("per_page") perPage: Int = 50,
        @Query("page") page: Int = 1,
        @Query("sort") sort: String = "updated",
        @Query("order") order: String = "desc",
    ): Response<GhSearchResponse>

    @POST("graphql")
    suspend fun graphql(@Body body: JsonObject): Response<JsonObject>

    @GET("repos/{owner}/{repo}/pulls")
    suspend fun listRepoPulls(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Query("state") state: String = "open",
        @Query("per_page") perPage: Int = 100,
        @Query("page") page: Int = 1,
    ): Response<List<GhPull>>

    @GET("repos/{owner}/{repo}/pulls/{number}/reviews")
    suspend fun listReviews(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("number") number: Long,
        @Query("per_page") perPage: Int = 100,
        @Query("page") page: Int = 1,
    ): Response<List<GhReview>>

    @POST("repos/{owner}/{repo}/pulls/{number}/reviews")
    suspend fun createReview(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("number") number: Long,
        @Body body: GhCreateReviewBody,
    ): Response<GhReview>

    @GET("repos/{owner}/{repo}/issues/{number}/comments")
    suspend fun listIssueComments(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("number") number: Long,
        @Query("per_page") perPage: Int = 100,
        @Query("page") page: Int = 1,
    ): Response<List<GhIssueComment>>

    @POST("repos/{owner}/{repo}/issues/{number}/comments")
    suspend fun createIssueComment(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("number") number: Long,
        @Body body: JsonObject,
    ): Response<GhIssueComment>

    @GET("repos/{owner}/{repo}/pulls/{number}/comments")
    suspend fun listReviewComments(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("number") number: Long,
        @Query("per_page") perPage: Int = 100,
        @Query("page") page: Int = 1,
    ): Response<List<GhReviewComment>>

    @POST("repos/{owner}/{repo}/pulls/{number}/comments")
    suspend fun createReviewComment(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("number") number: Long,
        @Body body: GhInlineCommentBody,
    ): Response<GhReviewComment>

    @GET("repos/{owner}/{repo}/pulls/{number}/files")
    suspend fun listPullFiles(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("number") number: Long,
        @Query("per_page") perPage: Int = 100,
        @Query("page") page: Int = 1,
    ): Response<List<GhFile>>

    @GET("repos/{owner}/{repo}/pulls/{number}/commits")
    suspend fun listPullCommits(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("number") number: Long,
        @Query("per_page") perPage: Int = 100,
        @Query("page") page: Int = 1,
    ): Response<List<GhCommit>>

    @GET("repos/{owner}/{repo}/commits/{ref}/status")
    suspend fun combinedStatus(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("ref") ref: String,
    ): Response<GhCombinedStatus>

    @GET("repos/{owner}/{repo}/compare/{range}")
    suspend fun compare(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path(value = "range", encoded = true) range: String,
    ): Response<GhCompare>

    @POST("repos/{owner}/{repo}/pulls")
    suspend fun createPull(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Body body: GhCreatePrBody,
    ): Response<GhPull>

    @PATCH("repos/{owner}/{repo}/pulls/{number}")
    suspend fun updatePull(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("number") number: Long,
        @Body body: JsonObject,
    ): Response<GhPull>

    @POST("repos/{owner}/{repo}/pulls/{number}/requested_reviewers")
    suspend fun requestReviewers(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("number") number: Long,
        @Body body: GhRequestReviewersBody,
    ): Response<GhPull>

    @PUT("repos/{owner}/{repo}/pulls/{number}/merge")
    suspend fun mergePull(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("number") number: Long,
        @Body body: JsonObject,
    ): Response<GhMergeResponseDto>

    @PUT("repos/{owner}/{repo}/pulls/{number}/update-branch")
    suspend fun updateBranch(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("number") number: Long,
        @Body body: JsonObject,
    ): Response<ResponseBody>

    @GET("repos/{owner}/{repo}/branches")
    suspend fun listBranches(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Query("per_page") perPage: Int = 100,
        @Query("page") page: Int = 1,
    ): Response<List<GhBranch>>

    @GET("repos/{owner}/{repo}/assignees")
    suspend fun listAssignees(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Query("per_page") perPage: Int = 100,
        @Query("page") page: Int = 1,
    ): Response<List<GhUser>>

}

@kotlinx.serialization.Serializable
data class GhMergeResponseDto(
    val merged: Boolean = false,
    val sha: String? = null,
    val message: String? = null,
)
