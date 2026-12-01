package com.example.data

enum class ScreenLayoutMode(val label: String, val subtitle: String, val screenCount: Int) {
    SINGLE_CINEMA("Cinéma", "1 écran géant incurvé", 1),
    DUAL_STUDIO("Studio", "2 écrans panoramiques", 2),
    TRIPLE_COCKPIT("Cockpit", "3 écrans flottants 180°", 3)
}

enum class VrEnvironmentMode(val label: String, val subtitle: String) {
    LOFT_AURORA("Loft Cosy", "Bureau noyer, cheminée, lampes & vue aurora"),
    CHALET_PLUIE("Chalet Pluie", "Ambiance boisée ultra-chaude, feu & pluie"),
    COSMIC_PRISM("Aurora Pur", "Vide 360° violet, rouge et bleu immersif")
}

enum class CozySoundMode(val label: String) {
    OFF("Silencieux"),
    RAIN_GLASS("Pluie vitre"),
    FIREPLACE("Cheminée"),
    RAIN_AND_FIRE("Pluie & Feu")
}

enum class AuroraTheme(
    val label: String,
    val primaryRgb: FloatArray,
    val secondaryRgb: FloatArray,
    val tertiaryRgb: FloatArray
) {
    PRISM_CLASSIC(
        label = "Prisme Royal",
        primaryRgb = floatArrayOf(0.58f, 0.20f, 0.96f),   // Electric Violet
        secondaryRgb = floatArrayOf(0.96f, 0.22f, 0.37f), // Crimson Red
        tertiaryRgb = floatArrayOf(0.16f, 0.45f, 0.98f)   // Cobalt Blue
    ),
    HYPERNOVA(
        label = "Hypernova",
        primaryRgb = floatArrayOf(0.76f, 0.14f, 0.88f),   // Magenta Violet
        secondaryRgb = floatArrayOf(1.00f, 0.18f, 0.28f), // Ruby Red
        tertiaryRgb = floatArrayOf(0.08f, 0.65f, 0.96f)   // Electric Cyan-Blue
    ),
    NEBULA_DEEP(
        label = "Nébuleuse",
        primaryRgb = floatArrayOf(0.42f, 0.16f, 0.90f),   // Deep Indigo-Violet
        secondaryRgb = floatArrayOf(0.86f, 0.16f, 0.46f), // Carmine Rose
        tertiaryRgb = floatArrayOf(0.12f, 0.34f, 0.94f)   // Royal Blue
    )
}

enum class ScreenBorderStyle(val id: Int, val label: String, val subtitle: String) {
    PRISM_AURORA(0, "Prisme Aurora", "Néons violet, rouge & bleu animés"),
    DARK_CHARCOAL(1, "Gris Foncé", "Contour simple mat et sobre"),
    BRUSHED_TITANIUM(2, "Titane Brossé", "Cadre aluminium gris argenté"),
    COZY_AMBER(3, "Ambre Cosy", "Finition laiton doré chaleureux"),
    FRAMELESS_GLASS(4, "Sans Bordure", "Verre ultra-fin épuré")
}

enum class StreamProtocol(val label: String, val description: String) {
    PRISM_TCP_MJPEG("PrismLink Ultra (TCP)", "Multi-écrans zéro-délai jusqu'à 240fps via prismvr_host.py"),
    PRISM_TCP_H264("PrismLink H.264 (HW)", "Décodage matériel NVENC/FFmpeg Zero-Copy 120-240fps"),
    HTTP_MJPEG("Flux HTTP MJPEG", "Compatible OBS / FFmpeg / tout serveur MJPEG local")
}

enum class HandControlMode(val label: String, val shortLabel: String, val subtitle: String) {
    HAND_TRACKING(
        label = "Hand Tracking 3D",
        shortLabel = "Hand Tracking",
        subtitle = "Rig anatomique intelligent 21 pts mains libres • pincement & poing ultra-précis"
    ),
    JOYCON_ARM_TRACKING(
        label = "Joy-Con 6DoF Spatial",
        shortLabel = "Joy-Con 6DoF",
        subtitle = "Position 3D du Joy-Con dans l'espace (caméra 0.6× + IMU) & gyroscope haute précision"
    )
}

enum class TrackingHandSelection(val label: String, val shortLabel: String) {
    LEFT_ONLY("Main gauche", "Gauche"),
    RIGHT_ONLY("Main droite", "Droite"),
    BOTH("Deux mains", "2 Mains")
}

enum class TrackingPresetMode(
    val controlMode: HandControlMode,
    val handSelection: TrackingHandSelection,
    val title: String,
    val groupLabel: String,
    val shortBadge: String
) {
    HAND_LEFT(
        controlMode = HandControlMode.HAND_TRACKING,
        handSelection = TrackingHandSelection.LEFT_ONLY,
        title = "Main gauche",
        groupLabel = "Hand Tracking 3D",
        shortBadge = "Main G (Hand)"
    ),
    HAND_RIGHT(
        controlMode = HandControlMode.HAND_TRACKING,
        handSelection = TrackingHandSelection.RIGHT_ONLY,
        title = "Main droite",
        groupLabel = "Hand Tracking 3D",
        shortBadge = "Main D (Hand)"
    ),
    HAND_BOTH(
        controlMode = HandControlMode.HAND_TRACKING,
        handSelection = TrackingHandSelection.BOTH,
        title = "Deux mains",
        groupLabel = "Hand Tracking 3D",
        shortBadge = "2 Mains (Hand)"
    ),
    JOYCON_LEFT(
        controlMode = HandControlMode.JOYCON_ARM_TRACKING,
        handSelection = TrackingHandSelection.LEFT_ONLY,
        title = "Main gauche",
        groupLabel = "Joy-Con 6DoF Spatial",
        shortBadge = "Main G (Joy-Con 6DoF)"
    ),
    JOYCON_RIGHT(
        controlMode = HandControlMode.JOYCON_ARM_TRACKING,
        handSelection = TrackingHandSelection.RIGHT_ONLY,
        title = "Main droite",
        groupLabel = "Joy-Con 6DoF Spatial",
        shortBadge = "Main D (Joy-Con 6DoF)"
    ),
    JOYCON_BOTH(
        controlMode = HandControlMode.JOYCON_ARM_TRACKING,
        handSelection = TrackingHandSelection.BOTH,
        title = "Deux mains",
        groupLabel = "Joy-Con 6DoF Spatial",
        shortBadge = "2 Mains (Joy-Con 6DoF)"
    );

    companion object {
        fun from(controlMode: HandControlMode, selection: TrackingHandSelection): TrackingPresetMode {
            return entries.first { it.controlMode == controlMode && it.handSelection == selection }
        }
    }
}

enum class VrLightingPreset(
    val id: Int,
    val label: String,
    val shortLabel: String,
    val description: String
) {
    COZY_HEARTH(0, "Foyer Cosy 2700K", "Cosy 2700K", "Lampes dorées, cheminée vivante & rayons doux"),
    AURORA_CYBER(1, "Aurore Néon Studio", "Aurore Néon", "Rebond lumineux violet/cyan des écrans & contrastes riches"),
    CINEMA_DARK(2, "Cinéma Immersion", "Cinéma", "Pièce tamisée, éclairage dynamique porté par les écrans"),
    GOLDEN_HOUR(3, "Crépuscule Doré", "Crépuscule", "Faisceaux volumétriques ambrés traversant la baie vitrée")
}

enum class LocalVrApp(val id: Int, val label: String, val shortLabel: String, val subtitle: String) {
    PAINT(0, "PrismPaint VR", "Paint", "Toile néon & pinceau 3D"),
    SYNTH(1, "Synthé & Beats VR", "Synthé", "16 pads musicaux audio temps réel"),
    CALCULATOR(2, "Calculatrice Spatiale", "Calc", "Calculatrice tactile & historique"),
    NOTES(3, "Bloc-Notes & Tâches", "Notes", "Post-its VR & checklist interactive"),
    POMODORO(4, "Focus & Zen", "Focus", "Pomodoro 25 min & respiration 4-7-8"),
    ARCADE(5, "Prism Pong VR", "Arcade", "Mini-jeu néon au laser en 120 Hz")
}

enum class WorkspaceFoldState(val label: String) {
    UNFOLDED("Déplié"),
    COMPACT("Compact"),
    FOLDED("Replié")
}

data class VrSettings(
    // PC Connection
    val hostIp: String = "127.0.0.1",
    val hostPort: Int = 9876,
    val httpStreamPath: String = "/stream",
    val protocol: StreamProtocol = StreamProtocol.PRISM_TCP_MJPEG,

    // Realistic Cozy 3D Environment
    val environmentMode: VrEnvironmentMode = VrEnvironmentMode.LOFT_AURORA,
    val cozyWarmth: Float = 0.90f,            // 0.1f .. 1.35f warm 2700K lamps & hearth
    val windowRainEnabled: Boolean = true,    // Animated rain droplets on panoramic glass
    val cozySoundMode: CozySoundMode = CozySoundMode.RAIN_AND_FIRE,
    val cozySoundVolume: Float = 0.42f,       // 0f .. 1f

    // Spatial Floating Screens
    val layoutMode: ScreenLayoutMode = ScreenLayoutMode.TRIPLE_COCKPIT,
    val borderStyle: ScreenBorderStyle = ScreenBorderStyle.PRISM_AURORA,
    val screenCurvature: Float = 0.42f,      // 0f (flat) .. 1f (deep curve)
    val cornerRadius: Float = 0.085f,        // 0.01f .. 0.18f SDF rounded corners
    val borderThickness: Float = 0.020f,     // 0.005f .. 0.045f bezel width
    val borderGlowIntensity: Float = 0.90f,  // 0f .. 1.4f outer bloom & rim
    val screenScale: Float = 1.00f,          // 0.65f .. 1.55f
    val screenDistance: Float = 2.25f,       // 1.4f .. 4.0f meters
    val floatingLevitation: Boolean = true,

    // Moving Aurora Background (Violet / Red / Blue)
    val auroraTheme: AuroraTheme = AuroraTheme.PRISM_CLASSIC,
    val auroraSpeed: Float = 1.0f,           // 0.2f .. 2.5f
    val auroraIntensity: Float = 0.95f,      // 0.2f .. 1.5f

    // Cardboard Optics & 120Hz Engine
    val stereoEnabled: Boolean = true,
    val ipdMm: Float = 63.0f,                // 54mm .. 74mm
    val barrelDistortion: Float = 0.24f,     // 0f .. 0.50f (k1 optical warp)
    val fovDegrees: Float = 86f,             // 65° .. 108°
    val targetRefreshHz: Int = 120,          // 60, 90, 120
    val headTrackingEnabled: Boolean = true,
    val headSensitivity: Float = 1.0f,       // 0.5f .. 1.8f
    val positionalTracking6DoF: Boolean = true, // Pure-IMU 400Hz 6DoF room-scale movement
    val handControlMode: HandControlMode = HandControlMode.HAND_TRACKING, // Explicit Hand vs Joy-Con Forearm Tracking
    val trackingHandSelection: TrackingHandSelection = TrackingHandSelection.BOTH, // Left only, Right only, or Both hands
    val handTrackingEnabled: Boolean = true, // Ultra-wide rear camera 3D hand + forearm tracking
    val joyConHybridEnabled: Boolean = true, // Joy-Con gyroscope orientation + camera hand position/distance fusion
    val joyConOrientationWeight: Float = 0.92f, // 0f (camera only) .. 1f (100% Joy-Con gyro orientation)
    val joyConGyroSensitivity: Float = 1.00f,   // 0.5f .. 1.8f Joy-Con gyro rotation gain
    val joyConSmoothing: Float = 0.28f,         // 0.05f (snappy) .. 0.75f (ultra silky)
    val joyConPositionDepthScale: Float = 1.00f,// 0.65f .. 1.50f camera distance (Z) multiplier
    val joyConHoldWhenOutOfView: Boolean = true,// Keep Joy-Con active at last hand position when out of camera FOV
    val joyConSwapHands: Boolean = false,       // Swap Left / Right Joy-Con mapping
    val vrPaintEnabled: Boolean = true,         // Standalone local VR apps when no PC stream is connected
    val activeLocalApp: LocalVrApp = LocalVrApp.PAINT, // Selected local VR app on main floating screen
    val widgetsVisible: Boolean = true,         // Floating 3D spatial desktop widgets constellation
    val lightingPreset: VrLightingPreset = VrLightingPreset.COZY_HEARTH, // Real-time 3D lighting mood
    val volumetricRaysEnabled: Boolean = true,  // Volumetric window god-rays & screen light bounce
    val reverseLandscape: Boolean = false,   // Locked landscape (false = ROTATION_90, true = ROTATION_270)
    val showHudTelemetry: Boolean = true
) {
    val activeTrackingPreset: TrackingPresetMode
        get() = TrackingPresetMode.from(handControlMode, trackingHandSelection)

    fun withTrackingPreset(preset: TrackingPresetMode): VrSettings = copy(
        handControlMode = preset.controlMode,
        trackingHandSelection = preset.handSelection,
        joyConHybridEnabled = preset.controlMode == HandControlMode.JOYCON_ARM_TRACKING,
        handTrackingEnabled = true
    )
}

data class DiscoveredPc(
    val id: String,
    val name: String,
    val ip: String,
    val port: Int,
    val monitorCount: Int = 1,
    val supportsH264: Boolean = true,
    val isUsbDirect: Boolean = false,
    val lastSeenMs: Long = System.currentTimeMillis()
)

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data class Connecting(val target: String) : ConnectionState
    data class Connected(val target: String, val codecLabel: String) : ConnectionState
    data object CalibrationMode : ConnectionState
    data class Error(val message: String) : ConnectionState
}

data class StreamTelemetry(
    val renderFps: Float = 0f,
    val frameTimeMs: Float = 8.3f,
    val streamFps: Float = 0f,
    val latencyMs: Int = 0,
    val bitrateMbps: Float = 0f,
    val streamWidth: Int = 0,
    val streamHeight: Int = 0,
    val activeMonitors: Int = 0,
    val deviceMaxHz: Int = 120
)
