package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SelfImprovement
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.outlined.RemoveRedEye
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.DiscoveredPc
import com.example.data.LocalVrApp
import com.example.data.StreamProtocol
import com.example.data.StreamTelemetry
import com.example.data.VrSettings
import com.example.ui.PingDiagnosticResult
import com.example.ui.components.PrismGlassCard
import com.example.ui.components.PrismPrimaryButton
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.ObsidianCard
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.PrismAmber
import com.example.ui.theme.PrismBlue
import com.example.ui.theme.PrismBlueBright
import com.example.ui.theme.PrismCrimson
import com.example.ui.theme.PrismEmerald
import com.example.ui.theme.PrismViolet
import com.example.ui.theme.PrismVioletBright

@Composable
fun ConnectScreen(
    settings: VrSettings,
    telemetry: StreamTelemetry,
    discoveredPcs: List<DiscoveredPc>,
    isScanning: Boolean,
    pingResult: PingDiagnosticResult,
    onUpdateSettings: (VrSettings) -> Unit,
    onSelectPc: (DiscoveredPc) -> Unit,
    onScanLan: () -> Unit,
    onRunPingTest: () -> Unit,
    onLaunchUsbDirect: () -> Unit,
    onLaunchVr: (VrSettings) -> Unit,
    onLaunchVrPaint: () -> Unit,
    onLaunchLocalApp: (LocalVrApp) -> Unit,
    onLaunchCalibration: () -> Unit,
    onOpenHandCalibration: () -> Unit,
    onOpenHostTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    var ipText by remember(settings.hostIp) { mutableStateOf(settings.hostIp) }
    var portText by remember(settings.hostPort) { mutableStateOf(settings.hostPort.toString()) }
    var httpPathText by remember(settings.httpStreamPath) { mutableStateOf(settings.httpStreamPath) }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Top Editorial Header with Live Hz Hardware Pill
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.displaySmall,
                            color = InkPrimary
                        )
                        Text(
                            text = stringResource(R.string.app_tagline),
                            style = MaterialTheme.typography.bodySmall,
                            color = InkSecondary
                        )
                    }

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(ObsidianCard.copy(alpha = 0.85f))
                            .border(
                                1.dp,
                                Brush.horizontalGradient(listOf(PrismVioletBright, PrismBlueBright)),
                                RoundedCornerShape(50)
                            )
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Bolt,
                            contentDescription = null,
                            tint = PrismBlueBright,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "${telemetry.deviceMaxHz} Hz MAX",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White
                        )
                    }
                }
            }

            // Hero VR Banner Card + Primary Launch CTAs
            item {
                val cardShape = RoundedCornerShape(26.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(ObsidianCard.copy(alpha = 0.82f))
                        .border(
                            1.5.dp,
                            Brush.linearGradient(
                                listOf(PrismVioletBright, PrismCrimson, PrismBlueBright)
                            ),
                            cardShape
                        )
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(178.dp)
                    ) {
                        val heroDrawable = if (settings.environmentMode == com.example.data.VrEnvironmentMode.COSMIC_PRISM) {
                            R.drawable.img_vr_hero_1795602710086
                        } else {
                            R.drawable.img_cozy_loft_1795617067657
                        }
                        Image(
                            painter = painterResource(id = heroDrawable),
                            contentDescription = stringResource(R.string.hero_banner_cd),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            ObsidianVoid.copy(alpha = 0.35f),
                                            ObsidianCard
                                        )
                                    )
                                )
                        )
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(14.dp)
                                .clip(RoundedCornerShape(50))
                                .background(ObsidianVoid.copy(alpha = 0.72f))
                                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(50))
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(PrismEmerald)
                            )
                            Text(
                                text = "${settings.environmentMode.label} • ${settings.activeTrackingPreset.shortBadge} • ${settings.targetRefreshHz} Hz",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PrismPrimaryButton(
                            text = "${stringResource(R.string.launch_vr_cta)} (${ipText.ifBlank { settings.hostIp }})",
                            icon = Icons.Filled.ViewInAr,
                            onClick = {
                                val parsedPort = portText.toIntOrNull()?.coerceIn(1, 65535) ?: settings.hostPort
                                val effective = settings.copy(
                                    hostIp = ipText.trim().ifEmpty { "127.0.0.1" },
                                    hostPort = parsedPort,
                                    httpStreamPath = httpPathText.ifBlank { "/stream" }
                                )
                                onLaunchVr(effective)
                            },
                            testTag = "launch_vr_button"
                        )

                        // Standalone Local VR Desktop Apps Shelf (Zero PC needed + 6 Floating 3D Widgets!)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            Color(0xFF38F2E6).copy(alpha = 0.14f),
                                            PrismViolet.copy(alpha = 0.22f),
                                            PrismAmber.copy(alpha = 0.14f)
                                        )
                                    )
                                )
                                .border(
                                    width = 1.2.dp,
                                    brush = Brush.horizontalGradient(
                                        listOf(Color(0xFF38F2E6), PrismVioletBright, PrismAmber)
                                    ),
                                    shape = RoundedCornerShape(18.dp)
                                )
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(
                                        text = "Bureau Local VR & 6 Widgets (Sans PC)",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = Color.White
                                    )
                                    Text(
                                        text = "Lancez directement une appli VR en attendant le PC",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = InkSecondary
                                    )
                                }
                                Text(
                                    text = "100% LOCAL",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = PrismAmber
                                )
                            }

                            val appRows = LocalVrApp.entries.chunked(3)
                            appRows.forEach { rowApps ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    rowApps.forEach { app ->
                                        val (icon, accent) = when (app) {
                                            LocalVrApp.PAINT -> Icons.Filled.Brush to Color(0xFF38F2E6)
                                            LocalVrApp.SYNTH -> Icons.Filled.MusicNote to PrismAmber
                                            LocalVrApp.CALCULATOR -> Icons.Filled.Calculate to PrismBlueBright
                                            LocalVrApp.NOTES -> Icons.Filled.Checklist to PrismVioletBright
                                            LocalVrApp.POMODORO -> Icons.Filled.SelfImprovement to PrismEmerald
                                            LocalVrApp.ARCADE -> Icons.Filled.SportsEsports to PrismCrimson
                                        }
                                        val tag = if (app == LocalVrApp.PAINT) "launch_vr_paint_button"
                                        else "launch_local_app_${app.name.lowercase()}"
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .clip(RoundedCornerShape(13.dp))
                                                .background(ObsidianVoid.copy(alpha = 0.68f))
                                                .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(13.dp))
                                                .clickable {
                                                    if (app == LocalVrApp.PAINT) onLaunchVrPaint()
                                                    else onLaunchLocalApp(app)
                                                }
                                                .testTag(tag)
                                                .padding(horizontal = 8.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.Center
                                        ) {
                                            Icon(
                                                imageVector = icon,
                                                contentDescription = null,
                                                tint = accent,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(5.dp))
                                            Text(
                                                text = app.shortLabel,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = Color.White,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Optical Calibration & Hand-Centering Launchers
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp))
                                    .clickable(onClick = onLaunchCalibration)
                                    .testTag("launch_calibration_button")
                                    .padding(horizontal = 10.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.RemoveRedEye,
                                    contentDescription = null,
                                    tint = PrismVioletBright,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.launch_calibration_cta),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = InkPrimary,
                                    maxLines = 1
                                )
                            }

                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color(0xFF38F2E6).copy(alpha = 0.14f))
                                    .border(1.dp, Color(0xFF38F2E6).copy(alpha = 0.50f), RoundedCornerShape(16.dp))
                                    .clickable(onClick = onOpenHandCalibration)
                                    .testTag("connect_hand_calibration_button")
                                    .padding(horizontal = 10.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.CenterFocusStrong,
                                    contentDescription = null,
                                    tint = Color(0xFF38F2E6),
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Aligner les mains",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            // USB-C Ultra-Low Latency Quick Card
            item {
                PrismGlassCard(
                    modifier = Modifier
                        .clickable(onClick = onLaunchUsbDirect)
                        .testTag("usb_direct_card")
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    Brush.linearGradient(listOf(PrismBlue.copy(alpha = 0.35f), PrismViolet.copy(alpha = 0.35f)))
                                )
                                .border(1.dp, PrismBlueBright.copy(alpha = 0.5f), RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Usb,
                                contentDescription = null,
                                tint = PrismBlueBright,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.connect_usb_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = InkPrimary
                            )
                            Text(
                                text = stringResource(R.string.connect_usb_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = InkSecondary
                            )
                        }
                        Text(
                            text = "< 10ms",
                            style = MaterialTheme.typography.labelMedium,
                            color = PrismEmerald
                        )
                    }
                }
            }

            // Auto-Discovered LAN PCs
            item {
                PrismGlassCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Wifi,
                                contentDescription = null,
                                tint = PrismVioletBright,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "PC détectés sur le réseau",
                                style = MaterialTheme.typography.titleMedium,
                                color = InkPrimary
                            )
                        }
                        IconButton(
                            onClick = onScanLan,
                            modifier = Modifier.testTag("scan_lan_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = stringResource(R.string.scan_lan_button),
                                tint = PrismBlueBright
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    if (discoveredPcs.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(ObsidianVoid.copy(alpha = 0.55f))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = if (isScanning) {
                                    "Écoute UDP active sur le port 9877..."
                                } else {
                                    "Aucun serveur PrismVR détecté pour l'instant."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = InkSecondary
                            )
                            Text(
                                text = "Lancez prismvr_host.py sur votre PC (onglet Serveur PC) pour une détection automatique instantanée.",
                                style = MaterialTheme.typography.bodySmall,
                                color = InkMuted
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Ouvrir le guide Serveur PC →",
                                style = MaterialTheme.typography.labelLarge,
                                color = PrismVioletBright,
                                modifier = Modifier
                                    .clickable(onClick = onOpenHostTab)
                                    .padding(vertical = 4.dp)
                                    .testTag("open_host_guide_link")
                            )
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            discoveredPcs.forEach { pc ->
                                val selected = pc.ip == settings.hostIp && pc.port == settings.hostPort
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(
                                            if (selected) PrismViolet.copy(alpha = 0.22f)
                                            else ObsidianVoid.copy(alpha = 0.55f)
                                        )
                                        .border(
                                            1.dp,
                                            if (selected) PrismVioletBright else Color.White.copy(alpha = 0.1f),
                                            RoundedCornerShape(16.dp)
                                        )
                                        .clickable {
                                            onSelectPc(pc)
                                            ipText = pc.ip
                                            portText = pc.port.toString()
                                        }
                                        .padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Computer,
                                        contentDescription = null,
                                        tint = PrismBlueBright,
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = pc.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = InkPrimary
                                        )
                                        Text(
                                            text = "${pc.ip}:${pc.port} • ${pc.monitorCount} écran(s)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = InkSecondary
                                        )
                                    }
                                    if (selected) {
                                        Icon(
                                            imageVector = Icons.Filled.CheckCircle,
                                            contentDescription = "Sélectionné",
                                            tint = PrismEmerald,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(PrismVioletBright.copy(alpha = 0.28f))
                                            .border(1.dp, PrismVioletBright, RoundedCornerShape(10.dp))
                                            .clickable {
                                                onSelectPc(pc)
                                                ipText = pc.ip
                                                portText = pc.port.toString()
                                                val proto = if (pc.supportsH264) {
                                                    StreamProtocol.PRISM_TCP_H264
                                                } else {
                                                    StreamProtocol.PRISM_TCP_MJPEG
                                                }
                                                onLaunchVr(
                                                    settings.copy(
                                                        hostIp = pc.ip,
                                                        hostPort = pc.port,
                                                        protocol = proto
                                                    )
                                                )
                                            }
                                            .testTag("connect_discovered_pc_button")
                                            .padding(horizontal = 12.dp, vertical = 7.dp)
                                    ) {
                                        Text(
                                            text = "Connecter",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Color.White
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Manual IP / Port / Protocol Configuration + Real TCP Ping Test
            item {
                PrismGlassCard {
                    Text(
                        text = stringResource(R.string.manual_connection_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = InkPrimary
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = ipText,
                            onValueChange = {
                                ipText = it
                                onUpdateSettings(settings.copy(hostIp = it.trim()))
                            },
                            label = { Text("IP du PC") },
                            placeholder = { Text("192.168.1.42") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1.7f)
                                .testTag("host_ip_input"),
                            colors = prismTextFieldColors()
                        )
                        OutlinedTextField(
                            value = portText,
                            onValueChange = { raw ->
                                val digits = raw.filter { it.isDigit() }.take(5)
                                portText = digits
                                digits.toIntOrNull()?.let { p ->
                                    if (p in 1..65535) onUpdateSettings(settings.copy(hostPort = p))
                                }
                            },
                            label = { Text("Port") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("host_port_input"),
                            colors = prismTextFieldColors()
                        )
                    }

                    if (settings.protocol == StreamProtocol.HTTP_MJPEG) {
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedTextField(
                            value = httpPathText,
                            onValueChange = {
                                httpPathText = it
                                onUpdateSettings(settings.copy(httpStreamPath = it))
                            },
                            label = { Text("Chemin flux HTTP MJPEG") },
                            placeholder = { Text("/stream") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("http_path_input"),
                            colors = prismTextFieldColors()
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "Protocole de diffusion",
                        style = MaterialTheme.typography.labelLarge,
                        color = InkSecondary
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        StreamProtocol.entries.forEach { proto ->
                            val isSelected = settings.protocol == proto
                            FilterChip(
                                selected = isSelected,
                                onClick = { onUpdateSettings(settings.copy(protocol = proto)) },
                                label = {
                                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                                        Text(
                                            text = proto.label,
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                        Text(
                                            text = proto.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (isSelected) Color.White.copy(alpha = 0.85f) else InkMuted
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("protocol_chip_${proto.name.lowercase()}"),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = PrismViolet.copy(alpha = 0.34f),
                                    selectedLabelColor = Color.White,
                                    containerColor = ObsidianVoid.copy(alpha = 0.55f),
                                    labelColor = InkPrimary
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = isSelected,
                                    borderColor = Color.White.copy(alpha = 0.12f),
                                    selectedBorderColor = PrismVioletBright
                                )
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Real TCP Reachability & Latency Tester
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(ObsidianVoid.copy(alpha = 0.65f))
                            .border(1.dp, PrismBlueBright.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                            .clickable(enabled = !pingResult.isChecking, onClick = onRunPingTest)
                            .testTag("ping_test_button")
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (pingResult.isChecking) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = PrismBlueBright
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.NetworkPing,
                                    contentDescription = null,
                                    tint = PrismBlueBright,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Text(
                                text = stringResource(R.string.ping_test_button),
                                style = MaterialTheme.typography.titleSmall,
                                color = InkPrimary
                            )
                        }

                        when {
                            pingResult.successLatencyMs != null -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.CheckCircle,
                                        contentDescription = null,
                                        tint = PrismEmerald,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "OK • ${pingResult.successLatencyMs} ms",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = PrismEmerald
                                    )
                                }
                            }
                            pingResult.errorMessage != null -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ErrorOutline,
                                        contentDescription = null,
                                        tint = PrismCrimson,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Injoignable",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = PrismCrimson
                                    )
                                }
                            }
                            else -> {
                                Text(
                                    text = "TCP RTT",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = InkMuted
                                )
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun prismTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = PrismVioletBright,
    unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
    focusedTextColor = InkPrimary,
    unfocusedTextColor = InkPrimary,
    focusedLabelColor = PrismVioletBright,
    unfocusedLabelColor = InkSecondary,
    cursorColor = PrismCrimson
)
