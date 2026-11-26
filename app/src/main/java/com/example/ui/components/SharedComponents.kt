package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import com.example.crypto.QrCodeCodec
import java.io.File
import com.example.p2p.PeerLinkState
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.StatusConnecting
import com.example.ui.theme.StatusLan
import com.example.ui.theme.StatusOffline
import com.example.ui.theme.StatusOnline
import com.example.ui.viewmodel.HandshakeDialogState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val AvatarGradients = listOf(
    listOf(Color(0xFF0A6C74), Color(0xFF14B8A6)),
    listOf(Color(0xFF1D4ED8), Color(0xFF06B6D4)),
    listOf(Color(0xFF0F766E), Color(0xFF10B981)),
    listOf(Color(0xFF4338CA), Color(0xFF6366F1)),
    listOf(Color(0xFF9A3412), Color(0xFFF59E0B)),
    listOf(Color(0xFF86198F), Color(0xFFD946EF))
)

@Composable
fun PeerAvatar(
    name: String,
    seed: String,
    size: Dp = 44.dp,
    isGroup: Boolean = false,
    linkState: PeerLinkState? = null,
    avatarLocalPath: String? = null,
    modifier: Modifier = Modifier
) {
    val palette = AvatarGradients[abs(seed.hashCode()) % AvatarGradients.size]
    val initials = remember(name) {
        val parts = name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        when {
            parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase()
            parts.size == 1 -> parts[0].take(2).uppercase()
            else -> "?"
        }
    }
    val hasLocalPhoto = remember(avatarLocalPath) {
        !avatarLocalPath.isNullOrBlank() && File(avatarLocalPath).exists()
    }

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(Brush.linearGradient(palette)),
            contentAlignment = Alignment.Center
        ) {
            when {
                hasLocalPhoto && !isGroup -> {
                    AsyncImage(
                        model = File(avatarLocalPath!!),
                        contentDescription = name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(size)
                            .clip(CircleShape)
                    )
                }
                isGroup -> {
                    Icon(
                        imageVector = Icons.Rounded.Group,
                        contentDescription = name,
                        tint = Color.White,
                        modifier = Modifier.size(size * 0.52f)
                    )
                }
                else -> {
                    Text(
                        text = initials,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    )
                }
            }
        }

        if (linkState != null && !isGroup) {
            val dotColor = when (linkState) {
                PeerLinkState.ONLINE_P2P -> StatusOnline
                PeerLinkState.ONLINE_LAN -> StatusLan
                PeerLinkState.CONNECTING -> StatusConnecting
                PeerLinkState.OFFLINE -> StatusOffline
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(13.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
        }
    }
}

@Composable
fun QrCodeCard(
    payload: String,
    sizeDp: Dp = 252.dp,
    modifier: Modifier = Modifier
) {
    val bitmap: Bitmap? = remember(payload) {
        QrCodeCodec.generateQrBitmap(payload, sizePx = 800)
    }
    var showFullScreen by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier.clickable { if (bitmap != null) showFullScreen = true },
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        tonalElevation = 2.dp,
        shadowElevation = 4.dp
    ) {
        Box(
            modifier = Modifier
                .padding(16.dp)
                .size(sizeDp),
            contentAlignment = Alignment.Center
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "QR Code",
                    modifier = Modifier.size(sizeDp)
                )
            } else {
                CircularProgressIndicator(modifier = Modifier.size(32.dp))
            }
        }
    }

    if (showFullScreen && bitmap != null) {
        Dialog(onDismissRequest = { showFullScreen = false }) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Color.White,
                modifier = Modifier.clickable { showFullScreen = false }
            ) {
                Box(
                    modifier = Modifier.padding(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "Full screen QR Code",
                        modifier = Modifier.size(310.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun HandshakePayloadDialog(
    state: HandshakeDialogState,
    onDismiss: () -> Unit,
    onCopied: () -> Unit
) {
    val strings = LocalAppStrings.current
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (state.isAnswer) strings.answerReadyTitle else strings.offerReadyTitle,
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (state.isLoading) {
                    Spacer(Modifier.height(12.dp))
                    CircularProgressIndicator()
                    Text(
                        text = strings.connecting,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (state.encodedPayload != null) {
                    val code = state.encodedPayload
                    if (code.length < 1800) {
                        QrCodeCard(payload = code, sizeDp = 220.dp)
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.outlineVariant,
                                RoundedCornerShape(12.dp)
                            )
                    ) {
                        Text(
                            text = code.take(120) + if (code.length > 120) "..." else "",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = {
                                copyToClipboard(context, "Rabit Handshake", code)
                                onCopied()
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("copy_handshake_button")
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.copyCode, maxLines = 1)
                        }
                        Button(
                            onClick = { shareTextIntent(context, code) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("share_handshake_button")
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.shareCode, maxLines = 1)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.cancel)
            }
        }
    )
}

fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

fun shareTextIntent(context: Context, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(intent, null))
}

fun formatTimeShort(timestamp: Long): String {
    if (timestamp <= 0L) return ""
    return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))
}

fun formatDateTimeShort(timestamp: Long): String {
    if (timestamp <= 0L) return "—"
    return SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()).format(Date(timestamp))
}

fun formatBytesHuman(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB")
    var value = bytes.toDouble()
    var idx = 0
    while (value >= 1024.0 && idx < units.lastIndex) {
        value /= 1024.0
        idx++
    }
    return if (idx == 0) "${bytes} B" else String.format(Locale.US, "%.1f %s", value, units[idx])
}

fun formatDurationClock(durationMs: Long): String {
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
}
