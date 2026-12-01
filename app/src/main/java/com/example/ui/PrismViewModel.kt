package com.example.ui

import android.app.Application
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ConnectionState
import com.example.data.DiscoveredPc
import com.example.data.LocalVrApp
import com.example.data.StreamTelemetry
import com.example.data.VrPreferencesRepository
import com.example.data.VrSettings
import com.example.stream.PcDiscoveryManager
import com.example.stream.PcStreamClient
import com.example.vr.JoyConControllerManager
import com.example.vr.JoyConStatusSnapshot
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

data class PingDiagnosticResult(
    val isChecking: Boolean = false,
    val successLatencyMs: Long? = null,
    val errorMessage: String? = null
)

class PrismViewModel(application: Application) : AndroidViewModel(application) {

    private val prefsRepo = VrPreferencesRepository(application)
    val discoveryManager = PcDiscoveryManager(application)
    val streamClient = PcStreamClient()
    val joyConManager = JoyConControllerManager(application)

    private val _settings = MutableStateFlow(VrSettings())
    val settings: StateFlow<VrSettings> = _settings.asStateFlow()

    private val _isVrActive = MutableStateFlow(false)
    val isVrActive: StateFlow<Boolean> = _isVrActive.asStateFlow()

    private val _telemetry = MutableStateFlow(StreamTelemetry(deviceMaxHz = detectMaxDisplayHz(application)))
    val telemetry: StateFlow<StreamTelemetry> = _telemetry.asStateFlow()

    private val _pingResult = MutableStateFlow(PingDiagnosticResult())
    val pingResult: StateFlow<PingDiagnosticResult> = _pingResult.asStateFlow()

    private val _recenterEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val recenterEvents: SharedFlow<Unit> = _recenterEvents.asSharedFlow()

    private var lastRenderMetricsEmitMs = 0L

    val discoveredPcs: StateFlow<List<DiscoveredPc>> = discoveryManager.discoveredPcs
    val isScanning: StateFlow<Boolean> = discoveryManager.isScanning
    val connectionState: StateFlow<ConnectionState> = streamClient.connectionState
    val joyConStatus: StateFlow<JoyConStatusSnapshot> = joyConManager.status

    init {
        joyConManager.onRecenterRequested = { triggerRecenter() }
        joyConManager.start()
        viewModelScope.launch {
            prefsRepo.settingsFlow.collect { saved ->
                _settings.value = saved
                joyConManager.swapHands = saved.joyConSwapHands
                joyConManager.forcedHandSelection = saved.trackingHandSelection
            }
        }
        // Automatically select the first discovered LAN PC if hostIp is still default 127.0.0.1
        viewModelScope.launch {
            discoveryManager.discoveredPcs.collect { pcs ->
                val firstLan = pcs.firstOrNull { !it.isUsbDirect }
                val current = _settings.value
                if (firstLan != null && (current.hostIp == "127.0.0.1" || current.hostIp.isBlank())) {
                    selectDiscoveredPc(firstLan)
                }
            }
        }
        viewModelScope.launch {
            streamClient.stats.collect { snap ->
                _telemetry.update {
                    it.copy(
                        streamFps = snap.streamFps,
                        latencyMs = snap.latencyMs,
                        bitrateMbps = snap.bitrateMbps,
                        streamWidth = snap.width,
                        streamHeight = snap.height,
                        activeMonitors = snap.activeMonitors
                    )
                }
            }
        }
        discoveryManager.startLanDiscovery(viewModelScope)
    }

    fun refreshDisplayCapabilities() {
        val maxHz = detectMaxDisplayHz(getApplication())
        _telemetry.update { it.copy(deviceMaxHz = maxHz) }
    }

    fun refreshJoyCons() {
        joyConManager.refreshConnectedDevices()
    }

    fun recenterJoyCons() {
        joyConManager.recenterAll()
    }

    fun updateSettings(newSettings: VrSettings) {
        _settings.value = newSettings
        joyConManager.swapHands = newSettings.joyConSwapHands
        joyConManager.forcedHandSelection = newSettings.trackingHandSelection
        viewModelScope.launch {
            prefsRepo.saveSettings(newSettings)
        }
    }

    fun selectDiscoveredPc(pc: DiscoveredPc) {
        val targetProto = if (pc.supportsH264) {
            com.example.data.StreamProtocol.PRISM_TCP_H264
        } else {
            com.example.data.StreamProtocol.PRISM_TCP_MJPEG
        }
        updateSettings(
            _settings.value.copy(
                hostIp = pc.ip,
                hostPort = pc.port,
                protocol = targetProto
            )
        )
    }

    fun configureUsbDirectAndLaunch() {
        val usbSettings = _settings.value.copy(
            hostIp = "127.0.0.1",
            hostPort = 9876
        )
        updateSettings(usbSettings)
        launchVrWithPcConnection(usbSettings)
    }

    fun launchVrWithPcConnection(overrideSettings: VrSettings = _settings.value) {
        // Ensure latest settings are stored and immediately passed to PcStreamClient without DataStore race
        val effective = if (overrideSettings.hostIp == "127.0.0.1") {
            val discoveredLan = discoveredPcs.value.firstOrNull { !it.isUsbDirect }
            if (discoveredLan != null) {
                overrideSettings.copy(hostIp = discoveredLan.ip, hostPort = discoveredLan.port)
            } else {
                overrideSettings
            }
        } else {
            overrideSettings
        }
        updateSettings(effective)
        // Pause active LAN UDP broadcast scanning while inside VR to keep 120Hz silky smooth!
        discoveryManager.stopLanDiscovery()
        streamClient.connect(viewModelScope, effective)
        _isVrActive.value = true
    }

    fun launchOpticalCalibration120Hz() {
        discoveryManager.stopLanDiscovery()
        streamClient.startCalibrationMode()
        _isVrActive.value = true
    }

    fun launchStandaloneVrPaint() {
        launchLocalVrApp(LocalVrApp.PAINT)
    }

    fun launchLocalVrApp(app: LocalVrApp) {
        discoveryManager.stopLanDiscovery()
        val current = _settings.value
        updateSettings(current.copy(vrPaintEnabled = true, activeLocalApp = app))
        streamClient.startCalibrationMode()
        _isVrActive.value = true
    }

    fun exitVrMode() {
        _isVrActive.value = false
        streamClient.disconnect()
        discoveryManager.startLanDiscovery(viewModelScope)
    }

    fun triggerRecenter() {
        _recenterEvents.tryEmit(Unit)
    }

    fun triggerLanScan() {
        discoveryManager.startLanDiscovery(viewModelScope)
        discoveryManager.triggerImmediateProbe(viewModelScope)
    }

    fun runPingTest() {
        val current = _settings.value
        viewModelScope.launch {
            _pingResult.value = PingDiagnosticResult(isChecking = true)
            val result = discoveryManager.testHostReachability(current.hostIp, current.hostPort)
            _pingResult.value = result.fold(
                onSuccess = { ms -> PingDiagnosticResult(successLatencyMs = ms) },
                onFailure = { err ->
                    PingDiagnosticResult(errorMessage = err.message ?: "Hôte PC injoignable")
                }
            )
        }
    }

    fun onRenderMetrics(fps: Float, frameTimeMs: Float) {
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastRenderMetricsEmitMs < 750L) return
        lastRenderMetricsEmitMs = nowMs
        _telemetry.update {
            it.copy(renderFps = fps, frameTimeMs = frameTimeMs)
        }
    }

    override fun onCleared() {
        super.onCleared()
        joyConManager.stop()
        discoveryManager.stopLanDiscovery()
        streamClient.disconnect()
    }

    /**
     * Detects true hardware max refresh rate including Samsung LTPO Dynamic AMOLED 2X
     * `alternativeRefreshRates` exposed on Android 12+ (API 31+).
     */
    private fun detectMaxDisplayHz(context: Context): Int {
        return runCatching {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val display = dm?.getDisplay(Display.DEFAULT_DISPLAY) ?: return 120
            val rates = mutableListOf(display.refreshRate)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                for (mode in display.supportedModes) {
                    rates.add(mode.refreshRate)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        for (alt in mode.alternativeRefreshRates) {
                            rates.add(alt)
                        }
                    }
                }
            }
            (rates.maxOrNull()?.roundToInt() ?: 60).coerceAtLeast(60)
        }.getOrDefault(120)
    }
}
