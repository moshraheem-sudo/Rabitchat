package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.media.StorageBreakdown
import com.example.ui.components.formatBytesHuman
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.StatusOnline

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageDashboardScreen(
    breakdown: StorageBreakdown,
    totalMessages: Int,
    isSqlCipherActive: Boolean,
    onRefresh: () -> Unit,
    onClearCategory: (String) -> Unit,
    onBack: () -> Unit
) {
    val strings = LocalAppStrings.current

    LaunchedEffect(Unit) { onRefresh() }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("storage_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = strings.cancel)
                    }
                },
                title = {
                    Text(
                        text = strings.storageTitle,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                },
                actions = {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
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
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Total Footprint Hero Card
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = strings.totalLocalUsage,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        text = formatBytesHuman(breakdown.totalBytes),
                        style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "$totalMessages ${strings.messagesStoredLabel}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.CloudOff, contentDescription = null, tint = StatusOnline, modifier = Modifier.size(18.dp))
                            Text(strings.zeroCloudGuarantee, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            val totalForRatio = breakdown.totalBytes.coerceAtLeast(1L).toFloat()

            StorageCategoryRow(
                icon = Icons.Rounded.Lock,
                title = strings.encryptedDbLabel,
                subtitle = if (isSqlCipherActive) "SQLCipher AES-256 + Keystore" else "Local SQLite",
                sizeBytes = breakdown.databaseBytes,
                ratio = breakdown.databaseBytes / totalForRatio,
                clearable = false,
                onClear = {}
            )

            StorageCategoryRow(
                icon = Icons.Rounded.Image,
                title = strings.photosLabel,
                subtitle = "${breakdown.imagesCount} ${strings.itemsUnit}",
                sizeBytes = breakdown.imagesBytes,
                ratio = breakdown.imagesBytes / totalForRatio,
                clearable = breakdown.imagesCount > 0,
                onClear = { onClearCategory("IMAGE") }
            )

            StorageCategoryRow(
                icon = Icons.Rounded.Videocam,
                title = strings.videosLabel,
                subtitle = "${breakdown.videosCount} ${strings.itemsUnit}",
                sizeBytes = breakdown.videosBytes,
                ratio = breakdown.videosBytes / totalForRatio,
                clearable = breakdown.videosCount > 0,
                onClear = { onClearCategory("VIDEO") }
            )

            StorageCategoryRow(
                icon = Icons.Rounded.GraphicEq,
                title = strings.voiceNotesLabel,
                subtitle = "${breakdown.voiceCount} ${strings.itemsUnit}",
                sizeBytes = breakdown.voiceBytes,
                ratio = breakdown.voiceBytes / totalForRatio,
                clearable = breakdown.voiceCount > 0,
                onClear = { onClearCategory("VOICE") }
            )

            StorageCategoryRow(
                icon = Icons.Rounded.Description,
                title = strings.documentsLabel,
                subtitle = "${breakdown.filesCount} ${strings.itemsUnit}",
                sizeBytes = breakdown.filesBytes,
                ratio = breakdown.filesBytes / totalForRatio,
                clearable = breakdown.filesCount > 0,
                onClear = { onClearCategory("FILE") }
            )

            StorageCategoryRow(
                icon = Icons.Rounded.CleaningServices,
                title = strings.tempCacheLabel,
                subtitle = formatBytesHuman(breakdown.cacheBytes),
                sizeBytes = breakdown.cacheBytes,
                ratio = breakdown.cacheBytes / totalForRatio,
                clearable = breakdown.cacheBytes > 0L,
                onClear = { onClearCategory("CACHE") }
            )

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun StorageCategoryRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    sizeBytes: Long,
    ratio: Float,
    clearable: Boolean,
    onClear: () -> Unit
) {
    val strings = LocalAppStrings.current
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "$subtitle • ${formatBytesHuman(sizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (clearable) {
                    FilledTonalButton(onClick = onClear) {
                        Text(strings.clearCategory)
                    }
                }
            }
            LinearProgressIndicator(
                progress = { ratio.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
            )
        }
    }
}
