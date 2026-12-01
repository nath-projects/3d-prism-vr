package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.PcCompanionScript
import com.example.ui.components.PrismGlassCard
import com.example.ui.components.PrismPrimaryButton
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.PrismBlueBright
import com.example.ui.theme.PrismCrimson
import com.example.ui.theme.PrismEmerald
import com.example.ui.theme.PrismVioletBright
import kotlinx.coroutines.delay

@Composable
fun HostServerScreen(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var copiedLabel by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(copiedLabel) {
        if (copiedLabel != null) {
            delay(2200L)
            copiedLabel = null
        }
    }

    fun copyText(label: String, text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
        copiedLabel = label
    }

    fun shareScriptToPc() {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "prismvr_host.py — Serveur PC PrismVR 120Hz")
            putExtra(Intent.EXTRA_TEXT, PcCompanionScript.PYTHON_SERVER_SCRIPT)
        }
        context.startActivity(Intent.createChooser(sendIntent, "Envoyer prismvr_host.py vers votre PC"))
    }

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
            item {
                Column {
                    Text(
                        text = "Serveur PC Compagnon",
                        style = MaterialTheme.typography.headlineMedium,
                        color = InkPrimary
                    )
                    Text(
                        text = "Transférez et lancez ce script léger sur Windows, macOS ou Linux pour diffuser jusqu'à 3 écrans à 120 Hz.",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                }
            }

            if (copiedLabel != null) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(PrismEmerald.copy(alpha = 0.18f))
                            .border(1.dp, PrismEmerald.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            tint = PrismEmerald,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Copié dans le presse-papiers : $copiedLabel",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White
                        )
                    }
                }
            }

            // Option 1: USB-C Ultra-Low Latency Setup
            item {
                PrismGlassCard(highlighted = true) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Usb,
                            contentDescription = null,
                            tint = PrismBlueBright,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Mode 1 : Câble USB-C (Recommandé 120 Hz)",
                            style = MaterialTheme.typography.titleMedium,
                            color = InkPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Branchez votre Galaxy S23 Ultra en USB-C au PC (débogage USB activé), puis exécutez cette commande pour une liaison Gigabit sans latence :",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    CopyableCommandBox(
                        command = PcCompanionScript.ADB_REVERSE_COMMAND,
                        onCopy = { copyText("Commande ADB USB-C", PcCompanionScript.ADB_REVERSE_COMMAND) },
                        testTag = "copy_adb_command"
                    )
                }
            }

            // Option 2: Wi-Fi 5/6 GHz Setup
            item {
                PrismGlassCard {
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
                            text = "Mode 2 : Wi-Fi 5/6E GHz (Sans fil)",
                            style = MaterialTheme.typography.titleMedium,
                            color = InkPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "1. Installez le moteur GPU Windows (DXGI + SIMD TurboJPEG) :",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    CopyableCommandBox(
                        command = PcCompanionScript.PIP_INSTALL_COMMAND,
                        onCopy = { copyText("Commande pip install Turbo", PcCompanionScript.PIP_INSTALL_COMMAND) },
                        testTag = "copy_pip_command"
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "2. PC Portable (fluide sans délai 60–120 FPS) :",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    CopyableCommandBox(
                        command = PcCompanionScript.RUN_COMMAND,
                        onCopy = { copyText("Commande PC Portable", PcCompanionScript.RUN_COMMAND) },
                        testTag = "copy_run_command"
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "3. PC Gamer 240 FPS Zéro-Délai (H.264 NVENC/AMF via FFmpeg) :",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    CopyableCommandBox(
                        command = PcCompanionScript.RUN_GAMER_240_COMMAND,
                        onCopy = { copyText("Commande PC Gamer 240 FPS", PcCompanionScript.RUN_GAMER_240_COMMAND) },
                        testTag = "copy_run_gamer_command"
                    )
                }
            }

            // Complete Shareable Python Host Script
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
                                imageVector = Icons.Filled.Code,
                                contentDescription = null,
                                tint = PrismCrimson,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "prismvr_host.py (v3)",
                                style = MaterialTheme.typography.titleMedium,
                                color = InkPrimary
                            )
                        }
                        Text(
                            text = "DXGI • H.264 • 240 FPS",
                            style = MaterialTheme.typography.labelSmall,
                            color = PrismBlueBright
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    PrismPrimaryButton(
                        text = "Partager prismvr_host.py vers PC",
                        icon = Icons.Filled.Share,
                        onClick = { shareScriptToPc() },
                        testTag = "share_script_button"
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.06f))
                            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                            .clickable { copyText("Script prismvr_host.py", PcCompanionScript.PYTHON_SERVER_SCRIPT) }
                            .testTag("copy_script_button")
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = null,
                            tint = PrismVioletBright,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Copier tout le code Python",
                            style = MaterialTheme.typography.labelLarge,
                            color = InkPrimary
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(230.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(ObsidianVoid)
                            .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(16.dp))
                            .horizontalScroll(rememberScrollState())
                            .padding(14.dp)
                    ) {
                        Text(
                            text = PcCompanionScript.PYTHON_SERVER_SCRIPT,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFD5D2F5)
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun CopyableCommandBox(
    command: String,
    onCopy: () -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(ObsidianVoid)
            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(14.dp))
            .clickable(onClick = onCopy)
            .testTag(testTag)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Terminal,
                contentDescription = null,
                tint = PrismVioletBright,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = command,
                style = MaterialTheme.typography.labelSmall,
                color = PrismBlueBright
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Icon(
            imageVector = Icons.Filled.ContentCopy,
            contentDescription = "Copier la commande",
            tint = InkSecondary,
            modifier = Modifier.size(18.dp)
        )
    }
}
