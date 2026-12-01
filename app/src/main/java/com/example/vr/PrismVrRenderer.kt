package com.example.vr

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Process
import android.view.Surface
import com.example.data.HandControlMode
import com.example.data.LocalVrApp
import com.example.data.VrEnvironmentMode
import com.example.data.VrSettings
import com.example.stream.PcStreamClient
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.sin

class PrismVrRenderer(
    private val headTracker: VrHeadTracker,
    private val positionalTracker: VrPositionalTracker,
    private val handTracker: UltraWideHandTracker,
    private val joyConManager: JoyConControllerManager,
    private val screenInteraction: SpatialScreenInteraction,
    private val roomPhysics: InteractiveRoomPhysics,
    private val paintEngine: VrPaintCanvasEngine,
    private val localAppsEngine: VrLocalAppsEngine,
    private val widgetsEngine: SpatialWidgetsEngine,
    private val streamClient: PcStreamClient,
    private val onRenderMetrics: (fps: Float, frameTimeMs: Float) -> Unit
) : GLSurfaceView.Renderer {

    private val hybridFusionEngine = HybridHandFusionEngine()

    @Volatile
    var settings: VrSettings = VrSettings()

    @Volatile
    var onHandHudSummary: ((String) -> Unit)? = null
    private var lastHandHudSummary: String = ""
    private var lastHandHudUpdateNs: Long = 0L

    // Shader programs
    private var auroraProgram = 0
    private var roomProgram = 0
    private var rainWindowProgram = 0
    private var volumetricRaysProgram = 0
    private var particlesProgram = 0
    private var handProgram = 0
    private var screen2dProgram = 0
    private var screenOesProgram = 0
    private var widgetProgram = 0
    private var distortionProgram = 0

    // Geometry meshes
    private lateinit var skyboxMesh: GlMesh
    private lateinit var cozyRoomMesh: RoomGlMesh
    private val propMeshes = LinkedHashMap<InteractivePropType, RoomGlMesh>()
    private lateinit var rainWindowMesh: GlMesh
    private lateinit var volumetricRaysMesh: GlMesh
    private lateinit var particlesBuffer: FloatBuffer
    private var particlesCount = 0
    private lateinit var screenMesh: GlMesh
    private lateinit var widgetMeshes: Array<GlMesh>
    private lateinit var quadMesh: GlMesh
    private var builtCurvature = -1f

    // Real 3D rigged anatomical hand renderer (21 live MediaPipe landmarks)
    private val riggedHandRenderer = VrRiggedHandRenderer()

    // Offscreen FBO for stereo barrel distortion
    private var fboId = 0
    private var fboColorTex = 0
    private var fboDepthRb = 0
    private var surfaceWidth = 1
    private var surfaceHeight = 1

    // Monitor textures (2D for MJPEG multi-monitor + OES for Hardware H.264)
    private val monitorTexIds = IntArray(3)
    private val uploadedVersions = LongArray(3)
    private val monitorHasTexture = BooleanArray(3)
    private val monitorTexW = IntArray(3)
    private val monitorTexH = IntArray(3)
    private var oesTexId = 0
    private var paintTexId = 0
    private var uploadedPaintVersion = -1L
    private var paintHasTexture = false

    // Offline Local VR Apps textures (Center Main + Left/Right Side Companion Apps)
    private var localMainTexId = 0
    private var localLeftTexId = 0
    private var localRightTexId = 0
    private var uploadedLocalMainVersion = -1L
    private var uploadedLocalLeftVersion = -1L
    private var uploadedLocalRightVersion = -1L
    private var localMainHasTex = false
    private var localLeftHasTex = false
    private var localRightHasTex = false

    private var videoSurfaceTexture: SurfaceTexture? = null
    private var videoSurface: Surface? = null
    @Volatile
    private var hasNewOesFrame = false

    // Reusable matrices & 6DoF camera position scratch (zero GC allocations at 120Hz)
    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val vpMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val identityMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val propModelMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)
    private val headWorldPos = FloatArray(3)

    // Timing & 120Hz frame telemetry
    private var startTimeNs = 0L
    private var lastFrameNs = 0L
    private var fpsWindowStartNs = 0L
    private var fpsFrameCount = 0
    private var lastPoseSendNs = 0L

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)

        GLES30.glClearColor(0.02f, 0.015f, 0.04f, 1.0f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        auroraProgram = createProgram(VrShaders.AURORA_VERTEX_SHADER, VrShaders.AURORA_FRAGMENT_SHADER)
        roomProgram = createProgram(VrShaders.ROOM_VERTEX_SHADER, VrShaders.ROOM_FRAGMENT_SHADER)
        rainWindowProgram = createProgram(VrShaders.RAIN_WINDOW_VERTEX_SHADER, VrShaders.RAIN_WINDOW_FRAGMENT_SHADER)
        volumetricRaysProgram = createProgram(VrShaders.VOLUMETRIC_RAYS_VERTEX_SHADER, VrShaders.VOLUMETRIC_RAYS_FRAGMENT_SHADER)
        particlesProgram = createProgram(VrShaders.PARTICLES_VERTEX_SHADER, VrShaders.PARTICLES_FRAGMENT_SHADER)
        handProgram = createProgram(VrShaders.HAND_VERTEX_SHADER, VrShaders.HAND_FRAGMENT_SHADER)
        riggedHandRenderer.init(handProgram)
        screen2dProgram = createProgram(VrShaders.SCREEN_VERTEX_SHADER, VrShaders.SCREEN_FRAGMENT_SHADER_2D)
        screenOesProgram = createProgram(VrShaders.SCREEN_VERTEX_SHADER, VrShaders.SCREEN_FRAGMENT_SHADER_OES)
        widgetProgram = createProgram(VrShaders.WIDGET_VERTEX_SHADER, VrShaders.WIDGET_FRAGMENT_SHADER)
        distortionProgram = createProgram(VrShaders.DISTORTION_VERTEX_SHADER, VrShaders.DISTORTION_FRAGMENT_SHADER)

        skyboxMesh = VrGeometry.createSkyboxSphere()
        cozyRoomMesh = VrEnvironmentGeometry.createCozyLoftRoomMesh()
        propMeshes.clear()
        for (propType in InteractivePropType.entries) {
            propMeshes[propType] = VrEnvironmentGeometry.createInteractivePropMesh(propType)
        }
        rainWindowMesh = VrEnvironmentGeometry.createPanoramicRainWindowMesh()
        volumetricRaysMesh = VrEnvironmentGeometry.createVolumetricLightShaftsMesh()
        val (pBuf, pCount) = VrEnvironmentGeometry.createCozyParticlesBuffer()
        particlesBuffer = pBuf
        particlesCount = pCount

        // Slightly curved frosted-glass widget meshes (1.12x accounts for outer glow padding in WIDGET_FRAGMENT_SHADER)
        widgetMeshes = Array(widgetsEngine.widgets.size) { idx ->
            val id = widgetsEngine.widgets[idx].id
            VrGeometry.createCurvedScreenMesh(
                widthMeters = id.widthMeters * 1.12f,
                heightMeters = id.heightMeters * 1.12f,
                curvature = 0.14f,
                cols = 16,
                rows = 4
            )
        }

        quadMesh = VrGeometry.createFullscreenQuad()
        rebuildScreenMeshIfNeeded(settings.screenCurvature)

        initMonitorTextures()
        initPaintTexture()
        initLocalAppsTextures()
        initWidgetTextures()
        initOesVideoTexture()

        val now = System.nanoTime()
        startTimeNs = now
        lastFrameNs = now
        fpsWindowStartNs = now
        fpsFrameCount = 0
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        setupOffscreenFbo(surfaceWidth, surfaceHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        val nowNs = System.nanoTime()
        val dtMs = ((nowNs - lastFrameNs) / 1_000_000.0).toFloat().coerceIn(0.1f, 100f)
        lastFrameNs = nowNs

        val cfg = settings
        headTracker.isEnabled = cfg.headTrackingEnabled
        headTracker.sensitivity = cfg.headSensitivity
        headTracker.reverseLandscape = cfg.reverseLandscape
        positionalTracker.isEnabled = cfg.positionalTracking6DoF && cfg.headTrackingEnabled
        positionalTracker.reverseLandscape = cfg.reverseLandscape
        handTracker.reverseLandscape = cfg.reverseLandscape
        handTracker.activeHandSelection = cfg.trackingHandSelection
        val joyConSpatialActive = cfg.handControlMode == HandControlMode.JOYCON_ARM_TRACKING && cfg.joyConHybridEnabled
        handTracker.joyConVisualTrackingActive = joyConSpatialActive

        // Sample smooth 6DoF room-scale camera position before computing View matrix
        positionalTracker.samplePosition(headWorldPos)
        headTracker.setHeadPosition(headWorldPos[0], headWorldPos[1], headWorldPos[2])

        rebuildScreenMeshIfNeeded(cfg.screenCurvature)
        uploadPendingStreamFrames()

        val elapsedSec = ((nowNs - startTimeNs) / 1_000_000_000.0).toFloat()
        val isCozyRoom = cfg.environmentMode != VrEnvironmentMode.COSMIC_PRISM

        // Refresh center head pose once before updating 120Hz hybrid Joy-Con + Hand Tracking fusion
        headTracker.getHeadViewMatrix(viewMatrix, 0f)
        val rawHandFrame = if (cfg.handTrackingEnabled) {
            handTracker.sampleAtRenderHz(nowNs)
        } else {
            HandTrackingFrame()
        }
        val handFrame = hybridFusionEngine.fuse(nowNs, cfg, rawHandFrame, joyConManager)
        if (joyConSpatialActive) {
            handTracker.updateJoyConOrientationHints(
                handFrame.leftHand.joyConQw,
                handFrame.leftHand.joyConQx,
                handFrame.leftHand.joyConQy,
                handFrame.leftHand.joyConQz,
                handFrame.rightHand.joyConQw,
                handFrame.rightHand.joyConQx,
                handFrame.rightHand.joyConQy,
                handFrame.rightHand.joyConQz
            )
        }
        val dtSec = (dtMs / 1000f).coerceIn(0.001f, 0.045f)
        val isLocalAppsActive = cfg.vrPaintEnabled && !streamClient.hasAnyLiveMonitor() && !streamClient.isOesVideoActive()

        // 1. Update 120Hz interactive room objects (grab, move, throw, bounce) first
        if (isCozyRoom) {
            roomPhysics.update(
                dtSec = dtSec,
                nowNs = nowNs,
                settings = cfg,
                handFrame = handFrame,
                headTracker = headTracker,
                joyConManager = joyConManager
            )
        }
        val leftObjBusy = isCozyRoom && roomPhysics.isHandBusyWithObject(isRight = false)
        val rightObjBusy = isCozyRoom && roomPhysics.isHandBusyWithObject(isRight = true)

        // 2. Update 6 Floating Spatial Widgets (origami spring unfold, 3D grab, live click controls)
        widgetsEngine.update(
            dtSec = dtSec,
            nowNs = nowNs,
            settings = cfg,
            handFrame = handFrame,
            headTracker = headTracker,
            joyConManager = joyConManager,
            leftBusyWithObject = leftObjBusy,
            rightBusyWithObject = rightObjBusy,
            screenGrabbed = screenInteraction.grabbedMonitorIndex >= 0
        )

        // 3. Update curved floating screens (spring unfold, velocity banking tilt, 3-axis grab & push/pull)
        screenInteraction.update(
            settings = cfg,
            isCozyRoom = isCozyRoom,
            handFrame = handFrame,
            headTracker = headTracker,
            joyConManager = joyConManager,
            leftBusyWithObject = leftObjBusy || widgetsEngine.isHandBusyWithWidget(isRight = false),
            rightBusyWithObject = rightObjBusy || widgetsEngine.isHandBusyWithWidget(isRight = true),
            interactiveAppsActive = isLocalAppsActive
        )

        // 4. Feed active VR hand / Joy-Con ray into standalone Local VR Apps (Paint, Synth, Calc, Notes, Focus, Arcade)
        if (isLocalAppsActive) {
            val hit = screenInteraction.latestHit
            val rightFree = handFrame.rightHand.isDetected && !rightObjBusy && !widgetsEngine.isHandBusyWithWidget(isRight = true)
            val leftFree = handFrame.leftHand.isDetected && !leftObjBusy && !widgetsEngine.isHandBusyWithWidget(isRight = false)
            val activeHand = when {
                rightFree -> handFrame.rightHand
                leftFree -> handFrame.leftHand
                else -> null
            }
            val validContentHit = activeHand != null &&
                !hit.isOnBorder &&
                screenInteraction.grabbedMonitorIndex < 0 &&
                hit.hitContentU in 0f..1f &&
                hit.hitContentV in 0f..1f
            val pressingContent = validContentHit && activeHand.isSelecting

            val mainHover = validContentHit && hit.monitorIndex == 0
            val leftHover = validContentHit && hit.monitorIndex == 1
            val rightHover = validContentHit && hit.monitorIndex == 2

            if (cfg.activeLocalApp == LocalVrApp.PAINT) {
                paintEngine.onPointerUpdate(
                    u = hit.hitContentU,
                    v = hit.hitContentV,
                    isHovering = mainHover,
                    isPressed = mainHover && pressingContent
                )
                uploadPaintTextureIfDirty()
            }

            localAppsEngine.updateFrame(
                dtSec = dtSec,
                mainApp = cfg.activeLocalApp,
                mainHitU = hit.hitContentU, mainHitV = hit.hitContentV,
                mainHover = mainHover, mainPressed = mainHover && pressingContent,
                leftHitU = hit.hitContentU, leftHitV = hit.hitContentV,
                leftHover = leftHover, leftPressed = leftHover && pressingContent,
                rightHitU = hit.hitContentU, rightHitV = hit.hitContentV,
                rightHover = rightHover, rightPressed = rightHover && pressingContent
            )
            uploadLocalAppTexturesIfDirty()
        }

        uploadWidgetTexturesIfDirty()

        val liveSummary = when {
            isCozyRoom && roomPhysics.activeHudLabel.isNotEmpty() -> roomPhysics.activeHudLabel
            widgetsEngine.activeHudLabel.isNotEmpty() -> widgetsEngine.activeHudLabel
            screenInteraction.activeHudLabel.isNotEmpty() -> screenInteraction.activeHudLabel
            isLocalAppsActive && cfg.activeLocalApp == LocalVrApp.PAINT && paintEngine.state.isDrawingNow ->
                "Paint VR • ${paintEngine.state.activeTool.labelFr}"
            isLocalAppsActive -> "${cfg.activeLocalApp.label} VR • ${cfg.lightingPreset.shortLabel}"
            else -> handFrame.hudSummary
        }
        if (nowNs - lastHandHudUpdateNs > 90_000_000L && liveSummary != lastHandHudSummary) {
            lastHandHudSummary = liveSummary
            lastHandHudUpdateNs = nowNs
            onHandHudSummary?.invoke(liveSummary)
        }

        // 1. Render 3D scene (Left & Right eyes or Mono) into offscreen FBO
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        if (cfg.stereoEnabled) {
            val halfW = surfaceWidth / 2
            val eyeAspect = halfW.toFloat() / surfaceHeight.toFloat().coerceAtLeast(1f)
            val halfIpdMeters = (cfg.ipdMm / 2000f)

            GLES30.glViewport(0, 0, halfW, surfaceHeight)
            renderEyeScene(eyeAspect, -halfIpdMeters, elapsedSec, cfg, handFrame)

            GLES30.glViewport(halfW, 0, surfaceWidth - halfW, surfaceHeight)
            renderEyeScene(eyeAspect, halfIpdMeters, elapsedSec, cfg, handFrame)
        } else {
            val fullAspect = surfaceWidth.toFloat() / surfaceHeight.toFloat().coerceAtLeast(1f)
            GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
            renderEyeScene(fullAspect, 0f, elapsedSec, cfg, handFrame)
        }

        // 2. Post-process FBO -> Display with Brown-Conrady Cardboard Barrel Distortion
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        drawDistortionPass(cfg)

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)

        // Update 120Hz FPS telemetry
        fpsFrameCount++
        val windowSec = (nowNs - fpsWindowStartNs) / 1_000_000_000.0
        if (windowSec >= 0.35) {
            val measuredFps = (fpsFrameCount / windowSec).toFloat()
            widgetsEngine.pushRenderFps(measuredFps)
            onRenderMetrics(measuredFps, dtMs)
            fpsFrameCount = 0
            fpsWindowStartNs = nowNs
        }

        if (nowNs - lastPoseSendNs > 16_600_000L && streamClient.hasAnyLiveMonitor()) {
            lastPoseSendNs = nowNs
            val (yaw, pitch, roll) = headTracker.getCurrentAngles()
            streamClient.sendHeadPose(yaw, pitch, roll)
        }
    }

    fun releaseResources() {
        streamClient.attachVideoSurface(null, 120)
        runCatching { videoSurface?.release() }
        runCatching { videoSurfaceTexture?.release() }
        videoSurface = null
        videoSurfaceTexture = null
    }

    private fun renderEyeScene(
        aspect: Float,
        eyeOffsetMeters: Float,
        elapsedSec: Float,
        cfg: VrSettings,
        handFrame: HandTrackingFrame
    ) {
        Matrix.perspectiveM(projMatrix, 0, cfg.fovDegrees.coerceIn(60f, 112f), aspect, 0.08f, 70f)
        headTracker.getHeadViewMatrix(viewMatrix, eyeOffsetMeters)
        Matrix.multiplyMM(vpMatrix, 0, projMatrix, 0, viewMatrix, 0)

        val isCozyRoom = cfg.environmentMode != VrEnvironmentMode.COSMIC_PRISM

        val camX = headWorldPos[0] + eyeOffsetMeters
        val camY = headWorldPos[1]
        val camZ = headWorldPos[2]

        // Pass A: Moving 360° Violet / Crimson Red / Blue Aurora Skybox (+ alpine horizon & lights)
        drawAuroraSkybox(elapsedSec * cfg.auroraSpeed, cfg, showLandscape = isCozyRoom)

        // Pass B: Rich 3D Cozy Architectural Loft + Volumetric God-Rays
        if (isCozyRoom) {
            drawCozyArchitecturalRoom(elapsedSec, camX, camY, camZ, cfg)
            drawPanoramicRainWindow(elapsedSec, cfg)
            if (cfg.volumetricRaysEnabled) {
                drawVolumetricLightShafts(elapsedSec, cfg)
            }
            drawCozyParticles(elapsedSec, cfg)
        }

        // Pass C: Curved Floating Screens with Spring Unfold & Velocity Banking Tilt
        val activeIndices = screenInteraction.getActiveMonitorIndices(cfg.layoutMode)
        for (monIdx in activeIndices) {
            val transform = screenInteraction.transforms[monIdx]
            if (transform.unfoldAlpha < 0.01f) continue
            val bobY = if (cfg.floatingLevitation && screenInteraction.grabbedMonitorIndex != monIdx) {
                sin(elapsedSec * 1.35f + monIdx * 1.15f) * 0.016f * transform.unfoldAlpha
            } else {
                0f
            }
            val highlight = (screenInteraction.hoverAmounts[monIdx] * 0.55f +
                screenInteraction.grabAmounts[monIdx] * 1.0f).coerceIn(0f, 1f)

            drawFloatingScreen(
                monitorIndex = monIdx,
                yawAngleDeg = transform.yawDeg,
                distance = transform.distance,
                yOffset = transform.yOffset + bobY,
                bankPitchDeg = transform.bankPitchDeg,
                bankRollDeg = transform.bankRollDeg,
                scale = screenInteraction.getMonitorScale(monIdx, cfg) * transform.unfoldScale,
                unfoldAlpha = transform.unfoldAlpha,
                borderHighlight = highlight,
                elapsedSec = elapsedSec,
                cfg = cfg
            )
        }

        // Pass C2: 6 Floating Interactive Spatial Desktop Widgets (frosted glass + spring unfold!)
        if (cfg.widgetsVisible) {
            drawFloatingWidgets(elapsedSec, cfg)
        }

        // Pass D: Real 3D Rigged Anatomical Hands / Arm Tracking (Camera + Joy-Con)
        if (cfg.handTrackingEnabled || cfg.handControlMode == HandControlMode.JOYCON_ARM_TRACKING) {
            riggedHandRenderer.render(
                handFrame = handFrame,
                headTracker = headTracker,
                screenInteraction = screenInteraction,
                widgetsEngine = widgetsEngine,
                roomPhysics = roomPhysics,
                vpMatrix = vpMatrix,
                cameraWorldX = camX,
                cameraWorldY = camY,
                cameraWorldZ = camZ
            )
        }
    }

    private fun drawAuroraSkybox(animTime: Float, cfg: VrSettings, showLandscape: Boolean) {
        GLES30.glDepthMask(false)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUseProgram(auroraProgram)

        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(auroraProgram, "uVpMatrix"), 1, false, vpMatrix, 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(auroraProgram, "uTime"), animTime)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(auroraProgram, "uIntensity"), cfg.auroraIntensity)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(auroraProgram, "uShowLandscape"), if (showLandscape) 1 else 0)

        val theme = cfg.auroraTheme
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(auroraProgram, "uColorPrimary"), 1, theme.primaryRgb, 0)
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(auroraProgram, "uColorSecondary"), 1, theme.secondaryRgb, 0)
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(auroraProgram, "uColorTertiary"), 1, theme.tertiaryRgb, 0)

        skyboxMesh.vertexBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, skyboxMesh.strideBytes, skyboxMesh.vertexBuffer)

        skyboxMesh.indexBuffer.position(0)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, skyboxMesh.indexCount, GLES30.GL_UNSIGNED_SHORT, skyboxMesh.indexBuffer)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
    }

    private fun drawCozyArchitecturalRoom(
        elapsedSec: Float,
        camX: Float,
        camY: Float,
        camZ: Float,
        cfg: VrSettings
    ) {
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
        GLES30.glUseProgram(roomProgram)

        val chaletTone = if (cfg.environmentMode == VrEnvironmentMode.CHALET_PLUIE) 1.0f else 0.0f
        val effectiveWarmth = if (cfg.environmentMode == VrEnvironmentMode.CHALET_PLUIE) {
            (cfg.cozyWarmth * 1.18f).coerceAtMost(1.5f)
        } else {
            cfg.cozyWarmth
        }

        val locModel = GLES30.glGetUniformLocation(roomProgram, "uModelMatrix")
        val locHighlight = GLES30.glGetUniformLocation(roomProgram, "uHighlight")

        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(roomProgram, "uVpMatrix"), 1, false, vpMatrix, 0)
        GLES30.glUniformMatrix4fv(locModel, 1, false, identityMatrix, 0)
        GLES30.glUniform1f(locHighlight, 0f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(roomProgram, "uTime"), elapsedSec)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(roomProgram, "uWarmth"), effectiveWarmth)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(roomProgram, "uChaletTone"), chaletTone)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(roomProgram, "uLightingPreset"), cfg.lightingPreset.id)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(roomProgram, "uCameraPos"), camX, camY, camZ)

        // Dynamic Floating-Screen Area-Light Bounce color (responds live to active local VR app & unfold state!)
        val screenLightRgb = computeDynamicScreenBounceColor(cfg)
        val screenBouncePower = screenInteraction.transforms[0].unfoldAlpha.coerceIn(0f, 1f) * 0.85f
        GLES30.glUniform3f(
            GLES30.glGetUniformLocation(roomProgram, "uScreenLightColor"),
            screenLightRgb[0], screenLightRgb[1], screenLightRgb[2]
        )
        GLES30.glUniform1f(GLES30.glGetUniformLocation(roomProgram, "uScreenLightIntensity"), screenBouncePower)

        val theme = cfg.auroraTheme
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(roomProgram, "uColorPrimary"), 1, theme.primaryRgb, 0)
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(roomProgram, "uColorSecondary"), 1, theme.secondaryRgb, 0)
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(roomProgram, "uColorTertiary"), 1, theme.tertiaryRgb, 0)

        GLES30.glEnableVertexAttribArray(0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glEnableVertexAttribArray(3)

        // 1. Draw static architectural loft & desk
        drawRoomMeshBuffers(cozyRoomMesh)

        // 2. Draw all 8 dynamic grabbable & throwable rigid-body room objects with zero shader switches!
        for (prop in roomPhysics.props) {
            val mesh = propMeshes[prop.type] ?: continue
            prop.buildModelMatrix(propModelMatrix)
            val hl = (prop.hoverAmount * 0.55f + prop.grabAmount).coerceIn(0f, 1f)
            GLES30.glUniformMatrix4fv(locModel, 1, false, propModelMatrix, 0)
            GLES30.glUniform1f(locHighlight, hl)
            drawRoomMeshBuffers(mesh)
        }

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glDisableVertexAttribArray(3)
        GLES30.glEnable(GLES30.GL_BLEND)
    }

    private fun drawRoomMeshBuffers(mesh: RoomGlMesh) {
        val stride = mesh.strideBytes
        mesh.vertexBuffer.position(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, mesh.vertexBuffer)

        mesh.vertexBuffer.position(3)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, mesh.vertexBuffer)

        mesh.vertexBuffer.position(6)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, stride, mesh.vertexBuffer)

        mesh.vertexBuffer.position(8)
        GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, stride, mesh.vertexBuffer)

        mesh.indexBuffer.position(0)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, mesh.indexCount, GLES30.GL_UNSIGNED_SHORT, mesh.indexBuffer)
    }

    private fun drawPanoramicRainWindow(elapsedSec: Float, cfg: VrSettings) {
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glUseProgram(rainWindowProgram)

        val rainLevel = when {
            cfg.windowRainEnabled && cfg.environmentMode == VrEnvironmentMode.CHALET_PLUIE -> 1.15f
            cfg.windowRainEnabled -> 0.85f
            else -> 0.0f
        }

        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(rainWindowProgram, "uVpMatrix"), 1, false, vpMatrix, 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(rainWindowProgram, "uTime"), elapsedSec)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(rainWindowProgram, "uRainActive"), rainLevel)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(rainWindowProgram, "uWarmth"), cfg.cozyWarmth)

        val theme = cfg.auroraTheme
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(rainWindowProgram, "uColorPrimary"), 1, theme.primaryRgb, 0)
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(rainWindowProgram, "uColorSecondary"), 1, theme.secondaryRgb, 0)
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(rainWindowProgram, "uColorTertiary"), 1, theme.tertiaryRgb, 0)

        rainWindowMesh.vertexBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, rainWindowMesh.strideBytes, rainWindowMesh.vertexBuffer)

        rainWindowMesh.vertexBuffer.position(3)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, rainWindowMesh.strideBytes, rainWindowMesh.vertexBuffer)

        rainWindowMesh.indexBuffer.position(0)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, rainWindowMesh.indexCount, GLES30.GL_UNSIGNED_SHORT, rainWindowMesh.indexBuffer)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDepthMask(true)
    }

    private fun drawCozyParticles(elapsedSec: Float, cfg: VrSettings) {
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
        GLES30.glUseProgram(particlesProgram)

        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(particlesProgram, "uVpMatrix"), 1, false, vpMatrix, 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(particlesProgram, "uTime"), elapsedSec)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(particlesProgram, "uWarmth"), cfg.cozyWarmth)

        val stride = 5 * 4
        particlesBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, particlesBuffer)

        particlesBuffer.position(3)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 1, GLES30.GL_FLOAT, false, stride, particlesBuffer)

        particlesBuffer.position(4)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 1, GLES30.GL_FLOAT, false, stride, particlesBuffer)

        GLES30.glDrawArrays(GLES30.GL_POINTS, 0, particlesCount)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(true)
    }

    private fun computeDynamicScreenBounceColor(cfg: VrSettings): FloatArray {
        if (streamClient.hasAnyLiveMonitor() || streamClient.isOesVideoActive()) {
            return floatArrayOf(0.72f, 0.82f, 1.0f)
        }
        return when (cfg.activeLocalApp) {
            LocalVrApp.PAINT -> floatArrayOf(0.28f, 0.88f, 0.96f)
            LocalVrApp.SYNTH -> floatArrayOf(0.86f, 0.42f, 0.96f)
            LocalVrApp.CALCULATOR -> floatArrayOf(0.32f, 0.62f, 1.0f)
            LocalVrApp.NOTES -> floatArrayOf(0.64f, 0.46f, 1.0f)
            LocalVrApp.POMODORO -> floatArrayOf(0.22f, 0.90f, 0.66f)
            LocalVrApp.ARCADE -> floatArrayOf(1.0f, 0.32f, 0.56f)
        }
    }

    private fun drawVolumetricLightShafts(elapsedSec: Float, cfg: VrSettings) {
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE)
        GLES30.glUseProgram(volumetricRaysProgram)

        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(volumetricRaysProgram, "uVpMatrix"), 1, false, vpMatrix, 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(volumetricRaysProgram, "uTime"), elapsedSec)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(volumetricRaysProgram, "uWarmth"), cfg.cozyWarmth)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(volumetricRaysProgram, "uLightingPreset"), cfg.lightingPreset.id)

        val theme = cfg.auroraTheme
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(volumetricRaysProgram, "uColorPrimary"), 1, theme.primaryRgb, 0)
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(volumetricRaysProgram, "uColorTertiary"), 1, theme.tertiaryRgb, 0)

        volumetricRaysMesh.vertexBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, volumetricRaysMesh.strideBytes, volumetricRaysMesh.vertexBuffer)

        volumetricRaysMesh.vertexBuffer.position(3)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, volumetricRaysMesh.strideBytes, volumetricRaysMesh.vertexBuffer)

        volumetricRaysMesh.indexBuffer.position(0)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, volumetricRaysMesh.indexCount, GLES30.GL_UNSIGNED_SHORT, volumetricRaysMesh.indexBuffer)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(true)
    }

    private fun drawFloatingWidgets(elapsedSec: Float, cfg: VrSettings) {
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(widgetProgram)

        val theme = cfg.auroraTheme
        val locMvp = GLES30.glGetUniformLocation(widgetProgram, "uMvpMatrix")
        val locTex = GLES30.glGetUniformLocation(widgetProgram, "uTexture")
        val locTime = GLES30.glGetUniformLocation(widgetProgram, "uTime")
        val locAspect = GLES30.glGetUniformLocation(widgetProgram, "uAspect")
        val locHighlight = GLES30.glGetUniformLocation(widgetProgram, "uHighlight")
        val locUnfold = GLES30.glGetUniformLocation(widgetProgram, "uUnfoldAlpha")

        GLES30.glUniform1f(locTime, elapsedSec)
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(widgetProgram, "uColorPrimary"), 1, theme.primaryRgb, 0)
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(widgetProgram, "uColorTertiary"), 1, theme.tertiaryRgb, 0)
        GLES30.glUniform1i(locTex, 0)

        GLES30.glEnableVertexAttribArray(0)
        GLES30.glEnableVertexAttribArray(1)

        for (i in widgetsEngine.widgets.indices) {
            val w = widgetsEngine.widgets[i]
            if (w.unfoldAlpha < 0.015f || !w.hasGlTexture) continue

            val bob = if (cfg.floatingLevitation && widgetsEngine.grabbedWidgetIndex != i) {
                sin(elapsedSec * 1.55f + i * 0.95f) * 0.008f * w.unfoldAlpha
            } else 0f

            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.rotateM(modelMatrix, 0, w.yawSpring.value, 0f, 1f, 0f)
            Matrix.translateM(modelMatrix, 0, 0f, w.ySpring.value + bob, -w.distSpring.value)
            Matrix.rotateM(modelMatrix, 0, w.bankPitchSpring.value, 1f, 0f, 0f)
            Matrix.rotateM(modelMatrix, 0, w.bankRollSpring.value, 0f, 0f, 1f)
            val s = w.scaleSpring.value.coerceAtLeast(0.02f)
            Matrix.scaleM(modelMatrix, 0, s, s, s)
            Matrix.multiplyMM(mvpMatrix, 0, vpMatrix, 0, modelMatrix, 0)

            val hl = (w.hoverAmount * 0.55f + w.grabAmount).coerceIn(0f, 1f)
            GLES30.glUniformMatrix4fv(locMvp, 1, false, mvpMatrix, 0)
            GLES30.glUniform1f(locAspect, w.id.widthMeters / w.id.heightMeters)
            GLES30.glUniform1f(locHighlight, hl)
            GLES30.glUniform1f(locUnfold, w.unfoldAlpha)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, w.glTexId)

            val mesh = widgetMeshes[i]
            mesh.vertexBuffer.position(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, mesh.strideBytes, mesh.vertexBuffer)
            mesh.vertexBuffer.position(3)
            GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, mesh.strideBytes, mesh.vertexBuffer)
            mesh.indexBuffer.position(0)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, mesh.indexCount, GLES30.GL_UNSIGNED_SHORT, mesh.indexBuffer)
        }

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun drawFloatingScreen(
        monitorIndex: Int,
        yawAngleDeg: Float,
        distance: Float,
        yOffset: Float,
        bankPitchDeg: Float,
        bankRollDeg: Float,
        scale: Float,
        unfoldAlpha: Float,
        borderHighlight: Float,
        elapsedSec: Float,
        cfg: VrSettings
    ) {
        val useOes = streamClient.isOesVideoActive() && monitorIndex == 0
        val program = if (useOes) screenOesProgram else screen2dProgram
        GLES30.glUseProgram(program)

        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.rotateM(modelMatrix, 0, yawAngleDeg, 0f, 1f, 0f)
        Matrix.translateM(modelMatrix, 0, 0f, yOffset, -distance)
        Matrix.rotateM(modelMatrix, 0, bankPitchDeg, 1f, 0f, 0f)
        Matrix.rotateM(modelMatrix, 0, bankRollDeg, 0f, 0f, 1f)
        val safeScale = scale.coerceAtLeast(0.02f)
        Matrix.scaleM(modelMatrix, 0, safeScale, safeScale, safeScale)
        Matrix.multiplyMM(mvpMatrix, 0, vpMatrix, 0, modelMatrix, 0)

        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(program, "uMvpMatrix"), 1, false, mvpMatrix, 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uTime"), elapsedSec * cfg.auroraSpeed)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uAspect"), 16f / 9f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uCornerRadius"), cfg.cornerRadius)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uBorderThickness"), cfg.borderThickness)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uGlowIntensity"), cfg.borderGlowIntensity)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uBorderHighlight"), borderHighlight)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uUnfoldAlpha"), unfoldAlpha)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uBorderStyle"), cfg.borderStyle.id)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uMonitorIndex"), monitorIndex)

        val theme = cfg.auroraTheme
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(program, "uColorPrimary"), 1, theme.primaryRgb, 0)
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(program, "uColorSecondary"), 1, theme.secondaryRgb, 0)
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(program, "uColorTertiary"), 1, theme.tertiaryRgb, 0)

        if (useOes) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uOesTexture"), 0)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uHasStream"), 1)
        } else {
            val effectiveTexIdx = when {
                monitorHasTexture[monitorIndex] -> monitorIndex
                monitorHasTexture[0] -> 0
                else -> -1
            }
            val hasPcStream = effectiveTexIdx >= 0 && streamClient.hasAnyLiveMonitor()
            val localTexId = when {
                hasPcStream || !cfg.vrPaintEnabled -> 0
                monitorIndex == 0 && cfg.activeLocalApp == LocalVrApp.PAINT && paintHasTexture -> paintTexId
                monitorIndex == 0 && cfg.activeLocalApp != LocalVrApp.PAINT && localMainHasTex -> localMainTexId
                monitorIndex == 1 && localLeftHasTex -> localLeftTexId
                monitorIndex == 2 && localRightHasTex -> localRightTexId
                else -> 0
            }
            when {
                hasPcStream -> {
                    GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uHasStream"), 1)
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, monitorTexIds[effectiveTexIdx])
                    GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uTexture"), 0)
                }
                localTexId != 0 -> {
                    GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uHasStream"), 1)
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, localTexId)
                    GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uTexture"), 0)
                }
                else -> {
                    GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uHasStream"), 0)
                }
            }
        }

        screenMesh.vertexBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, screenMesh.strideBytes, screenMesh.vertexBuffer)

        screenMesh.vertexBuffer.position(3)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, screenMesh.strideBytes, screenMesh.vertexBuffer)

        screenMesh.indexBuffer.position(0)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, screenMesh.indexCount, GLES30.GL_UNSIGNED_SHORT, screenMesh.indexBuffer)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun drawDistortionPass(cfg: VrSettings) {
        GLES30.glUseProgram(distortionProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboColorTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(distortionProgram, "uEyeTexture"), 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(distortionProgram, "uK1"), cfg.barrelDistortion)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(distortionProgram, "uK2"), cfg.barrelDistortion * 0.42f)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(distortionProgram, "uStereoMode"), if (cfg.stereoEnabled) 1 else 0)

        quadMesh.vertexBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, quadMesh.strideBytes, quadMesh.vertexBuffer)

        quadMesh.vertexBuffer.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, quadMesh.strideBytes, quadMesh.vertexBuffer)

        quadMesh.indexBuffer.position(0)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, quadMesh.indexCount, GLES30.GL_UNSIGNED_SHORT, quadMesh.indexBuffer)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun uploadPendingStreamFrames() {
        if (hasNewOesFrame) {
            hasNewOesFrame = false
            runCatching { videoSurfaceTexture?.updateTexImage() }
        }
        for (i in 0..2) {
            val latestVer = streamClient.getMonitorFrameVersion(i)
            if (latestVer != uploadedVersions[i] && latestVer > 0L) {
                val bmp = streamClient.peekMonitorBitmap(i)
                if (bmp != null && !bmp.isRecycled) {
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, monitorTexIds[i])
                    GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
                    if (monitorHasTexture[i] && monitorTexW[i] == bmp.width && monitorTexH[i] == bmp.height) {
                        GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bmp)
                    } else {
                        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
                        monitorTexW[i] = bmp.width
                        monitorTexH[i] = bmp.height
                    }
                    uploadedVersions[i] = latestVer
                    monitorHasTexture[i] = true
                }
            }
        }
    }

    private fun rebuildScreenMeshIfNeeded(curvature: Float) {
        if (abs(curvature - builtCurvature) > 0.005f) {
            screenMesh = VrGeometry.createCurvedScreenMesh(
                widthMeters = 2.08f,
                heightMeters = 1.24f,
                curvature = curvature
            )
            builtCurvature = curvature
        }
    }

    private fun initMonitorTextures() {
        GLES30.glGenTextures(3, monitorTexIds, 0)
        for (i in 0..2) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, monitorTexIds[i])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            uploadedVersions[i] = 0L
            monitorHasTexture[i] = false
            monitorTexW[i] = 0
            monitorTexH[i] = 0
        }
    }

    private fun initPaintTexture() {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        paintTexId = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, paintTexId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        paintHasTexture = false
        uploadedPaintVersion = -1L
        uploadPaintTextureIfDirty()
    }

    private fun uploadPaintTextureIfDirty() {
        if (paintTexId == 0) return
        val ver = paintEngine.textureVersion
        if (ver == uploadedPaintVersion && paintHasTexture) return
        paintEngine.withLockedBitmap { bmp ->
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, paintTexId)
            if (paintHasTexture) {
                GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bmp)
            } else {
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
                paintHasTexture = true
            }
            uploadedPaintVersion = ver
        }
    }

    private fun initLocalAppsTextures() {
        val ids = IntArray(3)
        GLES30.glGenTextures(3, ids, 0)
        localMainTexId = ids[0]
        localLeftTexId = ids[1]
        localRightTexId = ids[2]
        for (id in ids) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        }
        localMainHasTex = false; uploadedLocalMainVersion = -1L
        localLeftHasTex = false; uploadedLocalLeftVersion = -1L
        localRightHasTex = false; uploadedLocalRightVersion = -1L
        uploadLocalAppTexturesIfDirty()
    }

    private fun uploadLocalAppTexturesIfDirty() {
        if (localMainTexId != 0) {
            val v = localAppsEngine.mainTextureVersion
            if (v != uploadedLocalMainVersion || !localMainHasTex) {
                localAppsEngine.withLockedMainBitmap { bmp ->
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, localMainTexId)
                    if (localMainHasTex) GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bmp)
                    else { GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0); localMainHasTex = true }
                    uploadedLocalMainVersion = v
                }
            }
        }
        if (localLeftTexId != 0) {
            val v = localAppsEngine.leftTextureVersion
            if (v != uploadedLocalLeftVersion || !localLeftHasTex) {
                localAppsEngine.withLockedLeftBitmap { bmp ->
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, localLeftTexId)
                    if (localLeftHasTex) GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bmp)
                    else { GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0); localLeftHasTex = true }
                    uploadedLocalLeftVersion = v
                }
            }
        }
        if (localRightTexId != 0) {
            val v = localAppsEngine.rightTextureVersion
            if (v != uploadedLocalRightVersion || !localRightHasTex) {
                localAppsEngine.withLockedRightBitmap { bmp ->
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, localRightTexId)
                    if (localRightHasTex) GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bmp)
                    else { GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0); localRightHasTex = true }
                    uploadedLocalRightVersion = v
                }
            }
        }
    }

    private fun initWidgetTextures() {
        val count = widgetsEngine.widgets.size
        val ids = IntArray(count)
        GLES30.glGenTextures(count, ids, 0)
        for (i in 0 until count) {
            val w = widgetsEngine.widgets[i]
            w.glTexId = ids[i]
            w.hasGlTexture = false
            w.uploadedTextureVersion = -1L
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, w.glTexId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        }
        uploadWidgetTexturesIfDirty()
    }

    private fun uploadWidgetTexturesIfDirty() {
        for (i in widgetsEngine.widgets.indices) {
            val w = widgetsEngine.widgets[i]
            if (w.glTexId == 0) continue
            val v = w.textureVersion
            if (v == w.uploadedTextureVersion && w.hasGlTexture) continue
            widgetsEngine.withLockedWidgetBitmap(i) { bmp ->
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, w.glTexId)
                if (w.hasGlTexture) {
                    GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bmp)
                } else {
                    GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
                    w.hasGlTexture = true
                }
                w.uploadedTextureVersion = v
            }
        }
    }

    private fun initOesVideoTexture() {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        oesTexId = ids[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val st = SurfaceTexture(oesTexId).apply {
            setOnFrameAvailableListener { hasNewOesFrame = true }
        }
        val surface = Surface(st)
        videoSurfaceTexture = st
        videoSurface = surface
        streamClient.attachVideoSurface(surface, settings.targetRefreshHz)
    }

    private fun setupOffscreenFbo(width: Int, height: Int) {
        if (fboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
            GLES30.glDeleteTextures(1, intArrayOf(fboColorTex), 0)
            GLES30.glDeleteRenderbuffers(1, intArrayOf(fboDepthRb), 0)
        }

        val fbos = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        fboId = fbos[0]

        val texs = IntArray(1)
        GLES30.glGenTextures(1, texs, 0)
        fboColorTex = texs[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboColorTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
            width, height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val rbs = IntArray(1)
        GLES30.glGenRenderbuffers(1, rbs, 0)
        fboDepthRb = rbs[0]
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, fboDepthRb)
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT16, width, height)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, fboColorTex, 0)
        GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_RENDERBUFFER, fboDepthRb)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun createProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSrc)
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        return program
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        return shader
    }
}
