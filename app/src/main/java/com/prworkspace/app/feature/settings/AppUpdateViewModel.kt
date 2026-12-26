package com.prworkspace.app.feature.settings

import android.content.Context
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
                    _state.value = current.copy(
                        downloadState = ApkDownloadState.Idle,
                        showUpdateDialog = false,
                        availableUpdate = null,
                        installPermissionNeeded = false,
                        installEventMessage = event.message,
                        installedVersionLabel = "Installing new version…",
                    )
                } else if (!event.isPendingUserAction) {
                    _state.value = current.copy(installEventMessage = event.message)
                } else {
                    _state.value = current.copy(installEventMessage = "System confirmation shown — confirm the install in Android's dialog.")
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
                statusMessage = if (showUpToDateMessage || _state.value.statusMessage == null) "Update check failed: ${result.message}" else _state.value.statusMessage,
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

    fun handOffToInstallerIfPermitted(file: File? = pendingApkFile) {
        val apk = file ?: return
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
        try {
            _state.value = _state.value.copy(installPermissionNeeded = false, downloadState = ApkDownloadState.ReadyToInstall(apk, ""))
            apkInstaller.installViaSession(apk)
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                installEventMessage = "Could not hand off to Android installer: ${e.message ?: "error"}"
            )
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
