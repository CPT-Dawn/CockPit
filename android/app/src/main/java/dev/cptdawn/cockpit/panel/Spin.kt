package dev.cptdawn.cockpit.panel

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.os.Handler
import android.os.HandlerThread
import android.view.Choreographer
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

/** One drawing on a [RotorSurface], known by [key]: [paint] in a square of [side], centred, turning at [degreesPerSecond]. */
internal class Turning(val key: String, val degreesPerSecond: Float, val side: Dp, val paint: DrawScope.() -> Unit)

/** How quickly a rotor takes up a new speed: a real fan needs a second or two to spin up or down. */
private const val SPIN_UP_SECONDS = 0.9f

/** How long a drawing takes to fade in when it arrives, or out when it goes. */
private const val FADE_SECONDS = 0.4f

/**
 * A rotor drawn on a surface of its own by a thread of its own. Each Snapshot holds up the app's UI
 * thread for a frame or more, and Android 8.1's RenderThread only draws what the UI thread hands
 * it, so anything the window draws stops with it. SurfaceFlinger shows this surface's frames
 * whatever the window is doing, so the rotor turns on. It lies on top of the window, transparent
 * but for its [turnings], which [shade] darkens as the scrim darkens the window beneath.
 */
@SuppressLint("ViewConstructor")
internal class RotorSurface(context: Context) : SurfaceView(context), SurfaceHolder.Callback {
    @Volatile var turnings: List<Turning> = emptyList()

    @Volatile var density: Density = Density(1f)

    /** The scrim's opacity, 0 until 1. */
    @Volatile var shade: Float = 0f

    private var drawer: HandlerThread? = null

    init {
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val thread = HandlerThread("cockpit-rotor").apply { start() }
        drawer = thread
        Handler(thread.looper).post { Frames(holder).start() }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // The surface goes once this returns, so the drawing thread must be done with it first.
        drawer?.let {
            it.quitSafely()
            it.join()
        }
        drawer = null
    }

    /** The drawing thread's frame loop, on its own Choreographer. */
    private inner class Frames(private val holder: SurfaceHolder) : Choreographer.FrameCallback {
        private val choreographer = Choreographer.getInstance()
        private val scope = CanvasDrawScope()
        private val fade = android.graphics.Paint()

        /** What each drawing shows now: it eases toward its [Turning]'s speed, and fades in or out. */
        private inner class Shown(var turning: Turning) {
            var angle = 0f
            var speed = turning.degreesPerSecond
            var alpha = 0f
        }

        private val shown = LinkedHashMap<String, Shown>()
        private var last = 0L

        fun start() = choreographer.postFrameCallback(this)

        override fun doFrame(nanos: Long) {
            val turnings = turnings
            // A long pause (the app in the background) does not fling the rotor round.
            val seconds = if (last == 0L) 0f else ((nanos - last) / 1e9f).coerceIn(0f, 0.1f)
            val first = last == 0L
            last = nanos
            for (turning in turnings) {
                // The first frame shows what is there already; anything after it fades in.
                shown.getOrPut(turning.key) { Shown(turning).also { if (first) it.alpha = 1f } }.turning = turning
            }
            val ease = 1f - kotlin.math.exp(-seconds / SPIN_UP_SECONDS * 3f)
            val step = seconds / FADE_SECONDS
            val gone = ArrayList<String>()
            for ((key, s) in shown) {
                val wanted = turnings.any { it.key == key }
                // Gone, it spins down as it fades, the way the air stops.
                val target = if (wanted) s.turning.degreesPerSecond else 0f
                s.speed += (target - s.speed) * ease
                s.angle = (s.angle + s.speed * seconds) % 360f
                s.alpha = (s.alpha + if (wanted) step else -step).coerceIn(0f, 1f)
                if (!wanted && s.alpha == 0f) gone.add(key)
            }
            gone.forEach(shown::remove)
            draw()
            choreographer.postFrameCallback(this)
        }

        private fun draw() {
            // A software canvas: the rotor is a few dozen pixels, and a hardware one would queue on the
            // app's one RenderThread, which the window needs every frame.
            val canvas = runCatching { holder.lockCanvas() }.getOrNull() ?: return
            try {
                canvas.drawColor(0, PorterDuff.Mode.CLEAR)
                val density = density
                val cx = canvas.width / 2f
                val cy = canvas.height / 2f
                for (s in shown.values) {
                    val side = with(density) { s.turning.side.toPx() }
                    val faded = s.alpha < 1f
                    if (faded) {
                        fade.alpha = (s.alpha * 255).toInt()
                        canvas.saveLayer(null, fade)
                    } else {
                        canvas.save()
                    }
                    canvas.rotate(s.angle, cx, cy)
                    canvas.translate(cx - side / 2, cy - side / 2)
                    scope.draw(density, LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(canvas), Size(side, side), s.turning.paint)
                    canvas.restore()
                }
                val shade = shade
                if (shade > 0f) canvas.drawColor(android.graphics.Color.argb((shade * 255).toInt().coerceIn(0, 255), 0, 0, 0), PorterDuff.Mode.SRC_ATOP)
            } finally {
                holder.unlockCanvasAndPost(canvas)
            }
        }
    }
}
