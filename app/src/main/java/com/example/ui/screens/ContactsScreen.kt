package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import com.example.data.local.PeerContactEntity
import com.example.data.remote.ProfileDto
import com.example.data.remote.SupabaseAuthState
import com.example.p2p.DiscoveredLanPeer
import com.example.p2p.PeerLinkState
import com.example.ui.components.PeerAvatar
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.StatusLan
import com.example.ui.theme.StatusOnline

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsScreen(
    peers: List<PeerContactEntity>,
    peerLinkStates: Map<String, PeerLinkState>,
    lanPeers: List<DiscoveredLanPeer>,
    supabaseAuthState: SupabaseAuthState = SupabaseAuthState.NotConfigured,
    remoteSearchResults: List<ProfileDto> = emptyList(),
    isSearchingRemote: Boolean = false,
    onlineSupabaseUsers: Set<String> = emptySet(),
    onSearchRemoteUsers: (String) -> Unit = {},
    onAddRemoteProfile: (ProfileDto) -> Unit = {},
    onOpenSupabaseAuth: () -> Unit = {},
    onProcessLink: (String) -> Unit,
    onOpenQrScanner: () -> Unit,
    onGenerateServerlessOffer: (String) -> Unit,
    onConnectLanPeer: (DiscoveredLanPeer) -> Unit,
    onOpenChat: (String) -> Unit,
    onToggleVerifyPeer: (String) -> Unit
) {
    val strings = LocalAppStrings.current
    var linkInput by rememberSaveable { mutableStateOf("") }
    var remoteQuery by rememberSaveable { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = strings.contactsTitle,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                },
                actions = {
                    IconButton(
                        onClick = onOpenQrScanner,
                        modifier = Modifier.testTag("contacts_scan_qr_button")
                    ) {
                        Icon(Icons.Rounded.QrCodeScanner, contentDescription = strings.scanQrAction)
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 0. Search Users on Central Supabase Server
            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.Search, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text(strings.cloudSearchTitle, style = MaterialTheme.typography.titleMedium)
                        }

                        if (supabaseAuthState is SupabaseAuthState.SignedIn) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = remoteQuery,
                                    onValueChange = { remoteQuery = it },
                                    placeholder = {
                                        Text(strings.cloudSearchPlaceholder, style = MaterialTheme.typography.bodySmall)
                                    },
                                    singleLine = true,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("contacts_remote_search_input")
                                )
                                Button(
                                    onClick = { onSearchRemoteUsers(remoteQuery) },
                                    enabled = remoteQuery.trim().length >= 2 && !isSearchingRemote,
                                    modifier = Modifier.testTag("contacts_remote_search_button")
                                ) {
                                    if (isSearchingRemote) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onPrimary
                                        )
                                    } else {
                                        Text(strings.cloudSearchButton)
                                    }
                                }
                            }

                            if (remoteSearchResults.isNotEmpty()) {
                                remoteSearchResults.forEach { profile ->
                                    val isOnline = profile.isOnline || onlineSupabaseUsers.contains(profile.id)
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            PeerAvatar(
                                                name = profile.displayName,
                                                seed = profile.peerId,
                                                size = 42.dp,
                                                linkState = if (isOnline) PeerLinkState.ONLINE_P2P else PeerLinkState.OFFLINE
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = profile.displayName,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                val handle = profile.username?.let { "@$it • " }.orEmpty()
                                                Text(
                                                    text = "$handle${profile.peerId}",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            FilledTonalButton(
                                                onClick = { onAddRemoteProfile(profile) },
                                                modifier = Modifier.testTag("add_remote_${profile.id}")
                                            ) {
                                                Icon(Icons.Rounded.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text(strings.cloudAddAndChat, maxLines = 1)
                                            }
                                        }
                                    }
                                }
                            } else if (remoteQuery.trim().length >= 2 && !isSearchingRemote) {
                                Text(
                                    text = strings.cloudNoResults,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            FilledTonalButton(
                                onClick = onOpenSupabaseAuth,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("contacts_open_supabase_auth")
                            ) {
                                Text(strings.cloudOpenAuthAction)
                            }
                        }
                    }
                }
            }

            // 1. Add Peer / Paste Invite / Serverless Offer-Answer Card
            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.Link, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text(strings.addContactTitle, style = MaterialTheme.typography.titleMedium)
                        }

                        OutlinedTextField(
                            value = linkInput,
                            onValueChange = { linkInput = it },
                            placeholder = {
                                Text(strings.pasteInviteHint, style = MaterialTheme.typography.bodySmall)
                            },
                            maxLines = 3,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("contacts_link_input")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    if (linkInput.isNotBlank()) {
                                        onProcessLink(linkInput.trim())
                                        linkInput = ""
                                    }
                                },
                                enabled = linkInput.isNotBlank(),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("contacts_process_link_button")
                            ) {
                                Text(strings.processLinkButton)
                            }
                            FilledTonalButton(
                                onClick = onOpenQrScanner,
                                modifier = Modifier.testTag("contacts_card_scan_button")
                            ) {
                                Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(strings.scanQrAction)
                            }
                        }
                    }
                }
            }

            // 2. Serverless WebRTC Direct Handshake Card
            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.SwapHoriz, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text(strings.directHandshakeTitle, style = MaterialTheme.typography.titleSmall)
                        }
                        Text(
                            text = strings.directHandshakeSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FilledTonalButton(
                            onClick = { onGenerateServerlessOffer("DIRECT_SESSION") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("generate_serverless_offer_button")
                        ) {
                            Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(strings.generateOfferButton)
                        }
                    }
                }
            }

            // 3. Nearby LAN Peers (mDNS Zero-Internet Discovery)
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 4.dp)
                ) {
                    Icon(Icons.Rounded.WifiFind, contentDescription = null, tint = StatusLan, modifier = Modifier.size(20.dp))
                    Text(
                        text = strings.nearbyLanTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            if (lanPeers.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        Text(
                            text = strings.noLanPeersHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp)
                        )
                    }
                }
            } else {
                items(lanPeers, key = { "lan_${it.peerId}" }) { lanPeer ->
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PeerAvatar(
                                name = lanPeer.displayName,
                                seed = lanPeer.peerId,
                                size = 44.dp,
                                linkState = PeerLinkState.ONLINE_LAN
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(lanPeer.displayName, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "${lanPeer.host}:${lanPeer.port}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Button(
                                onClick = { onConnectLanPeer(lanPeer) },
                                modifier = Modifier.testTag("connect_lan_${lanPeer.peerId}")
                            ) {
                                Text(strings.connectDirect)
                            }
                        }
                    }
                }
            }

            // 4. Saved Contacts & Peers
            if (peers.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(strings.noContactsTitle, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = strings.noContactsSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(peers, key = { it.peerId }) { peer ->
                    val p2pState = peerLinkStates[peer.peerId] ?: PeerLinkState.OFFLINE
                    val linkState = when {
                        p2pState != PeerLinkState.OFFLINE -> p2pState
                        peer.isOnline || (peer.supabaseUserId != null && onlineSupabaseUsers.contains(peer.supabaseUserId)) ->
                            PeerLinkState.ONLINE_P2P
                        else -> PeerLinkState.OFFLINE
                    }
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                PeerAvatar(
                                    name = peer.displayName,
                                    seed = peer.peerId,
                                    size = 48.dp,
                                    linkState = linkState
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = peer.displayName,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (peer.verified) {
                                            Icon(
                                                Icons.Rounded.VerifiedUser,
                                                contentDescription = strings.verifiedPeer,
                                                tint = StatusOnline,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = peer.peerId,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = { onOpenChat(peer.peerId) },
                                    modifier = Modifier.testTag("contact_chat_${peer.peerId}")
                                ) {
                                    Icon(
                                        Icons.Rounded.ChatBubbleOutline,
                                        contentDescription = strings.tabChats,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }

                            Text(
                                text = peer.fingerprint,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { onToggleVerifyPeer(peer.peerId) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (peer.verified) strings.verifiedPeer else strings.verifyFingerprint,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                FilledTonalButton(
                                    onClick = { onGenerateServerlessOffer(peer.peerId) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        strings.directHandshakeShort,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(72.dp)) }
        }
    }
}
