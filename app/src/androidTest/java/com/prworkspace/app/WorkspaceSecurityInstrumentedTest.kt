package com.prworkspace.app

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.core.security.EncryptedToken
import com.prworkspace.app.core.security.KeystoreTokenCipher
import com.prworkspace.app.core.security.TokenVault
import com.prworkspace.app.data.local.DraftEntity
import com.prworkspace.app.data.local.PrWorkspaceDatabase
import com.prworkspace.app.data.local.PullRequestEntity
import com.prworkspace.app.data.local.WorkspaceEntity
import com.prworkspace.app.data.local.toEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class WorkspaceSecurityInstrumentedTest {
    private lateinit var db: PrWorkspaceDatabase

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = Room.inMemoryDatabaseBuilder(context, PrWorkspaceDatabase::class.java).build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun ws(id: String, name: String, provider: ProviderType = ProviderType.GITHUB) = Workspace(
        id = id, provider = provider, displayName = name, providerOwnerOrWorkspace = "acme",
        accountId = "acc-$id", accountDisplayName = name,
        authKind = if (provider == ProviderType.GITHUB) AuthKind.GITHUB_PAT else AuthKind.BITBUCKET_PERSONAL_API_TOKEN,
        bitbucketEmail = if (provider == ProviderType.BITBUCKET) "$id@example.com" else null,
        createdAt = System.currentTimeMillis(),
    )

    @Test
    fun keystoreCipherEncryptsDecryptsAndRejectsTamperedCiphertext() {
        val cipher = KeystoreTokenCipher()
        val secret = "ghp_superSecretToken_9876543210".toCharArray()
        val encrypted = cipher.encrypt(secret)

        val cipherString = String(encrypted.ciphertext, Charsets.ISO_8859_1)
        assertFalse("Ciphertext must not contain plaintext token", cipherString.contains("superSecretToken"))
        assertFalse("IV must be non-empty", encrypted.iv.isEmpty())

        val decrypted = cipher.decrypt(encrypted)
        assertEquals(String(secret), String(decrypted))

        val tampered = encrypted.ciphertext.copyOf()
        tampered[0] = (tampered[0].toInt() xor 0x01).toByte()
        try {
            cipher.decrypt(EncryptedToken(encrypted.iv, tampered))
            fail("Tampered ciphertext must fail GCM authentication")
        } catch (_: Exception) {
            // Expected AEADBadTagException
        }
    }

    @Test
    fun twoWorkspacesKeepEncryptedCredentialsIsolatedAndCascadeOnDelete() = runBlocking {
        val cipher = KeystoreTokenCipher()
        val vault = TokenVault(db.credentialDao(), cipher)
        val id1 = UUID.randomUUID().toString()
        val id2 = UUID.randomUUID().toString()
        val token1 = "ghp_tokenForWorkspaceOne_11111111"
        val token2 = "ATATT-tokenForWorkspaceTwo_222222"

        val w1 = ws(id1, "GitHub work", ProviderType.GITHUB)
        val w2 = ws(id2, "Bitbucket personal", ProviderType.BITBUCKET)
        db.workspaceDao().upsert(w1.toEntity())
        db.workspaceDao().upsert(w2.toEntity())
        vault.saveToken(id1, token1.toCharArray())
        vault.saveToken(id2, token2.toCharArray())

        assertEquals(2, db.workspaceDao().getAll().size)
        assertTrue("Workspaces have distinct local UUIDs", id1 != id2)

        // Plaintext is never in stored entity fields
        val c1 = db.credentialDao().get(id1)!!
        val c1Bytes = c1.ciphertext
        assertFalse(String(c1Bytes, Charsets.ISO_8859_1).contains("ghp_tokenForWorkspaceOne"))

        // Isolation: each UUID resolves to its own credential
        assertEquals(token1, vault.getTokenOnce(id1))
        assertEquals(token2, vault.getTokenOnce(id2))

        // Add PR, comment and draft cache for ws1
        val pr = PullRequestSummary(
            id = "1", repositoryId = "acme/r", repositoryFullName = "acme/r", number = 1,
            title = "Test PR", authorId = w1.accountId, authorLogin = "me",
            sourceBranch = "s", targetBranch = "m", createdAt = 1, updatedAt = 2, htmlUrl = "https://github.com/acme/r/pull/1",
        )
        db.pullRequestDao().upsert(pr.toEntity(id1, 1L))
        db.draftDao().upsert(
            DraftEntity("comment:$id1:x", id1, "comment", "", "unsent", "acme/r", null, null, "[]", "{}", 1L)
        )

        // Replace token for ws2 in-place (same workspace UUID, no new workspace row)
        vault.saveToken(id2, "replacedTokenValue_33333333".toCharArray())
        assertEquals(2, db.workspaceDao().getAll().size)
        assertEquals("replacedTokenValue_33333333", vault.getTokenOnce(id2))
        assertEquals(token1, vault.getTokenOnce(id1))

        // Delete workspace 1 -> FK CASCADE deletes encrypted credential row in SQLite
        db.workspaceDao().deleteById(id1)
        assertNull("Credential must be removed on workspace deletion", db.credentialDao().get(id1))
        assertNull(db.pullRequestDao().getOne(id1, "acme/r", "1"))
        assertEquals(1, db.workspaceDao().getAll().size)
        assertNotNull("Other workspace credential stays intact", vault.getTokenOnce(id2))
    }
}
