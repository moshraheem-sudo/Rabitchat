package com.example

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.PeopleOutline
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.p2p.CallPhase
import com.example.p2p.PeerLinkState
import com.example.ui.components.HandshakePayloadDialog
import com.example.ui.i18n.ArabicStrings
import com.example.ui.i18n.EnglishStrings
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.screens.CallOverlayScreen
import com.example.ui.screens.ChatDetailScreen
import com.example.ui.screens.ChatsScreen
import com.example.ui.screens.ContactsScreen
import com.example.ui.screens.GroupsScreen
import com.example.ui.screens.IdentityOnboardingScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.QrScannerScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.StorageDashboardScreen
import com.example.ui.screens.SupabaseAuthScreen
import com.example.ui.theme.RabitTheme
import com.example.ui.viewmodel.RabitViewModel
import java.net.URLDecoder
import java.net.URLEncoder

private object Routes {
    const val CHATS = "chats"
    const val CONTACTS = "contacts"
    const val GROUPS = "groups"
    const val PROFILE = "profile"
    const val SETTINGS = "settings"
    const val STORAGE = "storage"
    const val QR_SCANNER = "qr_scanner"
    const val SUPABASE_AUTH = "supabase_auth"
    const val CHAT_DETAIL = "chat_detail/{conversationId}"

    fun chatDetail(conversationId: String): String {
        return "chat_detail/${URLEncoder.encode(conversationId, "UTF-8")}"
    }
}

private data class MainTab(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initialConvId = intent?.getStringExtra("open_conversation_id")

        setContent {
            val vm: RabitViewModel = viewModel()
            val settings by vm.settings.collectAsStateWithLifecycle()

            LaunchedEffect(settings.screenSecurityEnabled) {
                if (settings.screenSecurityEnabled) {
                    window.setFlags(
                        WindowManager.LayoutParams.FLAG_SECURE,
                        WindowManager.LayoutParams.FLAG_SECURE
                    )
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            val strings = if (settings.language == "en") EnglishStrings else ArabicStrings
            val layoutDir = if (settings.language == "en") LayoutDirection.Ltr else LayoutDirection.Rtl

            CompositionLocalProvider(
                LocalAppStrings provides strings,
                LocalLayoutDirection provides layoutDir
            ) {
                RabitTheme(themeMode = settings.themeMode) {
                    RabitAppRoot(
                        viewModel = vm,
                        initialConversationId = initialConvId
                    )
                }
            }
        }
    }
}

@Composable
private fun RabitAppRoot(
    viewModel: RabitViewModel,
    initialConversationId: String?
) {
    val strings = LocalAppStrings.current
    val identity by viewModel.identity.collectAsStateWithLifecycle()
    val identityLoaded by viewModel.identityLoaded.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val handshakeState by viewModel.handshakeDialog.collectAsStateWithLifecycle()
    val callState by viewModel.activeCallState.collectAsStateWithLifecycle()
    val localVideo by viewModel.localVideoTrack.collectAsStateWithLifecycle()
    val remoteVideo by viewModel.remoteVideoTrack.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var showOnboardingCloudAuth by remember { mutableStateOf(false) }

    LaunchedEffect(snackbarMessage) {
        if (!snackbarMessage.isNullOrBlank()) {
            snackbarHostState.showSnackbar(snackbarMessage!!)
            viewModel.clearSnackbar()
        }
    }

    if (!identityLoaded) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    if (identity == null) {
        if (showOnboardingCloudAuth) {
            val authState by viewModel.supabaseAuthState.collectAsStateWithLifecycle()
            val authBusy by viewModel.supabaseAuthBusy.collectAsStateWithLifecycle()
            val authError by viewModel.supabaseAuthError.collectAsStateWithLifecycle()
            val connStatus by viewModel.supabaseConnectionStatus.collectAsStateWithLifecycle()
            BackHandler { showOnboardingCloudAuth = false }
            SupabaseAuthScreen(
                authState = authState,
                isBusy = authBusy,
                authError = authError,
                connectionStatus = connStatus,
                currentLanguage = settings.language,
                showBackButton = true,
                onToggleLanguage = { viewModel.setLanguage(it) },
                onClearError = viewModel::clearAuthError,
                onTestConnection = viewModel::checkSupabaseConnection,
                onSignIn = { email, pass ->
                    viewModel.supabaseSignIn(email, pass) { showOnboardingCloudAuth = false }
                },
                onSignUp = { email, pass, name, bio, uname ->
                    viewModel.supabaseSignUp(email, pass, name, bio, uname) {
                        showOnboardingCloudAuth = false
                    }
                },
                onResetPassword = { email ->
                    viewModel.supabaseSendPasswordReset(email, strings.cloudResetSentToast)
                },
                onContinueLocal = { showOnboardingCloudAuth = false },
                onBack = { showOnboardingCloudAuth = false }
            )
        } else {
            IdentityOnboardingScreen(
                currentLanguage = settings.language,
                onToggleLanguage = { viewModel.setLanguage(it) },
                onCreateIdentity = { name, bio -> viewModel.createIdentity(name, bio) },
                onOpenCloudAuth = { showOnboardingCloudAuth = true }
            )
        }
        return
    }

    val navController = rememberNavController()
    val navBackStack by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStack?.destination?.route

    LaunchedEffect(initialConversationId) {
        if (!initialConversationId.isNullOrBlank()) {
            navController.navigate(Routes.chatDetail(initialConversationId))
        }
    }

    val tabs = listOf(
        MainTab(Routes.CHATS, strings.tabChats, Icons.Rounded.ChatBubble, Icons.Outlined.ChatBubbleOutline, "nav_chats"),
        MainTab(Routes.CONTACTS, strings.tabContacts, Icons.Rounded.People, Icons.Outlined.PeopleOutline, "nav_contacts"),
        MainTab(Routes.GROUPS, strings.tabGroups, Icons.Rounded.Groups, Icons.Outlined.Groups, "nav_groups"),
        MainTab(Routes.PROFILE, strings.tabProfile, Icons.Rounded.Person, Icons.Outlined.PersonOutline, "nav_profile"),
        MainTab(Routes.SETTINGS, strings.tabSettings, Icons.Rounded.Settings, Icons.Outlined.Settings, "nav_settings")
    )
    val showMainNav = tabs.any { it.route == currentRoute }

    fun navigateToTab(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 600.dp

            Scaffold(
                snackbarHost = { SnackbarHost(snackbarHostState) },
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    if (showMainNav && !useRail) {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            tabs.forEach { tab ->
                                val selected = currentRoute == tab.route
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateToTab(tab.route) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = tab.label
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = tab.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    },
                                    modifier = Modifier.testTag(tab.testTag)
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (showMainNav && useRail) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            tabs.forEach { tab ->
                                val selected = currentRoute == tab.route
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { navigateToTab(tab.route) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = tab.label
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = tab.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    },
                                    modifier = Modifier.testTag(tab.testTag)
                                )
                            }
                        }
                    }

                    NavHost(
                        navController = navController,
                        startDestination = Routes.CHATS,
                        modifier = Modifier.weight(1f)
                    ) {
                        composable(Routes.CHATS) {
                            val conversations by viewModel.conversations.collectAsStateWithLifecycle()
                            val peerLinkStates by viewModel.peerLinkStates.collectAsStateWithLifecycle()
                            val typingPeers by viewModel.typingPeers.collectAsStateWithLifecycle()
                            val lanActive by viewModel.lanDiscoveryActive.collectAsStateWithLifecycle()
                            val signalingStatus by viewModel.signalingStatus.collectAsStateWithLifecycle()
                            val supabaseAuthState by viewModel.supabaseAuthState.collectAsStateWithLifecycle()
                            val supabaseRealtimeStatus by viewModel.supabaseRealtimeStatus.collectAsStateWithLifecycle()
                            val supabaseSyncStatus by viewModel.supabaseSyncStatus.collectAsStateWithLifecycle()
                            val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
                            val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()

                            ChatsScreen(
                                conversations = conversations,
                                peerLinkStates = peerLinkStates,
                                typingPeers = typingPeers,
                                lanActive = lanActive,
                                signalingStatus = signalingStatus,
                                supabaseAuthState = supabaseAuthState,
                                supabaseRealtimeStatus = supabaseRealtimeStatus,
                                supabaseSyncStatus = supabaseSyncStatus,
                                searchQuery = searchQuery,
                                searchResults = searchResults,
                                onSearchQueryChange = viewModel::setSearchQuery,
                                onSyncNow = viewModel::syncNow,
                                onOpenConversation = { id -> navController.navigate(Routes.chatDetail(id)) },
                                onOpenQrScanner = { navController.navigate(Routes.QR_SCANNER) },
                                onGoToContacts = { navigateToTab(Routes.CONTACTS) },
                                onGoToGroups = { navigateToTab(Routes.GROUPS) },
                                onTogglePin = viewModel::togglePinConversation,
                                onDeleteConversation = viewModel::deleteConversation
                            )
                        }

                        composable(Routes.CONTACTS) {
                            val peers by viewModel.peers.collectAsStateWithLifecycle()
                            val peerLinkStates by viewModel.peerLinkStates.collectAsStateWithLifecycle()
                            val lanMap by viewModel.discoveredLanPeers.collectAsStateWithLifecycle()
                            val supabaseAuthState by viewModel.supabaseAuthState.collectAsStateWithLifecycle()
                            val remoteResults by viewModel.remoteSearchResults.collectAsStateWithLifecycle()
                            val isSearchingRemote by viewModel.isSearchingRemote.collectAsStateWithLifecycle()
                            val onlineSupabaseUsers by viewModel.onlineSupabaseUsers.collectAsStateWithLifecycle()

                            ContactsScreen(
                                peers = peers,
                                peerLinkStates = peerLinkStates,
                                lanPeers = lanMap.values.toList(),
                                supabaseAuthState = supabaseAuthState,
                                remoteSearchResults = remoteResults,
                                isSearchingRemote = isSearchingRemote,
                                onlineSupabaseUsers = onlineSupabaseUsers,
                                onSearchRemoteUsers = viewModel::searchRemoteUsers,
                                onAddRemoteProfile = { profile ->
                                    viewModel.addRemoteContact(profile) { convId ->
                                        viewModel.clearRemoteSearch()
                                        navController.navigate(Routes.chatDetail(convId))
                                    }
                                },
                                onOpenSupabaseAuth = { navController.navigate(Routes.SUPABASE_AUTH) },
                                onProcessLink = { link ->
                                    viewModel.processLink(link) { peerId ->
                                        navController.navigate(Routes.chatDetail(peerId))
                                    }
                                },
                                onOpenQrScanner = { navController.navigate(Routes.QR_SCANNER) },
                                onGenerateServerlessOffer = viewModel::generateServerlessOffer,
                                onConnectLanPeer = { lanPeer ->
                                    viewModel.connectLanPeer(lanPeer) { peerId ->
                                        navController.navigate(Routes.chatDetail(peerId))
                                    }
                                },
                                onOpenChat = { peerId -> navController.navigate(Routes.chatDetail(peerId)) },
                                onToggleVerifyPeer = viewModel::togglePeerVerified
                            )
                        }

                        composable(Routes.GROUPS) {
                            val groups by viewModel.groups.collectAsStateWithLifecycle()
                            val peers by viewModel.peers.collectAsStateWithLifecycle()

                            GroupsScreen(
                                groups = groups,
                                peers = peers,
                                onOpenGroup = { id -> navController.navigate(Routes.chatDetail(id)) },
                                onCreateGroup = { title, memberIds ->
                                    viewModel.createGroup(title, memberIds) { groupId ->
                                        navController.navigate(Routes.chatDetail(groupId))
                                    }
                                }
                            )
                        }

                        composable(Routes.PROFILE) {
                            val myId = identity ?: return@composable
                            val inviteLink by viewModel.myInviteLink.collectAsStateWithLifecycle()
                            val supabaseAuthState by viewModel.supabaseAuthState.collectAsStateWithLifecycle()
                            val supabaseSyncStatus by viewModel.supabaseSyncStatus.collectAsStateWithLifecycle()

                            ProfileScreen(
                                identity = myId,
                                inviteLink = inviteLink,
                                isKeystoreActive = viewModel.isHardwareKeystoreAvailable,
                                isSqlCipherActive = viewModel.isSqlCipherActive,
                                supabaseAuthState = supabaseAuthState,
                                supabaseSyncStatus = supabaseSyncStatus,
                                onUpdateProfile = { name, bio, username ->
                                    viewModel.updateProfile(name, bio, strings.savedToast, username)
                                },
                                onOpenSupabaseAuth = { navController.navigate(Routes.SUPABASE_AUTH) },
                                onSyncNow = viewModel::syncNow,
                                onSignOutSupabase = viewModel::supabaseSignOut,
                                onUploadAvatar = { uri -> viewModel.uploadAvatar(uri, strings.savedToast) },
                                onCopied = { viewModel.postNotice(strings.copiedToast) }
                            )
                        }

                        composable(Routes.SETTINGS) {
                            val signalingStatus by viewModel.signalingStatus.collectAsStateWithLifecycle()
                            val supabaseAuthState by viewModel.supabaseAuthState.collectAsStateWithLifecycle()
                            val supabaseRealtimeStatus by viewModel.supabaseRealtimeStatus.collectAsStateWithLifecycle()
                            val supabaseSyncStatus by viewModel.supabaseSyncStatus.collectAsStateWithLifecycle()
                            val supabaseConnStatus by viewModel.supabaseConnectionStatus.collectAsStateWithLifecycle()
                            val callLogs by viewModel.callLogs.collectAsStateWithLifecycle()

                            SettingsScreen(
                                settings = settings,
                                signalingStatus = signalingStatus,
                                supabaseAuthState = supabaseAuthState,
                                supabaseRealtimeStatus = supabaseRealtimeStatus,
                                supabaseSyncStatus = supabaseSyncStatus,
                                supabaseConnectionStatus = supabaseConnStatus,
                                callLogs = callLogs,
                                onOpenSupabaseAuth = { navController.navigate(Routes.SUPABASE_AUTH) },
                                onSyncNow = viewModel::syncNow,
                                onCheckSupabaseConnection = viewModel::checkSupabaseConnection,
                                onSignOutSupabase = viewModel::supabaseSignOut,
                                onLanguageChange = viewModel::setLanguage,
                                onThemeChange = viewModel::setThemeMode,
                                onReadReceiptsChange = viewModel::setReadReceipts,
                                onTypingIndicatorsChange = viewModel::setTypingIndicators,
                                onZeroContentNotifChange = viewModel::setZeroContentNotifications,
                                onScreenSecurityChange = viewModel::setScreenSecurity,
                                onLanDiscoveryChange = viewModel::setLanDiscovery,
                                onInternetRelayChange = viewModel::setInternetRelay,
                                onSaveNetworkConfig = { s1, s2, tu, tusr, tp, sig ->
                                    viewModel.saveNetworkConfig(s1, s2, tu, tusr, tp, sig, strings.savedToast)
                                },
                                onOpenStorageDashboard = { navController.navigate(Routes.STORAGE) },
                                onExportBackup = viewModel::exportBackup,
                                onImportBackup = viewModel::importBackup,
                                onCopied = { viewModel.postNotice(strings.copiedToast) }
                            )
                        }

                        composable(Routes.SUPABASE_AUTH) {
                            val authState by viewModel.supabaseAuthState.collectAsStateWithLifecycle()
                            val authBusy by viewModel.supabaseAuthBusy.collectAsStateWithLifecycle()
                            val authError by viewModel.supabaseAuthError.collectAsStateWithLifecycle()
                            val connStatus by viewModel.supabaseConnectionStatus.collectAsStateWithLifecycle()
                            val myId = identity

                            SupabaseAuthScreen(
                                authState = authState,
                                isBusy = authBusy,
                                authError = authError,
                                connectionStatus = connStatus,
                                currentLanguage = settings.language,
                                initialDisplayName = myId?.displayName.orEmpty(),
                                initialBio = myId?.bio.orEmpty(),
                                showBackButton = true,
                                onToggleLanguage = viewModel::setLanguage,
                                onClearError = viewModel::clearAuthError,
                                onTestConnection = viewModel::checkSupabaseConnection,
                                onSignIn = { email, pass ->
                                    viewModel.supabaseSignIn(email, pass) { navController.popBackStack() }
                                },
                                onSignUp = { email, pass, name, bio, uname ->
                                    viewModel.supabaseSignUp(email, pass, name, bio, uname) {
                                        navController.popBackStack()
                                    }
                                },
                                onResetPassword = { email ->
                                    viewModel.supabaseSendPasswordReset(email, strings.cloudResetSentToast)
                                },
                                onContinueLocal = { navController.popBackStack() },
                                onBack = { navController.popBackStack() }
                            )
                        }

                        composable(Routes.STORAGE) {
                            val breakdown by viewModel.storageBreakdown.collectAsStateWithLifecycle()
                            val msgCount by viewModel.totalMessageCount.collectAsStateWithLifecycle()

                            StorageDashboardScreen(
                                breakdown = breakdown,
                                totalMessages = msgCount,
                                isSqlCipherActive = viewModel.isSqlCipherActive,
                                onRefresh = viewModel::refreshStorageStats,
                                onClearCategory = viewModel::clearStorageCategory,
                                onBack = { navController.popBackStack() }
                            )
                        }

                        composable(Routes.QR_SCANNER) {
                            QrScannerScreen(
                                onQrScanned = { scannedText ->
                                    navController.popBackStack()
                                    viewModel.processLink(scannedText) { peerId ->
                                        navController.navigate(Routes.chatDetail(peerId))
                                    }
                                },
                                onBack = { navController.popBackStack() }
                            )
                        }

                        composable(
                            route = Routes.CHAT_DETAIL,
                            arguments = listOf(navArgument("conversationId") { type = NavType.StringType })
                        ) { entry ->
                            val rawId = entry.arguments?.getString("conversationId") ?: return@composable
                            val convId = URLDecoder.decode(rawId, "UTF-8")

                            val conversation by remember(convId) { viewModel.observeConversation(convId) }
                                .collectAsStateWithLifecycle(initialValue = null)
                            val messages by remember(convId) { viewModel.observeMessages(convId) }
                                .collectAsStateWithLifecycle(initialValue = emptyList())
                            val members by remember(convId) { viewModel.observeGroupMembers(convId) }
                                .collectAsStateWithLifecycle(initialValue = emptyList())
                            val peers by viewModel.peers.collectAsStateWithLifecycle()
                            val peer = peers.firstOrNull { it.peerId == conversation?.peerId }
                            val linkStates by viewModel.peerLinkStates.collectAsStateWithLifecycle()
                            val linkState = conversation?.peerId?.let { linkStates[it] } ?: PeerLinkState.OFFLINE
                            val typingMap by viewModel.typingPeers.collectAsStateWithLifecycle()
                            val playbackState by viewModel.voicePlaybackState.collectAsStateWithLifecycle()
                            val progressMap by viewModel.fileTransferProgress.collectAsStateWithLifecycle()
                            val isRecording by viewModel.isRecordingVoice.collectAsStateWithLifecycle()
                            val recSec by viewModel.recordingDurationSec.collectAsStateWithLifecycle()
                            val recAmp by viewModel.recordingAmplitude.collectAsStateWithLifecycle()
                            val timersMap by viewModel.disappearingTimers.collectAsStateWithLifecycle()
                            val pinsMap by viewModel.pinnedMessages.collectAsStateWithLifecycle()
                            val isArabic = settings.language == "ar"

                            ChatDetailScreen(
                                conversation = conversation,
                                peer = peer,
                                groupMembers = members,
                                messages = messages,
                                linkState = linkState,
                                isPeerTyping = typingMap[convId] == true,
                                themeMode = settings.themeMode,
                                isArabic = isArabic,
                                disappearingSeconds = timersMap[convId] ?: 0L,
                                pinnedMessageId = pinsMap[convId],
                                playbackState = playbackState,
                                transferProgressMap = progressMap,
                                isRecordingVoice = isRecording,
                                recordingDurationSec = recSec,
                                recordingAmplitude = recAmp,
                                onBack = { navController.popBackStack() },
                                onActiveChanged = { active ->
                                    viewModel.setActiveConversation(if (active) convId else null)
                                },
                                onSendText = { text, reply -> viewModel.sendText(convId, text, reply) },
                                onAttachMedia = { uri, hint, reply ->
                                    viewModel.sendMediaFromUri(convId, uri, hint, reply)
                                },
                                onStartVoiceRecord = viewModel::startVoiceRecording,
                                onStopSendVoiceRecord = { reply -> viewModel.stopAndSendVoiceRecording(convId, reply) },
                                onCancelVoiceRecord = viewModel::cancelVoiceRecording,
                                onToggleVoicePlay = viewModel::toggleVoicePlayback,
                                onEditMessage = viewModel::editMessage,
                                onDeleteMessage = viewModel::deleteMessage,
                                onToggleReaction = viewModel::toggleReaction,
                                onTypingChanged = { typing -> viewModel.sendTyping(convId, typing) },
                                onStartCall = viewModel::startCall,
                                onReconnectOrHandshake = viewModel::reconnectPeer,
                                onSetDisappearingTimer = { sec ->
                                    val msg = if (isArabic) {
                                        if (sec > 0L) "تم تفعيل الاختفاء التلقائي للرسائل" else "تم إيقاف مؤقت الاختفاء"
                                    } else {
                                        if (sec > 0L) "Disappearing timer enabled" else "Disappearing timer turned off"
                                    }
                                    viewModel.setDisappearingTimer(convId, sec, msg)
                                },
                                onSetPinnedMessage = { msgId -> viewModel.setPinnedMessage(convId, msgId) },
                                onSaveImageToGallery = { path, name ->
                                    viewModel.saveImageToGallery(
                                        localPath = path,
                                        displayName = name,
                                        successMsg = if (isArabic) "تم حفظ الصورة في المعرض" else "Saved to gallery",
                                        errorMsg = if (isArabic) "تعذر حفظ الصورة" else "Failed to save image"
                                    )
                                },
                                onCopied = { viewModel.postNotice(strings.copiedToast) }
                            )
                        }
                    }
                }
            }
        }

        // Serverless WebRTC Handshake QR/Code Modal
        handshakeState?.let { state ->
            HandshakePayloadDialog(
                state = state,
                onDismiss = viewModel::dismissHandshakeDialog,
                onCopied = { viewModel.postNotice(strings.copiedToast) }
            )
        }

        // Full-Screen Direct Encrypted P2P Voice / Video Call Overlay
        if (callState.phase != CallPhase.IDLE) {
            CallOverlayScreen(
                callState = callState,
                localVideoTrack = localVideo,
                remoteVideoTrack = remoteVideo,
                eglContext = viewModel.getEglBaseContext(),
                onAccept = viewModel::acceptCall,
                onEnd = viewModel::endCall,
                onToggleMute = viewModel::toggleMute,
                onToggleSpeaker = viewModel::toggleSpeaker,
                onToggleVideo = viewModel::toggleLocalVideo,
                onSwitchCamera = viewModel::switchCamera
            )
        }
    }
}
