package dev.cptdawn.cockpit.stage

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLSurfaceView
import dev.cptdawn.cockpit.Telemetry
import dev.cptdawn.cockpit.View

/**
 * The surface the stage is drawn on, under the window: the window above it holds only text and
 * touch, and shows the stage through everything else. Its thread and its buffers are its own, so it
 * keeps its pace whatever the window is doing.
 */
@SuppressLint("ViewConstructor")
class StageView(context: Context, private val stage: Stage, telemetry: Telemetry) : GLSurfaceView(context) {
    /**
     * Shows [view]. One with no sky of its own is black here: the stage draws that once and then
     * rests, as the tablet may stand black all night on its battery.
     */
    fun show(view: View) {
        stage.show(view)
        renderMode = if (view == View.FULL || view == View.STANDBY) RENDERMODE_CONTINUOUSLY else RENDERMODE_WHEN_DIRTY
        requestRender()
    }

    private val renderer = Renderer(stage, telemetry, resources)

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 0, 0, 0)
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    /** The window is gone for good, and the drawing thread with it: what the stage runs beside it ends too. */
    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        renderer.close()
    }
}
