package com.example.p2p

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

data class DiscoveredLanPeer(
    val peerId: String,
    val displayName: String,
    val publicKeyBase64: String,
    val host: String,
    val port: Int,
    val discoveredAt: Long = System.currentTimeMillis()
)

/**
 * Zero-server Local Network (Wi-Fi / LAN) peer discovery using Android NsdManager (mDNS)
 * and a direct local TCP signaling exchange socket so nearby peers connect P2P automatically
 * with zero internet or cloud servers required.
 */
class LanDiscoveryManager(private val context: Context) {

    companion object {
        private const val SERVICE_TYPE = "_rabitp2p._tcp."
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nsdManager: NsdManager? = runCatching {
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    }.getOrNull()

    private var multicastLock: WifiManager.MulticastLock? = null
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    private var localPeerId: String = ""
    private var localDisplayName: String = ""
    private var localPublicKey: String = ""
    private var onOfferReceived: (suspend (DirectHandshakePayload) -> DirectHandshakePayload?)? = null

    private val _lanActive = MutableStateFlow(false)
    val lanActive: StateFlow<Boolean> = _lanActive.asStateFlow()

    private val _discoveredPeers = MutableStateFlow<Map<String, DiscoveredLanPeer>>(emptyMap())
    val discoveredPeers: StateFlow<Map<String, DiscoveredLanPeer>> = _discoveredPeers.asStateFlow()

    fun start(
        peerId: String,
        displayName: String,
        publicKeyBase64: String,
        onIncomingLanOffer: suspend (DirectHandshakePayload) -> DirectHandshakePayload?
    ) {
        stop()
        localPeerId = peerId
        localDisplayName = displayName
        localPublicKey = publicKeyBase64
        onOfferReceived = onIncomingLanOffer

        runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wm?.createMulticastLock("rabit_mdns_lock")?.apply {
                setReferenceCounted(true)
                acquire()
            }
        }

        val socket = runCatching { ServerSocket(0) }.getOrNull() ?: return
        serverSocket = socket
        val localPort = socket.localPort

        acceptJob = scope.launch {
            while (isActive && !socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                launch { handleIncomingSocket(client) }
            }
        }

        registerService(localPort)
        startDiscovery()
        _lanActive.value = true
    }

    private suspend fun handleIncomingSocket(client: Socket) {
        runCatching {
            client.soTimeout = 10_000
            client.use { sock ->
                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                val writer = PrintWriter(sock.getOutputStream(), true)
                val line = reader.readLine() ?: return
                val req = JSONObject(line)
                when (req.optString("cmd")) {
                    "INFO" -> {
                        val resp = JSONObject().apply {
                            put("peerId", localPeerId)
                            put("displayName", localDisplayName)
                            put("pubKey", localPublicKey)
                        }
                        writer.println(resp.toString())
                    }
                    "OFFER" -> {
                        val offer = DirectHandshakePayload(
                            kind = "offer",
                            peerId = req.getString("peerId"),
                            displayName = req.optString("displayName", "LAN Peer"),
                            publicKeyBase64 = req.getString("pubKey"),
                            sdp = req.getString("sdp")
                        )
                        val answer = onOfferReceived?.invoke(offer)
                        val resp = JSONObject().apply {
                            if (answer != null) {
                                put("ok", true)
                                put("peerId", answer.peerId)
                                put("displayName", answer.displayName)
                                put("pubKey", answer.publicKeyBase64)
                                put("sdp", answer.sdp)
                            } else {
                                put("ok", false)
                            }
                        }
                        writer.println(resp.toString())
                    }
                }
            }
        }
    }

    suspend fun exchangeOfferOverLan(
        host: String,
        port: Int,
        offer: DirectHandshakePayload
    ): DirectHandshakePayload? = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(host, port), 5_000)
                sock.soTimeout = 12_000
                val writer = PrintWriter(sock.getOutputStream(), true)
                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                val req = JSONObject().apply {
                    put("cmd", "OFFER")
                    put("peerId", offer.peerId)
                    put("displayName", offer.displayName)
                    put("pubKey", offer.publicKeyBase64)
                    put("sdp", offer.sdp)
                }
                writer.println(req.toString())
                val line = reader.readLine() ?: return@withContext null
                val resp = JSONObject(line)
                if (!resp.optBoolean("ok", false)) return@withContext null
                DirectHandshakePayload(
                    kind = "answer",
                    peerId = resp.getString("peerId"),
                    displayName = resp.optString("displayName", "LAN Peer"),
                    publicKeyBase64 = resp.getString("pubKey"),
                    sdp = resp.getString("sdp")
                )
            }
        }.getOrNull()
    }

    private fun registerService(port: Int) {
        val mgr = nsdManager ?: return
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "Rabit_${localPeerId.takeLast(8)}"
            serviceType = SERVICE_TYPE
            setPort(port)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        registrationListener = listener
        runCatching {
            mgr.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun startDiscovery() {
        val mgr = nsdManager ?: return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                runCatching { mgr.stopServiceDiscovery(this) }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val suffix = serviceInfo.serviceName.removePrefix("Rabit_")
                _discoveredPeers.update { current ->
                    current.filterKeys { !it.endsWith(suffix) }
                }
            }
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.contains("_rabitp2p")) return
                if (serviceInfo.serviceName.endsWith(localPeerId.takeLast(8))) return
                @Suppress("DEPRECATION")
                runCatching {
                    mgr.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = resolved.host?.hostAddress ?: return
                            val port = resolved.port
                            scope.launch { probePeerInfo(host, port) }
                        }
                    })
                }
            }
        }
        discoveryListener = listener
        runCatching {
            mgr.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun probePeerInfo(host: String, port: Int) {
        runCatching {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(host, port), 3_000)
                sock.soTimeout = 3_000
                val writer = PrintWriter(sock.getOutputStream(), true)
                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                writer.println(JSONObject().put("cmd", "INFO").toString())
                val line = reader.readLine() ?: return
                val obj = JSONObject(line)
                val peerId = obj.getString("peerId")
                if (peerId == localPeerId) return
                val peer = DiscoveredLanPeer(
                    peerId = peerId,
                    displayName = obj.optString("displayName", "Nearby Peer"),
                    publicKeyBase64 = obj.getString("pubKey"),
                    host = host,
                    port = port
                )
                _discoveredPeers.update { it + (peerId to peer) }
            }
        }
    }

    fun stop() {
        _lanActive.value = false
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        registrationListener?.let { l -> runCatching { nsdManager?.unregisterService(l) } }
        registrationListener = null
        discoveryListener?.let { l -> runCatching { nsdManager?.stopServiceDiscovery(l) } }
        discoveryListener = null
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        multicastLock = null
        _discoveredPeers.value = emptyMap()
    }
}
