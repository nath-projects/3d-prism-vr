package com.example.vr

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class GlMesh(
    val vertexBuffer: FloatBuffer,
    val indexBuffer: ShortBuffer,
    val indexCount: Int,
    val strideBytes: Int
)

object VrGeometry {

    /**
     * Generates a smoothly curved cylindrical floating screen mesh with extra outer margin
     * for the SDF rounded-bezel neon bloom glow.
     * Vertex layout: [x, y, z, u, v] (5 floats = 20 bytes)
     */
    fun createCurvedScreenMesh(
        widthMeters: Float = 2.08f,
        heightMeters: Float = 1.24f,
        curvature: Float = 0.42f,
        cols: Int = 44,
        rows: Int = 10
    ): GlMesh {
        val vertexCount = (cols + 1) * (rows + 1)
        val vertices = FloatArray(vertexCount * 5)

        // Curvature maps 0..1 -> 0°..52° arc angle
        val arcAngle = (curvature.coerceIn(0f, 1f) * 0.90f)
        val isCurved = arcAngle > 0.01f
        val radius = if (isCurved) widthMeters / arcAngle else 0f

        var vIdx = 0
        for (r in 0..rows) {
            val v = r.toFloat() / rows.toFloat() // 0 top .. 1 bottom
            val y = (0.5f - v) * heightMeters
            for (c in 0..cols) {
                val u = c.toFloat() / cols.toFloat() // 0 left .. 1 right
                val x: Float
                val z: Float
                if (isCurved) {
                    val theta = (u - 0.5f) * arcAngle
                    x = radius * sin(theta)
                    // Curve wraps toward the viewer (+Z) at left & right edges
                    z = radius * (1f - cos(theta))
                } else {
                    x = (u - 0.5f) * widthMeters
                    z = 0f
                }

                vertices[vIdx++] = x
                vertices[vIdx++] = y
                vertices[vIdx++] = z
                vertices[vIdx++] = u
                vertices[vIdx++] = v
            }
        }

        val indices = ShortArray(cols * rows * 6)
        var iIdx = 0
        val stride = cols + 1
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val topLeft = (r * stride + c).toShort()
                val topRight = (r * stride + c + 1).toShort()
                val bottomLeft = ((r + 1) * stride + c).toShort()
                val bottomRight = ((r + 1) * stride + c + 1).toShort()

                indices[iIdx++] = topLeft
                indices[iIdx++] = bottomLeft
                indices[iIdx++] = topRight

                indices[iIdx++] = topRight
                indices[iIdx++] = bottomLeft
                indices[iIdx++] = bottomRight
            }
        }

        return GlMesh(
            vertexBuffer = allocateFloatBuffer(vertices),
            indexBuffer = allocateShortBuffer(indices),
            indexCount = indices.size,
            strideBytes = 5 * 4
        )
    }

    /**
     * Generates a unit sphere for the 360-degree animated aurora skybox.
     * Vertex layout: [x, y, z] (3 floats = 12 bytes)
     */
    fun createSkyboxSphere(stacks: Int = 24, slices: Int = 36): GlMesh {
        val vertices = FloatArray((stacks + 1) * (slices + 1) * 3)
        var vIdx = 0
        for (i in 0..stacks) {
            val phi = PI * i / stacks
            val sinPhi = sin(phi).toFloat()
            val cosPhi = cos(phi).toFloat()
            for (j in 0..slices) {
                val theta = 2.0 * PI * j / slices
                val x = sinPhi * cos(theta).toFloat()
                val y = cosPhi
                val z = sinPhi * sin(theta).toFloat()
                vertices[vIdx++] = x
                vertices[vIdx++] = y
                vertices[vIdx++] = z
            }
        }

        val indices = ShortArray(stacks * slices * 6)
        var iIdx = 0
        val stride = slices + 1
        for (i in 0 until stacks) {
            for (j in 0 until slices) {
                val p1 = (i * stride + j).toShort()
                val p2 = ((i + 1) * stride + j).toShort()
                val p3 = (i * stride + j + 1).toShort()
                val p4 = ((i + 1) * stride + j + 1).toShort()
                indices[iIdx++] = p1
                indices[iIdx++] = p3
                indices[iIdx++] = p2
                indices[iIdx++] = p3
                indices[iIdx++] = p4
                indices[iIdx++] = p2
            }
        }

        return GlMesh(
            vertexBuffer = allocateFloatBuffer(vertices),
            indexBuffer = allocateShortBuffer(indices),
            indexCount = indices.size,
            strideBytes = 3 * 4
        )
    }

    /**
     * Fullscreen quad for post-process Cardboard optical barrel distortion.
     * Vertex layout: [x, y, u, v] (4 floats = 16 bytes)
     */
    fun createFullscreenQuad(): GlMesh {
        val verts = floatArrayOf(
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f
        )
        val idx = shortArrayOf(0, 1, 2, 2, 1, 3)
        return GlMesh(
            vertexBuffer = allocateFloatBuffer(verts),
            indexBuffer = allocateShortBuffer(idx),
            indexCount = idx.size,
            strideBytes = 4 * 4
        )
    }

    private fun allocateFloatBuffer(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(data)
                position(0)
            }

    private fun allocateShortBuffer(data: ShortArray): ShortBuffer =
        ByteBuffer.allocateDirect(data.size * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
            .apply {
                put(data)
                position(0)
            }
}
