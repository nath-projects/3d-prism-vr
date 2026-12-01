package com.example.vr

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.example.data.TrackingHandSelection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class JoyConHandPose(
    val isConnected: Boolean = false,
    val hasImu: Boolean = false,
    val isRightHand: Boolean = true,
    val deviceName: String = "",
    val sourceLabel: String = "",
    // Smooth unit quaternion in Head-Local OpenGL frame (+X right, +Y up, -Z forward)
    val qw: Float = 1f,
    val qx: Float = 0f,
    val qy: Float = 0f,
    val qz: Float = 0f,
    // Instant controller inputs (0 ms latency!)
    val isTriggerPressed: Boolean = false,
    val isSecondaryPressed: Boolean = false,
    val stickX: Float = 0f,
    val stickY: Float = 0f,
    val lastPacketNs: Long = 0L,
    val imuRateHz: Int = 0,
    // Gravity-compensated world linear acceleration (m/s²) & angular speed (rad/s) for 6DoF spatial tracking
    val linAccX: Float = 0f,
    val linAccY: Float = 0f,
    val linAccZ: Float = 0f,
    val angSpeedRadSec: Float = 0f,
    val hasAccel: Boolean = false
)

data class JoyConStatusSnapshot(
    val leftConnected: Boolean = false,
    val rightConnected: Boolean = false,
    val leftHasImu: Boolean = false,
    val rightHasImu: Boolean = false,
    val leftName: String = "",
    val rightName: String = "",
    val leftTrigger: Boolean = false,
    val rightTrigger: Boolean = false,
    val udpBridgeActive: Boolean = false,
    val summaryLabel: String = "Aucun Joy-Con connecté",
    val leftImuHz: Int = 0,
    val rightImuHz: Int = 0,
    val leftSensorAttached: Boolean = false,
    val rightSensorAttached: Boolean = false
)

internal enum class SideHint { LEFT, RIGHT, UNKNOWN }

internal enum class ImuAxisProfile {
    JOYCON_LEFT,
    JOYCON_RIGHT,
    GENERIC_OPENGL
}

internal data class ControllerDeviceDescriptor(
    val id: Int,
    val name: String,
    val vendorId: Int,
    val productId: Int,
    val hasGamepadButtons: Boolean,
    val hasImuSensor: Boolean,
    val sideHint: SideHint
)

internal data class PairedControllerChannels(
    val leftDeviceIds: List<Int>,
    val rightDeviceIds: List<Int>
)

/**
 * Dual-Source 120–240 Hz Joy-Con IMU & Button Manager:
 *
 * 1. **Direct Android Bluetooth Joy-Cons** (Android 12+ `InputDevice.sensorManager`):
 *    - Properly pairs BOTH split `hid-nintendo` nodes (`"Joy-Con (R)"` gamepad + `"Joy-Con (R) (IMU)"`
 *      sensor companion) onto the **same** hand channel so the gyroscope never gets dropped or bound
 *      to the opposite hand.
 *    - Automatic rate fallback (`SENSOR_DELAY_FASTEST -> GAME -> UI -> NORMAL`) + delayed re-scan
 *      for late-spawning Linux `hid-nintendo` IMU nodes.
 *    - Grip-agnostic tared-gravity 6-axis complementary filter with proper Joy-Con L/R OpenGL axis
 *      mapping and live packet-arrival telemetry.
 * 2. **Optional PC UDP Joy-Con Bridge (Port 9878)** from `PrismVR_PC_App.py`, for clones or Android
 *    kernels that don't expose Bluetooth HID IMU sensors (`JC|R|qw|qx|qy|qz|trig|sx|sy`).
 */
class JoyConControllerManager(context: Context) {

    companion object {
        const val UDP_JOYCON_PORT = 9878
        internal const val NINTENDO_VENDOR_ID = 0x057E
        internal const val JOYCON_L_PRODUCT_ID = 0x2006
        internal const val JOYCON_R_PRODUCT_ID = 0x2007

        /**
         * Pairs gamepad InputDevices and companion `(IMU)` InputDevices onto the SAME Left/Right
         * hand channels. Prevents Linux `hid-nintendo`'s split `"Joy-Con (R)"` + `"Joy-Con (R) (IMU)"`
         * nodes from spilling the IMU onto the wrong hand.
         */
        internal fun pairInputDevices(
            devices: List<ControllerDeviceDescriptor>,
            swapHands: Boolean,
            forcedHandSelection: TrackingHandSelection = TrackingHandSelection.BOTH
        ): PairedControllerChannels {
            val leftIds = linkedSetOf<Int>()
            val rightIds = linkedSetOf<Int>()

            var leftPad: ControllerDeviceDescriptor? = null
            var rightPad: ControllerDeviceDescriptor? = null
            val ambiguousPads = mutableListOf<ControllerDeviceDescriptor>()

            // Pass 1: assign primary gamepad / button controllers first
            val padDevices = devices.filter { it.hasGamepadButtons }
            for (dev in padDevices) {
                when (dev.sideHint) {
                    SideHint.LEFT -> if (leftPad == null) leftPad = dev else ambiguousPads.add(dev)
                    SideHint.RIGHT -> if (rightPad == null) rightPad = dev else ambiguousPads.add(dev)
                    SideHint.UNKNOWN -> ambiguousPads.add(dev)
                }
            }
            // Right hand first for single-controller ergonomics
            for (dev in ambiguousPads) {
                when {
                    rightPad == null -> rightPad = dev
                    leftPad == null -> leftPad = dev
                }
            }

            leftPad?.let { leftIds.add(it.id) }
            rightPad?.let { rightIds.add(it.id) }

            // Pass 2: attach sensor-only companion IMU nodes (e.g. "Joy-Con (R) (IMU)") to their matching hand
            val imuOnlyDevices = devices.filter { !it.hasGamepadButtons && it.hasImuSensor }
            for (imu in imuOnlyDevices) {
                val targetRight: Boolean? = when (imu.sideHint) {
                    SideHint.RIGHT -> true
                    SideHint.LEFT -> false
                    SideHint.UNKNOWN -> {
                        val matchesRightVidPid = rightPad != null &&
                            imu.vendorId != 0 &&
                            imu.vendorId == rightPad.vendorId &&
                            imu.productId == rightPad.productId
                        val matchesLeftVidPid = leftPad != null &&
                            imu.vendorId != 0 &&
                            imu.vendorId == leftPad.vendorId &&
                            imu.productId == leftPad.productId
                        when {
                            matchesRightVidPid && !matchesLeftVidPid -> true
                            matchesLeftVidPid && !matchesRightVidPid -> false
                            rightPad != null && leftPad == null -> true
                            leftPad != null && rightPad == null -> false
                            rightPad != null && !rightPad.hasImuSensor -> true
                            leftPad != null && !leftPad.hasImuSensor -> false
                            else -> true // Single IMU-only controller defaults to dominant Right hand
                        }
                    }
                }
                if (targetRight == true) {
                    rightIds.add(imu.id)
                } else if (targetRight == false) {
                    leftIds.add(imu.id)
                }
            }

            // Pass 3: swap full channels together if requested
            var outLeft = if (swapHands) rightIds.toList() else leftIds.toList()
            var outRight = if (swapHands) leftIds.toList() else rightIds.toList()

            // Pass 4: Single-Joy-Con forced-hand routing!
            // If user owns ONLY ONE Joy-Con (e.g. a Right Joy-Con) and chooses LEFT_ONLY mode
            // (or vice-versa), route that single Joy-Con seamlessly onto the chosen hand while
            // bindDevicesToChannel preserves its true physical chip ImuAxisProfile!
            when (forcedHandSelection) {
                TrackingHandSelection.LEFT_ONLY -> {
                    val chosen = if (outLeft.isNotEmpty()) outLeft else outRight
                    outLeft = chosen
                    outRight = emptyList()
                }
                TrackingHandSelection.RIGHT_ONLY -> {
                    val chosen = if (outRight.isNotEmpty()) outRight else outLeft
                    outRight = chosen
                    outLeft = emptyList()
                }
                TrackingHandSelection.BOTH -> Unit
            }

            return PairedControllerChannels(
                leftDeviceIds = outLeft,
                rightDeviceIds = outRight
            )
        }

        /**
         * Maps raw controller IMU (gyroscope rad/s or accelerometer m/s²) into right-handed OpenGL
         * Head-Local coordinates (`+X` right, `+Y` up, `-Z` forward). Every transform has det = +1.
         */
        internal fun mapRawImuToOpenGl(
            profile: ImuAxisProfile,
            rawX: Float,
            rawY: Float,
            rawZ: Float,
            out: FloatArray
        ) {
            when (profile) {
                // Nintendo Joy-Con (R) hid-nintendo raw chip axes:
                // +X toward ZR/top (-Z_gl), +Y left (-X_gl), +Z out of buttons (+Y_gl)
                ImuAxisProfile.JOYCON_RIGHT -> {
                    out[0] = -rawY
                    out[1] = rawZ
                    out[2] = -rawX
                }
                // Nintendo Joy-Con (L) hid-nintendo raw chip axes (PCB mirrored 180° around Z):
                // +X toward bottom (+Z_gl), +Y right (+X_gl), +Z out of buttons (+Y_gl)
                ImuAxisProfile.JOYCON_LEFT -> {
                    out[0] = rawY
                    out[1] = rawZ
                    out[2] = rawX
                }
                // Standard Android game controller sensor frame (DualSense / Pro Controller)
                ImuAxisProfile.GENERIC_OPENGL -> {
                    out[0] = rawX
                    out[1] = rawY
                    out[2] = rawZ
                }
            }
        }

        internal fun detectSideHint(name: String, vendorId: Int, productId: Int): SideHint {
            if (vendorId == NINTENDO_VENDOR_ID) {
                if (productId == JOYCON_L_PRODUCT_ID) return SideHint.LEFT
                if (productId == JOYCON_R_PRODUCT_ID) return SideHint.RIGHT
            }
            val n = name.lowercase()
            return when {
                n.contains("(l)") || n.endsWith(" l") || n.contains(" l ") ||
                    n.contains("left") || n.contains("gauche") -> SideHint.LEFT
                n.contains("(r)") || n.endsWith(" r") || n.contains(" r ") ||
                    n.contains("right") || n.contains("droit") -> SideHint.RIGHT
                else -> SideHint.UNKNOWN
            }
        }

        internal fun detectAxisProfile(name: String, vendorId: Int, productId: Int, isRightFallback: Boolean): ImuAxisProfile {
            if (vendorId == NINTENDO_VENDOR_ID) {
                if (productId == JOYCON_L_PRODUCT_ID) return ImuAxisProfile.JOYCON_LEFT
                if (productId == JOYCON_R_PRODUCT_ID) return ImuAxisProfile.JOYCON_RIGHT
            }
            val n = name.lowercase()
            val isJoyCon = n.contains("joy-con") || n.contains("joycon")
            if (isJoyCon) {
                return when (detectSideHint(name, vendorId, productId)) {
                    SideHint.LEFT -> ImuAxisProfile.JOYCON_LEFT
                    SideHint.RIGHT -> ImuAxisProfile.JOYCON_RIGHT
                    SideHint.UNKNOWN -> if (isRightFallback) ImuAxisProfile.JOYCON_RIGHT else ImuAxisProfile.JOYCON_LEFT
                }
            }
            return ImuAxisProfile.GENERIC_OPENGL
        }
    }

    private val inputManager = context.getSystemService(Context.INPUT_SERVICE) as InputManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val lock = Any()
    private val leftState = JoyConChannelState(isRight = false)
    private val rightState = JoyConChannelState(isRight = true)

    private val activeSensors = mutableMapOf<Int, BoundDeviceSensors>()
    private var deviceSideMap = mutableMapOf<Int, Boolean>() // deviceId -> isRight

    private val recenterCounter = AtomicInteger(0)
    val recenterGeneration: Int
        get() = recenterCounter.get()

    @Volatile
    var swapHands: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                refreshConnectedDevices()
            }
        }

    @Volatile
    var forcedHandSelection: TrackingHandSelection = TrackingHandSelection.BOTH
        set(value) {
            if (field != value) {
                field = value
                refreshConnectedDevices()
            }
        }

    @Volatile
    var onRecenterRequested: (() -> Unit)? = null

    private val _status = MutableStateFlow(JoyConStatusSnapshot())
    val status: StateFlow<JoyConStatusSnapshot> = _status.asStateFlow()

    private var isRunning = false
    private var udpThread: Thread? = null
    private var udpSocket: DatagramSocket? = null
    @Volatile
    private var lastUdpPacketNs = 0L
    @Volatile
    private var lastLiveImuStatusPublishNs = 0L

    private val delayedRefreshRunnable = Runnable {
        if (isRunning) refreshConnectedDevices()
    }

    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {
            refreshConnectedDevices()
            // Linux hid-nintendo often spawns the companion "(IMU)" InputDevice 300-1200ms later
            scheduleDelayedImuRescan()
        }

        override fun onInputDeviceRemoved(deviceId: Int) {
            refreshConnectedDevices()
        }

        override fun onInputDeviceChanged(deviceId: Int) {
            refreshConnectedDevices()
            scheduleDelayedImuRescan()
        }
    }

    fun start() {
        if (isRunning) return
        isRunning = true
        inputManager.registerInputDeviceListener(deviceListener, mainHandler)
        refreshConnectedDevices()
        startUdpBridgeListener()
    }

    fun stop() {
        if (!isRunning) return
        isRunning = false
        mainHandler.removeCallbacks(delayedRefreshRunnable)
        runCatching { inputManager.unregisterInputDeviceListener(deviceListener) }
        synchronized(lock) {
            activeSensors.values.forEach { it.release() }
            activeSensors.clear()
            deviceSideMap.clear()
            leftState.resetConnection()
            rightState.resetConnection()
        }
        stopUdpBridgeListener()
        publishStatusLockedSafe()
    }

    private fun scheduleDelayedImuRescan() {
        mainHandler.removeCallbacks(delayedRefreshRunnable)
        mainHandler.postDelayed(delayedRefreshRunnable, 650L)
        mainHandler.postDelayed({ if (isRunning) refreshConnectedDevices() }, 1800L)
    }

    fun refreshConnectedDevices() {
        synchronized(lock) {
            val ids = inputManager.inputDeviceIds
            val deviceById = LinkedHashMap<Int, InputDevice>()
            val descriptors = mutableListOf<ControllerDeviceDescriptor>()

            for (id in ids) {
                val dev = inputManager.getInputDevice(id) ?: continue
                val desc = inspectControllerDevice(dev) ?: continue
                deviceById[id] = dev
                descriptors.add(desc)
            }

            val paired = pairInputDevices(descriptors, swapHands, forcedHandSelection)
            val allBoundIds = (paired.leftDeviceIds + paired.rightDeviceIds).toSet()

            // Release sensors for removed or unbound devices
            val toRemove = activeSensors.keys.filter { it !in allBoundIds }
            for (rid in toRemove) {
                activeSensors.remove(rid)?.release()
            }

            deviceSideMap.clear()
            val leftDevices = paired.leftDeviceIds.mapNotNull { deviceById[it] }
            val rightDevices = paired.rightDeviceIds.mapNotNull { deviceById[it] }

            bindDevicesToChannel(leftDevices, leftState, isRight = false)
            bindDevicesToChannel(rightDevices, rightState, isRight = true)
        }
        publishStatusLockedSafe()
    }

    fun recenterAll() {
        recenterCounter.incrementAndGet()
        synchronized(lock) {
            leftState.tareCurrentOrientation()
            rightState.tareCurrentOrientation()
        }
    }

    fun sampleLeft(nowNs: Long, dtSec: Float, sensitivity: Float, smoothing: Float): JoyConHandPose {
        synchronized(lock) {
            return leftState.sample(nowNs, dtSec, sensitivity, smoothing)
        }
    }

    fun sampleRight(nowNs: Long, dtSec: Float, sensitivity: Float, smoothing: Float): JoyConHandPose {
        synchronized(lock) {
            return rightState.sample(nowNs, dtSec, sensitivity, smoothing)
        }
    }

    fun getStickY(isRight: Boolean): Float {
        synchronized(lock) {
            val ch = if (isRight) rightState else leftState
            val udpAlive = ch.isUdpAlive(System.nanoTime())
            return if (udpAlive && abs(ch.udpStickY) > abs(ch.btStickY)) ch.udpStickY else ch.btStickY
        }
    }

    /**
     * Handles Bluetooth Joy-Con / gamepad buttons forwarded from MainActivity.
     * Returns true if consumed during active VR mode.
     */
    fun onKeyEvent(event: KeyEvent, isVrActive: Boolean): Boolean {
        val dev = event.device ?: return false
        if (inspectControllerDevice(dev) == null) return false

        val isRight = synchronized(lock) {
            deviceSideMap[dev.id] ?: (detectSideHint(dev.name.orEmpty(), dev.vendorId, dev.productId) != SideHint.LEFT)
        }
        val state = if (isRight) rightState else leftState
        val isDown = event.action == KeyEvent.ACTION_DOWN

        when (event.keyCode) {
            // Triggers & primary grab buttons (ZL / ZR / L / R / A / B / R2 / L2)
            KeyEvent.KEYCODE_BUTTON_L1,
            KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_BUTTON_L2,
            KeyEvent.KEYCODE_BUTTON_R2,
            KeyEvent.KEYCODE_BUTTON_A,
            KeyEvent.KEYCODE_BUTTON_B,
            KeyEvent.KEYCODE_BUTTON_C,
            KeyEvent.KEYCODE_BUTTON_Z -> {
                synchronized(lock) {
                    state.btTriggerPressed = isDown
                    state.lastInputNs = System.nanoTime()
                }
                publishStatusLockedSafe()
                return isVrActive
            }

            // Secondary action (X / Y / SL / SR)
            KeyEvent.KEYCODE_BUTTON_X,
            KeyEvent.KEYCODE_BUTTON_Y -> {
                synchronized(lock) {
                    state.btSecondaryPressed = isDown
                    state.lastInputNs = System.nanoTime()
                }
                return isVrActive
            }

            // Recenter Joy-Con & VR view (L3 / R3 / + / - / Start / Select / Mode)
            KeyEvent.KEYCODE_BUTTON_THUMBL,
            KeyEvent.KEYCODE_BUTTON_THUMBR,
            KeyEvent.KEYCODE_BUTTON_START,
            KeyEvent.KEYCODE_BUTTON_SELECT,
            KeyEvent.KEYCODE_BUTTON_MODE -> {
                if (isDown && event.repeatCount == 0) {
                    recenterAll()
                    onRecenterRequested?.invoke()
                }
                return isVrActive
            }
        }
        return false
    }

    fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val dev = event.device ?: return false
        if (inspectControllerDevice(dev) == null) return false
        val isRight = synchronized(lock) {
            deviceSideMap[dev.id] ?: (detectSideHint(dev.name.orEmpty(), dev.vendorId, dev.productId) != SideHint.LEFT)
        }
        val state = if (isRight) rightState else leftState

        val sx = deadzone(event.getAxisValue(MotionEvent.AXIS_X), 0.12f)
        val sy = deadzone(event.getAxisValue(MotionEvent.AXIS_Y), 0.12f)
        val rz = deadzone(event.getAxisValue(MotionEvent.AXIS_RZ), 0.12f)
        val z = deadzone(event.getAxisValue(MotionEvent.AXIS_Z), 0.12f)
        val lTrig = event.getAxisValue(MotionEvent.AXIS_LTRIGGER)
        val rTrig = event.getAxisValue(MotionEvent.AXIS_RTRIGGER)

        synchronized(lock) {
            state.btStickX = if (abs(sx) >= abs(z)) sx else z
            state.btStickY = if (abs(sy) >= abs(rz)) -sy else -rz
            if (lTrig > 0.35f || rTrig > 0.35f) {
                state.btAnalogTriggerPressed = true
            } else if (lTrig < 0.15f && rTrig < 0.15f) {
                state.btAnalogTriggerPressed = false
            }
            state.lastInputNs = System.nanoTime()
        }
        return true
    }

    private fun inspectControllerDevice(device: InputDevice): ControllerDeviceDescriptor? {
        if (device.isVirtual) return null
        val sources = device.sources
        val hasGamepadButtons =
            (sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                (sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK

        val name = device.name.orEmpty()
        val nameLower = name.lowercase()
        val isNintendoOrJoyCon =
            device.vendorId == NINTENDO_VENDOR_ID ||
                nameLower.contains("joy-con") ||
                nameLower.contains("joycon") ||
                nameLower.contains("nintendo") ||
                nameLower.contains("pro controller") ||
                nameLower.contains("dualsense") ||
                nameLower.contains("dualshock") ||
                nameLower.contains("wireless controller")

        var hasImuSensor = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hasImuSensor = findDeviceImuSensors(device).hasAnyMotionSensor
        }

        // Accept gamepad controllers, Nintendo/Joy-Con devices, AND companion "(IMU)" sensor nodes
        val isImuCompanion = hasImuSensor && (isNintendoOrJoyCon || nameLower.contains("imu") || nameLower.contains("sensor") || nameLower.contains("controller"))
        if (!hasGamepadButtons && !isNintendoOrJoyCon && !isImuCompanion) {
            return null
        }

        return ControllerDeviceDescriptor(
            id = device.id,
            name = name,
            vendorId = device.vendorId,
            productId = device.productId,
            hasGamepadButtons = hasGamepadButtons,
            hasImuSensor = hasImuSensor,
            sideHint = detectSideHint(name, device.vendorId, device.productId)
        )
    }

    private data class DeviceImuSensors(
        val gyro: Sensor?,
        val accel: Sensor?,
        val rotVec: Sensor?
    ) {
        val hasAnyMotionSensor: Boolean
            get() = gyro != null || rotVec != null
    }

    private fun findDeviceImuSensors(device: InputDevice): DeviceImuSensors {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return DeviceImuSensors(null, null, null)
        }
        return runCatching {
            val sm = device.sensorManager
            val all = sm.getSensorList(Sensor.TYPE_ALL).orEmpty()
            val gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
                ?: all.firstOrNull { it.type == Sensor.TYPE_GYROSCOPE }
                ?: sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE_UNCALIBRATED)
                ?: all.firstOrNull { it.type == Sensor.TYPE_GYROSCOPE_UNCALIBRATED }
            val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
                ?: all.firstOrNull { it.type == Sensor.TYPE_ACCELEROMETER }
                ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER_UNCALIBRATED)
                ?: all.firstOrNull { it.type == Sensor.TYPE_ACCELEROMETER_UNCALIBRATED }
            val rotVec = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
                ?: all.firstOrNull { it.type == Sensor.TYPE_GAME_ROTATION_VECTOR }
                ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
                ?: all.firstOrNull { it.type == Sensor.TYPE_ROTATION_VECTOR }
            DeviceImuSensors(gyro = gyro, accel = accel, rotVec = rotVec)
        }.getOrElse { DeviceImuSensors(null, null, null) }
    }

    private fun registerSensorWithFallback(
        sm: SensorManager,
        listener: SensorEventListener,
        sensor: Sensor,
        preferFastest: Boolean
    ): Boolean {
        val rates = if (preferFastest) {
            intArrayOf(
                SensorManager.SENSOR_DELAY_FASTEST,
                SensorManager.SENSOR_DELAY_GAME,
                SensorManager.SENSOR_DELAY_UI,
                SensorManager.SENSOR_DELAY_NORMAL
            )
        } else {
            intArrayOf(
                SensorManager.SENSOR_DELAY_GAME,
                SensorManager.SENSOR_DELAY_UI,
                SensorManager.SENSOR_DELAY_NORMAL
            )
        }
        for (rate in rates) {
            val ok = runCatching { sm.registerListener(listener, sensor, rate) }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    private fun bindDevicesToChannel(
        devices: List<InputDevice>,
        channel: JoyConChannelState,
        isRight: Boolean
    ) {
        if (devices.isEmpty()) {
            channel.btConnected = false
            channel.btDeviceName = ""
            channel.btSensorAttached = false
            return
        }

        channel.btConnected = true
        val primaryName = devices.firstOrNull { !it.name.orEmpty().lowercase().contains("imu") }?.name
            ?: devices.first().name
        channel.btDeviceName = primaryName.orEmpty().ifBlank { if (isRight) "Joy-Con (R)" else "Joy-Con (L)" }

        var anySensorAttached = false

        for (device in devices) {
            deviceSideMap[device.id] = isRight
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) continue

            val existing = activeSensors[device.id]
            if (existing != null && existing.channel === channel) {
                if (existing.hasImu) anySensorAttached = true
                continue
            }
            existing?.release()
            activeSensors.remove(device.id)

            val sensors = findDeviceImuSensors(device)
            if (!sensors.hasAnyMotionSensor) continue

            val sm = device.sensorManager
            val axisProfile = detectAxisProfile(
                name = device.name.orEmpty(),
                vendorId = device.vendorId,
                productId = device.productId,
                isRightFallback = isRight
            )
            channel.axisProfile = axisProfile

            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val arrivalNs = System.nanoTime()
                    var shouldPublishStatus = false
                    synchronized(lock) {
                        val wasLive = channel.hasLiveBtImu(arrivalNs)
                        when (event.sensor.type) {
                            Sensor.TYPE_GYROSCOPE,
                            Sensor.TYPE_GYROSCOPE_UNCALIBRATED -> {
                                channel.onGyroSample(
                                    gxRaw = event.values[0],
                                    gyRaw = event.values[1],
                                    gzRaw = event.values[2],
                                    eventTimestampNs = event.timestamp,
                                    arrivalNs = arrivalNs
                                )
                            }
                            Sensor.TYPE_ACCELEROMETER,
                            Sensor.TYPE_ACCELEROMETER_UNCALIBRATED -> {
                                channel.onAccelSample(
                                    axRaw = event.values[0],
                                    ayRaw = event.values[1],
                                    azRaw = event.values[2]
                                )
                            }
                            Sensor.TYPE_GAME_ROTATION_VECTOR,
                            Sensor.TYPE_ROTATION_VECTOR -> {
                                channel.onRotationVectorSample(event.values, arrivalNs)
                            }
                        }
                        val isNowLive = channel.hasLiveBtImu(arrivalNs)
                        if (isNowLive && (!wasLive || arrivalNs - lastLiveImuStatusPublishNs > 2_000_000_000L)) {
                            lastLiveImuStatusPublishNs = arrivalNs
                            shouldPublishStatus = true
                        }
                    }
                    if (shouldPublishStatus) {
                        publishStatusLockedSafe()
                    }
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }

            // Prefer raw Gyro + Accel (so we control exact Joy-Con L/R axes & tared gravity!),
            // fallback to GameRotationVector only when raw gyro is unavailable.
            var registered = false
            if (sensors.gyro != null) {
                registered = registerSensorWithFallback(sm, listener, sensors.gyro, preferFastest = true)
                if (sensors.accel != null) {
                    registerSensorWithFallback(sm, listener, sensors.accel, preferFastest = false)
                }
            } else if (sensors.rotVec != null) {
                registered = registerSensorWithFallback(sm, listener, sensors.rotVec, preferFastest = true)
            }

            if (registered) {
                anySensorAttached = true
                activeSensors[device.id] = BoundDeviceSensors(sm, listener, channel, hasImu = true)
            }
        }

        channel.btSensorAttached = anySensorAttached
    }

    private fun startUdpBridgeListener() {
        stopUdpBridgeListener()
        val thread = Thread({
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(UDP_JOYCON_PORT))
                    soTimeout = 1000
                }
                udpSocket = sock
                val buf = ByteArray(512)
                val pkt = DatagramPacket(buf, buf.size)
                var lastStatusPublishNs = 0L

                while (isRunning && !Thread.currentThread().isInterrupted) {
                    try {
                        sock.receive(pkt)
                        val line = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8).trim()
                        val nowNs = System.nanoTime()
                        if (parseUdpTelemetryLine(line, nowNs)) {
                            lastUdpPacketNs = nowNs
                            if (nowNs - lastStatusPublishNs > 350_000_000L) {
                                lastStatusPublishNs = nowNs
                                publishStatusLockedSafe()
                            }
                        }
                    } catch (_: java.net.SocketTimeoutException) {
                        val nowNs = System.nanoTime()
                        if (lastUdpPacketNs > 0L && nowNs - lastUdpPacketNs > 1_500_000_000L) {
                            lastUdpPacketNs = 0L
                            publishStatusLockedSafe()
                        }
                    }
                }
            } catch (_: Exception) {
                // Socket closed cleanly
            } finally {
                runCatching { sock?.close() }
                if (udpSocket === sock) udpSocket = null
            }
        }, "PrismJoyConUdpBridge").apply {
            isDaemon = true
            start()
        }
        udpThread = thread
    }

    private fun stopUdpBridgeListener() {
        runCatching { udpSocket?.close() }
        udpSocket = null
        runCatching { udpThread?.interrupt() }
        udpThread = null
    }

    /**
     * Parses lightweight PC Joy-Con Bridge telemetry:
     * `JC|L|qw|qx|qy|qz|trigger|stickX|stickY|recenter` (or `JC|R|...`)
     */
    internal fun parseUdpTelemetryLine(line: String, nowNs: Long): Boolean {
        if (!line.startsWith("JC|")) return false
        val parts = line.split("|")
        if (parts.size < 7) return false
        val sideRaw = parts[1]
        val naturalRight = sideRaw.equals("R", ignoreCase = true)
        val isRight = when (forcedHandSelection) {
            TrackingHandSelection.LEFT_ONLY -> false
            TrackingHandSelection.RIGHT_ONLY -> true
            TrackingHandSelection.BOTH -> if (swapHands) !naturalRight else naturalRight
        }

        val qw = parts[2].toFloatOrNull() ?: return false
        val qx = parts[3].toFloatOrNull() ?: return false
        val qy = parts[4].toFloatOrNull() ?: return false
        val qz = parts[5].toFloatOrNull() ?: return false
        val trig = (parts[6].toIntOrNull() ?: 0) != 0
        val sx = parts.getOrNull(7)?.toFloatOrNull()?.coerceIn(-1f, 1f) ?: 0f
        val sy = parts.getOrNull(8)?.toFloatOrNull()?.coerceIn(-1f, 1f) ?: 0f
        val recenter = (parts.getOrNull(9)?.toIntOrNull() ?: 0) != 0

        synchronized(lock) {
            val ch = if (isRight) rightState else leftState
            ch.onUdpQuaternionPacket(qw, qx, qy, qz, trig, sx, sy, nowNs)
        }
        if (recenter) {
            recenterAll()
            onRecenterRequested?.invoke()
        }
        return true
    }

    private fun publishStatusLockedSafe() {
        val nowNs = System.nanoTime()
        val snap = synchronized(lock) {
            val lUdp = leftState.isUdpAlive(nowNs)
            val rUdp = rightState.isUdpAlive(nowNs)
            val lConn = leftState.btConnected || lUdp
            val rConn = rightState.btConnected || rUdp
            val lLiveBt = leftState.hasLiveBtImu(nowNs)
            val rLiveBt = rightState.hasLiveBtImu(nowNs)
            val lImu = lLiveBt || lUdp
            val rImu = rLiveBt || rUdp
            val lHz = if (lLiveBt) leftState.estimatedImuHz else if (lUdp) 120 else 0
            val rHz = if (rLiveBt) rightState.estimatedImuHz else if (rUdp) 120 else 0

            val summary = when {
                lConn && rConn -> {
                    val hz = maxOf(lHz, rHz)
                    if (lImu || rImu) "Joy-Con G+D • Gyro ${hz}Hz" else "Joy-Con G+D • Arm Caméra"
                }
                rConn -> if (rImu) "Joy-Con D • Gyro ${rHz}Hz" else "Joy-Con D • Arm Caméra"
                lConn -> if (lImu) "Joy-Con G • Gyro ${lHz}Hz" else "Joy-Con G • Arm Caméra"
                else -> "Aucun Joy-Con détecté"
            }
            JoyConStatusSnapshot(
                leftConnected = lConn,
                rightConnected = rConn,
                leftHasImu = lImu,
                rightHasImu = rImu,
                leftName = leftState.btDeviceName.ifBlank { if (lUdp) "Joy-Con G (Pont PC)" else "" },
                rightName = rightState.btDeviceName.ifBlank { if (rUdp) "Joy-Con D (Pont PC)" else "" },
                leftTrigger = leftState.isAnyTriggerPressed(nowNs),
                rightTrigger = rightState.isAnyTriggerPressed(nowNs),
                udpBridgeActive = lUdp || rUdp,
                summaryLabel = summary,
                leftImuHz = lHz,
                rightImuHz = rHz,
                leftSensorAttached = leftState.btSensorAttached,
                rightSensorAttached = rightState.btSensorAttached
            )
        }
        _status.value = snap
    }

    private fun deadzone(value: Float, dz: Float): Float {
        if (abs(value) < dz) return 0f
        return ((abs(value) - dz) / (1f - dz)) * if (value >= 0f) 1f else -1f
    }

    private class BoundDeviceSensors(
        val sm: SensorManager,
        val listener: SensorEventListener,
        val channel: JoyConChannelState,
        val hasImu: Boolean
    ) {
        fun release() {
            runCatching { sm.unregisterListener(listener) }
        }
    }

    /**
     * Per-Joy-Con quaternion IMU integrator + grip-agnostic tared-gravity tilt stabilizer +
     * smooth 120Hz SLERP sampler.
     */
    internal class JoyConChannelState(val isRight: Boolean) {
        var btConnected = false
        var btSensorAttached = false
        var btDeviceName = ""
        var axisProfile: ImuAxisProfile = if (isRight) ImuAxisProfile.JOYCON_RIGHT else ImuAxisProfile.JOYCON_LEFT
        var btTriggerPressed = false
        var btAnalogTriggerPressed = false
        var btSecondaryPressed = false
        var btStickX = 0f
        var btStickY = 0f
        var lastInputNs = 0L

        // Live Bluetooth IMU health telemetry
        private var btImuPackets = 0L
        private var lastBtImuArrivalNs = 0L
        private var smoothedImuHz = 0f
        val estimatedImuHz: Int
            get() = smoothedImuHz.roundToInt().coerceIn(0, 500)

        // UDP bridge channel
        var udpLastNs = 0L
        var udpTriggerPressed = false
        var udpStickX = 0f
        var udpStickY = 0f

        // Orientation state: raw integrated / absolute quaternion + tare inverse
        private var usesAbsoluteQuaternion = false
        private var rawQw = 1f; private var rawQx = 0f; private var rawQy = 0f; private var rawQz = 0f
        private var tareQw = 1f; private var tareQx = 0f; private var tareQy = 0f; private var tareQz = 0f
        private var hasTaredOnce = false
        private var hasTaredWithGripBasis = false

        // Render-smoothed quaternion at 120Hz
        private var smoothQw = 1f; private var smoothQx = 0f; private var smoothQy = 0f; private var smoothQz = 0f

        // Gyro integration (Midpoint RK2 + Mahony PI gravity stabilizer + automatic stationary bias calibration)
        private var lastGyroEventTsNs = 0L
        private var lastGyroArrivalNs = 0L
        private var prevGx = 0f; private var prevGy = 0f; private var prevGz = 0f
        private var hasPrevGyro = false
        private var biasX = 0f; private var biasY = 0f; private var biasZ = 0f
        private var biasSamples = 0
        private var errIntX = 0f; private var errIntY = 0f; private var errIntZ = 0f
        private var lastAngSpeed = 0f
        private var rawAccX = 0f; private var rawAccY = 0f; private var rawAccZ = 9.81f
        private var instAccX = 0f; private var instAccY = 0f; private var instAccZ = 9.81f
        private var worldLinAccX = 0f; private var worldLinAccY = 0f; private var worldLinAccZ = 0f
        private var instantAccMag = 9.81f
        private var hasRawAccel = false
        private val worldAccScratch = FloatArray(3)

        // Grip-adaptive orthonormal basis rows [rightRow, upRow, backRow] mapping raw IMU -> OpenGL
        // Automatically adapts whether user holds Joy-Con flat, angled 45°, or upright like a VR wand!
        private val rightRow = FloatArray(3)
        private val upRow = FloatArray(3)
        private val backRow = FloatArray(3)
        private var hasGripBasis = false

        private val mappedScratch = FloatArray(3)

        init {
            setDefaultGripBasis()
        }

        private fun setDefaultGripBasis() {
            when (axisProfile) {
                ImuAxisProfile.JOYCON_RIGHT -> {
                    rightRow[0] = 0f; rightRow[1] = -1f; rightRow[2] = 0f
                    upRow[0] = 0f; upRow[1] = 0f; upRow[2] = 1f
                    backRow[0] = -1f; backRow[1] = 0f; backRow[2] = 0f
                }
                ImuAxisProfile.JOYCON_LEFT -> {
                    rightRow[0] = 0f; rightRow[1] = 1f; rightRow[2] = 0f
                    upRow[0] = 0f; upRow[1] = 0f; upRow[2] = 1f
                    backRow[0] = 1f; backRow[1] = 0f; backRow[2] = 0f
                }
                ImuAxisProfile.GENERIC_OPENGL -> {
                    rightRow[0] = 1f; rightRow[1] = 0f; rightRow[2] = 0f
                    upRow[0] = 0f; upRow[1] = 1f; upRow[2] = 0f
                    backRow[0] = 0f; backRow[1] = 0f; backRow[2] = 1f
                }
            }
            hasGripBasis = false
        }

        private fun updateGripBasisFromAccel() {
            if (!hasRawAccel) {
                setDefaultGripBasis()
                return
            }
            val mag = sqrt(rawAccX * rawAccX + rawAccY * rawAccY + rawAccZ * rawAccZ)
            if (mag !in 6.5f..13.5f) return

            // Up axis in raw sensor frame = exact measured gravity direction at tare time
            val ux = rawAccX / mag
            val uy = rawAccY / mag
            val uz = rawAccZ / mag

            // Nominal right axis of controller in raw sensor frame
            var rnx: Float; var rny: Float; var rnz: Float
            when (axisProfile) {
                ImuAxisProfile.JOYCON_RIGHT -> { rnx = 0f; rny = -1f; rnz = 0f }
                ImuAxisProfile.JOYCON_LEFT -> { rnx = 0f; rny = 1f; rnz = 0f }
                ImuAxisProfile.GENERIC_OPENGL -> { rnx = 1f; rny = 0f; rnz = 0f }
            }

            // Gram-Schmidt orthogonalize right against up
            var dot = rnx * ux + rny * uy + rnz * uz
            var rx = rnx - dot * ux
            var ry = rny - dot * uy
            var rz = rnz - dot * uz
            var rLen = sqrt(rx * rx + ry * ry + rz * rz)
            if (rLen < 0.25f) {
                // Fallback if held sideways (e.g. horizontal Joy-Con grip)
                rnx = if (axisProfile == ImuAxisProfile.JOYCON_LEFT) -1f else 1f
                rny = 0f; rnz = 0f
                dot = rnx * ux + rny * uy + rnz * uz
                rx = rnx - dot * ux; ry = rny - dot * uy; rz = rnz - dot * uz
                rLen = sqrt(rx * rx + ry * ry + rz * rz).coerceAtLeast(1e-4f)
            }
            rx /= rLen; ry /= rLen; rz /= rLen

            // Back (+Z_gl) = Right × Up (guaranteed right-handed, det = +1)
            val bx = ry * uz - rz * uy
            val by = rz * ux - rx * uz
            val bz = rx * uy - ry * ux
            val bLen = sqrt(bx * bx + by * by + bz * bz).coerceAtLeast(1e-4f)

            rightRow[0] = rx; rightRow[1] = ry; rightRow[2] = rz
            upRow[0] = ux; upRow[1] = uy; upRow[2] = uz
            backRow[0] = bx / bLen; backRow[1] = by / bLen; backRow[2] = bz / bLen
            hasGripBasis = true
        }

        private fun mapWithGripBasis(vx: Float, vy: Float, vz: Float, out: FloatArray) {
            if (!hasGripBasis) {
                mapRawImuToOpenGl(axisProfile, vx, vy, vz, out)
            } else {
                out[0] = rightRow[0] * vx + rightRow[1] * vy + rightRow[2] * vz
                out[1] = upRow[0] * vx + upRow[1] * vy + upRow[2] * vz
                out[2] = backRow[0] * vx + backRow[1] * vy + backRow[2] * vz
            }
        }

        fun resetConnection() {
            btConnected = false
            btSensorAttached = false
            btDeviceName = ""
            btTriggerPressed = false
            btAnalogTriggerPressed = false
            btSecondaryPressed = false
            btStickX = 0f
            btStickY = 0f
            btImuPackets = 0L
            lastBtImuArrivalNs = 0L
            smoothedImuHz = 0f
            lastGyroEventTsNs = 0L
            lastGyroArrivalNs = 0L
            prevGx = 0f; prevGy = 0f; prevGz = 0f
            hasPrevGyro = false
            biasX = 0f; biasY = 0f; biasZ = 0f
            biasSamples = 0
            errIntX = 0f; errIntY = 0f; errIntZ = 0f
            lastAngSpeed = 0f
            instantAccMag = 9.81f
            instAccX = 0f; instAccY = 0f; instAccZ = 9.81f
            worldLinAccX = 0f; worldLinAccY = 0f; worldLinAccZ = 0f
            hasRawAccel = false
            setDefaultGripBasis()
            hasTaredOnce = false
            hasTaredWithGripBasis = false
            usesAbsoluteQuaternion = false
            rawQw = 1f; rawQx = 0f; rawQy = 0f; rawQz = 0f
            tareQw = 1f; tareQx = 0f; tareQy = 0f; tareQz = 0f
            smoothQw = 1f; smoothQx = 0f; smoothQy = 0f; smoothQz = 0f
        }

        fun hasLiveBtImu(nowNs: Long): Boolean {
            return btImuPackets >= 2L && lastBtImuArrivalNs > 0L && (nowNs - lastBtImuArrivalNs) < 1_500_000_000L
        }

        fun isUdpAlive(nowNs: Long): Boolean {
            return udpLastNs > 0L && (nowNs - udpLastNs) < 1_200_000_000L
        }

        fun isAnyTriggerPressed(nowNs: Long): Boolean {
            val udpLive = isUdpAlive(nowNs)
            return btTriggerPressed || btAnalogTriggerPressed || (udpLive && udpTriggerPressed)
        }

        fun onAccelSample(axRaw: Float, ayRaw: Float, azRaw: Float) {
            val instMag = sqrt(axRaw * axRaw + ayRaw * ayRaw + azRaw * azRaw)
            if (instMag.isFinite()) {
                instantAccMag = instMag
                instAccX = axRaw; instAccY = ayRaw; instAccZ = azRaw
            }
            if (!hasRawAccel) {
                rawAccX = axRaw; rawAccY = ayRaw; rawAccZ = azRaw
                hasRawAccel = true
                updateGripBasisFromAccel()
                // If gyro arrived a few milliseconds before the first accel packet, zero initial
                // orientation cleanly onto the gravity-leveled grip basis so forward laser stays level!
                if (hasGripBasis && !hasTaredWithGripBasis && !usesAbsoluteQuaternion) {
                    rawQw = 1f; rawQx = 0f; rawQy = 0f; rawQz = 0f
                    tareQw = 1f; tareQx = 0f; tareQy = 0f; tareQz = 0f
                    errIntX = 0f; errIntY = 0f; errIntZ = 0f
                    hasTaredOnce = true
                    hasTaredWithGripBasis = true
                }
            } else {
                // Only update filtered gravity vector strongly when near 1G (rejects fast linear swings!)
                val gDev = abs(instMag - 9.81f)
                val alpha = if (gDev < 0.75f) 0.24f else if (gDev < 1.8f) 0.06f else 0.01f
                rawAccX += (axRaw - rawAccX) * alpha
                rawAccY += (ayRaw - rawAccY) * alpha
                rawAccZ += (azRaw - rawAccZ) * alpha
                if (!hasGripBasis) {
                    updateGripBasisFromAccel()
                    if (hasGripBasis && !hasTaredWithGripBasis && !usesAbsoluteQuaternion) {
                        rawQw = 1f; rawQx = 0f; rawQy = 0f; rawQz = 0f
                        tareQw = 1f; tareQx = 0f; tareQy = 0f; tareQz = 0f
                        errIntX = 0f; errIntY = 0f; errIntZ = 0f
                        hasTaredOnce = true
                        hasTaredWithGripBasis = true
                    }
                }
            }
            // Compute real-time gravity-compensated Head-Local world linear acceleration for 6DoF spatial tracking!
            mapWithGripBasis(instAccX, instAccY, instAccZ, mappedScratch)
            val effW: Float; val effX: Float; val effY: Float; val effZ: Float
            if (usesAbsoluteQuaternion) {
                effW = tareQw * rawQw - tareQx * rawQx - tareQy * rawQy - tareQz * rawQz
                effX = tareQw * rawQx + tareQx * rawQw + tareQy * rawQz - tareQz * rawQy
                effY = tareQw * rawQy - tareQx * rawQz + tareQy * rawQw + tareQz * rawQx
                effZ = tareQw * rawQz + tareQx * rawQy - tareQy * rawQx + tareQz * rawQw
            } else {
                effW = rawQw; effX = rawQx; effY = rawQy; effZ = rawQz
            }
            HybridHandFusionEngine.rotateVecByQuaternion(
                mappedScratch[0], mappedScratch[1], mappedScratch[2],
                effW, effX, effY, effZ,
                worldAccScratch
            )
            // Subtract world gravity (0, +9.81, 0) & apply light noise filter (keeps 120Hz responsiveness!)
            val linX = worldAccScratch[0]
            val linY = worldAccScratch[1] - 9.81f
            val linZ = worldAccScratch[2]
            if (linX.isFinite() && linY.isFinite() && linZ.isFinite()) {
                worldLinAccX = worldLinAccX * 0.28f + linX * 0.72f
                worldLinAccY = worldLinAccY * 0.28f + linY * 0.72f
                worldLinAccZ = worldLinAccZ * 0.28f + linZ * 0.72f
            }
        }

        fun onRotationVectorSample(values: FloatArray, arrivalNs: Long) {
            val qx = values[0]
            val qy = values[1]
            val qz = values[2]
            val qw = if (values.size >= 4) {
                values[3]
            } else {
                sqrt((1f - qx * qx - qy * qy - qz * qz).coerceAtLeast(0f))
            }
            val n = sqrt(qw * qw + qx * qx + qy * qy + qz * qz).coerceAtLeast(1e-5f)
            usesAbsoluteQuaternion = true
            rawQw = qw / n; rawQx = qx / n; rawQy = qy / n; rawQz = qz / n
            if (!hasTaredOnce) {
                tareCurrentOrientation()
            }
            if (lastBtImuArrivalNs > 0L) {
                val dt = ((arrivalNs - lastBtImuArrivalNs) / 1_000_000_000.0).toFloat()
                if (dt in 0.001f..0.25f) {
                    val hz = 1f / dt
                    smoothedImuHz = if (smoothedImuHz == 0f) hz else smoothedImuHz * 0.88f + hz * 0.12f
                }
            }
            btImuPackets++
            lastBtImuArrivalNs = arrivalNs
            lastInputNs = arrivalNs
        }

        fun onGyroSample(
            gxRaw: Float,
            gyRaw: Float,
            gzRaw: Float,
            eventTimestampNs: Long,
            arrivalNs: Long
        ) {
            btImuPackets++
            val prevArrival = lastBtImuArrivalNs
            lastBtImuArrivalNs = arrivalNs
            lastInputNs = arrivalNs

            val dtFromEvent = if (lastGyroEventTsNs > 0L && eventTimestampNs > lastGyroEventTsNs) {
                ((eventTimestampNs - lastGyroEventTsNs) / 1_000_000_000.0).toFloat()
            } else {
                -1f
            }
            val dtFromArrival = if (lastGyroArrivalNs > 0L && arrivalNs > lastGyroArrivalNs) {
                ((arrivalNs - lastGyroArrivalNs) / 1_000_000_000.0).toFloat()
            } else {
                -1f
            }
            lastGyroEventTsNs = eventTimestampNs
            lastGyroArrivalNs = arrivalNs

            val dt = when {
                dtFromEvent in 0.0004f..0.12f -> dtFromEvent
                dtFromArrival in 0.0004f..0.12f -> dtFromArrival
                else -> return
            }

            if (prevArrival > 0L) {
                val hz = (1f / dt).coerceIn(10f, 500f)
                smoothedImuHz = if (smoothedImuHz == 0f) hz else smoothedImuHz * 0.90f + hz * 0.10f
            }

            // Remap Joy-Con raw IMU axes using our grip-adaptive orthonormal OpenGL basis
            mapWithGripBasis(gxRaw, gyRaw, gzRaw, mappedScratch)
            val mx = mappedScratch[0]
            val my = mappedScratch[1]
            val mz = mappedScratch[2]

            // Online gyro bias calibration when Joy-Con is genuinely stationary (< 0.065 rad/s & near 1G)
            val mag = sqrt(mx * mx + my * my + mz * mz)
            val accelNear1G = !hasRawAccel || abs(instantAccMag - 9.81f) < 0.55f
            if (mag < 0.065f && accelNear1G) {
                val alpha = if (biasSamples < 60) 0.08f else 0.005f
                biasX += (mx - biasX) * alpha
                biasY += (my - biasY) * alpha
                biasZ += (mz - biasZ) * alpha
                biasSamples++
            }

            var gx = mx - biasX
            var gy = my - biasY
            var gz = mz - biasZ

            // Soft micro-noise deadband (< 0.012 rad/s ~ 0.7 deg/s) eliminates idle pointer shimmer completely
            val corrMag = sqrt(gx * gx + gy * gy + gz * gz)
            if (corrMag < 0.012f) {
                gx = 0f; gy = 0f; gz = 0f
            } else if (corrMag < 0.028f) {
                val scale = (corrMag - 0.012f) / 0.016f
                gx *= scale; gy *= scale; gz *= scale
            }
            lastAngSpeed = corrMag

            // Midpoint (RK2 Trapezoidal) angular velocity: cuts fast-flick discretization error dramatically!
            var wxRate = if (hasPrevGyro) 0.5f * (prevGx + gx) else gx
            var wyRate = if (hasPrevGyro) 0.5f * (prevGy + gy) else gy
            var wzRate = if (hasPrevGyro) 0.5f * (prevGz + gz) else gz
            prevGx = gx; prevGy = gy; prevGz = gz
            hasPrevGyro = true

            usesAbsoluteQuaternion = false

            // True Mahony PI Gravity Stabilizer with strict Linear-Acceleration Gating:
            // - Gated cleanly off whenever |aMag - 9.81| > 0.85 m/s² so fast arm swings NEVER warp pitch/roll!
            // - Corrects ONLY tilt (pitch/roll) via body-frame cross-product error -> ZERO yaw distortion!
            if (hasRawAccel && hasGripBasis) {
                val instDev = abs(instantAccMag - 9.81f)
                mapWithGripBasis(rawAccX, rawAccY, rawAccZ, mappedScratch)
                val accX = mappedScratch[0]; val accY = mappedScratch[1]; val accZ = mappedScratch[2]
                val aMag = sqrt(accX * accX + accY * accY + accZ * accZ)
                val filtDev = abs(aMag - 9.81f)
                val maxDev = maxOf(instDev, filtDev)
                if (aMag > 5.0f && maxDev < 0.85f) {
                    val ax = accX / aMag; val ay = accY / aMag; val az = accZ / aMag
                    // Predicted world UP (0, +1, 0) expressed in body frame: R(rawQ)^T * (0, 1, 0)
                    val gxPred = 2f * (rawQx * rawQy + rawQw * rawQz)
                    val gyPred = 1f - 2f * (rawQx * rawQx + rawQz * rawQz)
                    val gzPred = 2f * (rawQy * rawQz - rawQw * rawQx)

                    // Body-frame tilt alignment error: e = a_meas × g_pred (always orthogonal to world UP!)
                    val ex = ay * gzPred - az * gyPred
                    val ey = az * gxPred - ax * gzPred
                    val ez = ax * gyPred - ay * gxPred

                    // Quadratic acceleration trust * angular-rate gate
                    val devFrac = (1f - maxDev / 0.85f).coerceIn(0f, 1f)
                    val rateGate = (1f - ((corrMag - 1.2f) / 3.5f).coerceIn(0f, 0.85f))
                    val trust = devFrac * devFrac * rateGate

                    val kp = 1.65f * trust
                    val ki = 0.14f * trust
                    errIntX = (errIntX + ex * ki * dt).coerceIn(-0.18f, 0.18f)
                    errIntY = (errIntY + ey * ki * dt).coerceIn(-0.18f, 0.18f)
                    errIntZ = (errIntZ + ez * ki * dt).coerceIn(-0.18f, 0.18f)

                    wxRate += kp * ex + errIntX
                    wyRate += kp * ey + errIntY
                    wzRate += kp * ez + errIntZ
                }
            }

            // Exact quaternion exponential map integration: q_next = q * exp(0.5 * w_eff * dt)
            val halfDt = 0.5f * dt
            val wx = wxRate * halfDt
            val wy = wyRate * halfDt
            val wz = wzRate * halfDt
            val theta = sqrt(wx * wx + wy * wy + wz * wz)
            val dqW: Float; val dqX: Float; val dqY: Float; val dqZ: Float
            if (theta > 1e-6f) {
                val s = sin(theta) / theta
                dqW = cos(theta); dqX = wx * s; dqY = wy * s; dqZ = wz * s
            } else {
                dqW = 1f; dqX = wx; dqY = wy; dqZ = wz
            }

            val nw = rawQw * dqW - rawQx * dqX - rawQy * dqY - rawQz * dqZ
            val nx = rawQw * dqX + rawQx * dqW + rawQy * dqZ - rawQz * dqY
            val ny = rawQw * dqY - rawQx * dqZ + rawQy * dqW + rawQz * dqX
            val nz = rawQw * dqZ + rawQx * dqY - rawQy * dqX + rawQz * dqW
            val norm = sqrt(nw * nw + nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f)
            rawQw = nw / norm; rawQx = nx / norm; rawQy = ny / norm; rawQz = nz / norm

            if (!hasTaredOnce) {
                tareCurrentOrientation()
            }
        }

        fun onUdpQuaternionPacket(
            qw: Float, qx: Float, qy: Float, qz: Float,
            trig: Boolean, sx: Float, sy: Float, nowNs: Long
        ) {
            val norm = sqrt(qw * qw + qx * qx + qy * qy + qz * qz).coerceAtLeast(1e-5f)
            usesAbsoluteQuaternion = true
            rawQw = qw / norm; rawQx = qx / norm; rawQy = qy / norm; rawQz = qz / norm
            udpTriggerPressed = trig
            udpStickX = sx
            udpStickY = sy
            udpLastNs = nowNs
            if (!hasTaredOnce) {
                tareCurrentOrientation()
            }
        }

        fun tareCurrentOrientation() {
            hasTaredOnce = true
            errIntX = 0f; errIntY = 0f; errIntZ = 0f
            prevGx = 0f; prevGy = 0f; prevGz = 0f
            hasPrevGyro = false
            worldLinAccX = 0f; worldLinAccY = 0f; worldLinAccZ = 0f
            if (usesAbsoluteQuaternion) {
                // Conjugate of absolute quaternion so q_rel = q_tare * q_raw = identity
                tareQw = rawQw
                tareQx = -rawQx
                tareQy = -rawQy
                tareQz = -rawQz
            } else {
                // Reset gyro integration cleanly to identity & lock current grip gravity as world UP!
                rawQw = 1f; rawQx = 0f; rawQy = 0f; rawQz = 0f
                tareQw = 1f; tareQx = 0f; tareQy = 0f; tareQz = 0f
                if (hasRawAccel) {
                    updateGripBasisFromAccel()
                    hasTaredWithGripBasis = hasGripBasis
                }
            }
            smoothQw = 1f; smoothQx = 0f; smoothQy = 0f; smoothQz = 0f
        }

        fun sample(nowNs: Long, dtSec: Float, sensitivity: Float, smoothing: Float): JoyConHandPose {
            val udpAlive = isUdpAlive(nowNs)
            val connected = btConnected || udpAlive
            val liveBtImu = hasLiveBtImu(nowNs)
            val hasImu = liveBtImu || udpAlive
            if (!connected) {
                return JoyConHandPose(isConnected = false, isRightHand = isRight)
            }

            // Compute tared relative quaternion: q_rel = q_tare * q_raw
            var rw = tareQw * rawQw - tareQx * rawQx - tareQy * rawQy - tareQz * rawQz
            var rx = tareQw * rawQx + tareQx * rawQw + tareQy * rawQz - tareQz * rawQy
            var ry = tareQw * rawQy - tareQx * rawQz + tareQy * rawQw + tareQz * rawQx
            var rz = tareQw * rawQz + tareQx * rawQy - tareQy * rawQx + tareQz * rawQw
            val rNorm = sqrt(rw * rw + rx * rx + ry * ry + rz * rz).coerceAtLeast(1e-5f)
            rw /= rNorm; rx /= rNorm; ry /= rNorm; rz /= rNorm

            // Swing-Twist sensitivity scaling around forward aim axis (0, 0, -1):
            // Scales ONLY yaw/pitch aiming swing cleanly while preserving natural 1:1 wrist roll!
            val sens = sensitivity.coerceIn(0.4f, 2.0f)
            if (abs(sens - 1f) > 0.01f) {
                if (rw < 0f) { rw = -rw; rx = -rx; ry = -ry; rz = -rz }
                // Twist quaternion around Z (pure roll)
                val tMag = sqrt(rw * rw + rz * rz)
                val tw: Float; val tz: Float
                if (tMag > 1e-5f) {
                    tw = rw / tMag; tz = rz / tMag
                } else {
                    tw = 1f; tz = 0f
                }
                // Swing quaternion = q_rel * conj(q_twist) -> pure yaw + pitch with zero roll
                var sw = rw * tw + rz * tz
                var sx = rx * tw - ry * tz
                var sy = ry * tw + rx * tz
                var sz = rz * tw - rw * tz
                if (sw < 0f) { sw = -sw; sx = -sx; sy = -sy; sz = -sz }
                val sinHalf = sqrt((sx * sx + sy * sy + sz * sz).coerceAtLeast(0f))
                if (sinHalf > 1e-5f) {
                    val halfAngle = (atan2(sinHalf, sw) * sens).coerceIn(-1.44f, 1.44f)
                    val sNew = sin(halfAngle) / sinHalf
                    sw = cos(halfAngle)
                    sx *= sNew; sy *= sNew; sz *= sNew
                }
                // Recompose q_scaled = q_swing_scaled * q_twist
                rw = sw * tw - sz * tz
                rx = sx * tw + sy * tz
                ry = sy * tw - sx * tz
                rz = sz * tw + sw * tz
                val rn = sqrt(rw * rw + rx * rx + ry * ry + rz * rz).coerceAtLeast(1e-5f)
                rw /= rn; rx /= rn; ry /= rn; rz /= rn
            }

            // Velocity-adaptive True Spherical SLERP at 120Hz (silkier when holding still, razor-crisp on fast swings!)
            val smoothClamped = smoothing.coerceIn(0.02f, 0.85f)
            val baseRateHz = 56f * (1f - smoothClamped * 0.84f)
            val motionBoost = ((lastAngSpeed - 0.12f) / 1.8f).coerceIn(0f, 1f) * 28f
            val alpha = (1f - exp(-dtSec * (baseRateHz + motionBoost))).coerceIn(0.06f, 0.96f)

            var dot = smoothQw * rw + smoothQx * rx + smoothQy * ry + smoothQz * rz
            var tw = rw; var tx = rx; var ty = ry; var tz = rz
            if (dot < 0f) {
                dot = -dot
                tw = -tw; tx = -tx; ty = -ty; tz = -tz
            }
            if (dot > 0.9995f) {
                val nw = smoothQw + (tw - smoothQw) * alpha
                val nx = smoothQx + (tx - smoothQx) * alpha
                val ny = smoothQy + (ty - smoothQy) * alpha
                val nz = smoothQz + (tz - smoothQz) * alpha
                val nNorm = sqrt(nw * nw + nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f)
                smoothQw = nw / nNorm; smoothQx = nx / nNorm; smoothQy = ny / nNorm; smoothQz = nz / nNorm
            } else {
                val theta0 = acos(dot.coerceIn(-1f, 1f))
                val sinTheta0 = sin(theta0).coerceAtLeast(1e-5f)
                val theta = theta0 * alpha
                val s1 = sin(theta) / sinTheta0
                val s0 = cos(theta) - dot * s1
                val nw = s0 * smoothQw + s1 * tw
                val nx = s0 * smoothQx + s1 * tx
                val ny = s0 * smoothQy + s1 * ty
                val nz = s0 * smoothQz + s1 * tz
                val nNorm = sqrt(nw * nw + nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f)
                smoothQw = nw / nNorm; smoothQx = nx / nNorm; smoothQy = ny / nNorm; smoothQz = nz / nNorm
            }

            val stickX = if (udpAlive && abs(udpStickX) > abs(btStickX)) udpStickX else btStickX
            val stickY = if (udpAlive && abs(udpStickY) > abs(btStickY)) udpStickY else btStickY
            val rateOut = if (liveBtImu) estimatedImuHz else if (udpAlive) 120 else 0

            return JoyConHandPose(
                isConnected = true,
                hasImu = hasImu,
                isRightHand = isRight,
                deviceName = btDeviceName.ifBlank { if (isRight) "Joy-Con (R)" else "Joy-Con (L)" },
                sourceLabel = when {
                    udpAlive -> "Pont PC Gyro"
                    liveBtImu -> "BT Gyro ${rateOut}Hz"
                    else -> "BT Boutons"
                },
                qw = smoothQw,
                qx = smoothQx,
                qy = smoothQy,
                qz = smoothQz,
                isTriggerPressed = isAnyTriggerPressed(nowNs),
                isSecondaryPressed = btSecondaryPressed,
                stickX = stickX,
                stickY = stickY,
                lastPacketNs = maxOf(lastInputNs, udpLastNs),
                imuRateHz = rateOut,
                linAccX = worldLinAccX,
                linAccY = worldLinAccY,
                linAccZ = worldLinAccZ,
                angSpeedRadSec = lastAngSpeed,
                hasAccel = hasRawAccel
            )
        }
    }
}
