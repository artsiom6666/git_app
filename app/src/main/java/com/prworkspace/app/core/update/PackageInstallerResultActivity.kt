package com.prworkspace.app.core.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Bundle
import com.prworkspace.app.core.common.Redactor
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class PackageInstallEvent(
    val statusCode: Int,
    val isSuccess: Boolean,
    val isPendingUserAction: Boolean,
    val message: String,
)

object PackageInstallerEvents {
    private val _events = MutableSharedFlow<PackageInstallEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<PackageInstallEvent> = _events.asSharedFlow()
    internal fun emit(event: PackageInstallEvent) {
        _events.tryEmit(event)
    }
}

object InstallStatusFormatter {
    fun describeStatus(status: Int, rawMessage: String?): String {
        val clean = Redactor.redact(rawMessage.orEmpty()).take(220)
        return when (status) {
            PackageInstaller.STATUS_SUCCESS -> "Update installed successfully."
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Installation was cancelled."
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                "APK is incompatible (signature or package mismatch). Android requires the same signing key as the installed app."
            PackageInstaller.STATUS_FAILURE_CONFLICT ->
                "Package conflict — another package conflicts with this update. $clean".trim()
            PackageInstaller.STATUS_FAILURE_STORAGE ->
                "Not enough storage space to install the update. Free some space and try again."
            PackageInstaller.STATUS_FAILURE_BLOCKED ->
                "Installation was blocked by Android system policy."
            PackageInstaller.STATUS_FAILURE_TIMEOUT ->
                "Installation session timed out. Refresh and try again."
            PackageInstaller.STATUS_FAILURE_INVALID ->
                "Android rejected the APK as invalid."
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                "Waiting for system confirmation to install."
            else -> "Installer failed (code $status). $clean".trim()
        }
    }

    internal fun recordLastResult(context: Context, event: PackageInstallEvent) {
        try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(KEY_LAST_MESSAGE, event.message)
                .putBoolean(KEY_LAST_SUCCESS, event.isSuccess)
                .apply()
        } catch (_: Exception) {
        }
    }

    fun consumeLastResultMessage(context: Context): String? {
        return try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val msg = prefs.getString(KEY_LAST_MESSAGE, null)
            prefs.edit().remove(KEY_LAST_MESSAGE).remove(KEY_LAST_SUCCESS).apply()
            msg
        } catch (_: Exception) {
            null
        }
    }

    private const val PREFS_NAME = "package_installer_last_result"
    private const val KEY_LAST_MESSAGE = "last_message"
    private const val KEY_LAST_SUCCESS = "last_success"
}

/**
 * Non-exported, translucent trampoline Activity used as the PackageInstaller session status PendingIntent.
 *
 * Why not a BroadcastReceiver? Android 10+ Background Activity Launch (BAL) rules block starting
 * CONFIRM_INSTALL activities from a background BroadcastReceiver. When the PackageInstaller system
 * service delivers session results to an Activity PendingIntent, the system starts this Activity
 * directly; from here we are in a foreground Activity context and can launch user confirmation safely.
 */
class PackageInstallerResultActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleStatusIntent(intent)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleStatusIntent(intent)
        finish()
    }

    private fun handleStatusIntent(source: Intent) {
        val status = source.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val rawMessage = source.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmIntent: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                source.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                source.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            if (confirmIntent != null) {
                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    startActivity(confirmIntent)
                    PackageInstallerEvents.emit(
                        PackageInstallEvent(status, false, true, "Android install confirmation dialog opened — review and confirm to continue.")
                    )
                } catch (e: Exception) {
                    val msg = "Could not open Android install confirmation: ${Redactor.redact(e.message)}"
                    InstallStatusFormatter.recordLastResult(applicationContext, PackageInstallEvent(status, false, false, msg))
                    PackageInstallerEvents.emit(PackageInstallEvent(status, false, false, msg))
                }
            } else {
                val msg = "System did not provide a confirmation intent for this install."
                InstallStatusFormatter.recordLastResult(applicationContext, PackageInstallEvent(status, false, false, msg))
                PackageInstallerEvents.emit(PackageInstallEvent(status, false, false, msg))
            }
            return
        }

        val event = PackageInstallEvent(
            statusCode = status,
            isSuccess = status == PackageInstaller.STATUS_SUCCESS,
            isPendingUserAction = false,
            message = InstallStatusFormatter.describeStatus(status, rawMessage),
        )
        InstallStatusFormatter.recordLastResult(applicationContext, event)
        PackageInstallerEvents.emit(event)
    }
}
