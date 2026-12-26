package com.prworkspace.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.prworkspace.app.core.update.AppForegroundTracker
import com.prworkspace.app.data.local.PreferenceStore
import com.prworkspace.app.ui.theme.PrWorkspaceTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var preferenceStore: PreferenceStore

    override fun onStart() {
        super.onStart()
        AppForegroundTracker.isInForeground = true
    }

    override fun onStop() {
        AppForegroundTracker.isInForeground = false
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val prefs by preferenceStore.preferences.collectAsState(initial = com.prworkspace.app.data.local.AppPreferences())
            PrWorkspaceTheme(mode = prefs.themeMode) {
                PrWorkspaceNavHost(lineWrap = prefs.lineWrap)
            }
        }
    }
}
