package com.n5cr4.desertrider

import android.app.Activity
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentHashMap
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class MainActivity : Activity() {
    private lateinit var gameView: GLSurfaceView
    private lateinit var game: DesertRenderer
    private lateinit var status: TextView
    private val ui = Handler(Looper.getMainLooper())
    private val hudTask = object : Runnable {
        override fun run() {
            if (::game.isInitialized && ::status.isInitialized) {
                status.text = "HORSE 27   •   ${game.distanceMeters.toInt()} m\n${game.boostLabel}"
                ui.postDelayed(this, 120L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)

        game = DesertRenderer()
        gameView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            setRenderer(game)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            preserveEGLContextOnPause = true
        }
        val root = FrameLayout(this)
        root.addView(gameView, FrameLayout.LayoutParams(-1, -1))

        status = TextView(this).apply {
            text = "HORSE 27   •   0 m\nBOOST READY"
            textSize = 14f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(22, 14, 22, 14)
            setBackgroundColor(0x990E1A25.toInt())
            typeface = android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.BOLD)
        }
        root.addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            setMargins(22, 20, 0, 0)
        })

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val left = controlButton("◀  LEFT")
        val right = controlButton("RIGHT  ▶")
        val boost = controlButton("BOOST")
        bindHold(left, { game.steerLeft = true }, { game.steerLeft = false })
        bindHold(right, { game.steerRight = true }, { game.steerRight = false })
        boost.setOnClickListener { game.activateBoost() }
        controls.addView(left, LinearLayout.LayoutParams(150, 68).apply { rightMargin = 12 })
        controls.addView(right, LinearLayout.LayoutParams(150, 68).apply { rightMargin = 28 })
        controls.addView(boost, LinearLayout.LayoutParams(150, 68))
        root.addView(controls, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = 28
        })
        setContentView(root)
        ui.post(hudTask)
    }

    private fun controlButton(label: String) = Button(this).apply {
        text = label
        textSize = 13f
        isAllCaps = false
        setTextColor(0xFFFFFFFF.toInt())
        setBackgroundColor(0xCC182A38.toInt())
        stateListAnimator = null
    }

    private fun bindHold(button: Button, down: () -> Unit, up: () -> Unit) {
        button.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { down(); true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { up(); true }
                else -> true
            }
        }
    }

    override fun onResume() { super.onResume(); gameView.onResume(); ui.post(hudTask) }
    override fun onPause() { ui.removeCallbacks(hudTask); gameView.onPause(); super.onPause() }
}

private class DesertRenderer : GLSurfaceView.Renderer {
    @Volatile var steerLeft = false
    @Volatile var steerRight = false
    @Volatile private var boostUntilNs = 0L
    @Volatile private var boostReadyNs = 0L
    @Volatile var distanceMeters = 0.0
        private set
    val boostLabel: String
        get() {
            val now = System.nanoTime()
            return when {
                now < boostUntilNs -> "BOOST ACTIVE"
                now < boostReadyNs -> "BOOST RECHARGING ${((boostReadyNs - now) / 1_000_000_000L) + 1}s"
                else -> "BOOST READY"
            }
        }

    private var playerX = 0f
    private var playerZ = 0f
    private var yaw = 0f
    private var headYaw = 0f
    private var lastFrameNs = 0L
    private var program = 0
    private var positionHandle = 0
    private var colorHandle = 0
    private var mvpHandle = 0
    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val vp = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private val chunks = ConcurrentHashMap<Long, TerrainChunk>()
    private val cube = CubeMesh.unit()
    private val cubeColorCache = HashMap<Long, FloatBuffer>()
    private val chunkSize = 24f

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.46f, 0.72f, 0.91f, 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        val vertex = """
            uniform mat4 uMvp;
            attribute vec3 aPosition;
            attribute vec4 aColor;
            varying vec4 vColor;
            void main() { gl_Position = uMvp * vec4(aPosition, 1.0); vColor = aColor; }
        """.trimIndent()
        val fragment = """
            precision mediump float;
            varying vec4 vColor;
            void main() { gl_FragColor = vColor; }
        """.trimIndent()
        program = linkProgram(vertex, fragment)
        positionHandle = GLES20.glGetAttribLocation(program, "aPosition")
        colorHandle = GLES20.glGetAttribLocation(program, "aColor")
        mvpHandle = GLES20.glGetUniformLocation(program, "uMvp")
        lastFrameNs = System.nanoTime()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        val targetRatio = 16f / 9f
        val actual = width.toFloat() / max(1, height).toFloat()
        val viewportWidth: Int
        val viewportHeight: Int
        if (actual > targetRatio) {
            viewportHeight = height
            viewportWidth = (height * targetRatio).toInt()
        } else {
            viewportWidth = width
            viewportHeight = (width / targetRatio).toInt()
        }
        GLES20.glViewport((width - viewportWidth) / 2, (height - viewportHeight) / 2, viewportWidth, viewportHeight)
        Matrix.perspectiveM(projection, 0, 62f, targetRatio, 0.1f, 180f)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val dt = min(0.05f, (now - lastFrameNs).coerceAtLeast(0L) / 1_000_000_000f)
        lastFrameNs = now
        updatePlayer(dt, now)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glUseProgram(program)
        val forwardX = sin(yaw)
        val forwardZ = -cos(yaw)
        val cameraX = playerX - forwardX * 10f
        val cameraZ = playerZ - forwardZ * 10f
        Matrix.setLookAtM(view, 0, cameraX, terrainHeight(playerX, playerZ) + 6.2f, cameraZ,
            playerX + forwardX * 4f, terrainHeight(playerX, playerZ) + 1.4f, playerZ + forwardZ * 4f,
            0f, 1f, 0f)
        Matrix.multiplyMM(vp, 0, projection, 0, view, 0)
        drawTerrain()
        drawPlayerHorse()
        drawStarterGroup()
        drawHerds()
    }

    fun activateBoost() {
        val now = System.nanoTime()
        if (now >= boostReadyNs && now >= boostUntilNs) {
            boostUntilNs = now + 2_700_000_000L
            boostReadyNs = now + 9_000_000_000L
        }
    }

    private fun updatePlayer(dt: Float, now: Long) {
        val steer = (if (steerRight) 1f else 0f) - (if (steerLeft) 1f else 0f)
        val targetHead = steer * 0.62f
        headYaw += (targetHead - headYaw) * min(1f, dt * 7.5f)
        if (abs(headYaw - targetHead) < 0.08f) yaw += steer * 1.65f * dt
        val speed = if (now < boostUntilNs) 13.5f else 6.2f
        playerX += sin(yaw) * speed * dt
        playerZ -= cos(yaw) * speed * dt
        distanceMeters += speed * dt
        val cx = floor(playerX / chunkSize).toInt()
        val cz = floor(playerZ / chunkSize).toInt()
        for (z in cz - 3..cz + 3) for (x in cx - 3..cx + 3) {
            val key = chunkKey(x, z)
            chunks.computeIfAbsent(key) { buildChunk(x, z) }
        }
        chunks.keys.removeAll { key ->
            val x = (key shr 32).toInt()
            val z = key.toInt()
            abs(x - cx) > 5 || abs(z - cz) > 5
        }
    }

    private fun drawTerrain() {
        for (chunk in chunks.values) {
            Matrix.setIdentityM(model, 0)
            Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
            drawMesh(chunk.mesh, mvp)
        }
    }

    private fun drawPlayerHorse() {
        val baseY = terrainHeight(playerX, playerZ)
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, playerX, baseY + 0.15f, playerZ)
        Matrix.rotateM(model, 0, Math.toDegrees(yaw.toDouble()).toFloat(), 0f, 1f, 0f)
        val riderHorse = HorsePalette(0.40f, 0.20f, 0.09f, 0.88f, 0.18f, 0.12f, 0.10f, 0.12f, 0.16f)
        drawHorse(model, riderHorse, true, headYaw)
        drawNumber27(model)
    }

    private fun drawNumber27(parent: FloatArray) {
        val white = floatArrayOf(0.96f, 0.92f, 0.78f)
        for (side in floatArrayOf(-1f, 1f)) {
            val z = 0.43f * side
            val digitTwo = arrayOf(
                floatArrayOf(-0.30f, 1.30f, 0.08f, 0.22f, 0.055f, 0.055f),
                floatArrayOf(-0.30f, 1.22f, 0.08f, 0.22f, 0.055f, 0.055f),
                floatArrayOf(-0.30f, 1.14f, 0.08f, 0.22f, 0.055f, 0.055f)
            )
            for (segment in digitTwo) cubePart(parent, segment[0], segment[1], z, segment[3], segment[4], 0.045f, white[0], white[1], white[2])
            cubePart(parent, 0.02f, 1.30f, z, 0.22f, 0.055f, 0.045f, white[0], white[1], white[2])
            cubePart(parent, 0.02f, 1.14f, z, 0.22f, 0.055f, 0.045f, white[0], white[1], white[2])
            cubePart(parent, 0.30f, 1.30f, z, 0.22f, 0.055f, 0.045f, white[0], white[1], white[2])
            cubePart(parent, 0.30f, 1.22f, z, 0.055f, 0.13f, 0.045f, white[0], white[1], white[2])
            cubePart(parent, 0.30f, 1.14f, z, 0.22f, 0.055f, 0.045f, white[0], white[1], white[2])
        }
    }

    private fun drawStarterGroup() {
        val positions = arrayOf(floatArrayOf(9f, -28f), floatArrayOf(13f, -30f), floatArrayOf(17f, -27f))
        val palettes = arrayOf(
            HorsePalette(0.58f, 0.27f, 0.10f, 0.18f, 0.28f, 0.68f, 0.12f, 0.12f, 0.16f),
            HorsePalette(0.76f, 0.72f, 0.62f, 0.66f, 0.20f, 0.16f, 0.14f, 0.15f, 0.18f),
            HorsePalette(0.16f, 0.14f, 0.12f, 0.16f, 0.48f, 0.22f, 0.12f, 0.14f, 0.16f)
        )
        for (i in positions.indices) {
            val x = positions[i][0]
            val z = positions[i][1]
            val dx = x - playerX
            val dz = z - playerZ
            if (dx * dx + dz * dz > 95f * 95f) continue
            val matrix = FloatArray(16)
            Matrix.setIdentityM(matrix, 0)
            Matrix.translateM(matrix, 0, x, terrainHeight(x, z) + 0.1f, z)
            Matrix.rotateM(matrix, 0, 180f, 0f, 1f, 0f)
            drawHorse(matrix, palettes[i], true, 0f)
        }
    }

    private fun drawHerds() {
        val centerX = floor(playerX / 48f).toInt()
        val centerZ = floor(playerZ / 48f).toInt()
        for (gz in centerZ - 2..centerZ + 2) for (gx in centerX - 2..centerX + 2) {
            val hash = mix(gx * 92837111 xor gz * 689287499)
            if (abs(hash % 5) > 1) continue
            val hx = gx * 48f + ((hash ushr 8) and 31).toFloat()
            val hz = gz * 48f - ((hash ushr 16) and 31).toFloat()
            val dx = hx - playerX
            val dz = hz - playerZ
            if (dx * dx + dz * dz > 82f * 82f || dx * sin(yaw) - dz * cos(yaw) < -8f) continue
            val colors = arrayOf(
                HorsePalette(0.62f, 0.30f, 0.12f, 0.20f, 0.28f, 0.72f, 0.10f, 0.12f, 0.16f),
                HorsePalette(0.78f, 0.75f, 0.67f, 0.75f, 0.18f, 0.16f, 0.12f, 0.14f, 0.18f),
                HorsePalette(0.18f, 0.16f, 0.14f, 0.18f, 0.62f, 0.24f, 0.12f, 0.14f, 0.18f)
            )
            for (i in 0..2) {
                val offsetX = (i - 1) * 2.3f
                val offsetZ = (i % 2) * 2.2f
                val matrix = FloatArray(16)
                Matrix.setIdentityM(matrix, 0)
                Matrix.translateM(matrix, 0, hx + offsetX, terrainHeight(hx + offsetX, hz + offsetZ) + 0.1f, hz + offsetZ)
                Matrix.rotateM(matrix, 0, ((hash ushr (i * 3)) % 360).toFloat(), 0f, 1f, 0f)
                drawHorse(matrix, colors[i], true, 0f)
            }
        }
    }

    private data class HorsePalette(
        val bodyR: Float, val bodyG: Float, val bodyB: Float,
        val clothR: Float, val clothG: Float, val clothB: Float,
        val riderR: Float, val riderG: Float, val riderB: Float
    )

    private fun drawHorse(parent: FloatArray, p: HorsePalette, rider: Boolean, headTurn: Float) {
        val horseY = 0f
        cubePart(parent, -0.05f, 1.05f + horseY, 0f, 1.65f, 0.85f, 0.65f, p.bodyR, p.bodyG, p.bodyB)
        cubePart(parent, 0.00f, 1.52f, -0.48f, 0.48f, 0.78f, 0.42f, p.bodyR, p.bodyG, p.bodyB)
        val head = FloatArray(16)
        System.arraycopy(parent, 0, head, 0, 16)
        Matrix.translateM(head, 0, 0.02f, 1.91f, -0.78f)
        Matrix.rotateM(head, 0, Math.toDegrees(headTurn.toDouble()).toFloat(), 0f, 1f, 0f)
        cubePart(head, 0f, 0f, -0.24f, 0.42f, 0.48f, 0.55f, p.bodyR, p.bodyG, p.bodyB)
        cubePart(head, 0f, 0.23f, -0.52f, 0.46f, 0.18f, 0.25f, p.bodyR * 0.78f, p.bodyG * 0.78f, p.bodyB * 0.78f)
        cubePart(parent, 0f, 1.48f, 0.34f, 0.16f, 0.18f, 1.05f, 0.12f, 0.08f, 0.05f)
        for (x in floatArrayOf(-0.52f, 0.52f)) for (z in floatArrayOf(-0.22f, 0.22f)) {
            cubePart(parent, x, 0.55f, z, 0.22f, 1.05f, 0.24f, p.bodyR * 0.82f, p.bodyG * 0.82f, p.bodyB * 0.82f)
            cubePart(parent, x, 0.12f, z - 0.03f, 0.25f, 0.22f, 0.34f, 0.10f, 0.07f, 0.05f)
        }
        if (rider) {
            cubePart(parent, 0f, 2.10f, 0.08f, 0.62f, 0.82f, 0.48f, p.clothR, p.clothG, p.clothB)
            cubePart(parent, 0f, 2.72f, -0.02f, 0.42f, 0.46f, 0.42f, 0.72f, 0.52f, 0.34f)
            cubePart(parent, 0f, 2.98f, -0.02f, 0.52f, 0.14f, 0.50f, p.riderR, p.riderG, p.riderB)
            cubePart(parent, -0.38f, 2.05f, -0.12f, 0.18f, 0.65f, 0.18f, p.clothR, p.clothG, p.clothB)
            cubePart(parent, 0.38f, 2.05f, -0.12f, 0.18f, 0.65f, 0.18f, p.clothR, p.clothG, p.clothB)
        }
    }

    private fun cubePart(parent: FloatArray, x: Float, y: Float, z: Float, sx: Float, sy: Float, sz: Float, r: Float, g: Float, b: Float) {
        val local = FloatArray(16)
        val combined = FloatArray(16)
        Matrix.setIdentityM(local, 0)
        Matrix.translateM(local, 0, x, y, z)
        Matrix.scaleM(local, 0, sx, sy, sz)
        Matrix.multiplyMM(combined, 0, parent, 0, local, 0)
        Matrix.multiplyMM(mvp, 0, vp, 0, combined, 0)
        drawSolidCube(mvp, r, g, b)
    }

    private fun drawSolidCube(matrix: FloatArray, r: Float, g: Float, b: Float) {
        val vertices = cube.positions
        val colorKey = (r.toBits().toLong() shl 32) xor (g.toBits().toLong() shl 1) xor b.toBits().toLong()
        val colors = cubeColorCache.getOrPut(colorKey) { cube.colorsFor(r, g, b) }
        bindArrays(vertices, colors)
        GLES20.glUniformMatrix4fv(mvpHandle, 1, false, matrix, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, cube.vertexCount)
        GLES20.glDisableVertexAttribArray(positionHandle)
        GLES20.glDisableVertexAttribArray(colorHandle)
    }

    private fun drawMesh(mesh: TerrainMesh, matrix: FloatArray) {
        bindArrays(mesh.positions, mesh.colors)
        GLES20.glUniformMatrix4fv(mvpHandle, 1, false, matrix, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, mesh.vertexCount)
        GLES20.glDisableVertexAttribArray(positionHandle)
        GLES20.glDisableVertexAttribArray(colorHandle)
    }

    private fun bindArrays(positions: FloatBuffer, colors: FloatBuffer) {
        positions.position(0); colors.position(0)
        GLES20.glEnableVertexAttribArray(positionHandle)
        GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 0, positions)
        GLES20.glEnableVertexAttribArray(colorHandle)
        GLES20.glVertexAttribPointer(colorHandle, 4, GLES20.GL_FLOAT, false, 0, colors)
    }

    private fun buildChunk(chunkX: Int, chunkZ: Int): TerrainChunk {
        val pos = ArrayList<Float>(24 * 24 * 36 * 3)
        val col = ArrayList<Float>(24 * 24 * 36 * 4)
        val startX = chunkX * chunkSize
        val startZ = chunkZ * chunkSize
        for (ix in 0 until 12) for (iz in 0 until 12) {
            val wx = startX + ix * 2f
            val wz = startZ + iz * 2f
            val h = terrainHeight(wx, wz)
            val variation = (mix((wx.toInt() * 73856093) xor (wz.toInt() * 19349663)) and 7) * 0.006f
            val sand = 0.72f + variation
            appendCube(pos, col, wx + 1f, (h - 1.9f) * 0.5f, wz + 1f, 2.02f, 1.9f + h, 2.02f,
                sand, 0.53f + variation, 0.29f + variation)
            if (h > 0.35f) {
                appendCube(pos, col, wx + 1f, h - 0.15f, wz + 1f, 2.02f, 0.32f, 2.02f,
                    0.78f, 0.59f, 0.35f)
            }
        }
        return TerrainChunk(TerrainMesh(toBuffer(pos), toBuffer(col), pos.size / 3))
    }

    private fun appendCube(p: MutableList<Float>, c: MutableList<Float>, x: Float, y: Float, z: Float,
                           sx: Float, sy: Float, sz: Float, r: Float, g: Float, b: Float) {
        val x0 = x - sx / 2f; val x1 = x + sx / 2f
        val y0 = y - sy / 2f; val y1 = y + sy / 2f
        val z0 = z - sz / 2f; val z1 = z + sz / 2f
        val faces = arrayOf(
            floatArrayOf(x0,y0,z1, x1,y0,z1, x1,y1,z1, x0,y0,z1, x1,y1,z1, x0,y1,z1),
            floatArrayOf(x1,y0,z0, x0,y0,z0, x0,y1,z0, x1,y0,z0, x0,y1,z0, x1,y1,z0),
            floatArrayOf(x0,y0,z0, x0,y0,z1, x0,y1,z1, x0,y0,z0, x0,y1,z1, x0,y1,z0),
            floatArrayOf(x1,y0,z1, x1,y0,z0, x1,y1,z0, x1,y0,z1, x1,y1,z0, x1,y1,z1),
            floatArrayOf(x0,y1,z1, x1,y1,z1, x1,y1,z0, x0,y1,z1, x1,y1,z0, x0,y1,z0),
            floatArrayOf(x0,y0,z0, x1,y0,z0, x1,y0,z1, x0,y0,z0, x1,y0,z1, x0,y0,z1)
        )
        for ((faceIndex, face) in faces.withIndex()) {
            val shade = when (faceIndex) { 4 -> 1.08f; 5 -> 0.72f; else -> 0.88f }
            for (i in face.indices step 3) {
                p.add(face[i]); p.add(face[i + 1]); p.add(face[i + 2])
                c.add(min(1f, r * shade)); c.add(min(1f, g * shade)); c.add(min(1f, b * shade)); c.add(1f)
            }
        }
    }

    private fun terrainHeight(x: Float, z: Float): Float {
        val broad = sin(x * 0.047f) * 1.7f + cos(z * 0.039f) * 1.5f
        val ridge = sin((x + z) * 0.081f) * cos((z - x) * 0.052f) * 1.0f
        val basin = cos(x * 0.022f + z * 0.031f) * 0.7f
        return (floor((broad + ridge + basin) * 1.15f) * 0.34f).coerceIn(-1.4f, 2.2f)
    }

    private fun chunkKey(x: Int, z: Int): Long = (x.toLong() shl 32) or (z.toLong() and 0xffffffffL)
    private fun mix(input: Int): Int {
        var v = input
        v = (v xor (v ushr 16)) * 0x7feb352d
        v = (v xor (v ushr 15)) * 0x846ca68b.toInt()
        return v xor (v ushr 16)
    }

    private fun toBuffer(values: List<Float>): FloatBuffer {
        val buffer = ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (value in values) buffer.put(value)
        buffer.position(0)
        return buffer
    }

    private fun linkProgram(vertexSource: String, fragmentSource: String): Int {
        fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                throw IllegalStateException("Shader compilation failed: $log")
            }
            return shader
        }
        val vertex = compile(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fragment = compile(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val linked = GLES20.glCreateProgram()
        GLES20.glAttachShader(linked, vertex)
        GLES20.glAttachShader(linked, fragment)
        GLES20.glLinkProgram(linked)
        val status = IntArray(1)
        GLES20.glGetProgramiv(linked, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vertex); GLES20.glDeleteShader(fragment)
        if (status[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(linked)
            GLES20.glDeleteProgram(linked)
            throw IllegalStateException("Program link failed: $log")
        }
        return linked
    }

    private data class TerrainChunk(val mesh: TerrainMesh)
    private data class TerrainMesh(val positions: FloatBuffer, val colors: FloatBuffer, val vertexCount: Int)

    private data class CubeMesh(val positions: FloatBuffer, val vertexCount: Int) {
        fun colorsFor(r: Float, g: Float, b: Float): FloatBuffer {
            val colors = FloatArray(vertexCount * 4)
            for (i in 0 until vertexCount) {
                val face = i / 6
                val shade = when (face) { 4 -> 1.08f; 5 -> 0.72f; else -> 0.88f }
                colors[i * 4] = min(1f, r * shade)
                colors[i * 4 + 1] = min(1f, g * shade)
                colors[i * 4 + 2] = min(1f, b * shade)
                colors[i * 4 + 3] = 1f
            }
            return ByteBuffer.allocateDirect(colors.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(colors); position(0) }
        }
        companion object {
            fun unit(): CubeMesh {
                val vertices = floatArrayOf(
                    -0.5f,-0.5f,0.5f, 0.5f,-0.5f,0.5f, 0.5f,0.5f,0.5f, -0.5f,-0.5f,0.5f, 0.5f,0.5f,0.5f, -0.5f,0.5f,0.5f,
                    0.5f,-0.5f,-0.5f, -0.5f,-0.5f,-0.5f, -0.5f,0.5f,-0.5f, 0.5f,-0.5f,-0.5f, -0.5f,0.5f,-0.5f, 0.5f,0.5f,-0.5f,
                    -0.5f,-0.5f,-0.5f, -0.5f,-0.5f,0.5f, -0.5f,0.5f,0.5f, -0.5f,-0.5f,-0.5f, -0.5f,0.5f,0.5f, -0.5f,0.5f,-0.5f,
                    0.5f,-0.5f,0.5f, 0.5f,-0.5f,-0.5f, 0.5f,0.5f,-0.5f, 0.5f,-0.5f,0.5f, 0.5f,0.5f,-0.5f, 0.5f,0.5f,0.5f,
                    -0.5f,0.5f,0.5f, 0.5f,0.5f,0.5f, 0.5f,0.5f,-0.5f, -0.5f,0.5f,0.5f, 0.5f,0.5f,-0.5f, -0.5f,0.5f,-0.5f,
                    -0.5f,-0.5f,-0.5f, 0.5f,-0.5f,-0.5f, 0.5f,-0.5f,0.5f, -0.5f,-0.5f,-0.5f, 0.5f,-0.5f,0.5f, -0.5f,-0.5f,0.5f
                )
                val buffer = ByteBuffer.allocateDirect(vertices.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(vertices); position(0) }
                return CubeMesh(buffer, vertices.size / 3)
            }
        }
    }
}