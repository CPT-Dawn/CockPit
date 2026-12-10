package dev.cptdawn.cockpit.panel

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.abs

/** A new speed within this share of the one turning does not restart the turn: each restart may slip a frame. */
private const val SPEED_SLACK = 0.05f

/**
 * A rotor's turn kept on the clock: where it stands at any moment, at a speed that changes only
 * when a Snapshot moves it by more than [SPEED_SLACK]. Times are System.nanoTime's.
 */
internal class Turn {
    var degreesPerSecond = 0f
        private set
    private var fromDegrees = 0.0
    private var fromNanos = 0L

    /** The angle at [nanos], 0 until 360. */
    fun degreesAt(nanos: Long): Float =
        ((fromDegrees + degreesPerSecond * (nanos - fromNanos) / 1e9) % 360.0).toFloat().let { if (it < 0f) it + 360f else it }

    /** Turns at [speed] from [nanos] on; false, and nothing changed, for a speed within the slack of this one. */
    fun set(speed: Float, nanos: Long): Boolean {
        if (speed == degreesPerSecond) return false
        if (speed != 0f && degreesPerSecond != 0f && abs(speed - degreesPerSecond) <= degreesPerSecond * SPEED_SLACK) return false
        fromDegrees = degreesAt(nanos).toDouble()
        fromNanos = nanos
        degreesPerSecond = speed
        return true
    }
}

/**
 * Android 8.1's RenderThread animator for a View's rotation. The UI thread stalls for a frame or
 * more each time a Snapshot lands; a rotation the RenderThread runs turns on through that.
 * It is a hidden class, which 8.1 still lets an app reach: null where it cannot be had.
 */
private object RenderThreadRotation {
    private val made = runCatching {
        val type = Class.forName("android.view.RenderNodeAnimator")
        Triple(
            type.getField("ROTATION").getInt(null),
            type.getConstructor(Int::class.javaPrimitiveType, Float::class.javaPrimitiveType),
            type.getMethod("setTarget", View::class.java),
        )
    }.getOrNull()

    val available: Boolean get() = made != null

    /** An animator turning [view] to [degrees], or null. [view] must be attached. */
    fun to(view: View, degrees: Float): Animator? = made?.let { (property, make, target) ->
        runCatching { (make.newInstance(property, degrees) as Animator).also { target.invoke(it, view) } }.getOrNull()
    }
}

/** True where [view]'s window can run a rotation on the RenderThread. */
internal fun turnsOnRenderThread(view: View): Boolean = view.isHardwareAccelerated && RenderThreadRotation.available

/** How long one RenderThread animator runs before the next takes over, in ms. */
private const val SEGMENT_MILLIS = 10 * 60 * 1000L

/**
 * A View that draws [paint] once and turns it on the RenderThread at [spin]'s speed, so the turn
 * goes on while the UI thread is busy with a Snapshot. The angle is kept by a [Turn]: a change of
 * speed starts a new animator from where the last one stands.
 */
@SuppressLint("ViewConstructor")
internal class SpinView(context: Context) : View(context) {
    var paint: DrawScope.() -> Unit = {}
        set(value) {
            if (field !== value) {
                field = value
                invalidate()
            }
        }
    var density: Density = Density(1f)
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    private val turn = Turn()
    private var animator: Animator? = null
    private val scope = CanvasDrawScope()

    /** Turns at [degreesPerSecond] from now on. */
    fun spin(degreesPerSecond: Float) {
        if (turn.set(degreesPerSecond, System.nanoTime())) restart()
    }

    private fun restart() {
        animator?.let {
            animator = null
            it.cancel()
        }
        val now = System.nanoTime()
        rotation = turn.degreesAt(now)
        val speed = turn.degreesPerSecond
        if (speed == 0f || !isAttachedToWindow) return
        val next = RenderThreadRotation.to(this, rotation + speed * SEGMENT_MILLIS / 1000f) ?: return
        next.duration = SEGMENT_MILLIS
        next.interpolator = LinearInterpolator()
        next.addListener(object : AnimatorListenerAdapter() {
            // A segment run out hands over to the next; a cancelled one has been replaced already.
            override fun onAnimationEnd(ended: Animator) {
                if (ended === animator) restart()
            }
        })
        animator = next
        next.start()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        restart()
    }

    override fun onDetachedFromWindow() {
        animator?.let {
            animator = null
            it.cancel()
        }
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        scope.draw(density, LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(canvas), Size(width.toFloat(), height.toFloat()), paint)
    }
}
