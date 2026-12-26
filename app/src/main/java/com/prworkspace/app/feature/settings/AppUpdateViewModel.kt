package com.prworkspace.app.feature.settings

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.prworkspace.app.core.update.ApkDownloadState
import com.prworkspace.app.core.update.ApkInstaller
import com.prworkspace.app.core.update.AvailableUpdate
import com.prworkspace.app.core.update.PackageInstallerEvents
import com.prworkspace.app.core.update.UpdateCheckResult
import com.prworkspace.app.core.update.UpdateRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

data class UpdateUiState(
    val isChecking: Boolean = false,
    val statusMessage: String? = null,
    val availableUpdate: AvailableUpdate? = null,
    val showUpdateDialog: Boolean = false,
    val downloadState: ApkDownloadState = ApkDownloadState.Idle,
    val installPermissionNeeded: Boolean = false,
    val installEventMessage: String? = null,
    val installedVersionLabel: String = "",
    val pendingSystemConfirmIntent: Intent? = null,
)

@HiltViewModel
class AppUpdateViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val updateRepository: UpdateRepository,
) : ViewModel() {
    private val apkInstaller = ApkInstaller(context)
    private var pendingApkFile: File? = null
    private var downloadJob: Job? = null
    private var launchCheckStarted = false

    private val _state = MutableStateFlow(
        UpdateUiState(installedVersionLabel = "${updateRepository.installedVersionName()} (${updateRepository.installedVersionCode()})")
    )
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    init {
        val persisted = com.prworkspace.app.core.update.InstallStatusFormatter.consumeLastResultMessage(context)
        if (persisted != null) {
            _state.value = _state.value.copy(installEventMessage = persisted)
        }
        viewModelScope.launch {
            PackageInstallerEvents.events.collect { event ->
                val current = _state.value
                if (event.isSuccess) {
                    pendingApkFile = null
                    com.prworkspace.app.core.update.PendingInstallConfirmationStore.set(null)
                    _state.value = current.copy(
                        downloadState = ApkDownloadState.Idle,
                        showUpdateDialog = false,
                        availableUpdate = null,
                        installPermissionNeeded = false,
                        pendingSystemConfirmIntent = null,
                        installEventMessage = event.message,
                        installedVersionLabel = "Installing new version…",
                    )
                } else if (!event.isPendingUserAction) {
                    com.prworkspace.app.core.update.PendingInstallConfirmationStore.set(null)
                    _state.value = current.copy(
                        pendingSystemConfirmIntent = null,
                        installEventMessage = event.message,
                    )
                } else {
                    _state.value = current.copy(
                        installEventMessage = event.message,
                        pendingSystemConfirmIntent = event.confirmIntent ?: current.pendingSystemConfirmIntent,
                    )
                }
            }
        }
    }

    fun checkOnLaunchIfNeeded() {
        if (launchCheckStarted) return
        launchCheckStarted = true
        viewModelScope.launch {
            val result = updateRepository.checkForUpdate(manual = false)
            handleCheckResult(result, showDialog = true, showUpToDateMessage = false)
        }
    }

    fun checkManual() {
        if (_state.value.isChecking) return
        viewModelScope.launch {
            _state.value = _state.value.copy(isChecking = true, statusMessage = "Checking for updates…")
            val result = updateRepository.checkForUpdate(manual = true)
            handleCheckResult(result, showDialog = true, showUpToDateMessage = true)
        }
    }

    private fun handleCheckResult(result: UpdateCheckResult, showDialog: Boolean, showUpToDateMessage: Boolean) {
        val installedLabel = "${updateRepository.installedVersionName()} (${updateRepository.installedVersionCode()})"
        _state.value = when (result) {
            is UpdateCheckResult.Available -> _state.value.copy(
                isChecking = false,
                availableUpdate = result.update,
                showUpdateDialog = showDialog,
                statusMessage = "Version ${result.update.versionName} (${result.update.versionCode}) is available.",
                downloadState = ApkDownloadState.Idle,
                installEventMessage = null,
                installedVersionLabel = installedLabel,
            )
            is UpdateCheckResult.UpToDate -> _state.value.copy(
                isChecking = false,
                availableUpdate = null,
                showUpdateDialog = false,
                statusMessage = if (showUpToDateMessage) "You're on the newest release ($installedLabel)." else null,
                installedVersionLabel = installedLabel,
            )
            is UpdateCheckResult.SkippedNotDue -> _state.value.copy(isChecking = false, statusMessage = null, installedVersionLabel = installedLabel)
            is UpdateCheckResult.Error -> _state.value.copy(
                isChecking = false,
                statusMessage = if (showUpToDateMessage || _state.value.statusMessage == null) result.message else _state.value.statusMessage,
                installedVersionLabel = installedLabel,
            )
        }
    }

    fun dismissLater() {
        val update = _state.value.availableUpdate
        if (update != null) updateRepository.laterDismissedVersionInSession = update.versionCode
        _state.value = _state.value.copy(showUpdateDialog = false)
    }

    fun openUpdateDialogManually() {
        val update = _state.value.availableUpdate ?: return
        _state.value = _state.value.copy(showUpdateDialog = true, downloadState = ApkDownloadState.Idle)
    }

    fun dismissStatusMessage() {
        _state.value = _state.value.copy(statusMessage = null, installEventMessage = null)
    }

    fun startDownloadAndInstall() {
        val update = _state.value.availableUpdate ?: return
        if (_state.value.downloadState is ApkDownloadState.Downloading || _state.value.downloadState is ApkDownloadState.Verifying) return

        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            _state.value = _state.value.copy(downloadState = ApkDownloadState.Downloading(null, 0L, null), installEventMessage = null)
            try {
                val file = updateRepository.downloadAndVerifyApk(update) { ds ->
                    _state.value = _state.value.copy(downloadState = ds)
                }
                pendingApkFile = file
                _state.value = _state.value.copy(downloadState = ApkDownloadState.ReadyToInstall(file, ""))
                handOffToInstallerIfPermitted(file)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    downloadState = ApkDownloadState.Failed(e.message ?: "Download failed"),
                    installEventMessage = e.message,
                )
            }
        }
    }

    /** Explicit user-tap action: launches pending system CONFIRM_INSTALL intent from foreground UI (never BAL-blocked). */
    fun confirmSystemInstall() {
        val confirm = _state.value.pendingSystemConfirmIntent
            ?: com.prworkspace.app.core.update.PendingInstallConfirmationStore.consume()
        if (confirm == null) {
            // Nothing stored (e.g. process recreated) — re-run installer handoff cleanly.
            handOffToInstallerIfPermitted()
            return
        }
        com.prworkspace.app.core.update.PendingInstallConfirmationStore.set(null)
        try {
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(confirm)
            _state.value = _state.value.copy(
                pendingSystemConfirmIntent = null,
                installEventMessage = "Android confirmation dialog opened — confirm Update in the system installer.",
            )
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                installEventMessage = "Could not open Android confirmation: ${e.message ?: e.javaClass.simpleName}",
            )
        }
    }

    fun handOffToInstallerIfPermitted(file: File? = pendingApkFile) {
        val apk = file ?: run {
            startDownloadAndInstall()
            return
        }
        if (!apk.isFile) {
            _state.value = _state.value.copy(installEventMessage = "Verified APK is missing — download again.")
            return
        }
        if (!apkInstaller.canRequestInstalls()) {
            _state.value = _state.value.copy(
                installPermissionNeeded = true,
                installEventMessage = "Android requires permission to install unknown apps from PR Workspace. Allow it in system settings — installation will continue when you return.",
            )
            apkInstaller.openUnknownSourcesSettings()
            return
        }
        _state.value = _state.value.copy(
            installPermissionNeeded = false,
            downloadState = ApkDownloadState.ReadyToInstall(apk, ""),
            installEventMessage = "Handing off to Android installer…",
        )
        // Session write + fsync of a multi-MB APK must not run on the main thread.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                apkInstaller.installViaSession(apk)
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    installEventMessage = "Could not hand off to Android installer: ${e.message ?: e.javaClass.simpleName}"
                )
            }
        }
    }

    fun onResumeCheckInstallPermission() {
        if (!_state.value.installPermissionNeeded) return
        val file = pendingApkFile ?: return
        if (apkInstaller.canRequestInstalls()) {
            handOffToInstallerIfPermitted(file)
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        _state.value = _state.value.copy(downloadState = ApkDownloadState.Idle)
    }
}
