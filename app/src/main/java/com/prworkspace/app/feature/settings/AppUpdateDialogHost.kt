package com.prworkspace.app.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.prworkspace.app.core.update.ApkDownloadState

@Composable
fun AppUpdateDialogHost(viewModel: AppUpdateViewModel) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        viewModel.checkOnLaunchIfNeeded()
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.onResumeCheckInstallPermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val update = state.availableUpdate
    if (state.showUpdateDialog && update != null) {
        val isDownloading = state.downloadState is ApkDownloadState.Downloading || state.downloadState is ApkDownloadState.Verifying
        AlertDialog(
            onDismissRequest = { if (!isDownloading) viewModel.dismissLater() },
            title = { Text("Update available") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text("Installed: ${state.installedVersionLabel}", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(4.dp))
                    Text("New version: ${update.versionName} (${update.versionCode})", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(4.dp))
                    Text("Commit: ${update.commitSha}  •  ${update.releaseTag}", style = MaterialTheme.typography.bodySmall)
                    if (update.releaseNotes.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(update.releaseNotes.take(1200), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(12.dp))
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

                    if (state.installEventMessage != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(state.installEventMessage.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        when {
                            state.installPermissionNeeded -> viewModel.handOffToInstallerIfPermitted()
                            state.downloadState is ApkDownloadState.ReadyToInstall -> viewModel.handOffToInstallerIfPermitted()
                            else -> viewModel.startDownloadAndInstall()
                        }
                    },
                    enabled = !isDownloading,
                ) {
                    Text(
                        when {
                            state.installPermissionNeeded -> "Check permission & install"
                            state.downloadState is ApkDownloadState.ReadyToInstall -> "Install"
                            state.downloadState is ApkDownloadState.Failed -> "Retry download"
                            else -> "Download and install"
                        }
                    )
                }
            },
            dismissButton = {
                Column {
                    TextButton(onClick = { openUrlInBrowser(context, update.releaseHtmlUrl) }) { Text("Open release") }
                    TextButton(onClick = { viewModel.dismissLater() }, enabled = !isDownloading) { Text("Later") }
                }
            },
        )
    } else if (state.installEventMessage != null) {
        val message = state.installEventMessage.orEmpty()
        AlertDialog(
            onDismissRequest = { viewModel.dismissStatusMessage() },
            title = { Text("App update") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { viewModel.dismissStatusMessage() }) { Text("OK") }
            },
        )
    }
}
