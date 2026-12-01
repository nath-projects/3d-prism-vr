package com.example.vr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.sqrt

enum class VrPaintTool(val labelFr: String) {
    BRUSH("Pinceau"),
    NEON("Néon"),
    ERASER("Gomme")
}

data class PaintPoint(val u: Float, val v: Float)

data class PaintStroke(
    val tool: VrPaintTool,
    val colorArgb: Int,
    val sizePx: Float,
    val points: MutableList<PaintPoint> = mutableListOf()
)

/**
 * Pure deterministic layout & stroke state for PrismPaint VR (also 100% JVM unit-testable!).
 */
class VrPaintState {

    companion object {
        const val CANVAS_W = 1280
        const val CANVAS_H = 720
        const val TOOLBAR_MAX_U = 0.145f
        const val HEADER_MAX_V = 0.082f
        const val MAX_UNDO_STROKES = 45

        val PALETTE_COLORS = intArrayOf(
            0xFF38F2E6.toInt(), // 0: Cyan Néon
            0xFF9B5CFF.toInt(), // 1: Violet Prisme
            0xFFFF3B6B.toInt(), // 2: Rouge Cramoisi
            0xFFFFB830.toInt(), // 3: Ambre Or
            0xFF2BE89A.toInt(), // 4: Émeraude
            0xFF3A86FF.toInt(), // 5: Bleu Électrique
            0xFFFFFFFF.toInt(), // 6: Blanc Pur
            0xFF181822.toInt()  // 7: Noir Encre
        )

        val BRUSH_SIZES = floatArrayOf(6f, 14f, 26f)
    }

    val strokes: MutableList<PaintStroke> = mutableListOf()
    var activeStroke: PaintStroke? = null
        private set

    var activeTool: VrPaintTool = VrPaintTool.NEON
    var selectedColorIndex: Int = 0
    var selectedSizeIndex: Int = 1
    var darkCanvasTheme: Boolean = true

    // Live VR hover cursor in normalized [0..1] screen content UV
    var cursorU: Float = -1f
    var cursorV: Float = -1f
    var isCursorVisible: Boolean = false
    var isDrawingNow: Boolean = false

    private var wasPressedPrev: Boolean = false
    var lastActionFeedback: String = ""
        private set

    val activeColorArgb: Int
        get() = PALETTE_COLORS[selectedColorIndex.coerceIn(0, PALETTE_COLORS.lastIndex)]

    val activeBrushSizePx: Float
        get() = BRUSH_SIZES[selectedSizeIndex.coerceIn(0, BRUSH_SIZES.lastIndex)]

    fun undo(): Boolean {
        if (activeStroke != null) {
            activeStroke = null
            isDrawingNow = false
            lastActionFeedback = "Trait annulé"
            return true
        }
        if (strokes.isNotEmpty()) {
            strokes.removeAt(strokes.lastIndex)
            lastActionFeedback = "Annulé (${strokes.size})"
            return true
        }
        return false
    }

    fun clearAll() {
        activeStroke = null
        strokes.clear()
        isDrawingNow = false
        lastActionFeedback = "Toile effacée"
    }

    fun toggleCanvasTheme() {
        darkCanvasTheme = !darkCanvasTheme
        lastActionFeedback = if (darkCanvasTheme) "Fond Sombre" else "Fond Blanc"
    }

    /**
     * Handles normalized [0..1] VR pointer coordinates from Hand Tracking or Joy-Con laser.
     * Returns true if the canvas bitmap needs to be redrawn and uploaded to OpenGL.
     */
    fun onPointerUpdate(u: Float, v: Float, isHovering: Boolean, isPressed: Boolean): Boolean {
        var dirty = false

        if (!isHovering || u !in 0f..1f || v !in 0f..1f) {
            if (isCursorVisible) {
                isCursorVisible = false
                dirty = true
            }
            if (activeStroke != null) {
                finalizeActiveStroke()
                dirty = true
            }
            wasPressedPrev = false
            isDrawingNow = false
            return dirty
        }

        val movedEnough = abs(u - cursorU) > 0.0022f || abs(v - cursorV) > 0.0022f || !isCursorVisible
        if (movedEnough) {
            cursorU = u
            cursorV = v
            isCursorVisible = true
            dirty = true
        }

        val justPressed = isPressed && !wasPressedPrev

        if (u <= TOOLBAR_MAX_U) {
            // Pointer is inside the Left VR Palette & Tool Dock!
            if (activeStroke != null) {
                finalizeActiveStroke()
                dirty = true
            }
            isDrawingNow = false
            if (justPressed) {
                if (handleToolbarClick(u, v)) {
                    dirty = true
                }
            }
        } else if (v > HEADER_MAX_V) {
            // Pointer is on the active VR Painting Canvas!
            if (isPressed) {
                if (activeStroke == null) {
                    activeStroke = PaintStroke(
                        tool = activeTool,
                        colorArgb = activeColorArgb,
                        sizePx = activeBrushSizePx,
                        points = mutableListOf(PaintPoint(u, v))
                    )
                    isDrawingNow = true
                    lastActionFeedback = "Dessin • ${activeTool.labelFr}"
                    dirty = true
                } else {
                    val pts = activeStroke!!.points
                    val last = pts.last()
                    val du = u - last.u
                    val dv = v - last.v
                    val dist = sqrt(du * du + dv * dv)
                    if (dist >= 0.0025f) {
                        // Subdivide fast strokes smoothly so curves never look faceted
                        if (dist > 0.018f) {
                            val steps = (dist / 0.012f).toInt().coerceAtMost(8)
                            for (s in 1 until steps) {
                                val f = s.toFloat() / steps
                                pts.add(PaintPoint(last.u + du * f, last.v + dv * f))
                            }
                        }
                        pts.add(PaintPoint(u, v))
                        dirty = true
                    }
                }
            } else if (activeStroke != null) {
                finalizeActiveStroke()
                isDrawingNow = false
                dirty = true
            }
        } else {
            // Pointer over top header strip
            if (activeStroke != null) {
                finalizeActiveStroke()
                isDrawingNow = false
                dirty = true
            }
        }

        wasPressedPrev = isPressed
        return dirty
    }

    private fun finalizeActiveStroke() {
        val st = activeStroke ?: return
        if (st.points.isNotEmpty()) {
            strokes.add(st)
            while (strokes.size > MAX_UNDO_STROKES) {
                strokes.removeAt(0)
            }
        }
        activeStroke = null
    }

    private fun handleToolbarClick(u: Float, v: Float): Boolean {
        // 1. 8 Color Swatches (2 cols x 4 rows) in v in [0.105 .. 0.445]
        if (v in 0.105f..0.445f) {
            val col = if (u < TOOLBAR_MAX_U * 0.5f) 0 else 1
            val row = (((v - 0.105f) / 0.340f) * 4f).toInt().coerceIn(0, 3)
            selectedColorIndex = (row * 2 + col).coerceIn(0, PALETTE_COLORS.lastIndex)
            if (activeTool == VrPaintTool.ERASER) {
                activeTool = VrPaintTool.BRUSH
            }
            lastActionFeedback = "Couleur #${selectedColorIndex + 1}"
            return true
        }

        // 2. Tools: Pinceau [0.465..0.535], Néon [0.545..0.615], Gomme [0.625..0.695]
        when {
            v in 0.465f..0.535f -> {
                activeTool = VrPaintTool.BRUSH
                lastActionFeedback = "Outil : Pinceau"
                return true
            }
            v in 0.545f..0.615f -> {
                activeTool = VrPaintTool.NEON
                lastActionFeedback = "Outil : Néon Glow"
                return true
            }
            v in 0.625f..0.695f -> {
                activeTool = VrPaintTool.ERASER
                lastActionFeedback = "Outil : Gomme"
                return true
            }
        }

        // 3. 3 Brush Sizes in v in [0.715..0.785] (left/mid/right thirds of toolbar)
        if (v in 0.715f..0.785f) {
            val frac = (u / TOOLBAR_MAX_U).coerceIn(0f, 0.999f)
            selectedSizeIndex = (frac * 3f).toInt().coerceIn(0, 2)
            lastActionFeedback = when (selectedSizeIndex) {
                0 -> "Taille : Fin"
                1 -> "Taille : Moyen"
                else -> "Taille : Large"
            }
            return true
        }

        // 4. Bottom Action Buttons: Theme [0.805..0.860], Undo [0.868..0.922], Clear [0.930..0.985]
        return when {
            v in 0.805f..0.860f -> {
                toggleCanvasTheme()
                true
            }
            v in 0.868f..0.922f -> {
                undo()
                true
            }
            v in 0.930f..0.985f -> {
                clearAll()
                true
            }
            else -> false
        }
    }
}

/**
 * Standalone 120Hz Offscreen Canvas & Bitmap Renderer for **PrismPaint VR**.
 * Runs 100% locally on the phone with ZERO PC connection required!
 */
class VrPaintCanvasEngine {

    val state = VrPaintState()
    val bitmap: Bitmap = Bitmap.createBitmap(
        VrPaintState.CANVAS_W,
        VrPaintState.CANVAS_H,
        Bitmap.Config.ARGB_8888
    )
    private val canvas = Canvas(bitmap)

    @Volatile
    var textureVersion: Long = 1L
        private set

    // Reusable Paints & Path (zero allocations during 120Hz VR drawing!)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val uiFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val uiStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }
    private val leftTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.LEFT
    }
    private val pathScratch = Path()
    private val rectScratch = RectF()
    private val lock = Any()

    init {
        redrawAllLocked()
    }

    fun onPointerUpdate(u: Float, v: Float, isHovering: Boolean, isPressed: Boolean) {
        synchronized(lock) {
            if (state.onPointerUpdate(u, v, isHovering, isPressed)) {
                redrawAllLocked()
                textureVersion++
            }
        }
    }

    fun undo() {
        synchronized(lock) {
            if (state.undo()) {
                redrawAllLocked()
                textureVersion++
            }
        }
    }

    fun clearAll() {
        synchronized(lock) {
            state.clearAll()
            redrawAllLocked()
            textureVersion++
        }
    }

    fun toggleTheme() {
        synchronized(lock) {
            state.toggleCanvasTheme()
            redrawAllLocked()
            textureVersion++
        }
    }

    fun withLockedBitmap(block: (Bitmap) -> Unit) {
        synchronized(lock) {
            if (!bitmap.isRecycled) {
                block(bitmap)
            }
        }
    }

    fun release() {
        synchronized(lock) {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private fun redrawAllLocked() {
        val w = VrPaintState.CANVAS_W.toFloat()
        val h = VrPaintState.CANVAS_H.toFloat()
        val dockW = w * VrPaintState.TOOLBAR_MAX_U
        val headerH = h * VrPaintState.HEADER_MAX_V

        // 1. Canvas Background (Dark OLED Studio Slate or Crisp Warm Artboard White)
        val canvasBgColor = if (state.darkCanvasTheme) 0xFF0E1020.toInt() else 0xFFF7F5F0.toInt()
        bgPaint.color = canvasBgColor
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // Subtle artistic dot grid inside drawing surface so depth & alignment feel great
        dotPaint.color = if (state.darkCanvasTheme) 0x229BA8FF else 0x1E22283A
        var gx = dockW + 36f
        while (gx < w - 16f) {
            var gy = headerH + 36f
            while (gy < h - 16f) {
                canvas.drawCircle(gx, gy, 1.8f, dotPaint)
                gy += 42f
            }
            gx += 42f
        }

        // Empty-canvas welcoming guide watermark before first stroke
        if (state.strokes.isEmpty() && state.activeStroke == null) {
            textPaint.color = if (state.darkCanvasTheme) 0x48FFFFFF else 0x481A1F30
            textPaint.textSize = 36f
            textPaint.isFakeBoldText = true
            canvas.drawText("PrismPaint VR", dockW + (w - dockW) * 0.5f, h * 0.47f, textPaint)
            textPaint.textSize = 21f
            textPaint.isFakeBoldText = false
            canvas.drawText(
                "Visez la toile et pincez (ou gâchette Joy-Con) pour dessiner en VR",
                dockW + (w - dockW) * 0.5f,
                h * 0.54f,
                textPaint
            )
            canvas.drawText(
                "Saisissez la bordure lumineuse (ou poing fermé) pour rapprocher / éloigner l'écran",
                dockW + (w - dockW) * 0.5f,
                h * 0.60f,
                textPaint
            )
        }

        // 2. Render all committed strokes + live stroke clipped cleanly to drawing surface
        canvas.save()
        canvas.clipRect(dockW, headerH, w, h)
        for (st in state.strokes) {
            drawStroke(st, w, h, canvasBgColor)
        }
        state.activeStroke?.let { drawStroke(it, w, h, canvasBgColor) }
        canvas.restore()

        // 3. Draw Sleek Left VR Tool & Palette Dock
        drawToolbarDock(w, h, dockW)

        // 4. Draw Top Status Bar
        drawHeaderStrip(w, h, dockW, headerH)

        // 5. Draw Crisp Live VR Hover Crosshair / Brush Ring
        if (state.isCursorVisible) {
            val cx = state.cursorU * w
            val cy = state.cursorV * h
            val ringR = if (state.cursorU <= VrPaintState.TOOLBAR_MAX_U) {
                12f
            } else {
                (state.activeBrushSizePx * 0.55f).coerceIn(7f, 24f)
            }
            uiStrokePaint.strokeWidth = 3f
            uiStrokePaint.color = if (state.activeTool == VrPaintTool.ERASER) {
                0xFFFF7A90.toInt()
            } else {
                state.activeColorArgb
            }
            canvas.drawCircle(cx, cy, ringR, uiStrokePaint)
            uiStrokePaint.strokeWidth = 1.6f
            uiStrokePaint.color = Color.WHITE
            canvas.drawCircle(cx, cy, ringR + 2.5f, uiStrokePaint)
            dotPaint.color = Color.WHITE
            canvas.drawCircle(cx, cy, 2.5f, dotPaint)
        }
    }

    private fun drawStroke(st: PaintStroke, w: Float, h: Float, bgColor: Int) {
        val pts = st.points
        if (pts.isEmpty()) return

        val strokeCol = if (st.tool == VrPaintTool.ERASER) bgColor else st.colorArgb
        val width = if (st.tool == VrPaintTool.ERASER) st.sizePx * 1.9f else st.sizePx

        if (pts.size == 1) {
            val px = pts[0].u * w
            val py = pts[0].v * h
            if (st.tool == VrPaintTool.NEON) {
                dotPaint.color = withAlpha(strokeCol, 72)
                canvas.drawCircle(px, py, width * 1.15f, dotPaint)
                dotPaint.color = strokeCol
                canvas.drawCircle(px, py, width * 0.62f, dotPaint)
                dotPaint.color = 0xE6FFFFFF.toInt()
                canvas.drawCircle(px, py, width * 0.28f, dotPaint)
            } else {
                dotPaint.color = strokeCol
                canvas.drawCircle(px, py, width * 0.5f, dotPaint)
            }
            return
        }

        pathScratch.reset()
        pathScratch.moveTo(pts[0].u * w, pts[0].v * h)
        for (i in 1 until pts.size) {
            val prev = pts[i - 1]
            val cur = pts[i]
            val midX = (prev.u + cur.u) * 0.5f * w
            val midY = (prev.v + cur.v) * 0.5f * h
            pathScratch.quadTo(prev.u * w, prev.v * h, midX, midY)
        }
        val last = pts.last()
        pathScratch.lineTo(last.u * w, last.v * h)

        if (st.tool == VrPaintTool.NEON) {
            // Multi-pass luminous VR neon glow!
            glowPaint.color = withAlpha(strokeCol, 52)
            glowPaint.strokeWidth = width * 2.55f
            canvas.drawPath(pathScratch, glowPaint)

            glowPaint.color = withAlpha(strokeCol, 125)
            glowPaint.strokeWidth = width * 1.48f
            canvas.drawPath(pathScratch, glowPaint)

            strokePaint.color = strokeCol
            strokePaint.strokeWidth = width * 0.90f
            canvas.drawPath(pathScratch, strokePaint)

            strokePaint.color = 0xEEFFFFFF.toInt()
            strokePaint.strokeWidth = (width * 0.34f).coerceAtLeast(2.2f)
            canvas.drawPath(pathScratch, strokePaint)
        } else {
            strokePaint.color = strokeCol
            strokePaint.strokeWidth = width
            canvas.drawPath(pathScratch, strokePaint)
        }
    }

    private fun drawToolbarDock(w: Float, h: Float, dockW: Float) {
        uiFillPaint.color = 0xF0121526.toInt()
        canvas.drawRect(0f, 0f, dockW, h, uiFillPaint)
        uiStrokePaint.color = 0x4438F2E6
        uiStrokePaint.strokeWidth = 2f
        canvas.drawLine(dockW, 0f, dockW, h, uiStrokePaint)

        // Top Badge
        textPaint.color = 0xFF38F2E6.toInt()
        textPaint.textSize = 23f
        textPaint.isFakeBoldText = true
        canvas.drawText("PAINT VR", dockW * 0.5f, h * 0.058f, textPaint)
        textPaint.textSize = 13f
        textPaint.isFakeBoldText = false
        textPaint.color = 0xAAFFFFFF.toInt()
        canvas.drawText("SANS PC", dockW * 0.5f, h * 0.084f, textPaint)

        // 1. 8 Color Swatches (2 cols x 4 rows in v [0.105 .. 0.445])
        val rowH = (0.340f * h) / 4f
        for (idx in VrPaintState.PALETTE_COLORS.indices) {
            val row = idx / 2
            val col = idx % 2
            val cx = dockW * (if (col == 0) 0.28f else 0.72f)
            val cy = 0.105f * h + (row + 0.5f) * rowH
            val isSelected = idx == state.selectedColorIndex && state.activeTool != VrPaintTool.ERASER

            dotPaint.color = VrPaintState.PALETTE_COLORS[idx]
            canvas.drawCircle(cx, cy, if (isSelected) 22f else 18f, dotPaint)

            uiStrokePaint.strokeWidth = if (isSelected) 4f else 1.5f
            uiStrokePaint.color = if (isSelected) Color.WHITE else 0x55FFFFFF
            canvas.drawCircle(cx, cy, if (isSelected) 25f else 19f, uiStrokePaint)
        }

        // 2. Tool Pills: Pinceau, Néon, Gomme
        drawDockButton(dockW, h * 0.465f, h * 0.535f, "Pinceau", state.activeTool == VrPaintTool.BRUSH, 0xFF3A86FF.toInt())
        drawDockButton(dockW, h * 0.545f, h * 0.615f, "Néon Glow", state.activeTool == VrPaintTool.NEON, 0xFF9B5CFF.toInt())
        drawDockButton(dockW, h * 0.625f, h * 0.695f, "Gomme", state.activeTool == VrPaintTool.ERASER, 0xFFFF3B6B.toInt())

        // 3. 3 Brush Size Selector Dots in v [0.715 .. 0.785]
        val sizeCenterY = h * 0.750f
        val radii = floatArrayOf(6f, 11f, 16f)
        for (i in 0..2) {
            val cx = dockW * (0.20f + i * 0.30f)
            val sel = state.selectedSizeIndex == i
            if (sel) {
                uiFillPaint.color = 0x4438F2E6
                canvas.drawCircle(cx, sizeCenterY, 21f, uiFillPaint)
                uiStrokePaint.color = 0xFF38F2E6.toInt()
                uiStrokePaint.strokeWidth = 2.5f
                canvas.drawCircle(cx, sizeCenterY, 21f, uiStrokePaint)
            }
            dotPaint.color = if (sel) Color.WHITE else 0x99FFFFFF.toInt()
            canvas.drawCircle(cx, sizeCenterY, radii[i], dotPaint)
        }

        // 4. Bottom Action Buttons: Theme, Undo, Clear
        drawDockButton(
            dockW, h * 0.805f, h * 0.860f,
            if (state.darkCanvasTheme) "Fond : Noir" else "Fond : Blanc",
            selected = false, accent = 0xFFFFB830.toInt()
        )
        drawDockButton(dockW, h * 0.868f, h * 0.922f, "Annuler", selected = false, accent = 0xFF38F2E6.toInt())
        drawDockButton(dockW, h * 0.930f, h * 0.985f, "Effacer", selected = false, accent = 0xFFFF3B6B.toInt())
    }

    private fun drawDockButton(
        dockW: Float,
        topY: Float,
        botY: Float,
        label: String,
        selected: Boolean,
        accent: Int
    ) {
        rectScratch.set(12f, topY + 2f, dockW - 12f, botY - 2f)
        uiFillPaint.color = if (selected) withAlpha(accent, 115) else 0x22FFFFFF
        canvas.drawRoundRect(rectScratch, 14f, 14f, uiFillPaint)
        uiStrokePaint.strokeWidth = if (selected) 2.5f else 1.2f
        uiStrokePaint.color = if (selected) accent else 0x33FFFFFF
        canvas.drawRoundRect(rectScratch, 14f, 14f, uiStrokePaint)

        textPaint.color = Color.WHITE
        textPaint.textSize = 18f
        textPaint.isFakeBoldText = selected
        val midY = (topY + botY) * 0.5f + 6f
        canvas.drawText(label, dockW * 0.5f, midY, textPaint)
    }

    private fun drawHeaderStrip(w: Float, h: Float, dockW: Float, headerH: Float) {
        uiFillPaint.color = 0xE614182C.toInt()
        canvas.drawRect(dockW, 0f, w, headerH, uiFillPaint)
        uiStrokePaint.color = 0x33FFFFFF
        uiStrokePaint.strokeWidth = 1.5f
        canvas.drawLine(dockW, headerH, w, headerH, uiStrokePaint)

        // Active status dot
        dotPaint.color = 0xFF2BE89A.toInt()
        canvas.drawCircle(dockW + 24f, headerH * 0.5f, 6f, dotPaint)

        leftTextPaint.color = Color.WHITE
        leftTextPaint.textSize = 20f
        leftTextPaint.isFakeBoldText = true
        val statusTitle = "PrismPaint VR • Autonome (En attente du PC…)"
        canvas.drawText(statusTitle, dockW + 42f, headerH * 0.5f + 7f, leftTextPaint)

        // Right-aligned live tool badge
        leftTextPaint.isFakeBoldText = false
        leftTextPaint.textSize = 16f
        leftTextPaint.color = 0xCC38F2E6.toInt()
        val info = "${state.activeTool.labelFr} • Traits : ${state.strokes.size} • Bordure = bouger l'écran"
        val infoW = leftTextPaint.measureText(info)
        canvas.drawText(info, (w - infoW - 22f).coerceAtLeast(dockW + 520f), headerH * 0.5f + 6f, leftTextPaint)
    }

    private fun withAlpha(argb: Int, alpha: Int): Int {
        return (alpha.coerceIn(0, 255) shl 24) or (argb and 0x00FFFFFF)
    }
}
