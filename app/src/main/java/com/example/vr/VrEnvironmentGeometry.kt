package com.example.vr

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class RoomGlMesh(
    val vertexBuffer: FloatBuffer,
    val indexBuffer: ShortBuffer,
    val indexCount: Int,
    val strideBytes: Int = 9 * 4
)

/**
 * High-Detail Procedural 3D Cozy Architectural Loft Builder for 120Hz OpenGL ES 3.0.
 *
 * Material IDs:
 *  1.0 = Warm Walnut Executive Desk / Credenza / Shelves / Ceiling Beams (PBR wood + bump)
 *  2.0 = Matte Stitched Charcoal Leather Desk Mat
 *  3.0 = Ceramic Matte Stoneware (coffee mug + sculptural planters)
 *  4.0 = Glowing Warm 2700K Frosted Lamp Shade & Shelf LED Cove Strips
 *  5.0 = Lush Botanical Monstera & Fiddle-Leaf Foliage
 *  6.0 = Scandinavian Slatted Walnut Acoustic Wall Panels (vertical slats + dark felt)
 *  7.0 = Warm Oak Hardwood Plank Floor (staggered planks + Fresnel reflection)
 *  8.0 = Matte Anodized Charcoal Architectural Steel / Mullions / Keyboard Frame / Headphones
 *  9.0 = Woven Cream-Taupe Bouclé Area Rug & Linen Notebook
 * 10.0 = Animated Cozy Linear Hearth Flames & Glowing Embers
 * 11.0 = Warm Architectural Plaster Ceiling & Walls
 * 12.0 = Brushed Warm Brass Hardware (lamps, headphone stand, gallery light, clock rim)
 * 13.0 = Rich Dark Hot Coffee Surface
 * 14.0 = Backlit Minimalist Mechanical Keyboard Keys
 * 15.0 = Recessed Warm 2700K Ceiling Spotlights
 * 16.0 = Forest-Green Cloth Hardcover Books & Cushion Accent
 * 17.0 = Deep Burgundy Cloth Hardcover Books & Cork Coaster
 * 18.0 = Glowing Warm-Amber Minimalist Digital Desk Clock Face
 * 19.0 = Warm Framed Modern Abstract Wall Art Canvas
 * 20.0 = Floor-to-Ceiling Soft Warm-Linen Drape Curtains
 * 21.0 = Dark Organic Planter Soil & Glowing Fireplace Lava Stones
 * 22.0 = Sculpted Matte PBT Dark-Charcoal Keycaps & Mouse Click Paddles
 * 23.0 = Satin Soft-Touch Ergonomic Obsidian Mouse Shell
 */
object VrEnvironmentGeometry {

    private class MeshBuilder {
        private val verts = ArrayList<Float>(28000)
        private val indices = ArrayList<Short>(14000)

        fun addVertex(
            x: Float, y: Float, z: Float,
            nx: Float, ny: Float, nz: Float,
            u: Float, v: Float,
            matId: Float
        ): Short {
            val idx = (verts.size / 9).toShort()
            verts.add(x); verts.add(y); verts.add(z)
            verts.add(nx); verts.add(ny); verts.add(nz)
            verts.add(u); verts.add(v)
            verts.add(matId)
            return idx
        }

        fun addQuad(
            x0: Float, y0: Float, z0: Float, u0: Float, v0: Float,
            x1: Float, y1: Float, z1: Float, u1: Float, v1: Float,
            x2: Float, y2: Float, z2: Float, u2: Float, v2: Float,
            x3: Float, y3: Float, z3: Float, u3: Float, v3: Float,
            nx: Float, ny: Float, nz: Float,
            matId: Float
        ) {
            val i0 = addVertex(x0, y0, z0, nx, ny, nz, u0, v0, matId)
            val i1 = addVertex(x1, y1, z1, nx, ny, nz, u1, v1, matId)
            val i2 = addVertex(x2, y2, z2, nx, ny, nz, u2, v2, matId)
            val i3 = addVertex(x3, y3, z3, nx, ny, nz, u3, v3, matId)
            indices.add(i0); indices.add(i1); indices.add(i2)
            indices.add(i0); indices.add(i2); indices.add(i3)
        }

        fun addBox(
            cx: Float, cy: Float, cz: Float,
            sx: Float, sy: Float, sz: Float,
            matId: Float,
            uvScale: Float = 1f
        ) {
            val hx = sx * 0.5f; val hy = sy * 0.5f; val hz = sz * 0.5f
            val x0 = cx - hx; val x1 = cx + hx
            val y0 = cy - hy; val y1 = cy + hy
            val z0 = cz - hz; val z1 = cz + hz

            addQuad(x0, y1, z1, 0f, 0f, x1, y1, z1, sx * uvScale, 0f, x1, y1, z0, sx * uvScale, sz * uvScale, x0, y1, z0, 0f, sz * uvScale, 0f, 1f, 0f, matId)
            addQuad(x0, y0, z0, 0f, 0f, x1, y0, z0, sx * uvScale, 0f, x1, y0, z1, sx * uvScale, sz * uvScale, x0, y0, z1, 0f, sz * uvScale, 0f, -1f, 0f, matId)
            addQuad(x0, y0, z1, 0f, 0f, x1, y0, z1, sx * uvScale, 0f, x1, y1, z1, sx * uvScale, sy * uvScale, x0, y1, z1, 0f, sy * uvScale, 0f, 0f, 1f, matId)
            addQuad(x1, y0, z0, 0f, 0f, x0, y0, z0, sx * uvScale, 0f, x0, y1, z0, sx * uvScale, sy * uvScale, x1, y1, z0, 0f, sy * uvScale, 0f, 0f, -1f, matId)
            addQuad(x0, y0, z0, 0f, 0f, x0, y0, z1, sz * uvScale, 0f, x0, y1, z1, sz * uvScale, sy * uvScale, x0, y1, z0, 0f, sy * uvScale, -1f, 0f, 0f, matId)
            addQuad(x1, y0, z1, 0f, 0f, x1, y0, z0, sz * uvScale, 0f, x1, y1, z0, sz * uvScale, sy * uvScale, x1, y1, z1, 0f, sy * uvScale, 1f, 0f, 0f, matId)
        }

        /**
         * Adds a sculpted tapered Cherry-profile 3D keycap (top + 4 beveled flanks, tilted along typing slope).
         */
        fun addSculptedKeycap(
            cx: Float, baseY: Float, cz: Float,
            w: Float, h: Float, d: Float,
            slopeTan: Float,
            matId: Float
        ) {
            val hbx = w * 0.5f
            val hbz = d * 0.5f
            val htx = (w - 0.0036f).coerceAtLeast(w * 0.68f) * 0.5f
            val htz = (d - 0.0036f).coerceAtLeast(d * 0.68f) * 0.5f

            val yFrontB = baseY
            val yBackB = baseY + d * slopeTan
            val yFrontT = baseY + h
            val yBackT = baseY + h + d * slopeTan * 0.85f

            val bx0 = cx - hbx; val bx1 = cx + hbx
            val bz0 = cz - hbz; val bz1 = cz + hbz
            val tx0 = cx - htx; val tx1 = cx + htx
            val tz0 = cz - htz; val tz1 = cz + htz

            // Top sculpted face (slightly tilted forward toward user)
            addQuad(
                tx0, yFrontT, tz1, 0f, 0f,
                tx1, yFrontT, tz1, 1f, 0f,
                tx1, yBackT, tz0, 1f, 1f,
                tx0, yBackT, tz0, 0f, 1f,
                0f, 0.99f, 0.14f, matId
            )
            // Front sloped flank
            addQuad(
                bx0, yFrontB, bz1, 0f, 0f,
                bx1, yFrontB, bz1, 1f, 0f,
                tx1, yFrontT, tz1, 1f, 1f,
                tx0, yFrontT, tz1, 0f, 1f,
                0f, 0.25f, 0.97f, matId
            )
            // Back sloped flank
            addQuad(
                bx1, yBackB, bz0, 0f, 0f,
                bx0, yBackB, bz0, 1f, 0f,
                tx0, yBackT, tz0, 1f, 1f,
                tx1, yBackT, tz0, 0f, 1f,
                0f, 0.25f, -0.97f, matId
            )
            // Left sloped flank
            addQuad(
                bx0, yBackB, bz0, 0f, 0f,
                bx0, yFrontB, bz1, 1f, 0f,
                tx0, yFrontT, tz1, 1f, 1f,
                tx0, yBackT, tz0, 0f, 1f,
                -0.97f, 0.25f, 0f, matId
            )
            // Right sloped flank
            addQuad(
                bx1, yFrontB, bz1, 0f, 0f,
                bx1, yBackB, bz0, 1f, 0f,
                tx1, yBackT, tz0, 1f, 1f,
                tx1, yFrontT, tz1, 0f, 1f,
                0.97f, 0.25f, 0f, matId
            )
        }

        /**
         * Custom Enthusiast 75% CNC Aluminum Mechanical Keyboard with individual sculpted 3D keycaps,
         * glowing switch plate under-glow, brushed brass volume knob, and coiled USB-C aviator cable.
         */
        fun addDetailedMechanicalKeyboard(cx: Float, deskTopY: Float, cz: Float) {
            val matTop = deskTopY + 0.008f // Resting cleanly atop stitched leather desk mat
            val kbW = 0.368f
            val kbD = 0.146f
            val slopeTan = 0.095f // ~5.5° ergonomic typing rake

            val x0 = cx - kbW * 0.5f; val x1 = cx + kbW * 0.5f
            val zBack = cz - kbD * 0.5f; val zFront = cz + kbD * 0.5f
            val hFront = 0.014f
            val hBack = 0.028f

            // 1. Sloped CNC Anodized Aluminum Chassis (6-sided wedge)
            val yF0 = matTop + 0.002f; val yB0 = matTop + 0.002f
            val yF1 = yF0 + hFront; val yB1 = yB0 + hBack
            // Top rim surround
            addQuad(x0, yF1, zFront, 0f, 0f, x1, yF1, zFront, 1f, 0f, x1, yB1, zBack, 1f, 1f, x0, yB1, zBack, 0f, 1f, 0f, 0.995f, 0.095f, 8f)
            // Front bevel lip
            addQuad(x0, yF0, zFront, 0f, 0f, x1, yF0, zFront, 1f, 0f, x1, yF1, zFront, 1f, 1f, x0, yF1, zFront, 0f, 1f, 0f, 0f, 1f, 8f)
            // Back aluminum wall
            addQuad(x1, yB0, zBack, 0f, 0f, x0, yB0, zBack, 1f, 0f, x0, yB1, zBack, 1f, 1f, x1, yB1, zBack, 0f, 1f, 0f, 0f, -1f, 8f)
            // Left aluminum flank
            addQuad(x0, yB0, zBack, 0f, 0f, x0, yF0, zFront, 1f, 0f, x0, yF1, zFront, 1f, 1f, x0, yB1, zBack, 0f, 1f, -1f, 0f, 0f, 8f)
            // Right aluminum flank
            addQuad(x1, yF0, zFront, 0f, 0f, x1, yB0, zBack, 1f, 0f, x1, yB1, zBack, 1f, 1f, x1, yF1, zFront, 0f, 1f, 1f, 0f, 0f, 8f)

            // Brushed-brass decorative accent bar along the top-rear edge
            addBox(cx, yB1 - 0.002f, zBack + 0.006f, kbW - 0.024f, 0.004f, 0.006f, 12f)

            // Recessed subtle backlit switch plate (warm/aurora light peeks softly between 3D keycaps!)
            val px0 = x0 + 0.011f; val px1 = x1 - 0.011f
            val pzBack = zBack + 0.012f; val pzFront = zFront - 0.011f
            addQuad(
                px0, yF1 + 0.0012f, pzFront, 0f, 0f,
                px1, yF1 + 0.0012f, pzFront, 1f, 0f,
                px1, yB1 + 0.0012f, pzBack, 1f, 1f,
                px0, yB1 + 0.0012f, pzBack, 0f, 1f,
                0f, 0.995f, 0.095f, 14f
            )

            // 2. Individual 3D Sculpted Keycaps across 6 authentic 75% mechanical rows
            val unit = 0.0212f // ~19.05mm + subtle realistic visual pitch
            val keyGap = 0.0028f
            val keyStartX = x0 + 0.014f

            fun rowBaseY(zPos: Float): Float {
                val t = ((zFront - zPos) / kbD).coerceIn(0f, 1f)
                return yF1 + (yB1 - yF1) * t + 0.0015f
            }

            fun addKeyRow(zPos: Float, keyHeight: Float, unitsList: FloatArray, accentIndices: Map<Int, Float> = emptyMap()) {
                var cursorX = keyStartX
                val yBase = rowBaseY(zPos)
                for (i in unitsList.indices) {
                    val u = unitsList[i]
                    if (u < 0f) {
                        // Negative value = horizontal spacer gap
                        cursorX += (-u) * unit
                        continue
                    }
                    val kw = u * unit - keyGap
                    val kcx = cursorX + (u * unit) * 0.5f
                    val mat = accentIndices[i] ?: 22f
                    addSculptedKeycap(
                        cx = kcx,
                        baseY = yBase,
                        cz = zPos,
                        w = kw,
                        h = keyHeight,
                        d = unit - keyGap,
                        slopeTan = slopeTan,
                        matId = mat
                    )
                    cursorX += u * unit
                }
            }

            // Row 0 (Function row: Esc in terracotta/crimson accent + F1..F12 + Del, leaving top-right for Brass Knob!)
            addKeyRow(
                zPos = zBack + 0.023f,
                keyHeight = 0.0105f,
                unitsList = floatArrayOf(1f, -0.35f, 1f, 1f, 1f, 1f, -0.25f, 1f, 1f, 1f, 1f, -0.25f, 1f, 1f, 1f, 1f),
                accentIndices = mapOf(0 to 17f) // Terracotta/Crimson ESC keycap!
            )
            // Brushed Brass Rotary Volume Encoder Knob (top-right corner)
            val knobX = x1 - 0.024f
            val knobZ = zBack + 0.023f
            addCylinder(knobX, rowBaseY(knobZ), knobZ, 0.0095f, 0.0092f, 0.0135f, 16, matId = 12f, capTop = true)

            // Row 1 (Number row: ` 1..0 - = Backspace + Home)
            addKeyRow(
                zPos = zBack + 0.047f,
                keyHeight = 0.0096f,
                unitsList = floatArrayOf(1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 2.0f, -0.2f, 1f),
                accentIndices = mapOf(13 to 8f, 15 to 8f)
            )
            // Row 2 (QWERTY row: Tab + 12 alphas + \ + PgUp)
            addKeyRow(
                zPos = zBack + 0.0685f,
                keyHeight = 0.0088f,
                unitsList = floatArrayOf(1.5f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1.5f, -0.2f, 1f),
                accentIndices = mapOf(0 to 8f, 15 to 8f)
            )
            // Row 3 (Home row: Caps + 11 alphas + warm Cream Enter + PgDn)
            addKeyRow(
                zPos = zBack + 0.090f,
                keyHeight = 0.0082f,
                unitsList = floatArrayOf(1.75f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 2.25f, -0.2f, 1f),
                accentIndices = mapOf(0 to 8f, 12 to 3f, 14 to 8f) // Cream Enter accent!
            )
            // Row 4 (Shift row: LShift + 10 alphas + RShift + Up Arrow + End)
            addKeyRow(
                zPos = zBack + 0.1115f,
                keyHeight = 0.0086f,
                unitsList = floatArrayOf(2.25f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1.75f, -0.2f, 1f, 1f),
                accentIndices = mapOf(0 to 8f, 11 to 8f, 13 to 3f, 14 to 8f)
            )
            // Row 5 (Bottom row: Ctrl Win Alt + Sculpted Spacebar + Alt Fn + Arrow cluster!)
            addKeyRow(
                zPos = zBack + 0.133f,
                keyHeight = 0.0092f,
                unitsList = floatArrayOf(1.25f, 1.25f, 1.25f, 6.25f, 1f, 1f, -0.2f, 1f, 1f, 1f),
                accentIndices = mapOf(0 to 8f, 1 to 8f, 2 to 8f, 3 to 22f, 4 to 8f, 5 to 8f, 7 to 3f, 8 to 3f, 9 to 3f)
            )

            // 3. Custom Braided Coiled USB-C Aviator Cable exiting rear-left of keyboard
            val usbX = x0 + 0.055f
            val cableY = matTop + 0.0055f
            addBox(usbX, yB0 + 0.011f, zBack - 0.008f, 0.012f, 0.008f, 0.016f, 12f) // Brass USB-C plug
            addBox(usbX, cableY, zBack - 0.045f, 0.006f, 0.006f, 0.068f, 9f) // Straight cable to coil
            // Coiled loops running horizontally to the right
            for (c in 0 until 12) {
                val loopX = usbX + 0.014f + c * 0.0115f
                addBox(loopX, cableY + 0.003f, zBack - 0.080f, 0.0075f, 0.015f, 0.016f, 9f)
            }
            // Brushed brass aviator quick-disconnect coupler
            addBox(usbX + 0.172f, cableY + 0.002f, zBack - 0.080f, 0.036f, 0.012f, 0.012f, 12f)
            // Straight rear cable heading smoothly toward back of desk
            addBox(usbX + 0.195f, cableY, zBack - 0.165f, 0.006f, 0.006f, 0.170f, 9f)
        }

        /**
         * Sculpted Ergonomic Wireless Gaming Mouse with contoured multi-segment arched shell,
         * split L/R click paddles, metallic scroll wheel, thumb side buttons, and DPI indicator.
         */
        fun addDetailedWirelessMouse(cx: Float, deskTopY: Float, cz: Float) {
            val matTop = deskTopY + 0.008f
            // Longitudinal cross-section profile from front nose (-0.062m) to rear palm (+0.062m)
            // Each slice: (zOffset, halfWidth, bottomYOffset, topHeight)
            val slices = arrayOf(
                floatArrayOf(-0.062f, 0.020f, 0.004f, 0.011f), // Tapered front nose
                floatArrayOf(-0.044f, 0.030f, 0.002f, 0.022f), // Front click paddles
                floatArrayOf(-0.018f, 0.032f, 0.002f, 0.034f), // Mid-front rise
                floatArrayOf( 0.008f, 0.034f, 0.002f, 0.041f), // Peak ergonomic palm hump
                floatArrayOf( 0.034f, 0.033f, 0.002f, 0.034f), // Rear palm slope
                floatArrayOf( 0.054f, 0.025f, 0.003f, 0.020f), // Tapered rear tail
                floatArrayOf( 0.064f, 0.014f, 0.005f, 0.010f)  // Rounded tail end
            )

            // Low-friction dark base skirt
            addBox(cx, matTop + 0.003f, cz + 0.002f, 0.056f, 0.005f, 0.112f, 8f)

            // Loft smooth arched multi-segment shell across slices (5 cross-section points per slice!)
            for (i in 0 until slices.size - 1) {
                val s0 = slices[i]
                val s1 = slices[i + 1]
                val z0 = cz + s0[0]; val z1 = cz + s1[0]
                val w0 = s0[1]; val w1 = s1[1]
                val b0 = matTop + s0[2]; val b1 = matTop + s1[2]
                val t0 = matTop + s0[3]; val t1 = matTop + s1[3]

                // Shoulder height (~68% of peak height) & shoulder width (~82% of full width) for smooth dome
                val shY0 = b0 + (t0 - b0) * 0.72f
                val shY1 = b1 + (t1 - b1) * 0.72f
                val shW0 = w0 * 0.74f
                val shW1 = w1 * 0.74f

                val mat = if (i <= 1) 22f else 23f // Matte textured click zone in front, satin palm shell behind

                // Left flank (base -> left shoulder)
                addQuad(
                    cx - w0, b0, z0, 0f, 0f,
                    cx - w1, b1, z1, 1f, 0f,
                    cx - shW1, shY1, z1, 1f, 1f,
                    cx - shW0, shY0, z0, 0f, 1f,
                    -0.92f, 0.39f, 0f, mat
                )
                // Left upper arch (left shoulder -> center spine)
                addQuad(
                    cx - shW0, shY0, z0, 0f, 0f,
                    cx - shW1, shY1, z1, 1f, 0f,
                    cx, t1, z1, 1f, 1f,
                    cx, t0, z0, 0f, 1f,
                    -0.38f, 0.92f, 0f, mat
                )
                // Right upper arch (center spine -> right shoulder)
                addQuad(
                    cx, t0, z0, 0f, 0f,
                    cx, t1, z1, 1f, 0f,
                    cx + shW1, shY1, z1, 1f, 1f,
                    cx + shW0, shY0, z0, 0f, 1f,
                    0.38f, 0.92f, 0f, mat
                )
                // Right flank (right shoulder -> base)
                addQuad(
                    cx + shW0, shY0, z0, 0f, 0f,
                    cx + shW1, shY1, z1, 1f, 0f,
                    cx + w1, b1, z1, 1f, 1f,
                    cx + w0, b0, z0, 0f, 1f,
                    0.92f, 0.39f, 0f, mat
                )
            }

            // Cap front nose & rear tail cleanly
            val front = slices.first()
            addQuad(
                cx - front[1], matTop + front[2], cz + front[0], 0f, 0f,
                cx + front[1], matTop + front[2], cz + front[0], 1f, 0f,
                cx + front[1] * 0.7f, matTop + front[3], cz + front[0], 1f, 1f,
                cx - front[1] * 0.7f, matTop + front[3], cz + front[0], 0f, 1f,
                0f, 0.25f, -0.97f, 8f
            )
            val tail = slices.last()
            addQuad(
                cx + tail[1], matTop + tail[2], cz + tail[0], 0f, 0f,
                cx - tail[1], matTop + tail[2], cz + tail[0], 1f, 0f,
                cx - tail[1] * 0.7f, matTop + tail[3], cz + tail[0], 1f, 1f,
                cx + tail[1] * 0.7f, matTop + tail[3], cz + tail[0], 0f, 1f,
                0f, 0.25f, 0.97f, 23f
            )

            // Crisp recessed center split seam between Left & Right mouse buttons
            addBox(cx, matTop + 0.024f, cz - 0.042f, 0.0026f, 0.008f, 0.040f, 8f)

            // Knurled Brushed-Brass & Rubber Scroll Wheel sitting inside the front slot
            val wheelZ = cz - 0.036f
            val wheelY = matTop + 0.0255f
            addBox(cx, wheelY, wheelZ, 0.0082f, 0.0115f, 0.020f, 12f) // Metallic side rims
            addBox(cx, wheelY + 0.0012f, wheelZ, 0.0054f, 0.0125f, 0.018f, 8f) // Dark tactile rubber tire

            // Subtle glowing DPI status micro-LED right behind the scroll wheel
            addBox(cx, matTop + 0.0345f, cz - 0.016f, 0.0038f, 0.0022f, 0.0055f, 14f)

            // Dual sculpted thumb side buttons on left flank (Forward / Back)
            addBox(cx - 0.0325f, matTop + 0.021f, cz - 0.014f, 0.0055f, 0.0065f, 0.018f, 12f)
            addBox(cx - 0.0332f, matTop + 0.022f, cz + 0.008f, 0.0055f, 0.0065f, 0.018f, 12f)
        }

        fun addCylinder(
            cx: Float, yBottom: Float, cz: Float,
            radiusBottom: Float, radiusTop: Float,
            height: Float,
            segments: Int,
            matId: Float,
            capTop: Boolean = true,
            topMatId: Float = matId
        ) {
            val yTop = yBottom + height
            for (i in 0 until segments) {
                val a0 = (2.0 * PI * i / segments).toFloat()
                val a1 = (2.0 * PI * (i + 1) / segments).toFloat()
                val c0 = cos(a0); val s0 = sin(a0)
                val c1 = cos(a1); val s1 = sin(a1)

                val bx0 = cx + c0 * radiusBottom; val bz0 = cz + s0 * radiusBottom
                val bx1 = cx + c1 * radiusBottom; val bz1 = cz + s1 * radiusBottom
                val tx0 = cx + c0 * radiusTop; val tz0 = cz + s0 * radiusTop
                val tx1 = cx + c1 * radiusTop; val tz1 = cz + s1 * radiusTop

                val u0 = i.toFloat() / segments
                val u1 = (i + 1).toFloat() / segments

                val i0 = addVertex(bx0, yBottom, bz0, c0, 0f, s0, u0, 0f, matId)
                val i1 = addVertex(bx1, yBottom, bz1, c1, 0f, s1, u1, 0f, matId)
                val i2 = addVertex(tx1, yTop, tz1, c1, 0f, s1, u1, 1f, matId)
                val i3 = addVertex(tx0, yTop, tz0, c0, 0f, s0, u0, 1f, matId)
                indices.add(i0); indices.add(i1); indices.add(i2)
                indices.add(i0); indices.add(i2); indices.add(i3)

                if (capTop) {
                    val centerIdx = addVertex(cx, yTop, cz, 0f, 1f, 0f, 0.5f, 0.5f, topMatId)
                    val p0 = addVertex(tx0, yTop, tz0, 0f, 1f, 0f, 0.5f + 0.5f * c0, 0.5f + 0.5f * s0, topMatId)
                    val p1 = addVertex(tx1, yTop, tz1, 0f, 1f, 0f, 0.5f + 0.5f * c1, 0.5f + 0.5f * s1, topMatId)
                    indices.add(centerIdx); indices.add(p1); indices.add(p0)
                }
            }
        }

        fun addPlantFoliage(cx: Float, baseY: Float, cz: Float, scale: Float, leafCount: Int = 13) {
            for (i in 0 until leafCount) {
                val angle = i * 2.39996f
                val tier = i % 3
                val tilt = 0.34f + tier * 0.24f
                val len = (0.32f + (i % 4) * 0.10f) * scale
                val width = (0.13f + (i % 2) * 0.05f) * scale
                val stemY = baseY + (0.04f + tier * 0.10f) * scale

                val dirX = cos(angle); val dirZ = sin(angle)
                val perpX = -dirZ * width; val perpZ = dirX * width

                val midX = cx + dirX * (len * 0.54f)
                val midY = stemY + len * (tilt * 0.78f) + 0.055f * scale
                val midZ = cz + dirZ * (len * 0.54f)

                val tipX = cx + dirX * len
                val tipY = stemY + len * (tilt * 0.85f) // Gentle natural droop at tip
                val tipZ = cz + dirZ * len

                val b0 = addVertex(cx, stemY, cz, 0f, 1f, 0f, 0.5f, 0f, 5f)
                val mL = addVertex(midX - perpX, midY, midZ - perpZ, -perpX, 0.85f, -perpZ, 0f, 0.55f, 5f)
                val mR = addVertex(midX + perpX, midY, midZ + perpZ, perpX, 0.85f, perpZ, 1f, 0.55f, 5f)
                val tip = addVertex(tipX, tipY, tipZ, dirX * 0.35f, 0.85f, dirZ * 0.35f, 0.5f, 1f, 5f)

                indices.add(b0); indices.add(mL); indices.add(tip)
                indices.add(b0); indices.add(tip); indices.add(mR)
                indices.add(b0); indices.add(tip); indices.add(mL)
                indices.add(b0); indices.add(mR); indices.add(tip)
            }
        }

        fun addCurtainPanel(xCenter: Float, yBottom: Float, yTop: Float, zPos: Float, width: Float, folds: Int = 8) {
            val step = width / folds
            for (i in 0 until folds) {
                val x0 = xCenter - width * 0.5f + i * step
                val x1 = x0 + step
                val z0 = zPos + sin(i * 1.45f) * 0.055f
                val z1 = zPos + sin((i + 1) * 1.45f) * 0.055f
                val u0 = i.toFloat() / folds
                val u1 = (i + 1).toFloat() / folds
                addQuad(
                    x0, yBottom, z0, u0, 0f,
                    x1, yBottom, z1, u1, 0f,
                    x1, yTop, z1, u1, 1f,
                    x0, yTop, z0, u0, 1f,
                    0f, 0f, 1f, 20f
                )
            }
        }

        fun addSphere(
            cx: Float, cy: Float, cz: Float,
            radius: Float,
            stacks: Int = 12,
            slices: Int = 18,
            matId: Float
        ) {
            val baseIdx = verts.size / 9
            for (i in 0..stacks) {
                val v = i.toFloat() / stacks
                val phi = PI * i / stacks
                val sinPhi = sin(phi).toFloat()
                val cosPhi = cos(phi).toFloat()
                for (j in 0..slices) {
                    val u = j.toFloat() / slices
                    val theta = 2.0 * PI * j / slices
                    val nx = sinPhi * cos(theta).toFloat()
                    val ny = cosPhi
                    val nz = sinPhi * sin(theta).toFloat()
                    addVertex(
                        cx + nx * radius, cy + ny * radius, cz + nz * radius,
                        nx, ny, nz,
                        u, v,
                        matId
                    )
                }
            }
            val ring = slices + 1
            for (i in 0 until stacks) {
                for (j in 0 until slices) {
                    val a = (baseIdx + i * ring + j).toShort()
                    val b = (baseIdx + (i + 1) * ring + j).toShort()
                    val c = (baseIdx + (i + 1) * ring + j + 1).toShort()
                    val d = (baseIdx + i * ring + j + 1).toShort()
                    indices.add(a); indices.add(b); indices.add(c)
                    indices.add(a); indices.add(c); indices.add(d)
                }
            }
        }

        fun build(): RoomGlMesh {
            val vArr = FloatArray(verts.size) { verts[it] }
            val iArr = ShortArray(indices.size) { indices[it] }
            val vb = ByteBuffer.allocateDirect(vArr.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(vArr); position(0)
            }
            val ib = ByteBuffer.allocateDirect(iArr.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer().apply {
                put(iArr); position(0)
            }
            return RoomGlMesh(vb, ib, iArr.size)
        }
    }

    fun createCozyLoftRoomMesh(): RoomGlMesh {
        val b = MeshBuilder()

        val floorY = -1.35f
        val ceilY = 2.25f
        val roomHalfW = 4.6f
        val frontZ = -4.35f
        val backZ = 3.25f

        // 1. WARM OAK HARDWOOD FLOOR + BASEBOARD TRIM
        b.addQuad(
            -roomHalfW, floorY, backZ, 0f, 0f,
            roomHalfW, floorY, backZ, 6f, 0f,
            roomHalfW, floorY, frontZ, 6f, 6f,
            -roomHalfW, floorY, frontZ, 0f, 6f,
            0f, 1f, 0f, 7f
        )
        // Architectural matte dark baseboards along side & back walls
        b.addBox(-roomHalfW + 0.03f, floorY + 0.06f, -0.55f, 0.05f, 0.12f, 7.6f, 8f)
        b.addBox(roomHalfW - 0.03f, floorY + 0.06f, -0.55f, 0.05f, 0.12f, 7.6f, 8f)
        b.addBox(0f, floorY + 0.06f, backZ - 0.03f, roomHalfW * 2f, 0.12f, 0.05f, 8f)

        // 2. WOVEN BOUCLÉ COZY AREA RUG WITH TRIM
        b.addBox(0f, floorY + 0.012f, -0.75f, 3.8f, 0.022f, 2.95f, 9f, uvScale = 2.2f)

        // 3. PLASTER CEILING + WALNUT TIMBER BEAMS + RECESSED 2700K SPOTS
        b.addQuad(
            -roomHalfW, ceilY, frontZ, 0f, 0f,
            roomHalfW, ceilY, frontZ, 4f, 0f,
            roomHalfW, ceilY, backZ, 4f, 4f,
            -roomHalfW, ceilY, backZ, 0f, 4f,
            0f, -1f, 0f, 11f
        )
        for (beamZ in listOf(-3.2f, -1.6f, 0.0f, 1.6f)) {
            b.addBox(0f, ceilY - 0.11f, beamZ, roomHalfW * 2f, 0.22f, 0.20f, 1f, uvScale = 0.7f)
        }
        for (sx in listOf(-2.2f, 0f, 2.2f)) {
            for (sz in listOf(-2.4f, -0.8f, 0.8f)) {
                b.addBox(sx, ceilY - 0.014f, sz, 0.24f, 0.024f, 0.24f, 8f)
                b.addBox(sx, ceilY - 0.022f, sz, 0.18f, 0.014f, 0.18f, 15f)
            }
        }

        // 4. SCANDINAVIAN SLATTED WALNUT ACOUSTIC WALLS + BOOKSHELVES + BOOKS + FRAMED WALL ART
        b.addQuad(-roomHalfW, floorY, backZ, 0f, 0f, -roomHalfW, floorY, frontZ, 4f, 0f, -roomHalfW, ceilY, frontZ, 4f, 2f, -roomHalfW, ceilY, backZ, 0f, 2f, 1f, 0f, 0f, 6f)
        b.addQuad(roomHalfW, floorY, frontZ, 0f, 0f, roomHalfW, floorY, backZ, 4f, 0f, roomHalfW, ceilY, backZ, 4f, 2f, roomHalfW, ceilY, frontZ, 0f, 2f, -1f, 0f, 0f, 6f)
        b.addQuad(roomHalfW, floorY, backZ, 0f, 0f, -roomHalfW, floorY, backZ, 4f, 0f, -roomHalfW, ceilY, backZ, 4f, 2f, roomHalfW, ceilY, backZ, 0f, 2f, 0f, 0f, -1f, 6f)

        // Floating walnut shelves + hidden warm 2700K LED strips + curated hardcover book stacks & ceramics
        for (sy in listOf(-0.20f, 0.44f, 1.08f)) {
            b.addBox(-roomHalfW + 0.18f, sy, -0.95f, 0.34f, 0.055f, 2.5f, 1f, uvScale = 1.2f)
            b.addBox(roomHalfW - 0.18f, sy, -0.95f, 0.34f, 0.055f, 2.5f, 1f, uvScale = 1.2f)
            b.addBox(-roomHalfW + 0.06f, sy - 0.036f, -0.95f, 0.04f, 0.018f, 2.3f, 4f)
            b.addBox(roomHalfW - 0.06f, sy - 0.036f, -0.95f, 0.04f, 0.018f, 2.3f, 4f)

            // Decorative books on left shelf
            b.addBox(-roomHalfW + 0.18f, sy + 0.14f, -1.65f, 0.22f, 0.24f, 0.06f, 16f)
            b.addBox(-roomHalfW + 0.18f, sy + 0.13f, -1.58f, 0.21f, 0.22f, 0.05f, 17f)
            b.addBox(-roomHalfW + 0.18f, sy + 0.15f, -1.51f, 0.22f, 0.26f, 0.06f, 9f)
            // Ceramic sculptural vase on right shelf
            b.addCylinder(roomHalfW - 0.18f, sy + 0.028f, -1.35f, 0.07f, 0.045f, 0.22f, 12, matId = 3f)
            // Books on right shelf
            b.addBox(roomHalfW - 0.18f, sy + 0.14f, -0.45f, 0.22f, 0.24f, 0.06f, 17f)
            b.addBox(roomHalfW - 0.18f, sy + 0.13f, -0.38f, 0.21f, 0.22f, 0.05f, 16f)
        }

        // Framed Modern Warm Abstract Gallery Canvas on Left Side Wall + Brass Picture Light
        b.addBox(-roomHalfW + 0.04f, 0.55f, 1.35f, 0.05f, 1.08f, 1.38f, 8f) // Matte frame
        b.addQuad(
            -roomHalfW + 0.072f, 0.06f, 0.72f, 0f, 0f,
            -roomHalfW + 0.072f, 0.06f, 1.98f, 1f, 0f,
            -roomHalfW + 0.072f, 1.04f, 1.98f, 1f, 1f,
            -roomHalfW + 0.072f, 1.04f, 0.72f, 0f, 1f,
            1f, 0f, 0f, 19f
        )
        // Brass gallery light above artwork
        b.addBox(-roomHalfW + 0.14f, 1.20f, 1.35f, 0.14f, 0.025f, 0.48f, 12f)
        b.addBox(-roomHalfW + 0.14f, 1.18f, 1.35f, 0.08f, 0.015f, 0.42f, 4f)

        // Cozy Lounge Reading Armchair & Round Brass Side Table (right-rear corner when looking around in 360°)
        val chairX = 2.95f; val chairZ = 1.25f
        b.addBox(chairX, floorY + 0.26f, chairZ, 0.86f, 0.22f, 0.82f, 9f, uvScale = 1.8f) // Seat cushion
        b.addBox(chairX, floorY + 0.62f, chairZ + 0.34f, 0.86f, 0.58f, 0.18f, 9f, uvScale = 1.8f) // Backrest
        b.addBox(chairX - 0.38f, floorY + 0.46f, chairZ + 0.02f, 0.14f, 0.34f, 0.76f, 9f, uvScale = 1.6f) // Left arm
        b.addBox(chairX + 0.38f, floorY + 0.46f, chairZ + 0.02f, 0.14f, 0.34f, 0.76f, 9f, uvScale = 1.6f) // Right arm
        b.addBox(chairX, floorY + 0.44f, chairZ + 0.16f, 0.44f, 0.32f, 0.12f, 16f) // Cozy forest-green accent pillow
        // Armchair walnut legs
        for (lx in listOf(-0.34f, 0.34f)) {
            for (lz in listOf(-0.30f, 0.30f)) {
                b.addCylinder(chairX + lx, floorY, chairZ + lz, 0.024f, 0.032f, 0.18f, 8, matId = 1f)
            }
        }

        // 5. PANORAMIC FLOOR-TO-CEILING WINDOW + LUXURY LINEAR HEARTH FIREPLACE + LINEN CURTAINS
        // Low walnut credenza with stone mantle top
        b.addBox(0f, floorY + 0.24f, frontZ + 0.34f, roomHalfW * 2f - 0.2f, 0.48f, 0.68f, 1f, uvScale = 0.9f)
        b.addBox(0f, floorY + 0.49f, frontZ + 0.34f, roomHalfW * 2f - 0.15f, 0.035f, 0.72f, 8f)
        // Recessed black-steel hearth firebox + glowing lava stone ember bed
        b.addBox(0f, floorY + 0.35f, frontZ + 0.64f, 2.55f, 0.30f, 0.12f, 8f)
        b.addBox(0f, floorY + 0.24f, frontZ + 0.68f, 2.34f, 0.06f, 0.10f, 21f)
        // Animated Cozy Linear Bio-Ethanol Fireplace Flames (mat 10)
        b.addQuad(
            -1.18f, floorY + 0.23f, frontZ + 0.72f, 0f, 0f,
             1.18f, floorY + 0.23f, frontZ + 0.72f, 1f, 0f,
             1.18f, floorY + 0.60f, frontZ + 0.72f, 1f, 1f,
            -1.18f, floorY + 0.60f, frontZ + 0.72f, 0f, 1f,
            0f, 0f, 1f, 10f
        )

        // Panoramic Window Mullions
        val winBottomY = floorY + 0.50f
        val winH = ceilY - winBottomY
        val winMidY = (winBottomY + ceilY) * 0.5f
        b.addBox(0f, ceilY - 0.07f, frontZ + 0.06f, roomHalfW * 2f, 0.14f, 0.14f, 8f)
        b.addBox(0f, winBottomY + 0.03f, frontZ + 0.06f, roomHalfW * 2f, 0.07f, 0.14f, 8f)
        for (mx in listOf(-4.52f, -2.55f, 2.55f, 4.52f)) {
            b.addBox(mx, winMidY, frontZ + 0.06f, 0.10f, winH, 0.14f, 8f)
        }
        // Floor-to-ceiling soft warm-linen curtains framing far left & right window edges
        b.addCurtainPanel(-4.10f, floorY + 0.02f, ceilY - 0.08f, frontZ + 0.24f, width = 0.85f)
        b.addCurtainPanel( 4.10f, floorY + 0.02f, ceilY - 0.08f, frontZ + 0.24f, width = 0.85f)

        // 6. EXECUTIVE WALNUT DESK WITH BEVELED EDGE, UNDER-DESK WARM LED & RICH ACCESSORIES
        val deskY = -0.68f
        val deskZ = -1.22f
        val deskW = 2.84f
        val deskD = 0.98f
        // Main walnut desktop slab + lower chamfer frame
        b.addBox(0f, deskY, deskZ, deskW, 0.056f, deskD, 1f, uvScale = 1.4f)
        b.addBox(0f, deskY - 0.036f, deskZ, deskW - 0.10f, 0.022f, deskD - 0.10f, 8f)
        // Warm under-desk indirect LED cove strip casting cozy glow downward
        b.addBox(0f, deskY - 0.048f, deskZ - 0.36f, deskW - 0.45f, 0.014f, 0.03f, 4f)
        // Matte architectural steel A-frame legs
        b.addBox(-deskW * 0.44f, (deskY + floorY) * 0.5f, deskZ, 0.06f, deskY - floorY, deskD * 0.76f, 8f)
        b.addBox(deskW * 0.44f, (deskY + floorY) * 0.5f, deskZ, 0.06f, deskY - floorY, deskD * 0.76f, 8f)

        val deskTopY = deskY + 0.028f

        // Stitched dark charcoal leather desk mat (mat 2)
        b.addBox(0f, deskTopY + 0.004f, deskZ + 0.08f, 1.36f, 0.008f, 0.56f, 2f, uvScale = 1.5f)

        // Custom Sculpted 75% Mechanical Keyboard (individual 3D keycaps + brass knob + coiled cable)
        // + Ergonomic Arched Wireless Gaming Mouse (split clicks, scroll wheel, thumb buttons, DPI LED)
        b.addDetailedMechanicalKeyboard(cx = -0.10f, deskTopY = deskTopY, cz = deskZ + 0.14f)
        b.addDetailedWirelessMouse(cx = 0.28f, deskTopY = deskTopY, cz = deskZ + 0.15f)

        // Cork Coaster under the now-interactive Coffee Mug (x = 0.62, z = -1.10)
        val mugX = 0.62f; val mugZ = deskZ + 0.12f
        b.addCylinder(mugX, deskTopY, mugZ, 0.058f, 0.058f, 0.007f, 16, matId = 17f)

        // Lower Cream Notebook + Brass Pen on left of desk (top green book is now interactive & throwable!)
        b.addBox(-0.68f, deskTopY + 0.012f, deskZ + 0.12f, 0.22f, 0.018f, 0.29f, 9f)
        b.addBox(-0.53f, deskTopY + 0.010f, deskZ + 0.12f, 0.012f, 0.012f, 0.19f, 12f)

        // Brushed-Brass Headphone Stand on far-left desk corner (headphones are now interactive & throwable!)
        val hpX = -0.96f; val hpZ = deskZ + 0.08f
        b.addCylinder(hpX, deskTopY, hpZ, 0.068f, 0.064f, 0.014f, 14, matId = 12f)
        b.addCylinder(hpX, deskTopY + 0.014f, hpZ, 0.010f, 0.010f, 0.24f, 10, matId = 12f)

        // 7. LEFT & RIGHT ARCHITECTURAL BRASS + WARM 2700K FROSTED GLASS DESK LAMPS
        for (lx in listOf(-1.18f, 1.18f)) {
            val lz = deskZ - 0.24f
            b.addCylinder(lx, deskTopY, lz, 0.098f, 0.090f, 0.022f, 18, matId = 12f)
            b.addCylinder(lx, deskTopY + 0.02f, lz, 0.014f, 0.014f, 0.25f, 12, matId = 12f)
            b.addCylinder(lx, deskTopY + 0.24f, lz, 0.110f, 0.085f, 0.20f, 20, matId = 4f)
            b.addCylinder(lx, deskTopY + 0.44f, lz, 0.088f, 0.028f, 0.022f, 16, matId = 12f)
        }

        // 8. LUSH INDOOR POTTED PLANTS WITH SOIL BEDS & MULTI-TIERED FOLIAGE
        for (px in listOf(-3.35f, 3.35f)) {
            val pz = frontZ + 1.12f
            b.addCylinder(px, floorY, pz, 0.21f, 0.28f, 0.48f, 18, matId = 3f, capTop = true, topMatId = 21f)
            b.addPlantFoliage(px, floorY + 0.46f, pz, scale = 1.45f, leafCount = 15)
        }

        return b.build()
    }

    /**
     * Builds a centered local-space 3D mesh for each grabbable & throwable interactive room prop.
     */
    fun createInteractivePropMesh(type: InteractivePropType): RoomGlMesh {
        val b = MeshBuilder()
        when (type) {
            InteractivePropType.BOUNCY_BALL -> {
                // High-bounce tactile Prism Sphere (radius 0.064m)
                b.addSphere(0f, 0f, 0f, radius = 0.064f, stacks = 14, slices = 20, matId = 24f)
            }
            InteractivePropType.PRISM_CUBE -> {
                // Faceted Obsidian-Aurora Prism Cube with brass corner accent caps
                b.addBox(0f, 0f, 0f, 0.106f, 0.106f, 0.106f, matId = 25f, uvScale = 9.43f)
                // Sleek brushed-brass gyro ring inlays along the 3 axes so rotation is super crisp!
                b.addBox(0f, 0f, 0f, 0.111f, 0.014f, 0.014f, matId = 12f)
                b.addBox(0f, 0f, 0f, 0.014f, 0.111f, 0.014f, matId = 12f)
                b.addBox(0f, 0f, 0f, 0.014f, 0.014f, 0.111f, matId = 12f)
            }
            InteractivePropType.GLOW_ORB -> {
                // Warm 2700K Frosted Glass Mood Orb resting on a compact brushed-brass base collar
                b.addCylinder(0f, -0.068f, 0f, 0.044f, 0.036f, 0.018f, 16, matId = 12f)
                b.addSphere(0f, 0.004f, 0f, radius = 0.062f, stacks = 14, slices = 20, matId = 4f)
            }
            InteractivePropType.MUG -> {
                // Ceramic Coffee Mug + dark hot coffee top + 3-part curved handle (centered vertically)
                b.addCylinder(0f, -0.052f, 0f, 0.044f, 0.048f, 0.105f, 18, matId = 3f, capTop = true, topMatId = 13f)
                // Bottom base cap so throwing/tumbling mug looks solid from underneath
                b.addCylinder(0f, -0.053f, 0f, 0.042f, 0.044f, 0.004f, 16, matId = 3f, capTop = true, topMatId = 3f)
                b.addBox(0.054f, 0.023f, 0f, 0.022f, 0.014f, 0.016f, 3f)
                b.addBox(0.064f, -0.001f, 0f, 0.014f, 0.046f, 0.016f, 3f)
                b.addBox(0.054f, -0.025f, 0f, 0.022f, 0.014f, 0.016f, 3f)
            }
            InteractivePropType.DESK_CLOCK -> {
                // Minimalist Walnut Digital Desk Clock + glowing warm-amber LED face
                b.addBox(0f, 0f, 0f, 0.19f, 0.085f, 0.055f, 1f)
                b.addQuad(
                    -0.085f, -0.032f, 0.029f, 0f, 0f,
                     0.085f, -0.032f, 0.029f, 1f, 0f,
                     0.085f,  0.032f, 0.029f, 1f, 1f,
                    -0.085f,  0.032f, 0.029f, 0f, 1f,
                    0f, 0f, 1f, 18f
                )
            }
            InteractivePropType.GREEN_BOOK -> {
                // Forest-Green Hardcover Book with cream inner page block & brass spine band
                b.addBox(0f, 0f, 0f, 0.20f, 0.026f, 0.26f, 16f)
                b.addBox(0.008f, 0f, 0f, 0.188f, 0.019f, 0.248f, 9f)
                b.addBox(-0.098f, 0f, 0f, 0.008f, 0.028f, 0.262f, 12f)
            }
            InteractivePropType.MINI_PLANT -> {
                // Tabletop Ceramic Pot + Dark Organic Soil + 9-Leaf Foliage (centered at COM)
                b.addCylinder(0f, -0.068f, 0f, 0.052f, 0.064f, 0.082f, 14, matId = 3f, capTop = true, topMatId = 21f)
                b.addPlantFoliage(0f, 0.008f, 0f, scale = 0.28f, leafCount = 9)
            }
            InteractivePropType.HEADPHONES -> {
                // Wireless Studio Headphones (matte steel headband + dual earcups + brushed brass yokes)
                b.addBox(0f, 0.058f, 0f, 0.145f, 0.022f, 0.036f, 8f)
                b.addBox(-0.068f, 0.022f, 0f, 0.012f, 0.068f, 0.018f, 12f)
                b.addBox( 0.068f, 0.022f, 0f, 0.012f, 0.068f, 0.018f, 12f)
                b.addBox(-0.072f, -0.022f, 0f, 0.036f, 0.092f, 0.078f, 8f)
                b.addBox( 0.072f, -0.022f, 0f, 0.036f, 0.092f, 0.078f, 8f)
                // Soft charcoal earpad rings
                b.addBox(-0.052f, -0.022f, 0f, 0.010f, 0.084f, 0.070f, 2f)
                b.addBox( 0.052f, -0.022f, 0f, 0.010f, 0.084f, 0.070f, 2f)
            }
        }
        return b.build()
    }

    fun createPanoramicRainWindowMesh(): GlMesh {
        val x0 = -4.55f; val x1 = 4.55f
        val y0 = -0.85f; val y1 = 2.20f
        val z = -4.28f
        val verts = floatArrayOf(
            x0, y0, z, 0f, 1f,
            x1, y0, z, 1f, 1f,
            x0, y1, z, 0f, 0f,
            x1, y1, z, 1f, 0f
        )
        val idx = shortArrayOf(0, 1, 2, 2, 1, 3)
        val vb = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(verts); position(0)
        }
        val ib = ByteBuffer.allocateDirect(idx.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer().apply {
            put(idx); position(0)
        }
        return GlMesh(vb, ib, idx.size, 5 * 4)
    }

    fun createCozyParticlesBuffer(dustCount: Int = 96): Pair<FloatBuffer, Int> {
        val data = FloatArray(dustCount * 5)
        var ptr = 0

        for (i in 0 until dustCount) {
            val f = i.toFloat()
            val x = ((sin(f * 12.9898f) * 43758.5453f) % 1f) * 3.8f
            val y = -0.9f + kotlin.math.abs((sin(f * 78.233f) * 23421.631f) % 1f) * 2.6f
            val z = -3.8f + kotlin.math.abs((sin(f * 39.425f) * 19283.112f) % 1f) * 3.8f
            data[ptr++] = x; data[ptr++] = y; data[ptr++] = z
            data[ptr++] = (i * 0.37f) % 6.283f
            data[ptr++] = 0f
        }

        val fb = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(data); position(0)
        }
        return fb to dustCount
    }

    /**
     * Builds 5 translucent angled volumetric light shafts streaming from the panoramic window
     * across the walnut desk and hardwood floor (rendered with additive soft volumetric shader).
     * Vertex layout: [x, y, z, u, v] (5 floats = 20 bytes)
     */
    fun createVolumetricLightShaftsMesh(): GlMesh {
        val verts = ArrayList<Float>(5 * 4 * 5)
        val indices = ArrayList<Short>(5 * 6)

        fun addShaft(
            xTopL: Float, xTopR: Float, yTop: Float, zTop: Float,
            xBotL: Float, xBotR: Float, yBot: Float, zBot: Float
        ) {
            val base = (verts.size / 5).toShort()
            verts.add(xTopL); verts.add(yTop); verts.add(zTop); verts.add(0f); verts.add(0f)
            verts.add(xTopR); verts.add(yTop); verts.add(zTop); verts.add(1f); verts.add(0f)
            verts.add(xBotR); verts.add(yBot); verts.add(zBot); verts.add(1f); verts.add(1f)
            verts.add(xBotL); verts.add(yBot); verts.add(zBot); verts.add(0f); verts.add(1f)
            indices.add(base); indices.add((base + 1).toShort()); indices.add((base + 2).toShort())
            indices.add(base); indices.add((base + 2).toShort()); indices.add((base + 3).toShort())
        }

        // 3 sweeping panoramic window light beams angling across the room toward the desk & rug
        addShaft(-3.1f, -1.1f, 2.05f, -4.15f, -2.3f,  0.1f, -1.25f, -0.55f)
        addShaft(-0.9f,  0.9f, 2.08f, -4.15f, -0.5f,  1.4f, -1.25f, -0.45f)
        addShaft( 1.2f,  3.2f, 2.05f, -4.15f,  0.6f,  2.8f, -1.25f, -0.60f)

        // 2 subtle warm lamp cones drifting down onto left & right edges of the walnut desk
        addShaft(-1.38f, -0.98f, -0.22f, -1.46f, -1.78f, -0.58f, -0.78f, -1.26f)
        addShaft( 0.98f,  1.38f, -0.22f, -1.46f,  0.58f,  1.78f, -0.78f, -1.26f)

        val vb = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            for (v in verts) put(v)
            position(0)
        }
        val ib = ByteBuffer.allocateDirect(indices.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer().apply {
            for (i in indices) put(i)
            position(0)
        }
        return GlMesh(vb, ib, indices.size, 5 * 4)
    }
}
