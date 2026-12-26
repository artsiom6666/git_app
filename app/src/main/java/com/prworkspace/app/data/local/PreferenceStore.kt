package com.prworkspace.app.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.prworkspace.app.ui.theme.ThemeMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "pr_workspace_preferences")

data class AppPreferences(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val lineWrap: Boolean = false,
    val periodicRefreshEnabled: Boolean = false,
    val lastUpdateCheckAt: Long = 0L,
    val updateCheckAutoPromptEnabled: Boolean = true,
)

@Singleton
class PreferenceStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val dataStore get() = context.dataStore

    val preferences: Flow<AppPreferences> = dataStore.data.map { p ->
        AppPreferences(
            themeMode = p[KEY_THEME]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.SYSTEM,
            lineWrap = p[KEY_LINE_WRAP] ?: false,
            periodicRefreshEnabled = p[KEY_PERIODIC_REFRESH] ?: false,
            lastUpdateCheckAt = p[KEY_LAST_UPDATE_CHECK] ?: 0L,
            updateCheckAutoPromptEnabled = p[KEY_UPDATE_AUTO_PROMPT] ?: true,
        )
    }

    suspend fun current(): AppPreferences = preferences.first()

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[KEY_THEME] = mode.name }
    }

    suspend fun setLineWrap(value: Boolean) {
        dataStore.edit { it[KEY_LINE_WRAP] = value }
    }

    suspend fun setPeriodicRefreshEnabled(value: Boolean) {
        dataStore.edit { it[KEY_PERIODIC_REFRESH] = value }
    }

    suspend fun setLastUpdateCheckAt(value: Long) {
        dataStore.edit { it[KEY_LAST_UPDATE_CHECK] = value }
    }

    suspend fun setUpdateCheckAutoPromptEnabled(value: Boolean) {
        dataStore.edit { it[KEY_UPDATE_AUTO_PROMPT] = value }
    }

    companion object {
        private val KEY_THEME = stringPreferencesKey("theme_mode")
        private val KEY_LINE_WRAP = booleanPreferencesKey("line_wrap")
        private val KEY_PERIODIC_REFRESH = booleanPreferencesKey("periodic_refresh_enabled")
        private val KEY_LAST_UPDATE_CHECK = longPreferencesKey("last_update_check_at")
        private val KEY_UPDATE_AUTO_PROMPT = booleanPreferencesKey("update_auto_prompt")
    }
}
