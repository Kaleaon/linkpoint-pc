package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.net.Http
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.core.scene.Vec3
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineScope
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.awt.AWTGLCanvas
import org.lwjgl.opengl.awt.GLData

/**
 * The Milestone-3 "3D view" tab: an LWJGL OpenGL canvas embedded in the
 * session window, fed by the core's scene store, heightmap and asset
 * fetchers. Rendering runs on its own thread, never on the Swing EDT.
 *
 * Controls: left-drag orbits, right-drag (or Shift+drag) pans, the wheel
 * zooms, and WASD / arrow keys move across the ground (R/F or PgUp/PgDn go
 * up and down) once the view has keyboard focus — click it first.
 */
class View3DPanel(
    private val session: ViewerSession,
    http: Http,
    scope: CoroutineScope,
) : JPanel(BorderLayout()) {

    private val textureFetcher = TextureFetcher(http, scope, { session.capabilities.value["GetTexture"] })
    private val meshFetcher = MeshFetcher(http, scope, { session.capabilities.value["GetMesh2"] ?: session.capabilities.value["GetMesh"] })
    private val sculptFetcher = SculptFetcher(http, scope, { session.capabilities.value["GetTexture"] })

    val camera = OrbitCamera()

    private val statusLabel = JLabel("3D view — waiting for the region…")
    private val followButton = JButton("Go to my avatar")
    private val resetButton = JButton("Reset view")

    @Volatile private var rendererError: String? = null
    private val renderer = SceneRenderer(
        textureRequest = { textureFetcher.request(it) },
        texturePeek = { textureFetcher.peek(it) },
        textureUploaded = { textureFetcher.release(it) },
        meshRequest = { meshFetcher.request(it) },
        meshPeek = { meshFetcher.peek(it) },
        sculptRequest = { sculptFetcher.request(it) },
        sculptPeek = { sculptFetcher.peek(it) },
        onError = { rendererError = it },
    )

    private val canvas: AWTGLCanvas = object : AWTGLCanvas(GLData().apply { swapInterval = 1 }) {
        override fun initGL() {
            GL.createCapabilities()
            renderer.init()
        }

        override fun paintGL() {
            renderer.frame(session, camera, framebufferWidth.coerceAtLeast(1), framebufferHeight.coerceAtLeast(1))
        }
    }

    @Volatile private var running = false
    private var renderThread: Thread? = null
    private var frames = 0
    private var fpsStamp = System.currentTimeMillis()
    @Volatile private var fps = 0
    private var centredOnAvatar = false
    private val pressedKeys = java.util.Collections.synchronizedSet(HashSet<Int>())

    init {
        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT))
        toolbar.add(followButton)
        toolbar.add(resetButton)
        toolbar.add(JLabel("Drag: orbit · Right-drag: pan · Wheel: zoom · WASD: move (click view for keys)"))
        add(toolbar, BorderLayout.NORTH)
        add(canvas, BorderLayout.CENTER)
        add(statusLabel, BorderLayout.SOUTH)

        followButton.addActionListener { centreOnAvatar() }
        resetButton.addActionListener {
            camera.yaw = 0f; camera.pitch = 0.45f; camera.distance = 35f
            centreOnAvatar()
        }
        installInput()
    }

    private fun centreOnAvatar() {
        val self = session.selfId ?: return
        val obj = session.scene.findByFullId(self) ?: return
        val wt = session.scene.worldTransform(obj) ?: return
        camera.target = wt.first
        centredOnAvatar = true
    }

    private fun installInput() {
        var lastX = 0
        var lastY = 0
        var dragButton = 0
        canvas.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                canvas.requestFocusInWindow()
                lastX = e.x; lastY = e.y; dragButton = e.button
            }
        })
        canvas.addMouseMotionListener(object : MouseAdapter() {
            override fun mouseDragged(e: MouseEvent) {
                val dx = e.x - lastX; val dy = e.y - lastY
                lastX = e.x; lastY = e.y
                val pan = dragButton == MouseEvent.BUTTON3 || e.isShiftDown
                if (pan) {
                    val scale = camera.distance * 0.0016f
                    camera.move(dy * scale, -dx * scale, 0f)
                } else {
                    camera.orbit(dx * 0.005f, dy * 0.005f)
                }
            }
        })
        canvas.addMouseWheelListener { e: MouseWheelEvent ->
            camera.zoomBy(if (e.wheelRotation > 0) 1.12f else 1f / 1.12f)
        }
        canvas.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) { pressedKeys += e.keyCode }
            override fun keyReleased(e: KeyEvent) { pressedKeys -= e.keyCode }
        })
    }

    /** Apply held movement keys; called from the render loop so motion is smooth. */
    private fun applyKeys(dtSeconds: Float) {
        if (pressedKeys.isEmpty()) return
        val speed = (if (pressedKeys.contains(KeyEvent.VK_SHIFT)) 30f else 10f) * dtSeconds
        var f = 0f; var r = 0f; var u = 0f
        if (pressedKeys.contains(KeyEvent.VK_W) || pressedKeys.contains(KeyEvent.VK_UP)) f += speed
        if (pressedKeys.contains(KeyEvent.VK_S) || pressedKeys.contains(KeyEvent.VK_DOWN)) f -= speed
        if (pressedKeys.contains(KeyEvent.VK_D) || pressedKeys.contains(KeyEvent.VK_RIGHT)) r += speed
        if (pressedKeys.contains(KeyEvent.VK_A) || pressedKeys.contains(KeyEvent.VK_LEFT)) r -= speed
        if (pressedKeys.contains(KeyEvent.VK_R) || pressedKeys.contains(KeyEvent.VK_PAGE_UP)) u += speed
        if (pressedKeys.contains(KeyEvent.VK_F) || pressedKeys.contains(KeyEvent.VK_PAGE_DOWN)) u -= speed
        if (f != 0f || r != 0f || u != 0f) camera.move(f, r, u)
    }

    fun start() {
        if (running) return
        running = true
        renderThread = Thread({
            var last = System.currentTimeMillis()
            while (running) {
                val now = System.currentTimeMillis()
                val dt = ((now - last).coerceAtMost(100)) / 1000f
                last = now
                if (canvas.isDisplayable && canvas.isShowing) {
                    if (!centredOnAvatar) centreOnAvatar()
                    applyKeys(dt)
                    try {
                        canvas.render()
                    } catch (t: Throwable) {
                        rendererError = "3D render error: ${t.message ?: t.javaClass.simpleName}"
                        Thread.sleep(250)
                    }
                    frames++
                    if (now - fpsStamp >= 500) {
                        fps = (frames * 1000 / (now - fpsStamp).coerceAtLeast(1)).toInt()
                        frames = 0
                        fpsStamp = now
                        val stats = rendererError ?: renderer.lastStats
                        SwingUtilities.invokeLater {
                            statusLabel.text = if (stats.isEmpty()) "3D view" else "$stats — $fps fps"
                        }
                    }
                    Thread.sleep(10)
                } else {
                    Thread.sleep(120)
                }
            }
        }, "linkpoint-3d-render").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        renderThread?.interrupt()
        renderThread = null
        runCatching { canvas.disposeCanvas() }
    }
}
