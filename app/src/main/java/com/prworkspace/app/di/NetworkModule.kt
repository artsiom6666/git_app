package com.prworkspace.app.di

import com.prworkspace.app.data.remote.ProviderSessionManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    /** The only Hilt-injected OkHttpClient is unauthenticated and reserved for public update checks. */
    @Provides
    @Singleton
    fun providePublicReleaseClient(sessionManager: ProviderSessionManager): OkHttpClient =
        sessionManager.updateCheckClient
}
