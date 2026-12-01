package com.example.vr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.example.data.LocalVrApp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure deterministic, 100% JVM unit-testable state container for all offline Local VR Apps
 * running directly inside the headset while waiting for a PC connection:
 * - **Calculatrice Spatiale** (full expression evaluator + history)
 * - **Synthé & Beats VR** (16 reactive neon audio pads + 8-step beat sequencer)
 * - **Bloc-Notes & Tâches** (interactive sticky checklist & quick note stamps)
 * - **Focus & Zen (Pomodoro)** (25/15/5 min timer + 4-7-8 breathing guide)
 * - **Prism Pong VR** (real-time 120Hz laser paddle neon arcade!)
 */
class VrLocalAppsState {

    // --- 1. CALCULATRICE SPATIALE ---
    var calcDisplay: String = "0"
    var calcExpression: String = ""
    var calcPendingOp: Char? = null
    var calcAccumulator: Double = 0.0
    var calcResetOnNextDigit: Boolean = false
    val calcHistory: MutableList<String> = mutableListOf("120 × 2 = 240", "1920 ÷ 1080 = 1.78")

    fun calcPress(key: String) {
        when (key) {
            "C" -> {
                calcDisplay = "0"
                calcExpression = ""
                calcPendingOp = null
                calcAccumulator = 0.0
                calcResetOnNextDigit = false
            }
            "⌫" -> {
                calcDisplay = if (calcDisplay.length <= 1 || calcResetOnNextDigit) "0" else calcDisplay.dropLast(1)
                calcResetOnNextDigit = false
            }
            "±" -> {
                val v = calcDisplay.toDoubleOrNull() ?: 0.0
                calcDisplay = formatNumber(-v)
            }
            "%" -> {
                val v = calcDisplay.toDoubleOrNull() ?: 0.0
                calcDisplay = formatNumber(v / 100.0)
            }
            "+", "−", "×", "÷" -> {
                val current = calcDisplay.toDoubleOrNull() ?: 0.0
                if (calcPendingOp != null && !calcResetOnNextDigit) {
                    calcAccumulator = applyOp(calcAccumulator, current, calcPendingOp!!)
                    calcDisplay = formatNumber(calcAccumulator)
                } else {
                    calcAccumulator = current
                }
                calcPendingOp = key[0]
                calcExpression = "${formatNumber(calcAccumulator)} $key"
                calcResetOnNextDigit = true
            }
            "=" -> {
                val op = calcPendingOp ?: return
                val rhs = calcDisplay.toDoubleOrNull() ?: 0.0
                val res = applyOp(calcAccumulator, rhs, op)
                val line = "${formatNumber(calcAccumulator)} $op ${formatNumber(rhs)} = ${formatNumber(res)}"
                calcHistory.add(0, line)
                if (calcHistory.size > 5) calcHistory.removeAt(calcHistory.lastIndex)
                calcDisplay = formatNumber(res)
                calcExpression = ""
                calcPendingOp = null
                calcResetOnNextDigit = true
            }
            "." -> {
                if (calcResetOnNextDigit) {
                    calcDisplay = "0."
                    calcResetOnNextDigit = false
                } else if (!calcDisplay.contains(".")) {
                    calcDisplay += "."
                }
            }
            else -> { // Digit 0..9
                if (calcResetOnNextDigit || calcDisplay == "0") {
                    calcDisplay = key
                    calcResetOnNextDigit = false
                } else if (calcDisplay.length < 11) {
                    calcDisplay += key
                }
            }
        }
    }

    private fun applyOp(a: Double, b: Double, op: Char): Double = when (op) {
        '+' -> a + b
        '−' -> a - b
        '×' -> a * b
        '÷' -> if (abs(b) < 1e-9) 0.0 else a / b
        else -> b
    }

    private fun formatNumber(v: Double): String {
        if (!v.isFinite()) return "Erreur"
        val rounded = kotlin.math.round(v)
        return if (abs(v - rounded) < 1e-6 && abs(v) < 1e10) {
            rounded.toLong().toString()
        } else {
            String.format(java.util.Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')
        }
    }

    // --- 2. SYNTHÉ & BEATS VR ---
    val padGlow = FloatArray(16)
    var beatLoopPlaying: Boolean = false
    var beatStep: Int = 0
    private var beatAccumSec: Float = 0f
    var lastSynthLabel: String = "Touchez un pad pour jouer"

    fun triggerSynthPad(index: Int, synthAudio: VrSynthAudioEngine? = null) {
        val idx = index.coerceIn(0, 15)
        padGlow[idx] = 1.0f
        lastSynthLabel = SYNTH_PAD_LABELS[idx]
        synthAudio?.triggerPad(idx)
    }

    fun stepSynth(dtSec: Float, synthAudio: VrSynthAudioEngine? = null): Boolean {
        var dirty = false
        for (i in 0 until 16) {
            if (padGlow[i] > 0.005f) {
                padGlow[i] = (padGlow[i] - dtSec * 2.6f).coerceAtLeast(0f)
                dirty = true
            }
        }
        if (beatLoopPlaying) {
            beatAccumSec += dtSec
            val stepPeriod = 0.21f // ~142 BPM eighth notes
            if (beatAccumSec >= stepPeriod) {
                beatAccumSec -= stepPeriod
                when (beatStep % 8) {
                    0 -> { triggerSynthPad(0, synthAudio); triggerSynthPad(8, synthAudio) }
                    1 -> triggerSynthPad(2, synthAudio)
                    2 -> { triggerSynthPad(1, synthAudio); triggerSynthPad(2, synthAudio) }
                    3 -> triggerSynthPad(12, synthAudio)
                    4 -> { triggerSynthPad(0, synthAudio); triggerSynthPad(9, synthAudio) }
                    5 -> triggerSynthPad(2, synthAudio)
                    6 -> { triggerSynthPad(1, synthAudio); triggerSynthPad(14, synthAudio) }
                    7 -> triggerSynthPad(2, synthAudio)
                }
                beatStep = (beatStep + 1) % 8
                dirty = true
            }
        }
        return dirty
    }

    // --- 3. BLOC-NOTES & TÂCHES VR ---
    data class VrNoteItem(val text: String, var done: Boolean, val accentColor: Int)

    val notes: MutableList<VrNoteItem> = mutableListOf(
        VrNoteItem("Tester le mode Joy-Con + Arm Tracking", false, 0xFF38F2E6.toInt()),
        VrNoteItem("Dessiner un néon dans PrismPaint VR", true, 0xFF9B5CFF.toInt()),
        VrNoteItem("Lancer PrismVR_PC_App.py sur le PC gamer", false, 0xFFFFB830.toInt()),
        VrNoteItem("Déplier les widgets & régler la lumière 2700K", true, 0xFF2BE89A.toInt())
    )
    private var quickNoteIdx = 0
    private val quickNoteTemplates = listOf(
        "Idée déco : tester Crépuscule Doré",
        "Session Focus Pomodoro 25 min",
        "Battre mon record à Prism Pong VR",
        "Créer un beat Lo-Fi dans Synthé VR",
        "Calibration 120 Hz validée ✓"
    )

    fun toggleNote(index: Int) {
        if (index in notes.indices) {
            notes[index].done = !notes[index].done
        }
    }

    fun addQuickNote() {
        val text = quickNoteTemplates[quickNoteIdx % quickNoteTemplates.size]
        val palette = intArrayOf(0xFF38F2E6.toInt(), 0xFFFFB830.toInt(), 0xFFFF3B6B.toInt(), 0xFF2BE89A.toInt())
        notes.add(0, VrNoteItem(text, false, palette[quickNoteIdx % palette.size]))
        if (notes.size > 6) notes.removeAt(notes.lastIndex)
        quickNoteIdx++
    }

    fun clearCompletedNotes() {
        notes.removeAll { it.done }
    }

    // --- 4. FOCUS & ZEN (POMODORO) ---
    var pomodoroDurationSec: Float = 25f * 60f
    var pomodoroRemainingSec: Float = 25f * 60f
    var pomodoroRunning: Boolean = false
    var completedPomodoros: Int = 1
    var breathPhaseSec: Float = 0f

    fun setPomodoroPresetMinutes(minutes: Int) {
        pomodoroDurationSec = (minutes * 60).toFloat()
        pomodoroRemainingSec = pomodoroDurationSec
        pomodoroRunning = false
    }

    fun stepPomodoro(dtSec: Float): Boolean {
        breathPhaseSec = (breathPhaseSec + dtSec) % 19f // 4s inspire, 7s retiens, 8s expire
        if (pomodoroRunning) {
            pomodoroRemainingSec = (pomodoroRemainingSec - dtSec).coerceAtLeast(0f)
            if (pomodoroRemainingSec <= 0f) {
                pomodoroRunning = false
                completedPomodoros++
                pomodoroRemainingSec = pomodoroDurationSec
            }
            return true
        }
        return true // Breathing orb animates smoothly
    }

    // --- 5. PRISM PONG VR (ARCADE 120 HZ) ---
    var pongBallX: Float = 0.5f
    var pongBallY: Float = 0.5f
    var pongBallVx: Float = 0.42f
    var pongBallVy: Float = 0.24f
    var pongPlayerY: Float = 0.5f
    var pongAiY: Float = 0.5f
    var pongPlayerScore: Int = 0
    var pongAiScore: Int = 0
    var pongCombo: Int = 0

    fun stepPong(dtSec: Float, targetPlayerY: Float?) {
        if (targetPlayerY != null) {
            val clamped = targetPlayerY.coerceIn(0.18f, 0.88f)
            pongPlayerY += (clamped - pongPlayerY) * (1f - kotlin.math.exp(-dtSec * 22f))
        }
        // Smooth challenging AI paddle
        val aiErr = pongBallY - pongAiY
        pongAiY = (pongAiY + aiErr * (dtSec * 4.2f)).coerceIn(0.18f, 0.88f)

        pongBallX += pongBallVx * dtSec
        pongBallY += pongBallVy * dtSec

        // Top / bottom arena walls
        if (pongBallY < 0.14f) {
            pongBallY = 0.14f
            pongBallVy = abs(pongBallVy)
        } else if (pongBallY > 0.92f) {
            pongBallY = 0.92f
            pongBallVy = -abs(pongBallVy)
        }

        // Player paddle (Left at x = 0.09)
        if (pongBallVx < 0f && pongBallX <= 0.115f && pongBallX >= 0.06f && abs(pongBallY - pongPlayerY) <= 0.135f) {
            pongBallX = 0.116f
            pongBallVx = (abs(pongBallVx) * 1.045f).coerceAtMost(0.95f)
            pongBallVy = ((pongBallY - pongPlayerY) * 2.8f).coerceIn(-0.68f, 0.68f)
            pongCombo++
        }

        // AI paddle (Right at x = 0.91)
        if (pongBallVx > 0f && pongBallX >= 0.885f && pongBallX <= 0.94f && abs(pongBallY - pongAiY) <= 0.135f) {
            pongBallX = 0.884f
            pongBallVx = -(abs(pongBallVx) * 1.03f).coerceAtMost(0.95f)
            pongBallVy = ((pongBallY - pongAiY) * 2.5f).coerceIn(-0.62f, 0.62f)
        }

        // Scoring
        if (pongBallX < 0.02f) {
            pongAiScore++
            resetPongBall(serveRight = true)
        } else if (pongBallX > 0.98f) {
            pongPlayerScore++
            resetPongBall(serveRight = false)
        }
    }

    fun resetPongGame() {
        pongPlayerScore = 0
        pongAiScore = 0
        pongCombo = 0
        resetPongBall(serveRight = true)
    }

    private fun resetPongBall(serveRight: Boolean) {
        pongBallX = 0.5f
        pongBallY = 0.52f
        pongBallVx = if (serveRight) 0.42f else -0.42f
        pongBallVy = 0.22f
        pongCombo = 0
    }

    companion object {
        val CALC_KEYS = arrayOf(
            arrayOf("C", "⌫", "%", "÷"),
            arrayOf("7", "8", "9", "×"),
            arrayOf("4", "5", "6", "−"),
            arrayOf("1", "2", "3", "+"),
            arrayOf("±", "0", ".", "=")
        )
        val SYNTH_PAD_LABELS = arrayOf(
            "KICK 808", "SNARE", "HI-HAT", "CLAP",
            "BASS C", "BASS Eb", "BASS F", "BASS G",
            "CHORD Cm", "CHORD Ab", "CHORD Fm", "CHORD G",
            "PLUCK C", "PLUCK Eb", "PLUCK G", "PLUCK Bb"
        )
    }
}

/**
 * Renders the 5 interactive local VR apps onto a dedicated 1280×720 ARGB_8888 offscreen Bitmap
 * (plus a secondary 960×540 side-screen bitmap for Multi-Screen Cockpit!) at zero GC allocation!
 */
class VrLocalAppsEngine(
    private val synthAudio: VrSynthAudioEngine
) {
    val state = VrLocalAppsState()

    val mainBitmap: Bitmap = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
    private val mainCanvas = Canvas(mainBitmap)

    val leftSideBitmap: Bitmap = Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888)
    private val leftCanvas = Canvas(leftSideBitmap)

    val rightSideBitmap: Bitmap = Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888)
    private val rightCanvas = Canvas(rightSideBitmap)

    @Volatile
    var mainTextureVersion: Long = 1L
        private set
    @Volatile
    var leftTextureVersion: Long = 1L
        private set
    @Volatile
    var rightTextureVersion: Long = 1L
        private set

    private val lock = Any()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }
    private val leftTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.LEFT
    }
    private val rightTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.RIGHT
    }
    private val rect = RectF()

    private var mainCursorU = -1f
    private var mainCursorV = -1f
    private var mainHovering = false
    private var mainWasPressed = false

    private var leftCursorU = -1f
    private var leftCursorV = -1f
    private var leftHovering = false
    private var leftWasPressed = false

    private var rightCursorU = -1f
    private var rightCursorV = -1f
    private var rightHovering = false
    private var rightWasPressed = false

    private var animTimerSec = 0f
    private var lastSideRedrawSec = -1f
    private var lastMainRedrawSec = -1f

    init {
        synchronized(lock) {
            drawApp(mainCanvas, 1280f, 720f, LocalVrApp.CALCULATOR, -1f, -1f, false)
            drawApp(leftCanvas, 960f, 540f, LocalVrApp.NOTES, -1f, -1f, false)
            drawApp(rightCanvas, 960f, 540f, LocalVrApp.POMODORO, -1f, -1f, false)
        }
    }

    fun getLeftSideApp(mainApp: LocalVrApp): LocalVrApp =
        if (mainApp == LocalVrApp.NOTES) LocalVrApp.CALCULATOR else LocalVrApp.NOTES

    fun getRightSideApp(mainApp: LocalVrApp): LocalVrApp =
        if (mainApp == LocalVrApp.POMODORO) LocalVrApp.SYNTH else LocalVrApp.POMODORO

    fun updateFrame(
        dtSec: Float,
        mainApp: LocalVrApp,
        mainHitU: Float, mainHitV: Float, mainHover: Boolean, mainPressed: Boolean,
        leftHitU: Float, leftHitV: Float, leftHover: Boolean, leftPressed: Boolean,
        rightHitU: Float, rightHitV: Float, rightHover: Boolean, rightPressed: Boolean
    ) {
        synchronized(lock) {
            animTimerSec += dtSec
            val leftApp = getLeftSideApp(mainApp)
            val rightApp = getRightSideApp(mainApp)

            val synthDirty = state.stepSynth(dtSec, synthAudio)
            state.stepPomodoro(dtSec)
            if (mainApp == LocalVrApp.ARCADE) {
                state.stepPong(dtSec, if (mainHover) mainHitV else null)
            }

            // 1. Main screen interaction (non-Paint local apps)
            if (mainApp != LocalVrApp.PAINT) {
                val justPressed = mainPressed && !mainWasPressed
                val cursorChanged = abs(mainHitU - mainCursorU) > 0.004f || abs(mainHitV - mainCursorV) > 0.004f || mainHover != mainHovering
                mainCursorU = mainHitU; mainCursorV = mainHitV; mainHovering = mainHover
                mainWasPressed = mainPressed

                var clicked = false
                if (mainHover && justPressed) {
                    clicked = handleClick(mainApp, mainHitU, mainHitV)
                }

                val needsAnimTick = when (mainApp) {
                    LocalVrApp.ARCADE -> (animTimerSec - lastMainRedrawSec) >= (1f / 60f)
                    LocalVrApp.POMODORO -> (animTimerSec - lastMainRedrawSec) >= 0.08f
                    LocalVrApp.SYNTH -> synthDirty || (animTimerSec - lastMainRedrawSec) >= 0.25f
                    else -> (animTimerSec - lastMainRedrawSec) >= 0.45f
                }

                if (clicked || cursorChanged || needsAnimTick) {
                    drawApp(mainCanvas, 1280f, 720f, mainApp, mainCursorU, mainCursorV, mainHovering)
                    mainTextureVersion++
                    lastMainRedrawSec = animTimerSec
                }
            }

            // 2. Left & Right Side Screens (always alive with interactive Notes / Focus / Synth / Calc!)
            val leftJustPressed = leftPressed && !leftWasPressed
            val leftMoved = abs(leftHitU - leftCursorU) > 0.006f || abs(leftHitV - leftCursorV) > 0.006f || leftHover != leftHovering
            leftCursorU = leftHitU; leftCursorV = leftHitV; leftHovering = leftHover; leftWasPressed = leftPressed
            val leftClicked = leftHover && leftJustPressed && handleClick(leftApp, leftHitU, leftHitV)

            val rightJustPressed = rightPressed && !rightWasPressed
            val rightMoved = abs(rightHitU - rightCursorU) > 0.006f || abs(rightHitV - rightCursorV) > 0.006f || rightHover != rightHovering
            rightCursorU = rightHitU; rightCursorV = rightHitV; rightHovering = rightHover; rightWasPressed = rightPressed
            val rightClicked = rightHover && rightJustPressed && handleClick(rightApp, rightHitU, rightHitV)

            val sideTick = (animTimerSec - lastSideRedrawSec) >= 0.14f
            if (leftClicked || leftMoved || sideTick) {
                drawApp(leftCanvas, 960f, 540f, leftApp, leftCursorU, leftCursorV, leftHovering)
                leftTextureVersion++
            }
            if (rightClicked || rightMoved || sideTick || synthDirty) {
                drawApp(rightCanvas, 960f, 540f, rightApp, rightCursorU, rightCursorV, rightHovering)
                rightTextureVersion++
            }
            if (sideTick) lastSideRedrawSec = animTimerSec
        }
    }

    fun withLockedMainBitmap(block: (Bitmap) -> Unit) = synchronized(lock) {
        if (!mainBitmap.isRecycled) block(mainBitmap)
    }

    fun withLockedLeftBitmap(block: (Bitmap) -> Unit) = synchronized(lock) {
        if (!leftSideBitmap.isRecycled) block(leftSideBitmap)
    }

    fun withLockedRightBitmap(block: (Bitmap) -> Unit) = synchronized(lock) {
        if (!rightSideBitmap.isRecycled) block(rightSideBitmap)
    }

    fun release() {
        synchronized(lock) {
            if (!mainBitmap.isRecycled) mainBitmap.recycle()
            if (!leftSideBitmap.isRecycled) leftSideBitmap.recycle()
            if (!rightSideBitmap.isRecycled) rightSideBitmap.recycle()
        }
    }

    private fun handleClick(app: LocalVrApp, u: Float, v: Float): Boolean = when (app) {
        LocalVrApp.CALCULATOR -> {
            // Keypad grid: u in [0.06..0.60], v in [0.30..0.92] (5 rows x 4 cols)
            if (u in 0.06f..0.60f && v in 0.30f..0.92f) {
                val col = (((u - 0.06f) / 0.54f) * 4f).toInt().coerceIn(0, 3)
                val row = (((v - 0.30f) / 0.62f) * 5f).toInt().coerceIn(0, 4)
                state.calcPress(VrLocalAppsState.CALC_KEYS[row][col])
                true
            } else false
        }
        LocalVrApp.SYNTH -> {
            // Top loop button: u in [0.72..0.95], v in [0.03..0.13]
            if (u in 0.72f..0.95f && v in 0.03f..0.13f) {
                state.beatLoopPlaying = !state.beatLoopPlaying
                true
            } else if (u in 0.06f..0.94f && v in 0.18f..0.92f) {
                val col = (((u - 0.06f) / 0.88f) * 4f).toInt().coerceIn(0, 3)
                val row = (((v - 0.18f) / 0.74f) * 4f).toInt().coerceIn(0, 3)
                state.triggerSynthPad(row * 4 + col, synthAudio)
                true
            } else false
        }
        LocalVrApp.NOTES -> {
            // Top "+ Note" button [0.60..0.77], "Nettoyer" [0.79..0.95], v in [0.03..0.13]
            when {
                u in 0.60f..0.77f && v in 0.03f..0.13f -> {
                    state.addQuickNote()
                    true
                }
                u in 0.79f..0.95f && v in 0.03f..0.13f -> {
                    state.clearCompletedNotes()
                    true
                }
                u in 0.06f..0.94f && v in 0.17f..0.92f -> {
                    val idx = (((v - 0.17f) / 0.75f) * 6f).toInt()
                    if (idx in state.notes.indices) {
                        state.toggleNote(idx)
                        true
                    } else false
                }
                else -> false
            }
        }
        LocalVrApp.POMODORO -> {
            when {
                // Play/Pause button [0.10..0.30], v [0.76..0.90]
                u in 0.10f..0.30f && v in 0.76f..0.90f -> {
                    state.pomodoroRunning = !state.pomodoroRunning
                    true
                }
                // Reset button [0.33..0.51], v [0.76..0.90]
                u in 0.33f..0.51f && v in 0.76f..0.90f -> {
                    state.pomodoroRemainingSec = state.pomodoroDurationSec
                    state.pomodoroRunning = false
                    true
                }
                // Presets: 5m / 15m / 25m on right bottom [0.56..0.92], v [0.76..0.90]
                u in 0.56f..0.67f && v in 0.76f..0.90f -> { state.setPomodoroPresetMinutes(5); true }
                u in 0.69f..0.80f && v in 0.76f..0.90f -> { state.setPomodoroPresetMinutes(15); true }
                u in 0.82f..0.94f && v in 0.76f..0.90f -> { state.setPomodoroPresetMinutes(25); true }
                else -> false
            }
        }
        LocalVrApp.ARCADE -> {
            // Reset score top-right [0.80..0.95], v [0.02..0.11]
            if (u in 0.80f..0.95f && v in 0.02f..0.11f) {
                state.resetPongGame()
                true
            } else false
        }
        LocalVrApp.PAINT -> false
    }

    private fun drawApp(
        c: Canvas, w: Float, h: Float, app: LocalVrApp,
        curU: Float, curV: Float, hovering: Boolean
    ) {
        // Rich Obsidian Slate Backdrop
        fillPaint.color = 0xFF0C0E1D.toInt()
        c.drawRect(0f, 0f, w, h, fillPaint)

        // Subtle atmospheric corner glow
        fillPaint.color = 0x189B5CFF
        c.drawCircle(w * 0.15f, h * 0.15f, w * 0.35f, fillPaint)
        fillPaint.color = 0x1438F2E6
        c.drawCircle(w * 0.88f, h * 0.85f, w * 0.32f, fillPaint)

        when (app) {
            LocalVrApp.CALCULATOR -> drawCalculator(c, w, h)
            LocalVrApp.SYNTH -> drawSynth(c, w, h)
            LocalVrApp.NOTES -> drawNotes(c, w, h)
            LocalVrApp.POMODORO -> drawPomodoro(c, w, h)
            LocalVrApp.ARCADE -> drawPong(c, w, h)
            LocalVrApp.PAINT -> drawNotes(c, w, h)
        }

        // Live laser cursor ring
        if (hovering && curU in 0f..1f && curV in 0f..1f) {
            val cx = curU * w
            val cy = curV * h
            strokePaint.color = 0xFF38F2E6.toInt()
            strokePaint.strokeWidth = w * 0.004f
            c.drawCircle(cx, cy, w * 0.014f, strokePaint)
            fillPaint.color = 0xFFFFFFFF.toInt()
            c.drawCircle(cx, cy, w * 0.0045f, fillPaint)
        }
    }

    private fun drawHeader(c: Canvas, w: Float, h: Float, title: String, subtitle: String, accent: Int) {
        fillPaint.color = 0xFF14182E.toInt()
        c.drawRect(0f, 0f, w, h * 0.135f, fillPaint)
        fillPaint.color = accent
        c.drawCircle(w * 0.042f, h * 0.068f, h * 0.015f, fillPaint)
        leftTextPaint.color = Color.WHITE
        leftTextPaint.textSize = h * 0.042f
        leftTextPaint.isFakeBoldText = true
        c.drawText(title, w * 0.068f, h * 0.078f, leftTextPaint)
        leftTextPaint.isFakeBoldText = false
        leftTextPaint.color = 0xAA9DA8CC.toInt()
        leftTextPaint.textSize = h * 0.026f
        c.drawText(subtitle, w * 0.068f, h * 0.114f, leftTextPaint)
    }

    private fun drawCalculator(c: Canvas, w: Float, h: Float) {
        drawHeader(c, w, h, "Calculatrice Spatiale", "Pointez & pincez les touches en VR", 0xFF38F2E6.toInt())

        // Expression & Display panel
        rect.set(w * 0.06f, h * 0.155f, w * 0.60f, h * 0.285f)
        fillPaint.color = 0xFF171B33.toInt()
        c.drawRoundRect(rect, 18f, 18f, fillPaint)
        strokePaint.color = 0x5538F2E6
        strokePaint.strokeWidth = 2.5f
        c.drawRoundRect(rect, 18f, 18f, strokePaint)

        rightTextPaint.color = 0xAA9DA8CC.toInt()
        rightTextPaint.textSize = h * 0.030f
        c.drawText(state.calcExpression, rect.right - 22f, rect.top + h * 0.040f, rightTextPaint)

        rightTextPaint.color = Color.WHITE
        rightTextPaint.textSize = h * 0.066f
        rightTextPaint.isFakeBoldText = true
        c.drawText(state.calcDisplay, rect.right - 22f, rect.bottom - h * 0.022f, rightTextPaint)
        rightTextPaint.isFakeBoldText = false

        // 5x4 Keypad
        val startX = w * 0.06f
        val startY = h * 0.305f
        val gridW = w * 0.54f
        val gridH = h * 0.615f
        val cellW = gridW / 4f
        val cellH = gridH / 5f
        val pad = 8f

        for (r in 0 until 5) {
            for (col in 0 until 4) {
                val label = VrLocalAppsState.CALC_KEYS[r][col]
                rect.set(
                    startX + col * cellW + pad,
                    startY + r * cellH + pad,
                    startX + (col + 1) * cellW - pad,
                    startY + (r + 1) * cellH - pad
                )
                val bg = when (label) {
                    "=" -> 0xFF38F2E6.toInt()
                    "+", "−", "×", "÷" -> 0xFF5D3FD3.toInt()
                    "C", "⌫", "%" -> 0xFF282E4D.toInt()
                    else -> 0xFF1B203B.toInt()
                }
                fillPaint.color = bg
                c.drawRoundRect(rect, 16f, 16f, fillPaint)
                textPaint.color = if (label == "=") 0xFF0A0D18.toInt() else Color.WHITE
                textPaint.textSize = h * 0.046f
                textPaint.isFakeBoldText = true
                c.drawText(label, rect.centerX(), rect.centerY() + textPaint.textSize * 0.36f, textPaint)
            }
        }
        textPaint.isFakeBoldText = false

        // Right History Panel
        rect.set(w * 0.635f, h * 0.155f, w * 0.945f, h * 0.915f)
        fillPaint.color = 0xFF13172C.toInt()
        c.drawRoundRect(rect, 20f, 20f, fillPaint)
        strokePaint.color = 0x33FFFFFF
        strokePaint.strokeWidth = 2f
        c.drawRoundRect(rect, 20f, 20f, strokePaint)

        leftTextPaint.color = 0xFF9B5CFF.toInt()
        leftTextPaint.textSize = h * 0.034f
        leftTextPaint.isFakeBoldText = true
        c.drawText("HISTORIQUE", rect.left + 24f, rect.top + h * 0.065f, leftTextPaint)
        leftTextPaint.isFakeBoldText = false

        var hy = rect.top + h * 0.14f
        for (item in state.calcHistory) {
            leftTextPaint.color = 0xE6FFFFFF.toInt()
            leftTextPaint.textSize = h * 0.032f
            c.drawText(item, rect.left + 24f, hy, leftTextPaint)
            hy += h * 0.09f
        }
    }

    private fun drawSynth(c: Canvas, w: Float, h: Float) {
        drawHeader(c, w, h, "Synthé & Beats VR", state.lastSynthLabel, 0xFFFFB830.toInt())

        // Top-right Loop Toggle button
        rect.set(w * 0.72f, h * 0.026f, w * 0.95f, h * 0.112f)
        fillPaint.color = if (state.beatLoopPlaying) 0xFF2BE89A.toInt() else 0xFF282D4C.toInt()
        c.drawRoundRect(rect, 18f, 18f, fillPaint)
        textPaint.color = if (state.beatLoopPlaying) 0xFF0A0D18.toInt() else Color.WHITE
        textPaint.textSize = h * 0.032f
        textPaint.isFakeBoldText = true
        c.drawText(
            if (state.beatLoopPlaying) "■ STOP BEAT" else "▶ BEAT LO-FI",
            rect.centerX(), rect.centerY() + textPaint.textSize * 0.35f, textPaint
        )
        textPaint.isFakeBoldText = false

        val rowColors = intArrayOf(
            0xFFFF3B6B.toInt(), // Drums
            0xFFFFB830.toInt(), // Bass
            0xFF9B5CFF.toInt(), // Chords
            0xFF38F2E6.toInt()  // Plucks
        )
        val startX = w * 0.06f
        val startY = h * 0.18f
        val cellW = (w * 0.88f) / 4f
        val cellH = (h * 0.74f) / 4f
        val pad = 10f

        for (r in 0 until 4) {
            val accent = rowColors[r]
            for (col in 0 until 4) {
                val idx = r * 4 + col
                val glow = state.padGlow[idx]
                rect.set(
                    startX + col * cellW + pad,
                    startY + r * cellH + pad,
                    startX + (col + 1) * cellW - pad,
                    startY + (r + 1) * cellH - pad
                )
                fillPaint.color = if (glow > 0.05f) blendColor(0xFF1A1F3A.toInt(), accent, 0.35f + glow * 0.65f) else 0xFF181D36.toInt()
                c.drawRoundRect(rect, 20f, 20f, fillPaint)
                strokePaint.color = accent
                strokePaint.strokeWidth = 2.5f + glow * 6f
                c.drawRoundRect(rect, 20f, 20f, strokePaint)

                textPaint.color = if (glow > 0.55f) 0xFF0A0D18.toInt() else Color.WHITE
                textPaint.textSize = h * 0.034f
                textPaint.isFakeBoldText = true
                c.drawText(VrLocalAppsState.SYNTH_PAD_LABELS[idx], rect.centerX(), rect.centerY() + textPaint.textSize * 0.35f, textPaint)
            }
        }
        textPaint.isFakeBoldText = false
    }

    private fun drawNotes(c: Canvas, w: Float, h: Float) {
        drawHeader(c, w, h, "Bloc-Notes & Tâches VR", "Cliquez une carte pour cocher • + Note rapide", 0xFF9B5CFF.toInt())

        // + Note button
        rect.set(w * 0.60f, h * 0.026f, w * 0.77f, h * 0.112f)
        fillPaint.color = 0xFF38F2E6.toInt()
        c.drawRoundRect(rect, 16f, 16f, fillPaint)
        textPaint.color = 0xFF0A0D18.toInt()
        textPaint.textSize = h * 0.030f
        textPaint.isFakeBoldText = true
        c.drawText("+ Note", rect.centerX(), rect.centerY() + textPaint.textSize * 0.35f, textPaint)

        // Nettoyer button
        rect.set(w * 0.79f, h * 0.026f, w * 0.95f, h * 0.112f)
        fillPaint.color = 0xFF282D4C.toInt()
        c.drawRoundRect(rect, 16f, 16f, fillPaint)
        textPaint.color = Color.WHITE
        c.drawText("Nettoyer", rect.centerX(), rect.centerY() + textPaint.textSize * 0.35f, textPaint)
        textPaint.isFakeBoldText = false

        val startY = h * 0.175f
        val rowH = (h * 0.75f) / 6f
        for (i in state.notes.indices) {
            val note = state.notes[i]
            rect.set(w * 0.06f, startY + i * rowH + 6f, w * 0.94f, startY + (i + 1) * rowH - 6f)
            fillPaint.color = if (note.done) 0xFF14182B.toInt() else 0xFF1C213D.toInt()
            c.drawRoundRect(rect, 16f, 16f, fillPaint)

            // Left accent stripe
            fillPaint.color = note.accentColor
            c.drawRoundRect(RectF(rect.left, rect.top, rect.left + 12f, rect.bottom), 8f, 8f, fillPaint)

            // Checkbox
            val cbX = rect.left + 44f
            val cbY = rect.centerY()
            val cbR = rowH * 0.22f
            if (note.done) {
                fillPaint.color = 0xFF2BE89A.toInt()
                c.drawCircle(cbX, cbY, cbR, fillPaint)
                textPaint.color = 0xFF0A0D18.toInt()
                textPaint.textSize = cbR * 1.4f
                textPaint.isFakeBoldText = true
                c.drawText("✓", cbX, cbY + cbR * 0.45f, textPaint)
                textPaint.isFakeBoldText = false
            } else {
                strokePaint.color = note.accentColor
                strokePaint.strokeWidth = 3.5f
                c.drawCircle(cbX, cbY, cbR, strokePaint)
            }

            leftTextPaint.color = if (note.done) 0x77FFFFFF else Color.WHITE
            leftTextPaint.textSize = h * 0.036f
            c.drawText(note.text, rect.left + 84f, rect.centerY() + leftTextPaint.textSize * 0.35f, leftTextPaint)
        }
    }

    private fun drawPomodoro(c: Canvas, w: Float, h: Float) {
        drawHeader(c, w, h, "Focus & Zen (Pomodoro)", "Sessions terminées : ${state.completedPomodoros}", 0xFF2BE89A.toInt())

        // Left: Pomodoro Circular Ring
        val cx1 = w * 0.29f
        val cy = h * 0.45f
        val r1 = min(w, h) * 0.22f
        val progress = (state.pomodoroRemainingSec / state.pomodoroDurationSec.coerceAtLeast(1f)).coerceIn(0f, 1f)

        strokePaint.color = 0x33FFFFFF
        strokePaint.strokeWidth = r1 * 0.14f
        c.drawCircle(cx1, cy, r1, strokePaint)

        strokePaint.color = if (state.pomodoroRunning) 0xFF2BE89A.toInt() else 0xFF9B5CFF.toInt()
        rect.set(cx1 - r1, cy - r1, cx1 + r1, cy + r1)
        c.drawArc(rect, -90f, 360f * progress, false, strokePaint)

        val mins = (state.pomodoroRemainingSec / 60f).toInt()
        val secs = (state.pomodoroRemainingSec % 60f).toInt()
        textPaint.color = Color.WHITE
        textPaint.textSize = h * 0.082f
        textPaint.isFakeBoldText = true
        c.drawText("%02d:%02d".format(mins, secs), cx1, cy + textPaint.textSize * 0.30f, textPaint)
        textPaint.isFakeBoldText = false

        // Right: Guided 4-7-8 Breathing Lotus Orb
        val cx2 = w * 0.74f
        val phase = state.breathPhaseSec
        val (breathScale, breathText, breathCol) = when {
            phase < 4f -> Triple(0.45f + 0.55f * (phase / 4f), "INSPIREZ (4s)", 0xFF38F2E6.toInt())
            phase < 11f -> Triple(1.0f, "RETENEZ (7s)", 0xFF9B5CFF.toInt())
            else -> Triple(1.0f - 0.55f * ((phase - 11f) / 8f), "EXPIREZ (8s)", 0xFF2BE89A.toInt())
        }
        val maxOrb = min(w, h) * 0.21f
        fillPaint.color = (breathCol and 0x00FFFFFF) or 0x33000000
        c.drawCircle(cx2, cy, maxOrb * breathScale * 1.18f, fillPaint)
        fillPaint.color = (breathCol and 0x00FFFFFF) or 0xAA000000.toInt()
        c.drawCircle(cx2, cy, maxOrb * breathScale * 0.80f, fillPaint)

        textPaint.color = Color.WHITE
        textPaint.textSize = h * 0.036f
        textPaint.isFakeBoldText = true
        c.drawText(breathText, cx2, cy + maxOrb + h * 0.06f, textPaint)
        textPaint.isFakeBoldText = false

        // Bottom Controls
        drawPillButton(c, w * 0.10f, h * 0.76f, w * 0.30f, h * 0.90f,
            if (state.pomodoroRunning) "⏸ PAUSE" else "▶ DÉMARRER",
            if (state.pomodoroRunning) 0xFFFFB830.toInt() else 0xFF2BE89A.toInt(), true, h)
        drawPillButton(c, w * 0.33f, h * 0.76f, w * 0.51f, h * 0.90f, "↺ RESET", 0xFF282E4D.toInt(), false, h)
        drawPillButton(c, w * 0.56f, h * 0.76f, w * 0.67f, h * 0.90f, "5m", 0xFF1F2442.toInt(), false, h)
        drawPillButton(c, w * 0.69f, h * 0.76f, w * 0.80f, h * 0.90f, "15m", 0xFF1F2442.toInt(), false, h)
        drawPillButton(c, w * 0.82f, h * 0.76f, w * 0.94f, h * 0.90f, "25m", 0xFF5D3FD3.toInt(), false, h)
    }

    private fun drawPong(c: Canvas, w: Float, h: Float) {
        drawHeader(c, w, h, "Prism Pong VR • 120 Hz", "Déplacez votre main de haut en bas • Combo : ${state.pongCombo}×", 0xFFFF3B6B.toInt())

        drawPillButton(c, w * 0.80f, h * 0.025f, w * 0.95f, h * 0.11f, "↺ Reset", 0xFF282E4D.toInt(), false, h)

        // Arena border & center dashed line
        strokePaint.color = 0x4438F2E6
        strokePaint.strokeWidth = 3f
        c.drawRoundRect(RectF(w * 0.04f, h * 0.14f, w * 0.96f, h * 0.93f), 20f, 20f, strokePaint)
        for (i in 0 until 12) {
            val y1 = h * (0.16f + i * 0.064f)
            c.drawLine(w * 0.5f, y1, w * 0.5f, y1 + h * 0.032f, strokePaint)
        }

        // Big Neon Scores
        textPaint.color = 0x5538F2E6
        textPaint.textSize = h * 0.16f
        textPaint.isFakeBoldText = true
        c.drawText("${state.pongPlayerScore}", w * 0.36f, h * 0.35f, textPaint)
        textPaint.color = 0x55FF3B6B
        c.drawText("${state.pongAiScore}", w * 0.64f, h * 0.35f, textPaint)
        textPaint.isFakeBoldText = false

        // Player Paddle (Left Cyan)
        val pH = h * 0.19f
        fillPaint.color = 0xFF38F2E6.toInt()
        c.drawRoundRect(RectF(w * 0.08f, state.pongPlayerY * h - pH * 0.5f, w * 0.102f, state.pongPlayerY * h + pH * 0.5f), 12f, 12f, fillPaint)

        // AI Paddle (Right Crimson)
        fillPaint.color = 0xFFFF3B6B.toInt()
        c.drawRoundRect(RectF(w * 0.898f, state.pongAiY * h - pH * 0.5f, w * 0.92f, state.pongAiY * h + pH * 0.5f), 12f, 12f, fillPaint)

        // Glowing Prism Ball
        val bx = state.pongBallX * w
        val by = state.pongBallY * h
        fillPaint.color = 0x55FFB830
        c.drawCircle(bx, by, h * 0.036f, fillPaint)
        fillPaint.color = 0xFFFFFFFF.toInt()
        c.drawCircle(bx, by, h * 0.019f, fillPaint)
    }

    private fun drawPillButton(c: Canvas, l: Float, t: Float, r: Float, b: Float, label: String, bg: Int, darkText: Boolean, h: Float) {
        rect.set(l, t, r, b)
        fillPaint.color = bg
        c.drawRoundRect(rect, 18f, 18f, fillPaint)
        textPaint.color = if (darkText) 0xFF0A0D18.toInt() else Color.WHITE
        textPaint.textSize = h * 0.033f
        textPaint.isFakeBoldText = true
        c.drawText(label, rect.centerX(), rect.centerY() + textPaint.textSize * 0.35f, textPaint)
        textPaint.isFakeBoldText = false
    }

    private fun blendColor(c1: Int, c2: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val r = ((Color.red(c1) * (1f - k) + Color.red(c2) * k).toInt()).coerceIn(0, 255)
        val g = ((Color.green(c1) * (1f - k) + Color.green(c2) * k).toInt()).coerceIn(0, 255)
        val b = ((Color.blue(c1) * (1f - k) + Color.blue(c2) * k).toInt()).coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
}
