package com.prworkspace.app.core.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.prworkspace.app.core.common.Redactor
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class PackageInstallEvent(
    val statusCode: Int,
    val isSuccess: Boolean,
    val isPendingUserAction: Boolean,
    val message: String,
    val confirmIntent: Intent? = null,
)

object PackageInstallerEvents {
    private val _events = MutableSharedFlow<PackageInstallEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<PackageInstallEvent> = _events.asSharedFlow()
    internal fun emit(event: PackageInstallEvent) {
        _events.tryEmit(event)
    }
}

/** Tracks whether a MainActivity window is currently visible (used for safe direct foreground launches). */
object AppForegroundTracker {
    @Volatile
    var isInForeground: Boolean = false
}

/** Holds pending system confirmation Intent across configuration rotation (cleared once consumed). */
object PendingInstallConfirmationStore {
    @Volatile
    private var stored: Intent? = null

    fun set(intent: Intent?) {
        stored = intent
    }

    fun peek(): Intent? = stored

    fun consume(): Intent? {
        val current = stored
        stored = null
        return current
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
 * Non-exported BroadcastReceiver receiving PackageInstaller session status callbacks.
 *
 * Broadcast PendingIntents from PackageInstaller are never blocked by Activity BAL rules (unlike Activity
 * PendingIntents sent by system UIDs which Android 14/15 BAL hardening can block before onCreate).
 * For STATUS_PENDING_USER_ACTION we never rely solely on receiver-side startActivity:
 * - if app is foreground we try immediate startActivity,
 * - and always surface confirmIntent to UI so a user tap on "Confirm in Android" launches it from foreground UI.
 */
class PackageInstallerResultReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_INSTALL_RESULT = "com.prworkspace.app.action.INSTALL_RESULT"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_INSTALL_RESULT) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val rawMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmIntent: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }

            if (confirmIntent != null && AppForegroundTracker.isInForeground) {
                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(confirmIntent)
                    PendingInstallConfirmationStore.set(null)
                    PackageInstallerEvents.emit(
                        PackageInstallEvent(
                            status,
                            isSuccess = false,
                            isPendingUserAction = true,
                            message = "Android install confirmation dialog opened — confirm Update to finish.",
                            confirmIntent = null,
                        )
                    )
                    return
                } catch (_: Exception) {
                    // Fall through to explicit user-tap confirmation button below.
                }
            }

            if (confirmIntent != null) PendingInstallConfirmationStore.set(confirmIntent)
            val message = if (confirmIntent != null) {
                "System requires confirmation — tap \"Confirm in Android\" to continue installation."
            } else {
                "System did not provide a confirmation intent — tap Install to retry installer handoff."
            }
            PackageInstallerEvents.emit(
                PackageInstallEvent(status, false, true, message, confirmIntent = confirmIntent)
            )
            return
        }

        PendingInstallConfirmationStore.set(null)
        val event = PackageInstallEvent(
            statusCode = status,
            isSuccess = status == PackageInstaller.STATUS_SUCCESS,
            isPendingUserAction = false,
            message = InstallStatusFormatter.describeStatus(status, rawMessage),
        )
        InstallStatusFormatter.recordLastResult(context, event)
        PackageInstallerEvents.emit(event)
    }
}
