package com.prworkspace.app.di

import android.content.Context
import androidx.room.Room
import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.common.SystemClock
import com.prworkspace.app.core.security.KeystoreTokenCipher
import com.prworkspace.app.core.security.TokenCipher
import com.prworkspace.app.data.local.AsyncOperationDao
import com.prworkspace.app.data.local.CommentDao
import com.prworkspace.app.data.local.CredentialDao
import com.prworkspace.app.data.local.DraftDao
import com.prworkspace.app.data.local.PrWorkspaceDatabase
import com.prworkspace.app.data.local.PullRequestDao
import com.prworkspace.app.data.local.RepositoryDao
import com.prworkspace.app.data.local.ReviewDao
import com.prworkspace.app.data.local.SyncStateDao
import com.prworkspace.app.data.local.WorkspaceCleanupDao
import com.prworkspace.app.data.local.WorkspaceDao
import com.prworkspace.app.data.remote.DiffDiskCache
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    fun provideClock(): Clock = SystemClock

    @Provides
    @Singleton
    fun provideTokenCipher(): TokenCipher = KeystoreTokenCipher()

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): PrWorkspaceDatabase =
        Room.databaseBuilder(context, PrWorkspaceDatabase::class.java, "pr_workspace.db")
            .build()

    @Provides fun workspaceDao(db: PrWorkspaceDatabase): WorkspaceDao = db.workspaceDao()
    @Provides fun credentialDao(db: PrWorkspaceDatabase): CredentialDao = db.credentialDao()
    @Provides fun repositoryDao(db: PrWorkspaceDatabase): RepositoryDao = db.repositoryDao()
    @Provides fun pullRequestDao(db: PrWorkspaceDatabase): PullRequestDao = db.pullRequestDao()
    @Provides fun commentDao(db: PrWorkspaceDatabase): CommentDao = db.commentDao()
    @Provides fun reviewDao(db: PrWorkspaceDatabase): ReviewDao = db.reviewDao()
    @Provides fun syncStateDao(db: PrWorkspaceDatabase): SyncStateDao = db.syncStateDao()
    @Provides fun draftDao(db: PrWorkspaceDatabase): DraftDao = db.draftDao()
    @Provides fun asyncOperationDao(db: PrWorkspaceDatabase): AsyncOperationDao = db.asyncOperationDao()
    @Provides fun workspaceCleanupDao(db: PrWorkspaceDatabase): WorkspaceCleanupDao = db.workspaceCleanupDao()

    @Provides
    @Singleton
    fun provideDiffDiskCache(@ApplicationContext context: Context): DiffDiskCache =
        DiffDiskCache(File(context.cacheDir, "pr_diff_cache"))
}
