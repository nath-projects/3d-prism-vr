package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.vrDataStore: DataStore<Preferences> by preferencesDataStore(name = "prismvr_settings")

class VrPreferencesRepository(private val context: Context) {

    private object Keys {
        val HOST_IP = stringPreferencesKey("host_ip")
        val HOST_PORT = intPreferencesKey("host_port")
        val HTTP_PATH = stringPreferencesKey("http_path")
        val PROTOCOL = stringPreferencesKey("protocol")
        val ENV_MODE = stringPreferencesKey("env_mode")
        val COZY_WARMTH = floatPreferencesKey("cozy_warmth")
        val WINDOW_RAIN = booleanPreferencesKey("window_rain")
        val COZY_SOUND_MODE = stringPreferencesKey("cozy_sound_mode")
        val COZY_SOUND_VOLUME = floatPreferencesKey("cozy_sound_volume")
        val LAYOUT_MODE = stringPreferencesKey("layout_mode")
        val BORDER_STYLE = stringPreferencesKey("border_style")
        val CURVATURE = floatPreferencesKey("curvature")
        val CORNER_RADIUS = floatPreferencesKey("corner_radius")
        val BORDER_THICKNESS = floatPreferencesKey("border_thickness")
        val BORDER_GLOW = floatPreferencesKey("border_glow")
        val SCREEN_SCALE = floatPreferencesKey("screen_scale")
        val SCREEN_DISTANCE = floatPreferencesKey("screen_distance")
        val FLOATING_LEVITATION = booleanPreferencesKey("floating_levitation")
        val AURORA_THEME = stringPreferencesKey("aurora_theme")
        val AURORA_SPEED = floatPreferencesKey("aurora_speed")
        val AURORA_INTENSITY = floatPreferencesKey("aurora_intensity")
        val STEREO_ENABLED = booleanPreferencesKey("stereo_enabled")
        val IPD_MM = floatPreferencesKey("ipd_mm")
        val BARREL_DISTORTION = floatPreferencesKey("barrel_distortion")
        val FOV_DEGREES = floatPreferencesKey("fov_degrees")
        val TARGET_HZ = intPreferencesKey("target_hz")
        val HEAD_TRACKING = booleanPreferencesKey("head_tracking")
        val HEAD_SENSITIVITY = floatPreferencesKey("head_sensitivity")
        val POSITIONAL_6DOF = booleanPreferencesKey("positional_6dof")
        val HAND_CONTROL_MODE = stringPreferencesKey("hand_control_mode")
        val TRACKING_HAND_SELECTION = stringPreferencesKey("tracking_hand_selection")
        val HAND_TRACKING = booleanPreferencesKey("hand_tracking")
        val JOYCON_HYBRID = booleanPreferencesKey("joycon_hybrid")
        val JOYCON_ORIENT_WEIGHT = floatPreferencesKey("joycon_orient_weight")
        val JOYCON_GYRO_SENS = floatPreferencesKey("joycon_gyro_sens")
        val JOYCON_SMOOTHING = floatPreferencesKey("joycon_smoothing")
        val JOYCON_DEPTH_SCALE = floatPreferencesKey("joycon_depth_scale")
        val JOYCON_HOLD_OOV = booleanPreferencesKey("joycon_hold_oov")
        val JOYCON_SWAP_HANDS = booleanPreferencesKey("joycon_swap_hands")
        val VR_PAINT_ENABLED = booleanPreferencesKey("vr_paint_enabled")
        val ACTIVE_LOCAL_APP = stringPreferencesKey("active_local_app")
        val WIDGETS_VISIBLE = booleanPreferencesKey("widgets_visible")
        val LIGHTING_PRESET = stringPreferencesKey("lighting_preset")
        val VOLUMETRIC_RAYS = booleanPreferencesKey("volumetric_rays")
        val REVERSE_LANDSCAPE = booleanPreferencesKey("reverse_landscape")
        val SHOW_HUD = booleanPreferencesKey("show_hud")
    }

    val settingsFlow: Flow<VrSettings> = context.vrDataStore.data.map { prefs ->
        VrSettings(
            hostIp = prefs[Keys.HOST_IP] ?: "127.0.0.1",
            hostPort = prefs[Keys.HOST_PORT] ?: 9876,
            httpStreamPath = prefs[Keys.HTTP_PATH] ?: "/stream",
            protocol = prefs[Keys.PROTOCOL]?.let { runCatching { StreamProtocol.valueOf(it) }.getOrNull() }
                ?: StreamProtocol.PRISM_TCP_MJPEG,
            environmentMode = prefs[Keys.ENV_MODE]?.let { runCatching { VrEnvironmentMode.valueOf(it) }.getOrNull() }
                ?: VrEnvironmentMode.LOFT_AURORA,
            cozyWarmth = prefs[Keys.COZY_WARMTH] ?: 0.90f,
            windowRainEnabled = prefs[Keys.WINDOW_RAIN] ?: true,
            cozySoundMode = prefs[Keys.COZY_SOUND_MODE]?.let { runCatching { CozySoundMode.valueOf(it) }.getOrNull() }
                ?: CozySoundMode.RAIN_AND_FIRE,
            cozySoundVolume = prefs[Keys.COZY_SOUND_VOLUME] ?: 0.42f,
            layoutMode = prefs[Keys.LAYOUT_MODE]?.let { runCatching { ScreenLayoutMode.valueOf(it) }.getOrNull() }
                ?: ScreenLayoutMode.TRIPLE_COCKPIT,
            borderStyle = prefs[Keys.BORDER_STYLE]?.let { runCatching { ScreenBorderStyle.valueOf(it) }.getOrNull() }
                ?: ScreenBorderStyle.PRISM_AURORA,
            screenCurvature = prefs[Keys.CURVATURE] ?: 0.42f,
            cornerRadius = prefs[Keys.CORNER_RADIUS] ?: 0.085f,
            borderThickness = prefs[Keys.BORDER_THICKNESS] ?: 0.020f,
            borderGlowIntensity = prefs[Keys.BORDER_GLOW] ?: 0.90f,
            screenScale = prefs[Keys.SCREEN_SCALE] ?: 1.00f,
            screenDistance = prefs[Keys.SCREEN_DISTANCE] ?: 2.25f,
            floatingLevitation = prefs[Keys.FLOATING_LEVITATION] ?: true,
            auroraTheme = prefs[Keys.AURORA_THEME]?.let { runCatching { AuroraTheme.valueOf(it) }.getOrNull() }
                ?: AuroraTheme.PRISM_CLASSIC,
            auroraSpeed = prefs[Keys.AURORA_SPEED] ?: 1.0f,
            auroraIntensity = prefs[Keys.AURORA_INTENSITY] ?: 0.95f,
            stereoEnabled = prefs[Keys.STEREO_ENABLED] ?: true,
            ipdMm = prefs[Keys.IPD_MM] ?: 63.0f,
            barrelDistortion = prefs[Keys.BARREL_DISTORTION] ?: 0.24f,
            fovDegrees = prefs[Keys.FOV_DEGREES] ?: 86f,
            targetRefreshHz = prefs[Keys.TARGET_HZ] ?: 120,
            headTrackingEnabled = prefs[Keys.HEAD_TRACKING] ?: true,
            headSensitivity = prefs[Keys.HEAD_SENSITIVITY] ?: 1.0f,
            positionalTracking6DoF = prefs[Keys.POSITIONAL_6DOF] ?: true,
            handControlMode = prefs[Keys.HAND_CONTROL_MODE]?.let { runCatching { HandControlMode.valueOf(it) }.getOrNull() }
                ?: HandControlMode.HAND_TRACKING,
            trackingHandSelection = prefs[Keys.TRACKING_HAND_SELECTION]?.let {
                runCatching { TrackingHandSelection.valueOf(it) }.getOrNull()
            } ?: TrackingHandSelection.BOTH,
            handTrackingEnabled = prefs[Keys.HAND_TRACKING] ?: true,
            joyConHybridEnabled = prefs[Keys.JOYCON_HYBRID] ?: true,
            joyConOrientationWeight = prefs[Keys.JOYCON_ORIENT_WEIGHT] ?: 0.92f,
            joyConGyroSensitivity = prefs[Keys.JOYCON_GYRO_SENS] ?: 1.00f,
            joyConSmoothing = prefs[Keys.JOYCON_SMOOTHING] ?: 0.28f,
            joyConPositionDepthScale = prefs[Keys.JOYCON_DEPTH_SCALE] ?: 1.00f,
            joyConHoldWhenOutOfView = prefs[Keys.JOYCON_HOLD_OOV] ?: true,
            joyConSwapHands = prefs[Keys.JOYCON_SWAP_HANDS] ?: false,
            vrPaintEnabled = prefs[Keys.VR_PAINT_ENABLED] ?: true,
            activeLocalApp = prefs[Keys.ACTIVE_LOCAL_APP]?.let { runCatching { LocalVrApp.valueOf(it) }.getOrNull() }
                ?: LocalVrApp.PAINT,
            widgetsVisible = prefs[Keys.WIDGETS_VISIBLE] ?: true,
            lightingPreset = prefs[Keys.LIGHTING_PRESET]?.let { runCatching { VrLightingPreset.valueOf(it) }.getOrNull() }
                ?: VrLightingPreset.COZY_HEARTH,
            volumetricRaysEnabled = prefs[Keys.VOLUMETRIC_RAYS] ?: true,
            reverseLandscape = prefs[Keys.REVERSE_LANDSCAPE] ?: false,
            showHudTelemetry = prefs[Keys.SHOW_HUD] ?: true
        )
    }

    suspend fun saveSettings(settings: VrSettings) {
        context.vrDataStore.edit { prefs ->
            prefs[Keys.HOST_IP] = settings.hostIp
            prefs[Keys.HOST_PORT] = settings.hostPort
            prefs[Keys.HTTP_PATH] = settings.httpStreamPath
            prefs[Keys.PROTOCOL] = settings.protocol.name
            prefs[Keys.ENV_MODE] = settings.environmentMode.name
            prefs[Keys.COZY_WARMTH] = settings.cozyWarmth
            prefs[Keys.WINDOW_RAIN] = settings.windowRainEnabled
            prefs[Keys.COZY_SOUND_MODE] = settings.cozySoundMode.name
            prefs[Keys.COZY_SOUND_VOLUME] = settings.cozySoundVolume
            prefs[Keys.LAYOUT_MODE] = settings.layoutMode.name
            prefs[Keys.BORDER_STYLE] = settings.borderStyle.name
            prefs[Keys.CURVATURE] = settings.screenCurvature
            prefs[Keys.CORNER_RADIUS] = settings.cornerRadius
            prefs[Keys.BORDER_THICKNESS] = settings.borderThickness
            prefs[Keys.BORDER_GLOW] = settings.borderGlowIntensity
            prefs[Keys.SCREEN_SCALE] = settings.screenScale
            prefs[Keys.SCREEN_DISTANCE] = settings.screenDistance
            prefs[Keys.FLOATING_LEVITATION] = settings.floatingLevitation
            prefs[Keys.AURORA_THEME] = settings.auroraTheme.name
            prefs[Keys.AURORA_SPEED] = settings.auroraSpeed
            prefs[Keys.AURORA_INTENSITY] = settings.auroraIntensity
            prefs[Keys.STEREO_ENABLED] = settings.stereoEnabled
            prefs[Keys.IPD_MM] = settings.ipdMm
            prefs[Keys.BARREL_DISTORTION] = settings.barrelDistortion
            prefs[Keys.FOV_DEGREES] = settings.fovDegrees
            prefs[Keys.TARGET_HZ] = settings.targetRefreshHz
            prefs[Keys.HEAD_TRACKING] = settings.headTrackingEnabled
            prefs[Keys.HEAD_SENSITIVITY] = settings.headSensitivity
            prefs[Keys.POSITIONAL_6DOF] = settings.positionalTracking6DoF
            prefs[Keys.HAND_CONTROL_MODE] = settings.handControlMode.name
            prefs[Keys.TRACKING_HAND_SELECTION] = settings.trackingHandSelection.name
            prefs[Keys.HAND_TRACKING] = settings.handTrackingEnabled
            prefs[Keys.JOYCON_HYBRID] = settings.joyConHybridEnabled
            prefs[Keys.JOYCON_ORIENT_WEIGHT] = settings.joyConOrientationWeight
            prefs[Keys.JOYCON_GYRO_SENS] = settings.joyConGyroSensitivity
            prefs[Keys.JOYCON_SMOOTHING] = settings.joyConSmoothing
            prefs[Keys.JOYCON_DEPTH_SCALE] = settings.joyConPositionDepthScale
            prefs[Keys.JOYCON_HOLD_OOV] = settings.joyConHoldWhenOutOfView
            prefs[Keys.JOYCON_SWAP_HANDS] = settings.joyConSwapHands
            prefs[Keys.VR_PAINT_ENABLED] = settings.vrPaintEnabled
            prefs[Keys.ACTIVE_LOCAL_APP] = settings.activeLocalApp.name
            prefs[Keys.WIDGETS_VISIBLE] = settings.widgetsVisible
            prefs[Keys.LIGHTING_PRESET] = settings.lightingPreset.name
            prefs[Keys.VOLUMETRIC_RAYS] = settings.volumetricRaysEnabled
            prefs[Keys.REVERSE_LANDSCAPE] = settings.reverseLandscape
            prefs[Keys.SHOW_HUD] = settings.showHudTelemetry
        }
    }
}
