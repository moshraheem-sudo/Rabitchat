package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.data.local.ConversationEntity
import com.example.data.local.GroupMemberEntity
import com.example.data.local.MessageEntity
import com.example.data.local.PeerContactEntity
import com.example.media.PlaybackState
import com.example.p2p.PeerLinkState
import com.example.ui.components.PeerAvatar
import com.example.ui.components.copyToClipboard
import com.example.ui.components.formatDateTimeShort
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.JetBrainsMonoFamily
import kotlinx.coroutines.launch

private val QuickEmojis = listOf("😀", "😂", "❤️", "👍", "🔥", "🙏", "🎉", "👏", "🤝", "🔒", "👌", "😍")
private val ReactionOptions = listOf("👍", "❤️", "😂", "😮", "😢", "🔥")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatDetailScreen(
    conversation: ConversationEntity?,
    peer: PeerContactEntity?,
    groupMembers: List<GroupMemberEntity>,
    messages: List<MessageEntity>,
    linkState: PeerLinkState,
    isPeerTyping: Boolean,
    themeMode: String,
    isArabic: Boolean,
    disappearingSeconds: Long,
    pinnedMessageId: String?,
    playbackState: PlaybackState,
    transferProgressMap: Map<String, Float>,
    isRecordingVoice: Boolean,
    recordingDurationSec: Int,
    recordingAmplitude: Float,
    onBack: () -> Unit,
    onActiveChanged: (Boolean) -> Unit,
    onSendText: (text: String, replyTo: MessageEntity?) -> Unit,
    onAttachMedia: (uri: Uri, typeHint: String?, replyTo: MessageEntity?) -> Unit,
    onStartVoiceRecord: () -> Unit,
    onStopSendVoiceRecord: (replyTo: MessageEntity?) -> Unit,
    onCancelVoiceRecord: () -> Unit,
    onToggleVoicePlay: (messageId: String, filePath: String) -> Unit,
    onEditMessage: (messageId: String, newText: String) -> Unit,
    onDeleteMessage: (messageId: String) -> Unit,
    onToggleReaction: (messageId: String, emoji: String) -> Unit,
    onTypingChanged: (Boolean) -> Unit,
    onStartCall: (peerId: String, peerName: String, withVideo: Boolean) -> Unit,
    onReconnectOrHandshake: (peerId: String) -> Unit,
    onSetDisappearingTimer: (Long) -> Unit,
    onSetPinnedMessage: (String?) -> Unit,
    onSaveImageToGallery: (localPath: String, fileName: String?) -> Unit,
    onCopied: () -> Unit
) {
    val strings = LocalAppStrings.current
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    var composerText by remember { mutableStateOf("") }
    var replyTarget by remember { mutableStateOf<MessageEntity?>(null) }
    var editingTarget by remember { mutableStateOf<MessageEntity?>(null) }
    var selectedMessageForActions by remember { mutableStateOf<MessageEntity?>(null) }
    var viewingImageMessage by remember { mutableStateOf<MessageEntity?>(null) }
    var showEmojiBar by remember { mutableStateOf(false) }
    var showAttachMenu by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showInChatSearch by remember { mutableStateOf(false) }
    var inChatQuery by remember { mutableStateOf("") }
    var showTimerDialog by remember { mutableStateOf(false) }
    var showFingerprintDialog by remember { mutableStateOf(false) }
    var pendingCallVideo by remember { mutableStateOf<Boolean?>(null) }

    val pinnedMessage = remember(messages, pinnedMessageId) {
        if (pinnedMessageId.isNullOrBlank()) null
        else messages.firstOrNull { it.messageId == pinnedMessageId && !it.isDeleted }
    }

    val matchingIds = remember(messages, inChatQuery) {
        val q = inChatQuery.trim()
        if (q.isEmpty()) emptySet()
        else messages.filter {
            !it.isDeleted && (
                it.textContent.contains(q, ignoreCase = true) ||
                    (it.fileName?.contains(q, ignoreCase = true) == true)
                )
        }.map { it.messageId }.toSet()
    }

    DisposableEffect(conversation?.conversationId) {
        onActiveChanged(true)
        onDispose { onActiveChanged(false) }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty() && !showInChatSearch) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    val photoVideoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            onAttachMedia(uri, null, replyTarget)
            replyTarget = null
        }
    }

    val documentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onAttachMedia(uri, "FILE", replyTarget)
            replyTarget = null
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) onStartVoiceRecord()
    }

    val callPermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val withVideo = pendingCallVideo ?: return@rememberLauncherForActivityResult
        val audioOk = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val camOk = !withVideo || results[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val pid = conversation?.peerId
        if (audioOk && camOk && pid != null) {
            onStartCall(pid, conversation.title, withVideo)
        }
        pendingCallVideo = null
    }

    fun requestCall(withVideo: Boolean) {
        val pid = conversation?.peerId ?: return
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (withVideo && ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (needed.isEmpty()) {
            onStartCall(pid, conversation.title, withVideo)
        } else {
            pendingCallVideo = withVideo
            callPermissionsLauncher.launch(needed.toTypedArray())
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("chat_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = strings.cancel)
                    }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PeerAvatar(
                            name = conversation?.title ?: "",
                            seed = conversation?.conversationId ?: "",
                            size = 36.dp,
                            isGroup = conversation?.isGroup == true,
                            linkState = if (conversation?.isGroup == true) null else linkState
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f, fill = false)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = conversation?.title ?: "",
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (disappearingSeconds > 0L) {
                                    Icon(
                                        Icons.Rounded.Timer,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                            val subtitle = when {
                                isPeerTyping -> strings.typingNow
                                conversation?.isGroup == true -> "${groupMembers.size} ${strings.groupMembersCount}"
                                linkState == PeerLinkState.ONLINE_P2P -> strings.onlineP2p
                                linkState == PeerLinkState.ONLINE_LAN -> strings.onlineLan
                                linkState == PeerLinkState.CONNECTING -> strings.connecting
                                (peer?.lastSeenAt ?: 0L) > 0L -> "${strings.lastSeenPrefix} ${formatDateTimeShort(peer!!.lastSeenAt)}"
                                else -> strings.offlineLocalQueue
                            }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isPeerTyping || linkState == PeerLinkState.ONLINE_P2P || linkState == PeerLinkState.ONLINE_LAN) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    if (conversation != null && !conversation.isGroup && conversation.peerId != null) {
                        IconButton(
                            onClick = { requestCall(withVideo = false) },
                            modifier = Modifier
                                .size(40.dp)
                                .testTag("chat_voice_call_button")
                        ) {
                            Icon(Icons.Rounded.Call, contentDescription = strings.voiceCall, modifier = Modifier.size(20.dp))
                        }
                        IconButton(
                            onClick = { requestCall(withVideo = true) },
                            modifier = Modifier
                                .size(40.dp)
                                .testTag("chat_video_call_button")
                        ) {
                            Icon(Icons.Rounded.Videocam, contentDescription = strings.videoCall, modifier = Modifier.size(21.dp))
                        }
                    }
                    Box {
                        IconButton(
                            onClick = { showOverflowMenu = true },
                            modifier = Modifier
                                .size(40.dp)
                                .testTag("chat_more_menu_button")
                        ) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = "More", modifier = Modifier.size(20.dp))
                        }
                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(if (isArabic) "بحث في المحادثة" else "Search in chat") },
                                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    showInChatSearch = !showInChatSearch
                                    if (!showInChatSearch) inChatQuery = ""
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    val timerSuffix = if (disappearingSeconds > 0L) " (${formatTimerLabel(disappearingSeconds, isArabic)})" else ""
                                    Text((if (isArabic) "رسائل ذاتية الاختفاء" else "Disappearing messages") + timerSuffix)
                                },
                                leadingIcon = { Icon(Icons.Rounded.Timer, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    showTimerDialog = true
                                }
                            )
                            if (conversation?.peerId != null) {
                                DropdownMenuItem(
                                    text = { Text(strings.connectPeerNow) },
                                    leadingIcon = { Icon(Icons.Rounded.QrCode2, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onReconnectOrHandshake(conversation.peerId)
                                    }
                                )
                            }
                            if (peer != null) {
                                DropdownMenuItem(
                                    text = { Text(if (isArabic) "بصمة التشفير (الأمان)" else "Safety fingerprint") },
                                    leadingIcon = { Icon(Icons.Rounded.VerifiedUser, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        showFingerprintDialog = true
                                    }
                                )
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .navigationBarsPadding()
        ) {
            // In-Chat Search Bar
            AnimatedVisibility(visible = showInChatSearch) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = inChatQuery,
                            onValueChange = { inChatQuery = it },
                            placeholder = { Text(if (isArabic) "ابحث داخل المحادثة..." else "Search messages...") },
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.weight(1f)
                        )
                        if (inChatQuery.isNotBlank()) {
                            Text(
                                text = "${matchingIds.size}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(onClick = {
                            showInChatSearch = false
                            inChatQuery = ""
                        }) {
                            Icon(Icons.Rounded.Close, contentDescription = strings.cancel)
                        }
                    }
                }
            }

            // Pinned Message Banner (Telegram-style)
            AnimatedVisibility(visible = pinnedMessage != null) {
                pinnedMessage?.let { pinned ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val idx = messages.indexOfFirst { it.messageId == pinned.messageId }
                                if (idx >= 0) {
                                    coroutineScope.launch { listState.animateScrollToItem(idx + 1) }
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                Icons.Rounded.PushPin,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (isArabic) "رسالة مثبّتة" else "Pinned Message",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = pinned.textContent.ifBlank { pinned.fileName ?: pinned.type },
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = { onSetPinnedMessage(null) },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = "Unpin", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }

            // Subtle offline sender-queue banner
            if (conversation != null && !conversation.isGroup && linkState == PeerLinkState.OFFLINE) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = strings.queuedLocallyNotice,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        conversation.peerId?.let { pid ->
                            TextButton(onClick = { onReconnectOrHandshake(pid) }) {
                                Text(strings.connectPeerNow)
                            }
                        }
                    }
                }
            }

            // Messages Canvas
            val dotColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val step = 28.dp.toPx()
                    var y = step / 2
                    while (y < size.height) {
                        var x = step / 2
                        while (x < size.width) {
                            drawCircle(color = dotColor, radius = 1.3.dp.toPx(), center = Offset(x, y))
                            x += step
                        }
                        y += step
                    }
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    item(key = "e2ee_banner") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Lock,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = strings.e2eeBannerText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                        }
                    }

                    val displayedMessages = if (inChatQuery.isBlank()) messages else messages.filter { it.messageId in matchingIds }
                    items(displayedMessages, key = { it.messageId }) { msg ->
                        ChatMessageBubble(
                            message = msg,
                            isGroup = conversation?.isGroup == true,
                            themeMode = themeMode,
                            playbackState = playbackState,
                            transferProgress = transferProgressMap[msg.messageId],
                            isHighlighted = msg.messageId in matchingIds,
                            onLongPress = {
                                if (!msg.isDeleted) selectedMessageForActions = msg
                            },
                            onOpenImage = { clickedMsg ->
                                viewingImageMessage = clickedMsg
                            },
                            onToggleVoicePlay = onToggleVoicePlay,
                            onReactionTap = { emoji -> onToggleReaction(msg.messageId, emoji) }
                        )
                    }
                }
            }

            // Reply / Edit Banner
            AnimatedVisibility(visible = replyTarget != null || editingTarget != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (editingTarget != null) Icons.Rounded.Edit else Icons.AutoMirrored.Rounded.Reply,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(19.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (editingTarget != null) strings.edit else "${strings.reply}: ${replyTarget?.senderName ?: ""}",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = (editingTarget ?: replyTarget)?.let { it.textContent.ifBlank { it.fileName ?: it.type } } ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = {
                            replyTarget = null
                            editingTarget = null
                        }) {
                            Icon(Icons.Rounded.Close, contentDescription = strings.cancel)
                        }
                    }
                }
            }

            // Quick Emoji Strip
            AnimatedVisibility(visible = showEmojiBar) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(QuickEmojis) { emoji ->
                            Surface(
                                onClick = { composerText += emoji },
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh
                            ) {
                                Text(
                                    text = emoji,
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Bottom Composer or Active Voice Recorder Bar with Live Equalizer
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isRecordingVoice) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        IconButton(
                            onClick = onCancelVoiceRecord,
                            modifier = Modifier.testTag("cancel_voice_button")
                        ) {
                            Icon(Icons.Rounded.Delete, contentDescription = strings.cancel, tint = MaterialTheme.colorScheme.error)
                        }
                        // Live equalizer bars responding to microphone amplitude
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier.height(26.dp)
                        ) {
                            val factors = listOf(0.45f, 0.8f, 1f, 0.65f, 0.9f, 0.55f, 0.75f)
                            factors.forEach { f ->
                                val barH = (6f + recordingAmplitude * 18f * f).dp
                                Box(
                                    modifier = Modifier
                                        .width(3.5.dp)
                                        .height(barH)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(MaterialTheme.colorScheme.error)
                                )
                            }
                        }
                        Text(
                            text = "${strings.voiceRecordingLabel} %d:%02d".format(recordingDurationSec / 60, recordingDurationSec % 60),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                onStopSendVoiceRecord(replyTarget)
                                replyTarget = null
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .testTag("send_voice_button")
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = strings.send, tint = MaterialTheme.colorScheme.onPrimary)
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        IconButton(
                            onClick = { showEmojiBar = !showEmojiBar },
                            modifier = Modifier.testTag("chat_emoji_button")
                        ) {
                            Icon(
                                Icons.Rounded.EmojiEmotions,
                                contentDescription = "Emoji",
                                tint = if (showEmojiBar) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Box {
                            IconButton(
                                onClick = { showAttachMenu = true },
                                modifier = Modifier.testTag("chat_attach_button")
                            ) {
                                Icon(Icons.Rounded.AttachFile, contentDescription = strings.attachFile)
                            }
                            DropdownMenu(
                                expanded = showAttachMenu,
                                onDismissRequest = { showAttachMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(strings.attachPhotoVideo) },
                                    leadingIcon = { Icon(Icons.Rounded.Image, contentDescription = null) },
                                    onClick = {
                                        showAttachMenu = false
                                        photoVideoPicker.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                        )
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(strings.attachFile) },
                                    leadingIcon = { Icon(Icons.Rounded.AttachFile, contentDescription = null) },
                                    onClick = {
                                        showAttachMenu = false
                                        documentPicker.launch(arrayOf("*/*"))
                                    }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = composerText,
                            onValueChange = {
                                composerText = it
                                onTypingChanged(it.isNotBlank())
                            },
                            placeholder = { Text(strings.messageInputHint) },
                            maxLines = 4,
                            shape = RoundedCornerShape(24.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surface,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                                unfocusedBorderColor = Color.Transparent,
                                focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("chat_message_input")
                        )

                        Spacer(Modifier.width(6.dp))

                        if (composerText.isNotBlank()) {
                            IconButton(
                                onClick = {
                                    val textToSend = composerText.trim()
                                    val editMsg = editingTarget
                                    if (editMsg != null) {
                                        onEditMessage(editMsg.messageId, textToSend)
                                        editingTarget = null
                                    } else {
                                        onSendText(textToSend, replyTarget)
                                        replyTarget = null
                                    }
                                    composerText = ""
                                    onTypingChanged(false)
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary)
                                    .testTag("chat_send_button")
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.Send,
                                    contentDescription = strings.send,
                                    tint = MaterialTheme.colorScheme.onPrimary
                                )
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    val granted = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.RECORD_AUDIO
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (granted) onStartVoiceRecord()
                                    else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer)
                                    .testTag("chat_voice_record_button")
                            ) {
                                Icon(
                                    Icons.Rounded.Mic,
                                    contentDescription = strings.voiceRecordingLabel,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Full-Screen Interactive Photo Viewer Modal
    viewingImageMessage?.let { imgMsg ->
        FullScreenImageViewerDialog(
            message = imgMsg,
            isArabic = isArabic,
            onDismiss = { viewingImageMessage = null },
            onSaveToGallery = onSaveImageToGallery
        )
    }

    // Disappearing Messages Timer Dialog
    if (showTimerDialog) {
        val options = listOf(0L, 30L, 300L, 3600L, 86400L)
        AlertDialog(
            onDismissRequest = { showTimerDialog = false },
            icon = { Icon(Icons.Rounded.Timer, contentDescription = null) },
            title = { Text(if (isArabic) "مؤقت الرسائل ذاتية الاختفاء" else "Disappearing Messages") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (isArabic) "تُحذف الرسائل والملفات تلقائياً من جهازك بعد انتهاء المدة المختارة."
                        else "Messages and media auto-delete from your local vault after the selected timer.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    options.forEach { sec ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    onSetDisappearingTimer(sec)
                                    showTimerDialog = false
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = disappearingSeconds == sec,
                                onClick = {
                                    onSetDisappearingTimer(sec)
                                    showTimerDialog = false
                                }
                            )
                            Text(
                                text = formatTimerLabel(sec, isArabic),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showTimerDialog = false }) { Text(strings.cancel) }
            }
        )
    }

    // E2EE Safety Fingerprint Dialog
    if (showFingerprintDialog && peer != null) {
        AlertDialog(
            onDismissRequest = { showFingerprintDialog = false },
            icon = { Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text(if (isArabic) "بصمة التشفير (ECDH P-256)" else "E2EE Safety Fingerprint") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (isArabic) "قارن هذه البصمة مع جهاز ${peer.displayName} للتأكد من عدم وجود أي وسيط:"
                        else "Compare this fingerprint with ${peer.displayName}'s device to verify end-to-end security:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = peer.fingerprint,
                            style = MaterialTheme.typography.titleSmall.copy(fontFamily = JetBrainsMonoFamily),
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showFingerprintDialog = false }) { Text(strings.cancel) }
            }
        )
    }

    // Long-press Message Actions Dialog (Reactions, Reply, Pin, Edit, Copy, Delete)
    selectedMessageForActions?.let { msg ->
        AlertDialog(
            onDismissRequest = { selectedMessageForActions = null },
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    ReactionOptions.forEach { emoji ->
                        Text(
                            text = emoji,
                            style = MaterialTheme.typography.headlineSmall,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable {
                                    onToggleReaction(msg.messageId, emoji)
                                    selectedMessageForActions = null
                                }
                                .padding(6.dp)
                        )
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ActionRowItem(Icons.AutoMirrored.Rounded.Reply, strings.reply) {
                        replyTarget = msg
                        editingTarget = null
                        selectedMessageForActions = null
                    }
                    ActionRowItem(
                        Icons.Rounded.PushPin,
                        if (pinnedMessageId == msg.messageId) {
                            if (isArabic) "إلغاء التثبيت" else "Unpin"
                        } else {
                            if (isArabic) "تثبيت الرسالة" else "Pin message"
                        }
                    ) {
                        onSetPinnedMessage(if (pinnedMessageId == msg.messageId) null else msg.messageId)
                        selectedMessageForActions = null
                    }
                    if (msg.isOutgoing && msg.type == "TEXT") {
                        ActionRowItem(Icons.Rounded.Edit, strings.edit) {
                            editingTarget = msg
                            replyTarget = null
                            composerText = msg.textContent
                            selectedMessageForActions = null
                        }
                    }
                    if (msg.textContent.isNotBlank()) {
                        ActionRowItem(Icons.Rounded.ContentCopy, strings.copy) {
                            copyToClipboard(context, "Message", msg.textContent)
                            onCopied()
                            selectedMessageForActions = null
                        }
                    }
                    ActionRowItem(
                        Icons.Rounded.Delete,
                        strings.delete,
                        tint = MaterialTheme.colorScheme.error
                    ) {
                        onDeleteMessage(msg.messageId)
                        selectedMessageForActions = null
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedMessageForActions = null }) {
                    Text(strings.cancel)
                }
            }
        )
    }
}

private fun formatTimerLabel(seconds: Long, isArabic: Boolean): String = when (seconds) {
    30L -> if (isArabic) "30 ثانية" else "30 seconds"
    300L -> if (isArabic) "5 دقائق" else "5 minutes"
    3600L -> if (isArabic) "ساعة واحدة" else "1 hour"
    86400L -> if (isArabic) "24 ساعة" else "24 hours"
    else -> if (isArabic) "متوقف" else "Off"
}

@Composable
private fun ActionRowItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint)
        Text(label, style = MaterialTheme.typography.titleSmall, color = tint)
    }
}
