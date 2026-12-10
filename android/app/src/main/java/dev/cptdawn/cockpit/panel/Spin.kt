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

/** One drawing on a [RotorSurface]: [paint] in a square of [side], centred, turning at [degreesPerSecond]. */
internal class Turning(val degreesPerSecond: Float, val side: Dp, val paint: DrawScope.() -> Unit)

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
        private var angles = FloatArray(0)
        private var last = 0L

        fun start() = choreographer.postFrameCallback(this)

        override fun doFrame(nanos: Long) {
            val turnings = turnings
            if (angles.size != turnings.size) angles = FloatArray(turnings.size)
            // A long pause (the app in the background) does not fling the rotor round.
            val seconds = if (last == 0L) 0f else ((nanos - last) / 1e9f).coerceIn(0f, 0.1f)
            last = nanos
            for (i in turnings.indices) angles[i] = (angles[i] + turnings[i].degreesPerSecond * seconds) % 360f
            draw(turnings)
            choreographer.postFrameCallback(this)
        }

        private fun draw(turnings: List<Turning>) {
            // A software canvas: the rotor is a few dozen pixels, and a hardware one would queue on the
            // app's one RenderThread, which the window needs every frame.
            val canvas = runCatching { holder.lockCanvas() }.getOrNull() ?: return
            try {
                canvas.drawColor(0, PorterDuff.Mode.CLEAR)
                val density = density
                val cx = canvas.width / 2f
                val cy = canvas.height / 2f
                for (i in turnings.indices) {
                    val turning = turnings[i]
                    val side = with(density) { turning.side.toPx() }
                    canvas.save()
                    canvas.rotate(angles[i], cx, cy)
                    canvas.translate(cx - side / 2, cy - side / 2)
                    scope.draw(density, LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(canvas), Size(side, side), turning.paint)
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
