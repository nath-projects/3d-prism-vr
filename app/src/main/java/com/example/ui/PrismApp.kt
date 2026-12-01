package com.example.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.components.AuroraBackdrop
import com.example.ui.screens.ConnectScreen
import com.example.ui.screens.HandCalibrationModal
import com.example.ui.screens.HostServerScreen
import com.example.ui.screens.OpticsScreen
import com.example.ui.screens.StudioScreen
import com.example.ui.theme.InkMuted
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.PrismViolet
import com.example.ui.theme.PrismVioletBright
import com.example.vr.VrViewportScreen

private enum class PrismTab(
    val titleRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tag: String
) {
    CONNECT(R.string.nav_connect, Icons.Filled.Link, Icons.Outlined.Link, "tab_connect"),
    STUDIO(R.string.nav_studio, Icons.Filled.AutoAwesome, Icons.Outlined.AutoAwesome, "tab_studio"),
    OPTICS(R.string.nav_optics, Icons.Filled.Tune, Icons.Outlined.Tune, "tab_optics"),
    HOST(R.string.nav_host, Icons.Filled.Computer, Icons.Outlined.Computer, "tab_host")
}

@Composable
fun PrismApp(viewModel: PrismViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val isVrActive by viewModel.isVrActive.collectAsStateWithLifecycle()
    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
    val discoveredPcs by viewModel.discoveredPcs.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val pingResult by viewModel.pingResult.collectAsStateWithLifecycle()
    val joyConStatus by viewModel.joyConStatus.collectAsStateWithLifecycle()

    if (isVrActive) {
        VrViewportScreen(
            settings = settings,
            connectionState = connectionState,
            telemetry = telemetry,
            streamClient = viewModel.streamClient,
            joyConManager = viewModel.joyConManager,
            recenterEvents = viewModel.recenterEvents,
            onUpdateSettings = viewModel::updateSettings,
            onRenderMetrics = viewModel::onRenderMetrics,
            onExitVr = viewModel::exitVrMode
        )
        return
    }

    var currentTab by rememberSaveable { mutableStateOf(PrismTab.CONNECT) }
    var showHandCalibration by rememberSaveable { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
        // Persistent animated violet / crimson red / electric blue aurora backdrop
        AuroraBackdrop(
            auroraTheme = settings.auroraTheme,
            speedMultiplier = settings.auroraSpeed,
            intensity = settings.auroraIntensity
        )

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useNavigationRail = maxWidth >= 700.dp

            if (useNavigationRail) {
                Row(modifier = Modifier.fillMaxSize()) {
                    NavigationRail(
                        containerColor = ObsidianSurface.copy(alpha = 0.84f),
                        modifier = Modifier
                            .fillMaxHeight()
                            .statusBarsPadding()
                    ) {
                        PrismTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.titleRes)
                                    )
                                },
                                label = { Text(stringResource(tab.titleRes), style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag(tab.tag),
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = Color.White,
                                    selectedTextColor = Color.White,
                                    indicatorColor = PrismViolet.copy(alpha = 0.42f),
                                    unselectedIconColor = InkMuted,
                                    unselectedTextColor = InkMuted
                                )
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .statusBarsPadding()
                    ) {
                        PrismTabContent(
                            currentTab = currentTab,
                            viewModel = viewModel,
                            settings = settings,
                            telemetry = telemetry,
                            joyConStatus = joyConStatus,
                            discoveredPcs = discoveredPcs,
                            isScanning = isScanning,
                            pingResult = pingResult,
                            onNavigateToHost = { currentTab = PrismTab.HOST },
                            onOpenHandCalibration = { showHandCalibration = true }
                        )
                    }
                }
            } else {
                Scaffold(
                    containerColor = Color.Transparent,
                    contentWindowInsets = WindowInsets.safeDrawing,
                    bottomBar = {
                        NavigationBar(
                            containerColor = ObsidianSurface.copy(alpha = 0.88f),
                            windowInsets = WindowInsets.navigationBars
                        ) {
                            PrismTab.entries.forEach { tab ->
                                val selected = currentTab == tab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { currentTab = tab },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = stringResource(tab.titleRes)
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = stringResource(tab.titleRes),
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    },
                                    modifier = Modifier.testTag(tab.tag),
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = Color.White,
                                        selectedTextColor = PrismVioletBright,
                                        indicatorColor = PrismViolet.copy(alpha = 0.38f),
                                        unselectedIconColor = InkMuted,
                                        unselectedTextColor = InkMuted
                                    )
                                )
                            }
                        }
                    }
                ) { innerPadding ->
                    PrismTabContent(
                        currentTab = currentTab,
                        viewModel = viewModel,
                        settings = settings,
                        telemetry = telemetry,
                        joyConStatus = joyConStatus,
                        discoveredPcs = discoveredPcs,
                        isScanning = isScanning,
                        pingResult = pingResult,
                        onNavigateToHost = { currentTab = PrismTab.HOST },
                        onOpenHandCalibration = { showHandCalibration = true },
                        modifier = Modifier.padding(innerPadding)
                    )
                }
            }
        }

        if (showHandCalibration) {
            HandCalibrationModal(
                settings = settings,
                onUpdateSettings = viewModel::updateSettings,
                onDismiss = { showHandCalibration = false }
            )
        }
    }
}

@Composable
private fun PrismTabContent(
    currentTab: PrismTab,
    viewModel: PrismViewModel,
    settings: com.example.data.VrSettings,
    telemetry: com.example.data.StreamTelemetry,
    joyConStatus: com.example.vr.JoyConStatusSnapshot,
    discoveredPcs: List<com.example.data.DiscoveredPc>,
    isScanning: Boolean,
    pingResult: PingDiagnosticResult,
    onNavigateToHost: () -> Unit,
    onOpenHandCalibration: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (currentTab) {
        PrismTab.CONNECT -> ConnectScreen(
            settings = settings,
            telemetry = telemetry,
            discoveredPcs = discoveredPcs,
            isScanning = isScanning,
            pingResult = pingResult,
            onUpdateSettings = viewModel::updateSettings,
            onSelectPc = viewModel::selectDiscoveredPc,
            onScanLan = viewModel::triggerLanScan,
            onRunPingTest = viewModel::runPingTest,
            onLaunchUsbDirect = viewModel::configureUsbDirectAndLaunch,
            onLaunchVr = { effective -> viewModel.launchVrWithPcConnection(effective) },
            onLaunchVrPaint = viewModel::launchStandaloneVrPaint,
            onLaunchLocalApp = viewModel::launchLocalVrApp,
            onLaunchCalibration = viewModel::launchOpticalCalibration120Hz,
            onOpenHandCalibration = onOpenHandCalibration,
            onOpenHostTab = onNavigateToHost,
            modifier = modifier
        )
        PrismTab.STUDIO -> StudioScreen(
            settings = settings,
            onUpdateSettings = viewModel::updateSettings,
            modifier = modifier
        )
        PrismTab.OPTICS -> OpticsScreen(
            settings = settings,
            telemetry = telemetry,
            joyConStatus = joyConStatus,
            onRefreshJoyCons = viewModel::refreshJoyCons,
            onRecenterJoyCons = viewModel::recenterJoyCons,
            onOpenHandCalibration = onOpenHandCalibration,
            onUpdateSettings = viewModel::updateSettings,
            modifier = modifier
        )
        PrismTab.HOST -> HostServerScreen(
            modifier = modifier
        )
    }
}
