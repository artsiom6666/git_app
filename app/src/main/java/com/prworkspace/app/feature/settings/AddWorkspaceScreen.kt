package com.prworkspace.app.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.ProviderType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddWorkspaceScreen(
    state: AddWorkspaceUiState,
    onBack: () -> Unit,
    onSetProvider: (ProviderType) -> Unit,
    onSetAuthKind: (AuthKind) -> Unit,
    onLabelChange: (String) -> Unit,
    onOwnerLabelChange: (String) -> Unit,
    onSlugChange: (String) -> Unit,
    onEmailChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onCreatedConsumed: () -> Unit,
    onCreatedNavigate: (String) -> Unit,
) {
    ScreenSecureWindow(true)
    val context = LocalContext.current

    LaunchedEffect(state.createdWorkspace) {
        val ws = state.createdWorkspace
        if (ws != null) {
            onCreatedConsumed()
            onCreatedNavigate(ws.id)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Add workspace", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "One token creates one new local workspace. Tokens are encrypted with Android Keystore and never sent to any server other than the provider.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.provider == ProviderType.GITHUB,
                    onClick = { onSetProvider(ProviderType.GITHUB) },
                    label = { Text("GitHub Cloud") },
                )
                FilterChip(
                    selected = state.provider == ProviderType.BITBUCKET,
                    onClick = { onSetProvider(ProviderType.BITBUCKET) },
                    label = { Text("Bitbucket Cloud") },
                )
            }

            OutlinedTextField(
                value = state.label,
                onValueChange = onLabelChange,
                label = { Text("Workspace label (optional)") },
                placeholder = { Text(if (state.provider == ProviderType.GITHUB) "e.g. Work GitHub" else "e.g. Team Bitbucket") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            if (state.provider == ProviderType.GITHUB) {
                Card {
                    Column(Modifier.padding(12.dp)) {
                        Text("GitHub token setup", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Recommended: fine-grained personal access token with Metadata (read), Pull requests (read/write), Contents (read/write), and Issues (read/write). Classic PATs also work.\n\n" +
                                "If your organization uses SSO or approves fine-grained tokens, authorize the token for that organization and grant access to the repositories you want to see. Tokens query all repositories visible to them.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = { openUrlInBrowser(context, "https://github.com/settings/personal-access-tokens/new") }) {
                            Text("Open GitHub token creation page")
                        }
                    }
                }

                OutlinedTextField(
                    value = state.githubOwnerLabel,
                    onValueChange = onOwnerLabelChange,
                    label = { Text("Owner / org label (optional)") },
                    placeholder = { Text("e.g. my-org (informational label)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                TokenInputField(
                    value = state.tokenField,
                    onValueChange = onTokenChange,
                    label = "GitHub personal access token",
                    enabled = !state.isSubmitting,
                )
            } else {
                Text("Bitbucket authentication method", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.authKind == AuthKind.BITBUCKET_PERSONAL_API_TOKEN,
                        onClick = { onSetAuthKind(AuthKind.BITBUCKET_PERSONAL_API_TOKEN) },
                        label = { Text("Personal API token") },
                    )
                    FilterChip(
                        selected = state.authKind == AuthKind.BITBUCKET_ACCESS_TOKEN,
                        onClick = { onSetAuthKind(AuthKind.BITBUCKET_ACCESS_TOKEN) },
                        label = { Text("Workspace access token") },
                    )
                }

                Card {
                    Column(Modifier.padding(12.dp)) {
                        if (state.authKind == AuthKind.BITBUCKET_PERSONAL_API_TOKEN) {
                            Text("Personal API token (Basic auth)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Authenticates as you: HTTP Basic with Atlassian email as username and API token as password. Required scopes: read:user, read:workspace, read:repository, read:pullrequest, write:pullrequest (scopes do not implicitly include one another).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text("Workspace access token (Bearer)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Secondary mode: uses a workspace access token via Bearer auth. Comments, reviews, and merges are attributed to the access-token identity, not a human reviewer. For a human's personal review queue, prefer a personal API token.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { openUrlInBrowser(context, "https://bitbucket.org/account/settings/api-tokens/") }) {
                            Text("Open Bitbucket API tokens page")
                        }
                    }
                }

                OutlinedTextField(
                    value = state.bitbucketSlug,
                    onValueChange = onSlugChange,
                    label = { Text("Bitbucket workspace slug *") },
                    placeholder = { Text("e.g. acme-team") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (state.authKind == AuthKind.BITBUCKET_PERSONAL_API_TOKEN) {
                    OutlinedTextField(
                        value = state.bitbucketEmail,
                        onValueChange = onEmailChange,
                        label = { Text("Atlassian account email *") },
                        placeholder = { Text("you@example.com") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "Email is an authentication identifier required by Bitbucket, not a password login.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                TokenInputField(
                    value = state.tokenField,
                    onValueChange = onTokenChange,
                    label = if (state.authKind == AuthKind.BITBUCKET_PERSONAL_API_TOKEN) "API token *" else "Workspace access token *",
                    enabled = !state.isSubmitting,
                )
            }

            if (state.errorMessage != null) {
                Card {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Info, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(8.dp))
                        Text(state.errorMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            Button(
                onClick = onSubmit,
                enabled = !state.isSubmitting,
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                if (state.isSubmitting) {
                    CircularProgressIndicator(modifier = Modifier.width(20.dp).height(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Validating token…")
                } else {
                    Text("Validate & add workspace")
                }
            }
        }
    }
}

@Composable
private fun TokenInputField(value: String, onValueChange: (String) -> Unit, label: String, enabled: Boolean) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        singleLine = true,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    )
}
