package com.example.vr

import android.Manifest
import android.app.Activity
import android.content.pm.ActivityInfo
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.BackHand
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DirectionsWalk
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.RoundedCorner
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.ConnectionState
import com.example.data.CozySoundMode
import com.example.data.HandControlMode
import com.example.data.LocalVrApp
import com.example.data.ScreenBorderStyle
import com.example.data.ScreenLayoutMode
import com.example.data.StreamTelemetry
import com.example.data.TrackingHandSelection
import com.example.data.VrEnvironmentMode
import com.example.data.VrLightingPreset
import com.example.data.VrSettings
import com.example.data.WorkspaceFoldState
import com.example.stream.PcStreamClient
import com.example.ui.theme.ObsidianCard
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.PrismAmber
import com.example.ui.theme.PrismBlueBright
import com.example.ui.theme.PrismCrimson
import com.example.ui.theme.PrismEmerald
import com.example.ui.theme.PrismVioletBright
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow

@Composable
fun VrViewportScreen(
    settings: VrSettings,
    connectionState: ConnectionState,
    telemetry: StreamTelemetry,
    streamClient: PcStreamClient,
    joyConManager: JoyConControllerManager,
    recenterEvents: SharedFlow<Unit>,
    onUpdateSettings: (VrSettings) -> Unit,
    onRenderMetrics: (fps: Float, frameTimeMs: Float) -> Unit,
    onExitVr: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val haptics = LocalHapticFeedback.current

    val headTracker = remember(context) { VrHeadTracker(context) }
    val positionalTracker = remember(context, headTracker) { VrPositionalTracker(context, headTracker) }
    val handTracker = remember(context) { UltraWideHandTracker(context) }
    val screenInteraction = remember { SpatialScreenInteraction() }
    val roomPhysics = remember { InteractiveRoomPhysics() }
    val paintEngine = remember { VrPaintCanvasEngine() }
    val synthAudio = remember { VrSynthAudioEngine() }
    val localAppsEngine = remember(synthAudio) { VrLocalAppsEngine(synthAudio) }
    val widgetsEngine = remember(context) { SpatialWidgetsEngine(context) }
    val cozyAudio = remember { CozyAudioEngine() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val latestSettings by rememberUpdatedState(settings)
    val latestOnUpdateSettings by rememberUpdatedState(onUpdateSettings)
    val lastAppliedSurfaceHz = remember { IntArray(1) { -1 } }

    var foldState by remember { mutableStateOf(WorkspaceFoldState.UNFOLDED) }

    val renderer = remember(
        headTracker, positionalTracker, handTracker, joyConManager,
        screenInteraction, roomPhysics, paintEngine, localAppsEngine, widgetsEngine, streamClient
    ) {
        PrismVrRenderer(
            headTracker = headTracker,
            positionalTracker = positionalTracker,
            handTracker = handTracker,
            joyConManager = joyConManager,
            screenInteraction = screenInteraction,
            roomPhysics = roomPhysics,
            paintEngine = paintEngine,
            localAppsEngine = localAppsEngine,
            widgetsEngine = widgetsEngine,
            streamClient = streamClient,
            onRenderMetrics = onRenderMetrics
        )
    }

    val cameraStatus by handTracker.statusLabel.collectAsStateWithLifecycle()
    val joyConStatus by joyConManager.status.collectAsStateWithLifecycle()
    var liveHandSummary by remember { mutableStateOf("") }
    var hasCameraPerm by remember { mutableStateOf(handTracker.hasCameraPermission()) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPerm = granted
        if (granted && settings.handTrackingEnabled) {
            handTracker.start()
        }
    }

    // Sync settings synchronously to the 120Hz GL renderer without restarting Camera2 or Audio!
    SideEffect {
        renderer.settings = settings
    }

    LaunchedEffect(settings.cozySoundMode, settings.cozySoundVolume) {
        cozyAudio.update(
            mode = settings.cozySoundMode,
            volume = settings.cozySoundVolume,
            active = true
        )
    }

    LaunchedEffect(settings.handTrackingEnabled, hasCameraPerm) {
        if (settings.handTrackingEnabled) {
            if (hasCameraPerm) {
                handTracker.start()
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        } else {
            handTracker.stop()
        }
    }

    var controlsVisible by remember { mutableStateOf(true) }
    var quickTuneOpen by remember { mutableStateOf(false) }
    var lastInteractionMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(controlsVisible, quickTuneOpen, lastInteractionMs) {
        if (controlsVisible && !quickTuneOpen) {
            delay(4500L)
            controlsVisible = false
        }
    }

    LaunchedEffect(recenterEvents) {
        recenterEvents.collect {
            headTracker.recenter()
            positionalTracker.resetPosition()
            joyConManager.recenterAll()
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    LaunchedEffect(activity, settings.reverseLandscape) {
        activity?.requestedOrientation = if (settings.reverseLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
    }

    LaunchedEffect(activity, settings.targetRefreshHz) {
        val window = activity?.window ?: return@LaunchedEffect
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                activity.display
            } else {
                @Suppress("DEPRECATION")
                activity.windowManager.defaultDisplay
            }
            val supported = display?.supportedModes.orEmpty()
            val currentMode = display?.mode
            val sameRes = supported.filter {
                currentMode == null ||
                    (it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight)
            }
            val attrs = window.attributes
            // Critical for Samsung S23 Ultra LTPO: ALWAYS set preferredRefreshRate directly!
            attrs.preferredRefreshRate = settings.targetRefreshHz.toFloat()
            val nativeMatch = sameRes
                .filter { it.refreshRate >= settings.targetRefreshHz - 1f }
                .minByOrNull { kotlin.math.abs(it.refreshRate - settings.targetRefreshHz.toFloat()) }
            if (nativeMatch != null) {
                attrs.preferredDisplayModeId = nativeMatch.modeId
            }
            window.attributes = attrs
        }
    }

    DisposableEffect(activity) {
        headTracker.start()
        positionalTracker.start()
        joyConManager.refreshConnectedDevices()
        renderer.onHandHudSummary = { summary -> mainHandler.post { liveHandSummary = summary } }
        screenInteraction.onHandsFreeRecenter = {
            headTracker.recenter()
            positionalTracker.resetPosition()
            joyConManager.recenterAll()
        }
        widgetsEngine.onSelectLocalApp = { app ->
            mainHandler.post {
                val cur = latestSettings
                latestOnUpdateSettings(cur.copy(vrPaintEnabled = true, activeLocalApp = app))
            }
        }
        widgetsEngine.onCycleFoldState = { next ->
            screenInteraction.setFoldState(next)
            mainHandler.post { foldState = next }
        }
        widgetsEngine.onSelectLightingPreset = { preset ->
            mainHandler.post {
                latestOnUpdateSettings(latestSettings.copy(lightingPreset = preset))
            }
        }
        widgetsEngine.onToggleRain = {
            mainHandler.post {
                val cur = latestSettings
                latestOnUpdateSettings(cur.copy(windowRainEnabled = !cur.windowRainEnabled))
            }
        }
        widgetsEngine.onCycleCozySound = {
            mainHandler.post {
                val cur = latestSettings
                val modes = CozySoundMode.entries
                val next = modes[(modes.indexOf(cur.cozySoundMode) + 1) % modes.size]
                latestOnUpdateSettings(cur.copy(cozySoundMode = next))
            }
        }
        widgetsEngine.onResetObjects = {
            roomPhysics.resetAllObjects()
        }
        val window = activity?.window
        val prevOrientation = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        if (activity != null && window != null) {
            // Strictly locked landscape (never SENSOR_LANDSCAPE!) so tilting/turning never flips the screen
            activity.requestedOrientation = if (latestSettings.reverseLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

            val insetsController = WindowCompat.getInsetsController(window, window.decorView)
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
        }

        onDispose {
            renderer.onHandHudSummary = null
            screenInteraction.onHandsFreeRecenter = null
            widgetsEngine.onSelectLocalApp = null
            widgetsEngine.onCycleFoldState = null
            widgetsEngine.onSelectLightingPreset = null
            widgetsEngine.onToggleRain = null
            widgetsEngine.onCycleCozySound = null
            widgetsEngine.onResetObjects = null
            positionalTracker.stop()
            headTracker.stop()
            handTracker.destroy()
            cozyAudio.stop()
            synthAudio.stop()
            renderer.releaseResources()
            paintEngine.release()
            localAppsEngine.release()
            widgetsEngine.release()
            if (activity != null && window != null) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                activity.requestedOrientation = prevOrientation
                val insetsController = WindowCompat.getInsetsController(window, window.decorView)
                insetsController.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    BackHandler { onExitVr() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianVoid)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        controlsVisible = !controlsVisible
                        lastInteractionMs = System.currentTimeMillis()
                    },
                    onDoubleTap = {
                        headTracker.recenter()
                        positionalTracker.resetPosition()
                        joyConManager.recenterAll()
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                )
            }
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    headTracker.addManualDrag(
                        deltaYawRad = -dragAmount.x * 0.0022f,
                        deltaPitchRad = dragAmount.y * 0.0022f
                    )
                }
            }
    ) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .testTag("vr_gl_surface"),
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    setEGLContextClientVersion(3)
                    setEGLConfigChooser(8, 8, 8, 8, 16, 0)
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                    preserveEGLContextOnPause = true
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            applyHighRefreshRate(holder.surface, settings.targetRefreshHz.toFloat())
                        }
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                            applyHighRefreshRate(holder.surface, settings.targetRefreshHz.toFloat())
                        }
                        override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
                    })
                }
            },
            update = { view ->
                if (lastAppliedSurfaceHz[0] != settings.targetRefreshHz) {
                    view.holder.surface?.let { surface ->
                        if (surface.isValid) {
                            applyHighRefreshRate(surface, settings.targetRefreshHz.toFloat())
                            lastAppliedSurfaceHz[0] = settings.targetRefreshHz
                        }
                    }
                }
            }
        )

        if (settings.showHudTelemetry) {
            val isArmMode = settings.handControlMode == HandControlMode.JOYCON_ARM_TRACKING
            val anyJoyCon = isArmMode && (joyConStatus.leftConnected || joyConStatus.rightConnected)
            VrTelemetryBadge(
                connectionState = connectionState,
                telemetry = telemetry,
                envLabel = if (settings.vrPaintEnabled) "${settings.activeLocalApp.label} VR" else settings.environmentMode.label,
                handTrackingActive = (settings.handTrackingEnabled && hasCameraPerm) || isArmMode,
                cameraStatus = liveHandSummary.ifEmpty {
                    if (anyJoyCon) "${settings.activeTrackingPreset.shortBadge} • ${joyConStatus.summaryLabel}"
                    else if (isArmMode) settings.activeTrackingPreset.shortBadge
                    else "${settings.activeTrackingPreset.shortBadge} • $cameraStatus"
                },
                isStereo = settings.stereoEnabled,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
            )
        }

        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 18.dp, start = 16.dp, end = 16.dp)
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (quickTuneOpen) {
                    VrQuickTuneOverlay(
                        settings = settings,
                        foldState = foldState,
                        joyConSummary = joyConStatus.summaryLabel,
                        onUpdateSettings = {
                            onUpdateSettings(it)
                            lastInteractionMs = System.currentTimeMillis()
                        },
                        onCycleFoldState = {
                            val next = widgetsEngine.cycleFoldState()
                            screenInteraction.setFoldState(next)
                            foldState = next
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            lastInteractionMs = System.currentTimeMillis()
                        },
                        onRecenterJoyCons = {
                            joyConManager.recenterAll()
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            lastInteractionMs = System.currentTimeMillis()
                        },
                        onResetScreens = {
                            screenInteraction.resetPositions()
                            widgetsEngine.resetPositions()
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            lastInteractionMs = System.currentTimeMillis()
                        },
                        onResetObjects = {
                            roomPhysics.resetAllObjects()
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            lastInteractionMs = System.currentTimeMillis()
                        },
                        onPaintUndo = {
                            paintEngine.undo()
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            lastInteractionMs = System.currentTimeMillis()
                        },
                        onPaintClear = {
                            paintEngine.clearAll()
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            lastInteractionMs = System.currentTimeMillis()
                        },
                        onPaintToggleTheme = {
                            paintEngine.toggleTheme()
                            lastInteractionMs = System.currentTimeMillis()
                        }
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(28.dp))
                        .background(ObsidianCard.copy(alpha = 0.88f))
                        .border(
                            width = 1.dp,
                            brush = Brush.horizontalGradient(
                                listOf(PrismVioletBright, PrismCrimson, PrismBlueBright)
                            ),
                            shape = RoundedCornerShape(28.dp)
                        )
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = onExitVr,
                        modifier = Modifier.testTag("vr_exit_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.vr_exit_cd),
                            tint = Color.White
                        )
                    }

                    IconButton(
                        onClick = {
                            headTracker.recenter()
                            positionalTracker.resetPosition()
                            joyConManager.recenterAll()
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            lastInteractionMs = System.currentTimeMillis()
                        },
                        modifier = Modifier.testTag("vr_recenter_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CenterFocusStrong,
                            contentDescription = stringResource(R.string.vr_recenter_cd),
                            tint = PrismBlueBright
                        )
                    }

                    // Ultra-Wide Hand Tracking Toggle
                    IconButton(
                        onClick = {
                            val nextEnabled = !settings.handTrackingEnabled
                            onUpdateSettings(settings.copy(handTrackingEnabled = nextEnabled))
                            if (nextEnabled && !hasCameraPerm) {
                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            }
                            lastInteractionMs = System.currentTimeMillis()
                        },
                        modifier = Modifier.testTag("vr_toggle_hand_tracking_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.BackHand,
                            contentDescription = "Activer ou couper le suivi des mains grand-angle",
                            tint = if (settings.handTrackingEnabled && hasCameraPerm) {
                                Color(0xFF38F2E6)
                            } else {
                                Color.Gray
                            }
                        )
                    }

                    // Origami Unfold / Compact / Fold Workspace Toggle
                    IconButton(
                        onClick = {
                            val next = widgetsEngine.cycleFoldState()
                            screenInteraction.setFoldState(next)
                            foldState = next
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            lastInteractionMs = System.currentTimeMillis()
                        },
                        modifier = Modifier.testTag("vr_toggle_fold_button")
                    ) {
                        Icon(
                            imageVector = if (foldState == WorkspaceFoldState.FOLDED) {
                                Icons.Filled.UnfoldMore
                            } else {
                                Icons.Filled.UnfoldLess
                            },
                            contentDescription = "Déplier ou replier les écrans et widgets 3D",
                            tint = if (foldState == WorkspaceFoldState.UNFOLDED) Color(0xFF38F2E6) else PrismAmber
                        )
                    }

                    // Standalone VR Local Apps Toggle (Sans PC)
                    IconButton(
                        onClick = {
                            onUpdateSettings(settings.copy(vrPaintEnabled = !settings.vrPaintEnabled))
                            lastInteractionMs = System.currentTimeMillis()
                        },
                        modifier = Modifier.testTag("vr_toggle_paint_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Brush,
                            contentDescription = "Activer ou masquer les applis locales VR",
                            tint = if (settings.vrPaintEnabled) PrismAmber else Color.Gray
                        )
                    }

                    IconButton(
                        onClick = {
                            val nextEnv = when (settings.environmentMode) {
                                VrEnvironmentMode.LOFT_AURORA -> VrEnvironmentMode.CHALET_PLUIE
                                VrEnvironmentMode.CHALET_PLUIE -> VrEnvironmentMode.COSMIC_PRISM
                                VrEnvironmentMode.COSMIC_PRISM -> VrEnvironmentMode.LOFT_AURORA
                            }
                            onUpdateSettings(settings.copy(environmentMode = nextEnv))
                            lastInteractionMs = System.currentTimeMillis()
                        },
                        modifier = Modifier.testTag("vr_cycle_env_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Home,
                            contentDescription = "Changer d'environnement 3D cosy",
                            tint = PrismAmber
                        )
                    }

                    IconButton(
                        onClick = {
                            val nextSound = if (settings.cozySoundMode == CozySoundMode.OFF) {
                                CozySoundMode.RAIN_AND_FIRE
                            } else {
                                CozySoundMode.OFF
                            }
                            onUpdateSettings(settings.copy(cozySoundMode = nextSound))
                            lastInteractionMs = System.currentTimeMillis()
                        },
                        modifier = Modifier.testTag("vr_toggle_sound_button")
                    ) {
                        Icon(
                            imageVector = if (settings.cozySoundMode == CozySoundMode.OFF) {
                                Icons.Filled.VolumeOff
                            } else {
                                Icons.Filled.VolumeUp
                            },
                            contentDescription = "Activer ou couper le son cosy",
                            tint = if (settings.cozySoundMode == CozySoundMode.OFF) Color.Gray else PrismEmerald
                        )
                    }

                    IconButton(
                        onClick = {
                            onUpdateSettings(settings.copy(stereoEnabled = !settings.stereoEnabled))
                            lastInteractionMs = System.currentTimeMillis()
                        },
                        modifier = Modifier.testTag("vr_toggle_stereo_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ViewInAr,
                            contentDescription = stringResource(R.string.vr_toggle_stereo_cd),
                            tint = if (settings.stereoEnabled) PrismVioletBright else Color.Gray
                        )
                    }

                    IconButton(
                        onClick = {
                            val nextLayout = when (settings.layoutMode) {
                                ScreenLayoutMode.SINGLE_CINEMA -> ScreenLayoutMode.DUAL_STUDIO
                                ScreenLayoutMode.DUAL_STUDIO -> ScreenLayoutMode.TRIPLE_COCKPIT
                                ScreenLayoutMode.TRIPLE_COCKPIT -> ScreenLayoutMode.SINGLE_CINEMA
                            }
                            screenInteraction.resetPositions()
                            onUpdateSettings(settings.copy(layoutMode = nextLayout))
                            lastInteractionMs = System.currentTimeMillis()
                        },
                        modifier = Modifier.testTag("vr_cycle_layout_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.GridView,
                            contentDescription = "Changer disposition écrans",
                            tint = PrismCrimson
                        )
                    }

                    IconButton(
                        onClick = {
                            quickTuneOpen = !quickTuneOpen
                            lastInteractionMs = System.currentTimeMillis()
                        },
                        modifier = Modifier.testTag("vr_quick_tune_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = stringResource(R.string.vr_settings_cd),
                            tint = if (quickTuneOpen) PrismVioletBright else Color.White
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VrTelemetryBadge(
    connectionState: ConnectionState,
    telemetry: StreamTelemetry,
    envLabel: String,
    handTrackingActive: Boolean,
    cameraStatus: String,
    isStereo: Boolean,
    modifier: Modifier = Modifier
) {
    val (statusLabel, dotColor) = when (connectionState) {
        is ConnectionState.Connected -> {
            val streamTag = if (telemetry.streamFps > 0.5f) {
                "PC ${telemetry.streamFps.toInt()}fps • ${telemetry.latencyMs}ms"
            } else {
                "PC connecté • attente image…"
            }
            streamTag to PrismEmerald
        }
        is ConnectionState.Connecting -> "Connexion ${connectionState.target}…" to PrismBlueBright
        is ConnectionState.CalibrationMode -> envLabel to PrismAmber
        is ConnectionState.Error -> connectionState.message to PrismCrimson
        ConnectionState.Disconnected -> envLabel to PrismVioletBright
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(ObsidianVoid.copy(alpha = 0.72f))
            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(50))
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = statusLabel,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White
        )
        if (handTrackingActive) {
            Text("•", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.4f))
            Icon(
                imageVector = Icons.Filled.BackHand,
                contentDescription = null,
                tint = Color(0xFF38F2E6),
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = cameraStatus,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF38F2E6)
            )
        }
        Text("•", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.4f))
        Icon(
            imageVector = Icons.Filled.Speed,
            contentDescription = null,
            tint = PrismBlueBright,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = "${telemetry.renderFps.toInt().coerceAtLeast(1)} Hz",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = PrismBlueBright
        )
        Text(
            text = if (isStereo) "VR" else "MONO",
            style = MaterialTheme.typography.labelSmall,
            color = PrismCrimson
        )
    }
}

@Composable
private fun VrQuickTuneOverlay(
    settings: VrSettings,
    foldState: WorkspaceFoldState,
    joyConSummary: String,
    onUpdateSettings: (VrSettings) -> Unit,
    onCycleFoldState: () -> Unit,
    onRecenterJoyCons: () -> Unit,
    onResetScreens: () -> Unit,
    onResetObjects: () -> Unit,
    onPaintUndo: () -> Unit,
    onPaintClear: () -> Unit,
    onPaintToggleTheme: () -> Unit
) {
    val isHandOnly = settings.handControlMode == HandControlMode.HAND_TRACKING
    val isJoyConArm = settings.handControlMode == HandControlMode.JOYCON_ARM_TRACKING

    Column(
        modifier = Modifier
            .widthIn(max = 520.dp)
            .heightIn(max = 310.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(ObsidianCard.copy(alpha = 0.94f))
            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(22.dp))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // 1. Offline Local VR Apps Quick Switcher (Paint, Synthé, Calc, Notes, Focus, Arcade)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            LocalVrApp.entries.forEach { app ->
                val selected = settings.vrPaintEnabled && settings.activeLocalApp == app
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (selected) PrismVioletBright.copy(alpha = 0.34f)
                            else Color.White.copy(alpha = 0.06f)
                        )
                        .border(
                            width = if (selected) 1.3.dp else 0.8.dp,
                            color = if (selected) Color(0xFF38F2E6) else Color.White.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(10.dp)
                        )
                        .clickable {
                            onUpdateSettings(settings.copy(vrPaintEnabled = true, activeLocalApp = app))
                        }
                        .testTag("vr_local_app_${app.name.lowercase()}")
                        .padding(vertical = 7.dp, horizontal = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = app.shortLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (selected) Color.White else Color.White.copy(alpha = 0.72f),
                        maxLines = 1
                    )
                }
            }
        }

        // 2. Lighting Mood Selector + Widgets & Fold Quick Strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            VrLightingPreset.entries.forEach { preset ->
                val selected = settings.lightingPreset == preset
                val accent = when (preset) {
                    VrLightingPreset.COZY_HEARTH -> PrismAmber
                    VrLightingPreset.AURORA_CYBER -> PrismVioletBright
                    VrLightingPreset.CINEMA_DARK -> PrismBlueBright
                    VrLightingPreset.GOLDEN_HOUR -> Color(0xFFFF7A3D)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selected) accent.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.06f))
                        .border(
                            width = if (selected) 1.3.dp else 0.8.dp,
                            color = if (selected) accent else Color.White.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(10.dp)
                        )
                        .clickable { onUpdateSettings(settings.copy(lightingPreset = preset)) }
                        .testTag("vr_lighting_${preset.name.lowercase()}")
                        .padding(vertical = 7.dp, horizontal = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = preset.shortLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        maxLines = 1
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (settings.widgetsVisible) Color(0xFF38F2E6).copy(alpha = 0.18f) else Color.White.copy(alpha = 0.06f))
                    .clickable { onUpdateSettings(settings.copy(widgetsVisible = !settings.widgetsVisible)) }
                    .testTag("vr_toggle_widgets_button")
                    .padding(horizontal = 8.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Widgets,
                    contentDescription = null,
                    tint = if (settings.widgetsVisible) Color(0xFF38F2E6) else Color.Gray,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (settings.widgetsVisible) "Widgets ON" else "Widgets OFF",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    maxLines = 1
                )
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(PrismAmber.copy(alpha = 0.18f))
                    .clickable(onClick = onCycleFoldState)
                    .testTag("vr_cycle_fold_overlay_button")
                    .padding(horizontal = 8.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = if (foldState == WorkspaceFoldState.FOLDED) Icons.Filled.UnfoldMore else Icons.Filled.UnfoldLess,
                    contentDescription = null,
                    tint = PrismAmber,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Dépli : ${foldState.label}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    maxLines = 1
                )
            }

            Row(
                modifier = Modifier
                    .weight(0.9f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (settings.volumetricRaysEnabled) PrismVioletBright.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.06f))
                    .clickable { onUpdateSettings(settings.copy(volumetricRaysEnabled = !settings.volumetricRaysEnabled)) }
                    .testTag("vr_toggle_rays_button")
                    .padding(horizontal = 8.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.WbSunny,
                    contentDescription = null,
                    tint = if (settings.volumetricRaysEnabled) PrismAmber else Color.Gray,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (settings.volumetricRaysEnabled) "Rayons" else "Sans ray.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    maxLines = 1
                )
            }
        }

        // Explicit 6-Mode Control Selector: (Hand / Joy-Con) × (Main gauche / Main droite / Deux mains)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (isHandOnly) Color(0xFF38F2E6).copy(alpha = 0.22f)
                        else Color.White.copy(alpha = 0.06f)
                    )
                    .border(
                        width = if (isHandOnly) 1.4.dp else 1.dp,
                        color = if (isHandOnly) Color(0xFF38F2E6) else Color.White.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(12.dp)
                    )
                    .clickable {
                        onUpdateSettings(
                            settings.copy(
                                handControlMode = HandControlMode.HAND_TRACKING,
                                joyConHybridEnabled = false,
                                handTrackingEnabled = true
                            )
                        )
                    }
                    .testTag("vr_mode_hand_tracking")
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.BackHand,
                    contentDescription = null,
                    tint = if (isHandOnly) Color(0xFF38F2E6) else Color.White.copy(alpha = 0.65f),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Hand Tracking",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    maxLines = 1
                )
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (isJoyConArm) PrismAmber.copy(alpha = 0.24f)
                        else Color.White.copy(alpha = 0.06f)
                    )
                    .border(
                        width = if (isJoyConArm) 1.4.dp else 1.dp,
                        color = if (isJoyConArm) PrismAmber else Color.White.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(12.dp)
                    )
                    .clickable {
                        onUpdateSettings(
                            settings.copy(
                                handControlMode = HandControlMode.JOYCON_ARM_TRACKING,
                                joyConHybridEnabled = true,
                                handTrackingEnabled = true
                            )
                        )
                    }
                    .testTag("vr_mode_joycon_arm")
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.SportsEsports,
                    contentDescription = null,
                    tint = if (isJoyConArm) PrismAmber else Color.White.copy(alpha = 0.65f),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Joy-Con 6DoF",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    maxLines = 1
                )
            }
        }

        // 3-Way Hand Selection (Main gauche / Main droite / Deux mains) -> completes all 6 modes in-VR
        val activeAccent = if (isJoyConArm) PrismAmber else Color(0xFF38F2E6)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TrackingHandSelection.entries.forEach { sel ->
                val isSelected = settings.trackingHandSelection == sel
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (isSelected) activeAccent.copy(alpha = 0.24f)
                            else Color.White.copy(alpha = 0.05f)
                        )
                        .border(
                            width = if (isSelected) 1.3.dp else 1.dp,
                            color = if (isSelected) activeAccent else Color.White.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(10.dp)
                        )
                        .clickable {
                            onUpdateSettings(settings.copy(trackingHandSelection = sel))
                        }
                        .testTag("vr_hand_sel_${sel.name.lowercase()}")
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = sel.label,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = if (isSelected) Color.White else Color.White.copy(alpha = 0.72f),
                        maxLines = 1
                    )
                }
            }
        }

        if (settings.vrPaintEnabled && settings.activeLocalApp == LocalVrApp.PAINT) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(PrismVioletBright.copy(alpha = 0.18f))
                        .clickable(onClick = onPaintUndo)
                        .testTag("vr_paint_undo_button")
                        .padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Undo,
                        contentDescription = null,
                        tint = PrismVioletBright,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Annuler", style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1)
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .clickable(onClick = onPaintToggleTheme)
                        .testTag("vr_paint_theme_button")
                        .padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Brush,
                        contentDescription = null,
                        tint = Color(0xFF38F2E6),
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Fond Toile", style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1)
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(PrismCrimson.copy(alpha = 0.20f))
                        .clickable(onClick = onPaintClear)
                        .testTag("vr_paint_clear_button")
                        .padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteSweep,
                        contentDescription = null,
                        tint = PrismCrimson,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Effacer", style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1)
                }
            }
        }

        if (isJoyConArm) {
            QuickSliderRow(
                label = "Mix Gyro Joy-Con",
                valueLabel = "${(settings.joyConOrientationWeight * 100).toInt()}%",
                value = settings.joyConOrientationWeight,
                range = 0f..1f,
                onChange = { onUpdateSettings(settings.copy(joyConOrientationWeight = it)) }
            )
            QuickSliderRow(
                label = "Lissage Mains/JC",
                valueLabel = "${(settings.joyConSmoothing * 100).toInt()}%",
                value = settings.joyConSmoothing,
                range = 0.05f..0.75f,
                onChange = { onUpdateSettings(settings.copy(joyConSmoothing = it)) }
            )
        }
        QuickSliderRow(
            label = "IPD Lentilles",
            valueLabel = "${"%.1f".format(settings.ipdMm)} mm",
            value = settings.ipdMm,
            range = 54f..74f,
            onChange = { onUpdateSettings(settings.copy(ipdMm = it)) }
        )
        QuickSliderRow(
            label = "Chaleur Lampes/Feu",
            valueLabel = "${(settings.cozyWarmth * 100).toInt()}%",
            value = settings.cozyWarmth,
            range = 0.15f..1.35f,
            onChange = { onUpdateSettings(settings.copy(cozyWarmth = it)) }
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF38F2E6).copy(alpha = 0.16f))
                    .clickable(onClick = onRecenterJoyCons)
                    .testTag("vr_recenter_joycon_button")
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.CenterFocusStrong,
                    contentDescription = null,
                    tint = Color(0xFF38F2E6),
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = "Calibrer $joyConSummary".take(28),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    maxLines = 1
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .clickable(onClick = onResetScreens)
                    .testTag("vr_reset_screens_button")
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.RestartAlt,
                    contentDescription = null,
                    tint = Color(0xFF38F2E6),
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Réinit. écrans",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    maxLines = 1
                )
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(PrismAmber.copy(alpha = 0.16f))
                    .clickable(onClick = onResetObjects)
                    .testTag("vr_reset_objects_button")
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.RestartAlt,
                    contentDescription = null,
                    tint = PrismAmber,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Réinit. objets",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    maxLines = 1
                )
            }

            Row(
                modifier = Modifier
                    .weight(0.9f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (settings.reverseLandscape) PrismVioletBright.copy(alpha = 0.25f)
                        else Color.White.copy(alpha = 0.08f)
                    )
                    .clickable {
                        onUpdateSettings(settings.copy(reverseLandscape = !settings.reverseLandscape))
                    }
                    .testTag("vr_flip_landscape_button")
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.ScreenRotation,
                    contentDescription = null,
                    tint = PrismAmber,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (settings.reverseLandscape) "180°" else "0°",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    maxLines = 1
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .clickable {
                        val styles = ScreenBorderStyle.entries
                        val next = styles[(styles.indexOf(settings.borderStyle) + 1) % styles.size]
                        onUpdateSettings(settings.copy(borderStyle = next))
                    }
                    .testTag("vr_cycle_border_style_button")
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.RoundedCorner,
                    contentDescription = null,
                    tint = PrismVioletBright,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = "Bord : ${settings.borderStyle.label}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White
                )
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (settings.positionalTracking6DoF) PrismEmerald.copy(alpha = 0.24f)
                        else Color.White.copy(alpha = 0.08f)
                    )
                    .clickable {
                        onUpdateSettings(settings.copy(positionalTracking6DoF = !settings.positionalTracking6DoF))
                    }
                    .testTag("vr_toggle_6dof_button")
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.DirectionsWalk,
                    contentDescription = null,
                    tint = if (settings.positionalTracking6DoF) PrismEmerald else Color.Gray,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = if (settings.positionalTracking6DoF) "6DoF Marche ON" else "6DoF Fixe",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White
                )
            }
        }
    }
}

@Composable
private fun QuickSliderRow(
    label: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = Color.White,
            modifier = Modifier.width(138.dp)
        )
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = PrismAmber,
                activeTrackColor = PrismVioletBright,
                inactiveTrackColor = Color.White.copy(alpha = 0.16f)
            )
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = valueLabel,
            style = MaterialTheme.typography.labelSmall,
            color = PrismBlueBright,
            modifier = Modifier.width(52.dp)
        )
    }
}

private fun applyHighRefreshRate(surface: Surface, targetHz: Float) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        runCatching {
            // FRAME_RATE_COMPATIBILITY_DEFAULT prevents SurfaceFlinger from dropping LTPO to 60Hz when Camera2 is active
            surface.setFrameRate(
                targetHz,
                Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                Surface.CHANGE_FRAME_RATE_ALWAYS
            )
        }
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        runCatching {
            surface.setFrameRate(
                targetHz,
                Surface.FRAME_RATE_COMPATIBILITY_DEFAULT
            )
        }
    }
}
