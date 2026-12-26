package io.wutz.apollo.ui.authlogin

import android.app.Application
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.wutz.apollo.R
import io.wutz.apollo.data.remote.ClientCertificates
import io.wutz.apollo.ui.common.Button
import io.wutz.apollo.ui.common.CustomHeadersButton
import io.wutz.apollo.ui.common.OutlinedButton
import io.wutz.apollo.ui.common.asString
import io.wutz.apollo.ui.common.transportWarningText

@Composable
fun AuthLoginScreen(
    onConnected: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: AuthLoginViewModel =
        viewModel(
            factory =
                run {
                    val app = LocalContext.current.applicationContext as Application
                    AuthLoginViewModelFactory(app)
                },
        ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val certificateState by viewModel.certificatePrompt.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    if (certificateState.origin != null) {
        CertificatePromptDialog(
            state = certificateState,
            onSelect = {
                val host = activity
                val origin = certificateState.origin
                if (host != null && origin != null) {
                    val attempt = viewModel.certificatePrompt.beginSelection()
                    if (attempt != null) {
                        ClientCertificates.select(host, origin, certificateState.alias) { alias, valid ->
                            viewModel.certificatePrompt.selected(attempt, alias, valid)
                        }
                    }
                }
            },
            onSave = viewModel::saveCertificate,
            onDismiss = { viewModel.certificatePrompt.reset() },
        )
    }

    LaunchedEffect(Unit) {
        viewModel.refreshForSelectedConnection()
    }

    val lanPermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
            onResult = { granted -> viewModel.onLanPermissionResult(granted) },
        )

    LaunchedEffect(state.lanPermissionNeeded) {
        if (state.lanPermissionNeeded) {
            lanPermissionLauncher.launch(android.Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
    }

    LaunchedEffect(state.connectionSuccess) {
        if (state.connectionSuccess) {
            onConnected()
        }
    }

    // Clear ephemeral connection state when screen leaves composition
    // (ViewModel is Activity-scoped so it survives navigation — without
    // this, stale connectionSuccess would auto-bounce the user on re-entry)
    DisposableEffect(Unit) {
        onDispose { viewModel.clearConnectionState() }
    }

    var passwordVisible by remember { mutableStateOf(false) }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .imePadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Hero icon
            Box(
                modifier = Modifier.size(64.dp),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_iris_mark),
                    contentDescription = null,
                    modifier = Modifier.size(56.dp),
                )
            }

            Text(
                text = stringResource(R.string.auth_login_title),
                style =
                    MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.Bold,
                    ),
            )

            Text(
                text = stringResource(R.string.auth_login_desc),
                style =
                    MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
            )

            Spacer(modifier = Modifier.height(8.dp))

            if (state.loggedInProfiles.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.auth_login_existing_profiles_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
                state.loggedInProfiles.forEach { profile ->
                    androidx.compose.material3.OutlinedButton(
                        onClick = { viewModel.useExistingProfile(profile.id) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AccountCircle,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text(stringResource(R.string.auth_login_use_profile, profile.name))
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(modifier = Modifier.height(8.dp))
            }

            val context = LocalContext.current
            val canSubmit =
                !state.isLoading &&
                    !state.probing &&
                    (state.authMode != DashboardAuthMode.BROWSER || state.browserSupported)
            // Shared by the button and the keyboard's Go key, which covers the button while typing.
            val submit: () -> Unit = {
                if (canSubmit) {
                    when (state.authMode) {
                        null -> {
                            viewModel.requestProbe(context)
                        }

                        DashboardAuthMode.BROWSER -> {
                            viewModel.startBrowserLogin { url ->
                                CustomTabsIntent.Builder().build().launchUrl(context, url.toUri())
                            }
                        }

                        else -> {
                            viewModel.connect()
                        }
                    }
                }
            }

            // Server URL field
            OutlinedTextField(
                value = state.baseUrl,
                onValueChange = viewModel::onBaseUrlChange,
                label = { Text(stringResource(R.string.auth_login_base_url_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { submit() }),
                // Still editable after a successful check: an edit drops the sign-in form and asks for a new check.
                enabled = !state.probing && !state.isLoading,
            )

            CustomHeadersButton(
                baseUrl = state.baseUrl,
                enabled = !state.probing && !state.isLoading,
                onSaved = viewModel::probe,
            )

            // Cleartext transport warning
            AnimatedVisibility(
                visible = state.transportWarning != null,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                state.transportWarning?.let { warning ->
                    Text(
                        text = transportWarningText(warning),
                        style =
                            MaterialTheme.typography.bodySmall.copy(
                                color = MaterialTheme.colorScheme.error,
                            ),
                        textAlign = TextAlign.Start,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // Probe / probing indicator
            if (state.probing) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                Text(
                    text = stringResource(R.string.auth_login_probing_dashboard),
                    style =
                        MaterialTheme.typography.bodySmall.copy(
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                )
            }

            // ── Dynamic fields based on auth mode ──

            // Provider chooser — only when the dashboard offers more than one way to sign in.
            AnimatedVisibility(
                visible =
                    state.providers.size > 1 &&
                        state.authMode != null &&
                        state.authMode != DashboardAuthMode.TOKEN_ONLY,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.providers.forEach { option ->
                        FilterChip(
                            selected = option.name == state.selectedProvider,
                            onClick = { viewModel.onProviderSelected(option.name) },
                            enabled = !state.isLoading,
                            label = { Text(option.displayName) },
                        )
                    }
                }
            }

            // Token field — shown for TOKEN_ONLY and ALL
            AnimatedVisibility(
                visible =
                    state.authMode == DashboardAuthMode.TOKEN_ONLY ||
                        state.authMode == DashboardAuthMode.ALL,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                // No autofill type: next to a password field, password managers would fill the password in here.
                OutlinedTextField(
                    value = state.token,
                    onValueChange = viewModel::onTokenChange,
                    label = { Text(stringResource(R.string.auth_login_token_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { submit() }),
                    visualTransformation =
                        if (passwordVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                imageVector =
                                    if (passwordVisible) {
                                        Icons.Filled.Visibility
                                    } else {
                                        Icons.Filled.VisibilityOff
                                    },
                                contentDescription = stringResource(R.string.keys_action_toggle_visibility),
                            )
                        }
                    },
                )
            }

            // Username field — shown for BASIC_AUTH and ALL
            AnimatedVisibility(
                visible =
                    state.authMode == DashboardAuthMode.BASIC_AUTH ||
                        state.authMode == DashboardAuthMode.ALL,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                OutlinedTextField(
                    value = state.username,
                    onValueChange = viewModel::onUsernameChange,
                    label = { Text(stringResource(R.string.auth_login_username_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Username },
                    keyboardOptions =
                        KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Next,
                        ),
                )
            }

            // Password field — shown for BASIC_AUTH and ALL
            AnimatedVisibility(
                visible =
                    state.authMode == DashboardAuthMode.BASIC_AUTH ||
                        state.authMode == DashboardAuthMode.ALL,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                OutlinedTextField(
                    value = state.password,
                    onValueChange = viewModel::onPasswordChange,
                    label = { Text(stringResource(R.string.auth_login_password_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Password },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { submit() }),
                )
            }

            // Browser sign-in (OIDC, Nous Portal, ...) — the system browser does the credential entry.
            AnimatedVisibility(
                visible = state.authMode == DashboardAuthMode.BROWSER,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                val provider = state.providers.firstOrNull { it.name == state.selectedProvider }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text =
                            if (state.browserWaiting) {
                                stringResource(R.string.auth_login_browser_waiting)
                            } else {
                                stringResource(
                                    R.string.auth_login_browser_desc,
                                    provider?.displayName ?: state.selectedProvider.orEmpty(),
                                )
                            },
                        style =
                            MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        textAlign = TextAlign.Start,
                    )
                    if (!state.browserSupported) {
                        Text(
                            text = stringResource(R.string.auth_login_error_browser_unsupported),
                            style =
                                MaterialTheme.typography.bodySmall.copy(
                                    color = MaterialTheme.colorScheme.error,
                                ),
                        )
                    }
                }
            }

            certificateState.savedOrigin?.let { CertificateSavedNotice(it) }

            // Error message
            AnimatedVisibility(
                visible = state.errorMessage != null,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                state.errorMessage?.let { msg ->
                    Text(
                        text = msg.asString(),
                        style =
                            MaterialTheme.typography.bodySmall.copy(
                                color = MaterialTheme.colorScheme.error,
                            ),
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Connect / Probe button
            Button(
                onClick = submit,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                enabled = canSubmit,
            ) {
                if (state.isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Text(
                        text =
                            when (state.authMode) {
                                null -> {
                                    stringResource(R.string.auth_login_action_probing)
                                }

                                DashboardAuthMode.BROWSER -> {
                                    stringResource(
                                        R.string.auth_login_action_browser,
                                        state.providers.firstOrNull { it.name == state.selectedProvider }?.displayName
                                            ?: state.selectedProvider.orEmpty(),
                                    )
                                }

                                else -> {
                                    stringResource(R.string.auth_login_action_connect)
                                }
                            },
                    )
                }
            }

            if (state.browserWaiting) {
                OutlinedButton(
                    onClick = viewModel::cancelBrowserLogin,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        }
    }
}
