package com.prworkspace.app.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.unit.dp
import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.ProviderType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

val BITBUCKET_PERSONAL_API_TOKEN_SCOPES: List<String> = listOf(
    "read:user:bitbucket",
    "read:workspace:bitbucket",
    "read:repository:bitbucket",
    "read:pullrequest:bitbucket",
    "write:pullrequest:bitbucket",
)

val BITBUCKET_WORKSPACE_ACCESS_TOKEN_SCOPES: List<String> = listOf(
    "repository",
    "pullrequest",
    "pullrequest:write",
)

const val ATLASSIAN_API_TOKENS_URL: String = "https://id.atlassian.com/manage-profile/security/api-tokens"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
    val focusManager = LocalFocusManager.current
    val scrollState = rememberScrollState()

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
                // imePadding shrinks the scroll viewport above the software keyboard under edge-to-edge;
                // without it Scaffold's content padding only includes system bars and inputs sit behind the keyboard.
                .imePadding()
                .verticalScroll(scrollState)
                .padding(16.dp)
                .testTag("add_workspace_scroll"),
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
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Next) }),
                modifier = Modifier
                    .fillMaxWidth()
                    .then(rememberImeScrollOnFocusModifier())
                    .testTag("add_workspace_label_input"),
            )

            if (state.provider == ProviderType.GITHUB) {
                Card {
                    Column(Modifier.padding(12.dp)) {
                        Text("GitHub token setup", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Recommended: fine-grained personal access token with:\n" +
                                "• Metadata: Read (required default)\n" +
                                "• Pull requests: Read and write\n" +
                                "• Contents: Read and write (merge / branch)\n" +
                                "• Issues: Read and write (conversation comments)\n\n" +
                                "Classic PATs also work (repo scope for private repos). If your organization uses SSO or approves fine-grained tokens, authorize the token for that organization and grant access to the repositories you want to see.",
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
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Next) }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(rememberImeScrollOnFocusModifier())
                        .testTag("add_workspace_owner_input"),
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
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Authenticates as you using your Atlassian email + API token (HTTP Basic).\n\n" +
                                    "In Atlassian choose \"Create API token with scopes\" (plain unscoped tokens are rejected), select Bitbucket as the app, and tick all 5 scopes below. Scopes do not imply one another — write does not include read.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(8.dp))
                            ScopesBox(scopes = BITBUCKET_PERSONAL_API_TOKEN_SCOPES, tag = "bitbucket_personal_scopes_list")
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Not needed: write:repository:bitbucket or admin scopes (Bitbucket branch sync opens Bitbucket in browser). Your account itself must still have write access to merge or decline PRs.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text("Workspace access token (Bearer)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Secondary mode: workspace access token via Bearer auth (Workspace Settings → Access tokens). Comments, reviews, and merges are attributed to the access-token identity, not a human reviewer. Grant these access-token scopes:",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(8.dp))
                            ScopesBox(scopes = BITBUCKET_WORKSPACE_ACCESS_TOKEN_SCOPES, tag = "bitbucket_access_scopes_list")
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(0.dp),
                        ) {
                            CopyScopesButton(
                                scopes = if (state.authKind == AuthKind.BITBUCKET_PERSONAL_API_TOKEN) {
                                    BITBUCKET_PERSONAL_API_TOKEN_SCOPES
                                } else {
                                    BITBUCKET_WORKSPACE_ACCESS_TOKEN_SCOPES
                                }
                            )
                            TextButton(
                                onClick = {
                                    openUrlInBrowser(
                                        context,
                                        if (state.authKind == AuthKind.BITBUCKET_PERSONAL_API_TOKEN) {
                                            ATLASSIAN_API_TOKENS_URL
                                        } else {
                                            "https://bitbucket.org/account/settings/access-tokens/"
                                        },
                                    )
                                },
                            ) {
                                Text(
                                    if (state.authKind == AuthKind.BITBUCKET_PERSONAL_API_TOKEN) {
                                        "Open Atlassian API tokens page"
                                    } else {
                                        "Open access tokens page"
                                    }
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = state.bitbucketSlug,
                    onValueChange = onSlugChange,
                    label = { Text("Bitbucket workspace slug *") },
                    placeholder = { Text("e.g. acme-team") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Next) }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(rememberImeScrollOnFocusModifier())
                        .testTag("add_workspace_slug_input"),
                )

                if (state.authKind == AuthKind.BITBUCKET_PERSONAL_API_TOKEN) {
                    OutlinedTextField(
                        value = state.bitbucketEmail,
                        onValueChange = onEmailChange,
                        label = { Text("Atlassian account email *") },
                        placeholder = { Text("you@example.com") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Next) }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(rememberImeScrollOnFocusModifier())
                            .testTag("add_workspace_email_input"),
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
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("add_workspace_submit_button"),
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
private fun ScopesBox(scopes: List<String>, tag: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        SelectionContainer {
            Text(
                text = scopes.joinToString("\n"),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth().padding(10.dp).testTag(tag),
            )
        }
    }
}

@Composable
private fun CopyScopesButton(scopes: List<String>) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    TextButton(
        onClick = {
            clipboard.setText(AnnotatedString(scopes.joinToString("\n")))
            copied = true
        },
        modifier = Modifier.testTag("copy_scopes_button"),
    ) {
        Text(if (copied) "Copied scopes ✓" else "Copy scopes")
    }
}

@Composable
private fun rememberImeScrollOnFocusModifier(): Modifier {
    val requester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    return Modifier
        .bringIntoViewRequester(requester)
        .onFocusChanged { state ->
            if (state.isFocused) {
                scope.launch {
                    // Let IME inset animation settle, then ensure the focused field is inside the visible viewport.
                    delay(350)
                    runCatching { requester.bringIntoView() }
                }
            }
        }
}

@Composable
private fun TokenInputField(value: String, onValueChange: (String) -> Unit, label: String, enabled: Boolean) {
    val focusManager = LocalFocusManager.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus(force = true) }),
        singleLine = true,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .then(rememberImeScrollOnFocusModifier())
            .testTag("add_workspace_token_input"),
    )
}
