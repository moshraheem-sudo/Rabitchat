package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.p2p.ActiveCallState
import com.example.p2p.CallPhase
import com.example.ui.components.PeerAvatar
import com.example.ui.components.formatDurationClock
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.StatusOnline
import kotlinx.coroutines.delay
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

@Composable
fun CallOverlayScreen(
    callState: ActiveCallState,
    localVideoTrack: VideoTrack?,
    remoteVideoTrack: VideoTrack?,
    eglContext: EglBase.Context?,
    onAccept: () -> Unit,
    onEnd: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onToggleVideo: () -> Unit,
    onSwitchCamera: () -> Unit
) {
    val strings = LocalAppStrings.current
    val context = LocalContext.current
    var elapsedMs by remember(callState.phase, callState.startedAt) { mutableLongStateOf(0L) }

    // Ensure Callee ALWAYS grants mic (and camera for video calls) BEFORE accepting & attaching WebRTC tracks
    val acceptPermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        // Proceed with accept even if camera was declined (audio fallback)
        onAccept()
    }

    fun requestPermissionsAndAccept() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (callState.isVideo && ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (needed.isEmpty()) {
            onAccept()
        } else {
            acceptPermissionsLauncher.launch(needed.toTypedArray())
        }
    }

    LaunchedEffect(callState.phase, callState.startedAt) {
        if (callState.phase == CallPhase.CONNECTED) {
            while (true) {
                elapsedMs = (System.currentTimeMillis() - callState.startedAt).coerceAtLeast(0L)
                delay(1000L)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF07131A), Color(0xFF0C2A32), Color(0xFF061016))
                )
            )
    ) {
        // Remote full-screen WebRTC Video Renderer
        if (callState.isVideo && remoteVideoTrack != null && eglContext != null) {
            WebRtcVideoSurface(
                track = remoteVideoTrack,
                eglContext = eglContext,
                mirror = false,
                isOverlay = false,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Top E2EE Badge & Call Header (placed cleanly above PIP area)
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 18.dp, start = 24.dp, end = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(50),
                color = Color(0x88000000)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = Color(0xFF4AD9CE),
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = strings.callEncryptedBadge,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                }
            }

            if (!callState.isVideo || remoteVideoTrack == null) {
                Spacer(Modifier.height(48.dp))
                PeerAvatar(
                    name = callState.peerName,
                    seed = callState.peerId ?: "call",
                    size = 92.dp
                )
            }

            Text(
                text = callState.peerName,
                style = MaterialTheme.typography.headlineSmall.copy(
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            )

            val statusLabel = when (callState.phase) {
                CallPhase.OUTGOING -> strings.callOutgoing
                CallPhase.INCOMING -> strings.callIncoming
                CallPhase.CONNECTED -> "${strings.callConnected} • ${formatDurationClock(elapsedMs)}"
                CallPhase.IDLE -> ""
            }
            Text(
                text = statusLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFBEE7E4)
            )
        }

        // Local Picture-in-Picture Video Renderer (positioned safely below top badge with zOrderMediaOverlay)
        if (callState.isVideo && callState.isVideoEnabled && localVideoTrack != null && eglContext != null) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                shadowElevation = 10.dp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 68.dp, end = 16.dp)
                    .width(108.dp)
                    .height(152.dp)
            ) {
                WebRtcVideoSurface(
                    track = localVideoTrack,
                    eglContext = eglContext,
                    mirror = true,
                    isOverlay = true,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Bottom Controls Bar
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 32.dp, start = 20.dp, end = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            if (callState.phase == CallPhase.INCOMING) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    CallCircleControl(
                        icon = Icons.Rounded.CallEnd,
                        label = strings.callEnd,
                        bgColor = Color(0xFFDC2626),
                        tag = "call_decline_button",
                        onClick = onEnd
                    )
                    CallCircleControl(
                        icon = Icons.Rounded.Call,
                        label = strings.callAccept,
                        bgColor = StatusOnline,
                        tag = "call_accept_button",
                        onClick = { requestPermissionsAndAccept() }
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    CallCircleControl(
                        icon = if (callState.isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                        label = strings.callMute,
                        bgColor = if (callState.isMuted) Color.White else Color(0x44FFFFFF),
                        iconTint = if (callState.isMuted) Color.Black else Color.White,
                        tag = "call_mute_button",
                        onClick = onToggleMute
                    )
                    CallCircleControl(
                        icon = Icons.Rounded.VolumeUp,
                        label = strings.callSpeaker,
                        bgColor = if (callState.isSpeakerOn) Color.White else Color(0x44FFFFFF),
                        iconTint = if (callState.isSpeakerOn) Color.Black else Color.White,
                        tag = "call_speaker_button",
                        onClick = onToggleSpeaker
                    )
                    if (callState.isVideo) {
                        CallCircleControl(
                            icon = if (callState.isVideoEnabled) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff,
                            label = strings.callCamera,
                            bgColor = if (!callState.isVideoEnabled) Color.White else Color(0x44FFFFFF),
                            iconTint = if (!callState.isVideoEnabled) Color.Black else Color.White,
                            tag = "call_video_toggle_button",
                            onClick = onToggleVideo
                        )
                        CallCircleControl(
                            icon = Icons.Rounded.Cameraswitch,
                            label = strings.callFlip,
                            bgColor = Color(0x44FFFFFF),
                            tag = "call_flip_button",
                            onClick = onSwitchCamera
                        )
                    }
                }
                CallCircleControl(
                    icon = Icons.Rounded.CallEnd,
                    label = strings.callEnd,
                    bgColor = Color(0xFFDC2626),
                    tag = "call_end_button",
                    onClick = onEnd
                )
            }
        }
    }
}

@Composable
private fun CallCircleControl(
    icon: ImageVector,
    label: String,
    bgColor: Color,
    iconTint: Color = Color.White,
    tag: String,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .size(58.dp)
                .clip(CircleShape)
                .background(bgColor)
                .testTag(tag)
        ) {
            Icon(icon, contentDescription = label, tint = iconTint, modifier = Modifier.size(26.dp))
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = Color.White)
    }
}

@Composable
private fun WebRtcVideoSurface(
    track: VideoTrack,
    eglContext: EglBase.Context,
    mirror: Boolean,
    isOverlay: Boolean,
    modifier: Modifier = Modifier
) {
    var rendererRef by remember(track, eglContext) { mutableStateOf<SurfaceViewRenderer?>(null) }

    DisposableEffect(track, eglContext) {
        onDispose {
            rendererRef?.let { r ->
                runCatching { track.removeSink(r) }
                runCatching { r.release() }
            }
            rendererRef = null
        }
    }

    AndroidView(
        factory = { ctx ->
            SurfaceViewRenderer(ctx).apply {
                init(eglContext, null)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                setMirror(mirror)
                setEnableHardwareScaler(true)
                if (isOverlay) {
                    setZOrderMediaOverlay(true)
                }
                track.addSink(this)
                rendererRef = this
            }
        },
        update = { view ->
            view.setMirror(mirror)
        },
        modifier = modifier
    )
}
