package com.prworkspace.app.feature.settings

import android.app.Activity
import androidx.core.net.toUri
import android.view.WindowManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.Workspace

@Composable
fun ScreenSecureWindow(enabled: Boolean = true) {
    val context = LocalContext.current
    DisposableEffect(enabled) {
        val window = (context as? Activity)?.window
        if (enabled && window != null) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {
            if (window != null) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }
}

@Composable
fun RenameWorkspaceDialog(workspace: Workspace, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember(workspace.id) { mutableStateOf(workspace.displayName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename workspace") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Workspace label") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.trim()) }, enabled = name.isNotBlank()) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun ReplaceTokenDialog(workspace: Workspace, onDismiss: () -> Unit, onConfirm: (CharArray, String?) -> Unit) {
    ScreenSecureWindow(true)
    var token by remember { mutableStateOf("") }
    var email by remember { mutableStateOf(workspace.bitbucketEmail.orEmpty()) }
    val isBbPersonal = workspace.provider == com.prworkspace.app.core.model.ProviderType.BITBUCKET &&
        workspace.authKind == AuthKind.BITBUCKET_PERSONAL_API_TOKEN

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Replace token") },
        text = {
            Column {
                Text(
                    "Updates credentials for this workspace (${workspace.displayName}) only. Does not create a new workspace.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                if (isBbPersonal) {
                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it },
                        label = { Text("Atlassian email") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                }
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text("New token") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val chars = token.toCharArray()
                    token = ""
                    onConfirm(chars, if (isBbPersonal) email else null)
                },
                enabled = token.isNotBlank() && (!isBbPersonal || email.isNotBlank()),
            ) { Text("Replace and validate") }
        },
        dismissButton = { TextButton(onClick = { token = ""; onDismiss() }) { Text("Cancel") } },
    )
}

@Composable
fun ConfirmRemoveWorkspaceDialog(workspace: Workspace, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove workspace \"${workspace.displayName}\"?") },
        text = {
            Text(
                "This deletes its encrypted credential, cached pull requests and comments, unsent drafts, and temporary diff files for this workspace only. Other workspaces are unaffected."
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Remove workspace", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

fun openUrlInBrowser(context: android.content.Context, url: String) {
    try {
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, url.toUri())
        context.startActivity(intent)
    } catch (_: Exception) {
    }
}
