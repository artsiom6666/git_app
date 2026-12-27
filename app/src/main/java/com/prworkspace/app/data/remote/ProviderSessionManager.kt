package com.prworkspace.app.data.remote

import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.common.SystemClock
import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.core.security.TokenVault
import com.prworkspace.app.data.bitbucket.BitbucketApi
import com.prworkspace.app.data.bitbucket.BitbucketProvider
import com.prworkspace.app.data.github.GitHubApi
import com.prworkspace.app.data.github.GitHubProvider
import com.prworkspace.app.data.local.WorkspaceDao
import com.prworkspace.app.data.local.toDomain
import com.prworkspace.app.domain.pr.GitHostingProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import android.content.Context
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

object ProviderHosts {
    val GITHUB_HOSTS = setOf("api.github.com")
    val BITBUCKET_HOSTS = setOf("api.bitbucket.org")
    const val GITHUB_BASE = "https://api.github.com/"
    const val BITBUCKET_BASE = "https://api.bitbucket.org/2.0/"

    fun basicHeaderValue(email: String, token: String): String {
        val raw = "$email:$token"
        return "Basic " + Base64.getEncoder().encodeToString(raw.toByteArray(Charsets.UTF_8))
    }
}

/**
 * Builds isolated HTTP clients and provider adapters per local workspace.
 * - Separate authenticated client per workspace (never a shared mutable token interceptor).
 * - Tokens only sent to allowlisted provider hosts over HTTPS.
 * - Updating/replacing a token or removing a workspace evicts its cached session.
 */
@Singleton
class ProviderSessionManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val workspaceDao: WorkspaceDao,
    private val tokenVault: TokenVault,
    private val clock: Clock,
    private val sharedDiffCache: DiffDiskCache,
) {
    val baseUnauthenticatedClient: OkHttpClient by lazy { createBaseOkHttpClient() }

    /** Unauthenticated client strictly for public GitHub release/update checks. */
    val updateCheckClient: OkHttpClient by lazy {
        baseUnauthenticatedClient.newBuilder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    /**
     * Only fields that affect endpoint selection or authentication. Transient row updates such as
     * `health`/`lastError`/`lastSuccessfulSyncAt` during a sync must not evict and rebuild the session.
     */
    private data class SessionIdentity(
        val provider: ProviderType,
        val authKind: AuthKind,
        val ownerOrWorkspace: String,
        val accountId: String,
        val bitbucketEmail: String?,
    )

    private fun identityOf(ws: Workspace) = SessionIdentity(
        provider = ws.provider,
        authKind = ws.authKind,
        ownerOrWorkspace = ws.providerOwnerOrWorkspace,
        accountId = ws.accountId,
        bitbucketEmail = ws.bitbucketEmail,
    )

    private val sessions = ConcurrentHashMap<String, Pair<SessionIdentity, GitHostingProvider>>()
    private val mutex = Mutex()

    suspend fun providerFor(workspaceId: String): GitHostingProvider {
        val wsEntity = workspaceDao.getById(workspaceId)
            ?: throw IllegalArgumentException("Workspace no longer exists.")
        val ws = wsEntity.toDomain()
        val identity = identityOf(ws)
        synchronized(sessions) {
            sessions[workspaceId]?.let { (cachedIdentity, provider) ->
                if (cachedIdentity == identity) return provider
            }
        }
        val provider = createForWorkspace(ws, tokenProvider = { tokenVault.getTokenOnce(workspaceId) })
        synchronized(sessions) { sessions[workspaceId] = identity to provider }
        return provider
    }

    fun invalidate(workspaceId: String) {
        synchronized(sessions) { sessions.remove(workspaceId) }
    }

    fun invalidateAll() {
        synchronized(sessions) { sessions.clear() }
    }

    fun createForWorkspace(
        workspace: Workspace,
        tokenProvider: suspend () -> String?,
        baseUrlOverride: String? = null,
        diffCache: DiffDiskCache? = sharedDiffCache,
    ): GitHostingProvider {
        val isGithub = workspace.provider == ProviderType.GITHUB
        val allowedHosts = if (baseUrlOverride != null) {
            setOf(okhttp3.HttpUrl.Companion.run { baseUrlOverride.toHttpUrlOrNull() }?.host ?: if (isGithub) "api.github.com" else "api.bitbucket.org")
        } else {
            if (isGithub) ProviderHosts.GITHUB_HOSTS else ProviderHosts.BITBUCKET_HOSTS
        }
        val baseUrl = baseUrlOverride ?: if (isGithub) ProviderHosts.GITHUB_BASE else ProviderHosts.BITBUCKET_BASE
        val allowHttp = baseUrlOverride != null

        val authInterceptor = when (workspace.provider) {
            ProviderType.GITHUB -> SafeAuthInterceptor(
                allowedHosts = allowedHosts,
                tokenProvider = tokenProvider,
                authPrefix = "Bearer",
                extraHeaders = mapOf("X-GitHub-Api-Version" to "2022-11-28"),
                allowHttpForTests = allowHttp,
            )
            ProviderType.BITBUCKET -> {
                if (workspace.authKind == AuthKind.BITBUCKET_PERSONAL_API_TOKEN) {
                    val email = workspace.bitbucketEmail.orEmpty()
                    SafeAuthInterceptor(
                        allowedHosts = allowedHosts,
                        tokenProvider = {
                            val token = tokenProvider() ?: return@SafeAuthInterceptor null
                            ProviderHosts.basicHeaderValue(email, token)
                        },
                        authPrefix = "",
                        allowBasicBase64Token = true,
                        extraHeaders = mapOf("User-Agent" to "PrWorkspaceAndroid"),
                        allowHttpForTests = allowHttp,
                    )
                } else {
                    SafeAuthInterceptor(
                        allowedHosts = allowedHosts,
                        tokenProvider = tokenProvider,
                        authPrefix = "Bearer",
                        allowHttpForTests = allowHttp,
                    )
                }
            }
        }

        val client = baseUnauthenticatedClient.newBuilder()
            .addInterceptor(authInterceptor)
            .build()

        val retrofit = Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(retrofitConverterFactory(AppJson))
            .build()

        return when (workspace.provider) {
            ProviderType.GITHUB -> GitHubProvider(
                workspace = workspace,
                api = retrofit.create(GitHubApi::class.java),
                okHttpClient = client,
                clock = clock,
                baseUrl = baseUrl,
                allowedHosts = allowedHosts,
                allowHttpForTests = allowHttp,
                diffCache = diffCache,
            )
            ProviderType.BITBUCKET -> BitbucketProvider(
                workspace = workspace,
                api = retrofit.create(BitbucketApi::class.java),
                clock = clock,
                allowedHosts = allowedHosts,
                allowHttpForTests = allowHttp,
                diffCache = diffCache,
            )
        }
    }

    fun cacheDirSafe(): java.io.File = context.cacheDir


}
