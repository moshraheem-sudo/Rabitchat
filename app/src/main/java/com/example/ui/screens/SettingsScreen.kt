package com.example.ui.screens

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.ScreenshotMonitor
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.local.UserSettings
import com.example.p2p.SignalingRelayStatus
import com.example.p2p.SignalingWebSocketClient
import com.example.ui.components.copyToClipboard
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.StatusOnline

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: UserSettings,
    signalingStatus: SignalingRelayStatus,
    onLanguageChange: (String) -> Unit,
    onThemeChange: (String) -> Unit,
    onReadReceiptsChange: (Boolean) -> Unit,
    onTypingIndicatorsChange: (Boolean) -> Unit,
    onZeroContentNotifChange: (Boolean) -> Unit,
    onScreenSecurityChange: (Boolean) -> Unit,
    onLanDiscoveryChange: (Boolean) -> Unit,
    onInternetRelayChange: (Boolean) -> Unit,
    onSaveNetworkConfig: (String, String, String, String, String, String) -> Unit,
    onOpenStorageDashboard: () -> Unit,
    onExportBackup: (Uri, String) -> Unit,
    onImportBackup: (Uri, String) -> Unit,
    onCopied: () -> Unit
) {
    val strings = LocalAppStrings.current
    val context = LocalContext.current
    val isArabic = settings.language == "ar"

    var showAdvancedSection by remember { mutableStateOf(false) }
    var showNetworkDialog by remember { mutableStateOf(false) }
    var showWorkerCodeDialog by remember { mutableStateOf(false) }
    var showAuditDialog by remember { mutableStateOf(false) }
    var pendingBackupMode by remember { mutableStateOf<String?>(null) }
    var pendingBackupPassphrase by remember { mutableStateOf("") }
    var showPassphraseDialog by remember { mutableStateOf(false) }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {}

    val createBackupDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null && pendingBackupPassphrase.length >= 6) {
            onExportBackup(uri, pendingBackupPassphrase)
        }
        pendingBackupPassphrase = ""
        pendingBackupMode = null
    }

    val openBackupDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null && pendingBackupPassphrase.length >= 6) {
            onImportBackup(uri, pendingBackupPassphrase)
        }
        pendingBackupPassphrase = ""
        pendingBackupMode = null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = strings.settingsTitle,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Live Security & P2P Readiness Overview Card
            val relayConnected = signalingStatus == SignalingRelayStatus.CONNECTED
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (isArabic) "اتصال P2P مشفر وجاهز" else "Encrypted P2P Ready",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (relayConnected) StatusOnline else Color(0xFFF59E0B))
                            )
                            Text(
                                text = when {
                                    relayConnected && isArabic -> "الربط عبر الإنترنت نشط • 0 بايت في السحابة"
                                    relayConnected -> "Internet relay live • 0 bytes in cloud"
                                    isArabic -> "جارٍ تهيئة الربط عبر الإنترنت..."
                                    else -> "Connecting internet relay..."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                            )
                        }
                    }
                }
            }

            // Layer 1: Appearance & Language
            SettingsSectionCard(title = strings.sectionAppearance) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(strings.languageLabel, style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = settings.language == "ar",
                            onClick = { onLanguageChange("ar") },
                            label = { Text("العربية") },
                            modifier = Modifier.testTag("settings_lang_ar")
                        )
                        FilterChip(
                            selected = settings.language == "en",
                            onClick = { onLanguageChange("en") },
                            label = { Text("English") },
                            modifier = Modifier.testTag("settings_lang_en")
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(strings.themeLabel, style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = settings.themeMode == "system",
                            onClick = { onThemeChange("system") },
                            label = { Text(strings.themeSystem) }
                        )
                        FilterChip(
                            selected = settings.themeMode == "light",
                            onClick = { onThemeChange("light") },
                            label = { Text(strings.themeLight) }
                        )
                        FilterChip(
                            selected = settings.themeMode == "dark",
                            onClick = { onThemeChange("dark") },
                            label = { Text(strings.themeDark) }
                        )
                    }
                }
            }

            // Layer 2: Simple Connection Controls
            SettingsSectionCard(title = if (isArabic) "الاتصال المباشر" else "Direct Connection") {
                SettingsToggleRow(
                    icon = Icons.Rounded.Public,
                    title = if (isArabic) "الربط التلقائي عبر الإنترنت" else "Auto Internet P2P Relay",
                    subtitle = if (isArabic) {
                        "يربط الأجهزة تلقائياً عبر 4G و Wi-Fi دون تخزين الرسائل"
                    } else {
                        "Connects peers automatically over 4G & Wi-Fi with zero cloud storage"
                    },
                    checked = settings.internetRelayEnabled,
                    onCheckedChange = onInternetRelayChange
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingsToggleRow(
                    icon = Icons.Rounded.Wifi,
                    title = strings.lanDiscoveryTitle,
                    subtitle = if (isArabic) "اكتشاف الأجهزة القريبة على نفس شبكة Wi-Fi" else "Discover nearby devices on the same Wi-Fi",
                    checked = settings.lanDiscoveryEnabled,
                    onCheckedChange = onLanDiscoveryChange
                )
            }

            // Layer 3: Privacy & Security
            SettingsSectionCard(title = strings.sectionPrivacy) {
                SettingsToggleRow(
                    icon = Icons.Rounded.DoneAll,
                    title = strings.readReceiptsTitle,
                    subtitle = strings.readReceiptsSub,
                    checked = settings.readReceiptsEnabled,
                    onCheckedChange = onReadReceiptsChange
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingsToggleRow(
                    icon = Icons.Rounded.Keyboard,
                    title = strings.typingIndicatorsTitle,
                    subtitle = strings.typingIndicatorsSub,
                    checked = settings.typingIndicatorsEnabled,
                    onCheckedChange = onTypingIndicatorsChange
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingsToggleRow(
                    icon = Icons.Rounded.NotificationsOff,
                    title = strings.zeroContentNotifTitle,
                    subtitle = strings.zeroContentNotifSub,
                    checked = settings.zeroContentNotifications,
                    onCheckedChange = { enabled ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        onZeroContentNotifChange(enabled)
                    }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingsToggleRow(
                    icon = Icons.Rounded.ScreenshotMonitor,
                    title = strings.screenSecurityTitle,
                    subtitle = strings.screenSecuritySub,
                    checked = settings.screenSecurityEnabled,
                    onCheckedChange = onScreenSecurityChange
                )
            }

            // Layer 4: Storage & Encrypted Local Backup
            SettingsSectionCard(title = strings.sectionData) {
                SettingsActionRow(
                    icon = Icons.Rounded.Storage,
                    title = strings.storageDashboardTitle,
                    subtitle = strings.storageDashboardSub,
                    tag = "settings_storage_dashboard_row",
                    onClick = onOpenStorageDashboard
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingsActionRow(
                    icon = Icons.Rounded.Backup,
                    title = strings.exportBackupTitle,
                    subtitle = strings.exportBackupSub,
                    tag = "settings_export_backup_row",
                    onClick = {
                        pendingBackupMode = "EXPORT"
                        showPassphraseDialog = true
                    }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingsActionRow(
                    icon = Icons.Rounded.Restore,
                    title = strings.importBackupTitle,
                    subtitle = strings.importBackupSub,
                    tag = "settings_import_backup_row",
                    onClick = {
                        pendingBackupMode = "IMPORT"
                        showPassphraseDialog = true
                    }
                )
            }

            // Layer 5: Collapsible Advanced & Developer Options (Hidden by default to keep UI clean!)
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showAdvancedSection = !showAdvancedSection }
                            .padding(horizontal = 14.dp, vertical = 14.dp)
                            .testTag("settings_advanced_toggle"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Tune,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isArabic) "خيارات متقدمة للمطورين" else "Advanced & Developer Options",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Text(
                                text = if (isArabic) "خوادم STUN/TURN مخصصة، كود Worker، وترخيص GPL-3.0+" else "Custom STUN/TURN, self-hosted Worker & GPL-3.0+ audit",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = if (showAdvancedSection) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    AnimatedVisibility(visible = showAdvancedSection) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            SettingsActionRow(
                                icon = Icons.Rounded.Lan,
                                title = strings.networkConfigTitle,
                                subtitle = "${strings.networkConfigSub} • ${signalingStatus.name}",
                                tag = "settings_network_config_row",
                                onClick = { showNetworkDialog = true }
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            SettingsActionRow(
                                icon = Icons.Rounded.Code,
                                title = strings.viewWorkerCode,
                                subtitle = "cloudflare-worker/signaling-worker.js",
                                tag = "settings_worker_code_row",
                                onClick = { showWorkerCodeDialog = true }
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            SettingsActionRow(
                                icon = Icons.Rounded.Gavel,
                                title = strings.privacyAuditTitle,
                                subtitle = strings.privacyAuditSub,
                                tag = "settings_privacy_audit_row",
                                onClick = { showAuditDialog = true }
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
        }
    }

    if (showNetworkDialog) {
        var stun1 by remember { mutableStateOf(settings.stunServerUrl) }
        var stun2 by remember { mutableStateOf(settings.secondaryStunUrl) }
        var turnUrl by remember { mutableStateOf(settings.turnServerUrl) }
        var turnUser by remember { mutableStateOf(settings.turnUsername) }
        var turnPass by remember { mutableStateOf(settings.turnCredential) }
        var workerUrl by remember { mutableStateOf(settings.signalingWorkerUrl) }

        AlertDialog(
            onDismissRequest = { showNetworkDialog = false },
            title = { Text(strings.networkConfigTitle) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = stun1,
                        onValueChange = { stun1 = it },
                        label = { Text(strings.stunPrimaryLabel) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = stun2,
                        onValueChange = { stun2 = it },
                        label = { Text(strings.stunSecondaryLabel) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = turnUrl,
                        onValueChange = { turnUrl = it },
                        label = { Text(strings.turnUrlLabel) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = turnUser,
                        onValueChange = { turnUser = it },
                        label = { Text(strings.turnUserLabel) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = turnPass,
                        onValueChange = { turnPass = it },
                        label = { Text(strings.turnPassLabel) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = workerUrl,
                        onValueChange = { workerUrl = it },
                        label = { Text(strings.signalingWorkerLabel) },
                        placeholder = { Text(strings.signalingWorkerHint) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    onSaveNetworkConfig(stun1, stun2, turnUrl, turnUser, turnPass, workerUrl)
                    showNetworkDialog = false
                }) {
                    Text(strings.saveNetworkConfig)
                }
            },
            dismissButton = {
                TextButton(onClick = { showNetworkDialog = false }) {
                    Text(strings.cancel)
                }
            }
        )
    }

    if (showWorkerCodeDialog) {
        AlertDialog(
            onDismissRequest = { showWorkerCodeDialog = false },
            title = { Text(strings.viewWorkerCode) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = SignalingWebSocketClient.CLOUDFLARE_WORKER_SOURCE,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily)
                    )
                }
            },
            confirmButton = {
                FilledTonalButton(onClick = {
                    copyToClipboard(context, "Cloudflare Signaling Worker", SignalingWebSocketClient.CLOUDFLARE_WORKER_SOURCE)
                    onCopied()
                    showWorkerCodeDialog = false
                }) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.copy)
                }
            },
            dismissButton = {
                TextButton(onClick = { showWorkerCodeDialog = false }) {
                    Text(strings.cancel)
                }
            }
        )
    }

    if (showPassphraseDialog) {
        var passphrase by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = {
                showPassphraseDialog = false
                pendingBackupMode = null
            },
            title = {
                Text(
                    if (pendingBackupMode == "EXPORT") strings.exportBackupTitle else strings.importBackupTitle
                )
            },
            text = {
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text(strings.backupPassphraseLabel) },
                    placeholder = { Text(strings.backupPassphraseHint) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingBackupPassphrase = passphrase
                        showPassphraseDialog = false
                        if (pendingBackupMode == "EXPORT") {
                            createBackupDocLauncher.launch("rabit_backup_${System.currentTimeMillis()}.rabitbak")
                        } else {
                            openBackupDocLauncher.launch(arrayOf("*/*"))
                        }
                    },
                    enabled = passphrase.length >= 6
                ) {
                    Text(strings.saveChanges)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showPassphraseDialog = false
                    pendingBackupMode = null
                }) {
                    Text(strings.cancel)
                }
            }
        )
    }

    if (showAuditDialog) {
        AlertDialog(
            onDismissRequest = { showAuditDialog = false },
            icon = { Icon(Icons.Rounded.Security, contentDescription = null) },
            title = { Text(strings.privacyAuditTitle) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "• License: GNU General Public License v3.0+ (GPL-3.0-or-later)\n" +
                            "• Cloud Message Storage: 0 bytes (Zero Firebase/Supabase/Central DB)\n" +
                            "• Local Database: Room + SQLCipher AES-256 (Key wrapped by Android Keystore)\n" +
                            "• E2EE Transport: WebRTC DTLS-SRTP + ECDH P-256 + HKDF-SHA256 + AES-256-GCM + ECDSA signatures\n" +
                            "• Backup Encryption: PBKDF2-HMAC-SHA256 (120,000 rounds) + AES-256-GCM\n" +
                            "• Permissions: Zero broad storage permissions (uses Android Photo Picker & SAF)\n\n" +
                            "Open-Source Libraries (GPL-3.0+ Compatible):\n" +
                            "- Stream WebRTC Android (BSD-3-Clause)\n" +
                            "- SQLCipher for Android (BSD-3-Clause)\n" +
                            "- ZXing Core (Apache-2.0)\n" +
                            "- OkHttp & Coil & AndroidX Jetpack (Apache-2.0)",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showAuditDialog = false }) {
                    Text(strings.cancel)
                }
            }
        )
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                content()
            }
        }
    }
}

@Composable
private fun SettingsToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(21.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingsActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tag: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(21.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
