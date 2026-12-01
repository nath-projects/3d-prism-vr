package com.example.stream

import android.content.Context
import android.net.wifi.WifiManager
import com.example.data.DiscoveredPc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

class PcDiscoveryManager(private val context: Context) {

    companion object {
        const val DISCOVERY_PORT = 9877
        private const val HOST_STALE_MS = 12_000L
    }

    private val _discoveredPcs = MutableStateFlow<List<DiscoveredPc>>(emptyList())
    val discoveredPcs: StateFlow<List<DiscoveredPc>> = _discoveredPcs.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private var scanJob: Job? = null

    fun startLanDiscovery(scope: CoroutineScope) {
        if (scanJob?.isActive == true) return
        scanJob = scope.launch(Dispatchers.IO) {
            _isScanning.value = true
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val multicastLock = runCatching {
                wifiManager?.createMulticastLock("PrismVrDiscovery")?.apply {
                    setReferenceCounted(true)
                    acquire()
                }
            }.getOrNull()

            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 2000
                    bind(InetSocketAddress(DISCOVERY_PORT))
                }

                // Calm periodic UDP probe (4.5s interval -> zero Wi-Fi radio jitter!)
                val probeJob = launch {
                    val probeBytes = "PRISMVR_DISCOVER".toByteArray(Charsets.UTF_8)
                    val broadcastAddr = InetAddress.getByName("255.255.255.255")
                    while (isActive) {
                        runCatching {
                            val probePacket = DatagramPacket(probeBytes, probeBytes.size, broadcastAddr, DISCOVERY_PORT)
                            socket.send(probePacket)
                        }
                        pruneStaleHosts()
                        delay(4500L)
                    }
                }

                val buffer = ByteArray(512)
                while (isActive) {
                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        val msg = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                        val senderIp = packet.address?.hostAddress ?: continue
                        parseBeacon(msg, senderIp)?.let { upsertDiscoveredPc(it) }
                    } catch (_: SocketTimeoutException) {
                        pruneStaleHosts()
                    } catch (_: Exception) {
                        delay(500L)
                    }
                }
                probeJob.cancel()
            } catch (_: Exception) {
                // Socket bind might fail if unavailable; fall back silently without crashing
            } finally {
                runCatching { socket?.close() }
                runCatching { if (multicastLock?.isHeld == true) multicastLock.release() }
                _isScanning.value = false
            }
        }
    }

    fun triggerImmediateProbe(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                DatagramSocket().use { probeSock ->
                    probeSock.broadcast = true
                    val probeBytes = "PRISMVR_DISCOVER".toByteArray(Charsets.UTF_8)
                    val packet = DatagramPacket(
                        probeBytes,
                        probeBytes.size,
                        InetAddress.getByName("255.255.255.255"),
                        DISCOVERY_PORT
                    )
                    probeSock.send(packet)
                }
            }
        }
    }

    fun stopLanDiscovery() {
        scanJob?.cancel()
        scanJob = null
        _isScanning.value = false
    }

    suspend fun testHostReachability(ip: String, port: Int): Result<Long> = withContext(Dispatchers.IO) {
        val cleanIp = ip.trim()
        if (cleanIp.isEmpty() || port !in 1..65535) {
            return@withContext Result.failure(IllegalArgumentException("Adresse IP ou port invalide"))
        }
        runCatching {
            val startNs = System.nanoTime()
            Socket().use { sock ->
                sock.connect(InetSocketAddress(cleanIp, port), 1800)
            }
            ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        }
    }

    private fun parseBeacon(message: String, senderIp: String): DiscoveredPc? {
        // Format: PRISMVR_HOST|<hostname>|<port>|<monitorCount>|<supportsH264>
        if (!message.startsWith("PRISMVR_HOST|")) return null
        val parts = message.split("|")
        if (parts.size < 3) return null
        val name = parts[1].ifBlank { "PC PrismVR" }
        val port = parts[2].toIntOrNull() ?: 9876
        val monitors = parts.getOrNull(3)?.toIntOrNull()?.coerceIn(1, 3) ?: 1
        val h264 = parts.getOrNull(4) == "1"
        return DiscoveredPc(
            id = "$senderIp:$port",
            name = name,
            ip = senderIp,
            port = port,
            monitorCount = monitors,
            supportsH264 = h264,
            isUsbDirect = senderIp == "127.0.0.1",
            lastSeenMs = System.currentTimeMillis()
        )
    }

    private fun upsertDiscoveredPc(pc: DiscoveredPc) {
        val current = _discoveredPcs.value.toMutableList()
        val index = current.indexOfFirst { it.id == pc.id }
        if (index >= 0) {
            current[index] = pc
        } else {
            current.add(pc)
        }
        _discoveredPcs.value = current.sortedByDescending { it.lastSeenMs }
    }

    private fun pruneStaleHosts() {
        val now = System.currentTimeMillis()
        val filtered = _discoveredPcs.value.filter { now - it.lastSeenMs <= HOST_STALE_MS }
        if (filtered.size != _discoveredPcs.value.size) {
            _discoveredPcs.value = filtered
        }
    }
}
