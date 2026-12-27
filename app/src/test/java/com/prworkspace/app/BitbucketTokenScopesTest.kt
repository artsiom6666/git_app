package com.prworkspace.app

import com.prworkspace.app.feature.settings.ATLASSIAN_API_TOKENS_URL
import com.prworkspace.app.feature.settings.BITBUCKET_PERSONAL_API_TOKEN_SCOPES
import com.prworkspace.app.feature.settings.BITBUCKET_WORKSPACE_ACCESS_TOKEN_SCOPES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

class BitbucketTokenScopesTest {
    @Test
    fun `personal API token scopes use full Bitbucket scope ids`() {
        assertEquals(
            listOf(
                "read:user:bitbucket",
                "read:workspace:bitbucket",
                "read:repository:bitbucket",
                "read:pullrequest:bitbucket",
                "write:pullrequest:bitbucket",
            ),
            BITBUCKET_PERSONAL_API_TOKEN_SCOPES,
        )
        assertTrue(BITBUCKET_PERSONAL_API_TOKEN_SCOPES.all { it.endsWith(":bitbucket") })
    }

    @Test
    fun `workspace access token scopes use access token scope names`() {
        assertEquals(listOf("repository", "pullrequest", "pullrequest:write"), BITBUCKET_WORKSPACE_ACCESS_TOKEN_SCOPES)
    }

    @Test
    fun `personal token creation URL points to scoped Atlassian tokens page`() {
        val uri = URI(ATLASSIAN_API_TOKENS_URL)
        assertEquals("https", uri.scheme)
        assertEquals("id.atlassian.com", uri.host)
        assertEquals("/manage-profile/security/api-tokens", uri.path)
    }
}
