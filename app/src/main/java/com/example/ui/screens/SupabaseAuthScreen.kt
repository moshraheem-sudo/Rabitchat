package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.remote.ConnectionErrorKind
import com.example.data.remote.SupabaseAuthState
import com.example.data.remote.SupabaseConnectionStatus
import com.example.ui.i18n.LocalAppStrings

private enum class AuthMode { SIGN_IN, SIGN_UP, RESET }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SupabaseAuthScreen(
    authState: SupabaseAuthState,
    isBusy: Boolean,
    authError: String?,
    connectionStatus: SupabaseConnectionStatus = SupabaseConnectionStatus.Idle,
    currentLanguage: String,
    initialDisplayName: String = "",
    initialBio: String = "",
    showBackButton: Boolean = true,
    onToggleLanguage: (String) -> Unit,
    onClearError: () -> Unit,
    onTestConnection: () -> Unit = {},
    onSignIn: (email: String, password: String) -> Unit,
    onSignUp: (email: String, password: String, displayName: String, bio: String, username: String?) -> Unit,
    onResetPassword: (email: String) -> Unit,
    onContinueLocal: () -> Unit,
    onBack: () -> Unit
) {
    val strings = LocalAppStrings.current
    var mode by rememberSaveable { mutableStateOf(AuthMode.SIGN_IN) }
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var displayName by rememberSaveable { mutableStateOf(initialDisplayName) }
    var username by rememberSaveable { mutableStateOf("") }
    var bio by rememberSaveable { mutableStateOf(initialBio) }

    val isNotConfigured = authState is SupabaseAuthState.NotConfigured

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = strings.cloudSyncTitle,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1
                    )
                },
                navigationIcon = {
                    if (showBackButton) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("supabase_auth_back_button")
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = strings.cancel)
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = { onToggleLanguage(if (currentLanguage == "ar") "en" else "ar") },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("supabase_auth_lang_button")
                    ) {
                        Icon(Icons.Rounded.Language, contentDescription = strings.languageLabel)
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 540.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (isNotConfigured) {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(
                                Icons.Rounded.CloudOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = strings.cloudNotConfiguredTitle,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Text(
                                    text = strings.cloudNotConfiguredDesc,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                    }
                } else {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Rounded.CloudDone,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = strings.zeroCloudGuarantee,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val diagText = when (connectionStatus) {
                                    is SupabaseConnectionStatus.Checking -> strings.serverDiagChecking
                                    is SupabaseConnectionStatus.Connected ->
                                        "${strings.serverDiagConnected} (${connectionStatus.latencyMs} ms)"
                                    is SupabaseConnectionStatus.Error -> when (connectionStatus.kind) {
                                        ConnectionErrorKind.TIMEOUT -> strings.serverDiagTimeout
                                        ConnectionErrorKind.HTTP_ERROR -> "${strings.serverDiagHttpError} (${connectionStatus.httpCode ?: ""})"
                                        else -> strings.serverDiagNoInternet
                                    }
                                    is SupabaseConnectionStatus.NotConfigured -> strings.cloudNotConfiguredTitle
                                    is SupabaseConnectionStatus.Idle -> strings.serverDiagTestAction
                                }
                                Text(
                                    text = diagText,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (connectionStatus is SupabaseConnectionStatus.Error) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    onClick = onTestConnection,
                                    enabled = connectionStatus !is SupabaseConnectionStatus.Checking,
                                    modifier = Modifier.testTag("auth_test_connection_button")
                                ) {
                                    Text(strings.serverDiagTestAction)
                                }
                            }
                        }
                    }
                }

                // Mode Switcher Chips
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = mode == AuthMode.SIGN_IN,
                        onClick = {
                            mode = AuthMode.SIGN_IN
                            onClearError()
                        },
                        label = { Text(strings.cloudAuthSignIn) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("auth_mode_signin")
                    )
                    FilterChip(
                        selected = mode == AuthMode.SIGN_UP,
                        onClick = {
                            mode = AuthMode.SIGN_UP
                            onClearError()
                        },
                        label = { Text(strings.cloudAuthSignUp) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("auth_mode_signup")
                    )
                    FilterChip(
                        selected = mode == AuthMode.RESET,
                        onClick = {
                            mode = AuthMode.RESET
                            onClearError()
                        },
                        label = { Text(strings.cloudAuthReset) },
                        modifier = Modifier.testTag("auth_mode_reset")
                    )
                }

                if (!authError.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = authError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = email,
                    onValueChange = {
                        email = it
                        onClearError()
                    },
                    label = { Text(strings.cloudEmailLabel) },
                    leadingIcon = { Icon(Icons.Rounded.Email, contentDescription = null) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auth_email_input")
                )

                if (mode != AuthMode.RESET) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            onClearError()
                        },
                        label = { Text(strings.cloudPasswordLabel) },
                        leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                        trailingIcon = {
                            IconButton(
                                onClick = { showPassword = !showPassword },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(
                                    if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = null
                                )
                            }
                        },
                        singleLine = true,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_password_input")
                    )
                }

                if (mode == AuthMode.SIGN_UP) {
                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { if (it.length <= 40) displayName = it },
                        label = { Text(strings.displayNameLabel) },
                        placeholder = { Text(strings.displayNamePlaceholder) },
                        leadingIcon = { Icon(Icons.Rounded.Person, contentDescription = null) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_display_name_input")
                    )

                    OutlinedTextField(
                        value = username,
                        onValueChange = { raw ->
                            val clean = raw.lowercase().filter { it.isLetterOrDigit() || it == '_' }
                            if (clean.length <= 28) username = clean
                        },
                        label = { Text(strings.cloudUsernameLabel) },
                        placeholder = { Text(strings.cloudUsernameHint) },
                        prefix = { Text("@") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_username_input")
                    )

                    OutlinedTextField(
                        value = bio,
                        onValueChange = { if (it.length <= 120) bio = it },
                        label = { Text(strings.bioLabel) },
                        placeholder = { Text(strings.bioPlaceholder) },
                        maxLines = 2,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_bio_input")
                    )
                }

                val emailOk = email.trim().contains("@") && email.trim().contains(".")
                val passwordOk = password.length >= 6
                val submitEnabled = !isBusy && !isNotConfigured && when (mode) {
                    AuthMode.SIGN_IN -> emailOk && passwordOk
                    AuthMode.SIGN_UP -> emailOk && passwordOk && displayName.trim().isNotEmpty()
                    AuthMode.RESET -> emailOk
                }

                Button(
                    onClick = {
                        when (mode) {
                            AuthMode.SIGN_IN -> onSignIn(email.trim(), password)
                            AuthMode.SIGN_UP -> onSignUp(
                                email.trim(),
                                password,
                                displayName.trim(),
                                bio.trim(),
                                username.trim().takeIf { it.isNotBlank() }
                            )
                            AuthMode.RESET -> onResetPassword(email.trim())
                        }
                    },
                    enabled = submitEnabled,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("auth_submit_button")
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    } else {
                        Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = when (mode) {
                                AuthMode.SIGN_IN -> strings.cloudAuthSignIn
                                AuthMode.SIGN_UP -> strings.cloudAuthSignUp
                                AuthMode.RESET -> strings.cloudAuthReset
                            }
                        )
                    }
                }

                OutlinedButton(
                    onClick = onContinueLocal,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("auth_continue_local_button")
                ) {
                    Text(strings.cloudContinueLocal)
                }

                if (mode == AuthMode.SIGN_IN) {
                    TextButton(
                        onClick = {
                            mode = AuthMode.RESET
                            onClearError()
                        },
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    ) {
                        Text(strings.cloudAuthReset)
                    }
                }
            }
        }
    }
}
