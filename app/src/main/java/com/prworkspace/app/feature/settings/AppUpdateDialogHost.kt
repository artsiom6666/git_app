package com.prworkspace.app.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.prworkspace.app.core.update.ApkDownloadState

@Composable
fun AppUpdateDialogHost(viewModel: AppUpdateViewModel) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        viewModel.checkOnLaunchIfNeeded()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.onResumeCheckInstallPermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    AppUpdateDialogContent(
        state = state,
        onDismissLater = { viewModel.dismissLater() },
        onDismissStatus = { viewModel.dismissStatusMessage() },
        onConfirmAction = {
            when {
                state.pendingSystemConfirmIntent != null -> viewModel.confirmSystemInstall()
                state.installPermissionNeeded -> viewModel.handOffToInstallerIfPermitted()
                state.downloadState is ApkDownloadState.ReadyToInstall -> viewModel.handOffToInstallerIfPermitted()
                else -> viewModel.startDownloadAndInstall()
            }
        },
        onOpenRelease = { url -> openUrlInBrowser(context, url) },
    )
}

@Composable
fun AppUpdateDialogContent(
    state: UpdateUiState,
    onDismissLater: () -> Unit,
    onDismissStatus: () -> Unit,
    onConfirmAction: () -> Unit,
    onOpenRelease: (String) -> Unit,
) {
    val update = state.availableUpdate
    if (state.showUpdateDialog && update != null) {
        val isDownloading = state.downloadState is ApkDownloadState.Downloading || state.downloadState is ApkDownloadState.Verifying
        AlertDialog(
            onDismissRequest = { if (!isDownloading) onDismissLater() },
            title = { Text("Update available") },
            text = {
                // Fixed status message outside the scroll region so installer results are NEVER hidden below the fold.
                Column(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    ) {
                        Text("Installed: ${state.installedVersionLabel}", style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(4.dp))
                        Text("New version: ${update.versionName} (${update.versionCode})", style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(4.dp))
                        Text("Commit: ${update.commitSha}  •  ${update.releaseTag}", style = MaterialTheme.typography.bodySmall)
                        if (update.releaseNotes.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                update.releaseNotes.take(1200),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        TextButton(
                            onClick = { onOpenRelease(update.releaseHtmlUrl) },
                            modifier = Modifier.testTag("update_open_release_button"),
                        ) { Text("Open release in browser") }

                        Text(
                            "Downloaded APK is checked for SHA-256 integrity and matching package/signature before Android's installer opens. Android may ask you to confirm — updates never install silently.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        when (val ds = state.downloadState) {
                            is ApkDownloadState.Downloading -> {
                                Spacer(Modifier.height(10.dp))
                                if (ds.progressPercent != null) {
                                    LinearProgressIndicator(progress = { ds.progressPercent / 100f }, modifier = Modifier.fillMaxWidth())
                                } else {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                                Spacer(Modifier.height(4.dp))
                                Text("Downloading… ${ds.downloadedBytes / 1024} KiB", style = MaterialTheme.typography.bodySmall)
                            }
                            ApkDownloadState.Verifying -> {
                                Spacer(Modifier.height(10.dp))
                                Text("Verifying SHA-256 checksum and package…", style = MaterialTheme.typography.bodySmall)
                            }
                            is ApkDownloadState.ReadyToInstall -> {
                                Spacer(Modifier.height(10.dp))
                                Text("APK verified. Tapping Install opens the Android package installer.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            }
                            is ApkDownloadState.Failed -> {
                                Spacer(Modifier.height(10.dp))
                                Text(ds.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            ApkDownloadState.Idle -> Unit
                        }
                    }

                    if (state.installEventMessage != null) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            state.installEventMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("update_install_status_message"),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onConfirmAction, enabled = !isDownloading) {
                    Text(
                        when {
                            state.pendingSystemConfirmIntent != null -> "Confirm in Android"
                            state.installPermissionNeeded -> "Check permission & install"
                            state.downloadState is ApkDownloadState.ReadyToInstall -> "Install"
                            state.downloadState is ApkDownloadState.Failed -> "Retry download"
                            else -> "Download and install"
                        }
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissLater, enabled = !isDownloading) { Text("Later") }
            },
        )
    } else if (state.installEventMessage != null) {
        AlertDialog(
            onDismissRequest = onDismissStatus,
            title = { Text("App update") },
            text = { Text(state.installEventMessage.orEmpty()) },
            confirmButton = {
                TextButton(onClick = onDismissStatus) { Text("OK") }
            },
        )
    }
}
