package io.github.ziracode.pdflib.view

import android.content.Context
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.FrameLayout

/**
 * Pinch and double-tap zoom for its single child. While the fingers move the
 * child is just scaled and moved (cheap, instant): the point of the page that
 * was under the fingers when the pinch began follows them. When they lift,
 * [Listener.onZoomChanged] lets the owner re-layout and re-render at the new
 * size so the content stays sharp, placing that same point where the fingers
 * ended. Zoom is clamped between 1 and [MAX_ZOOM].
 */
internal class ZoomContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    fun interface Listener {
        /**
         * Called once per gesture. The point at ([anchorX], [anchorY]) of the
         * old layout (container coordinates) must end up at ([targetX], [targetY]).
         */
        fun onZoomChanged(
            oldZoom: Float,
            newZoom: Float,
            anchorX: Float,
            anchorY: Float,
            targetX: Float,
            targetY: Float
        )
    }

    var listener: Listener? = null

    /** Zoom already applied by the owner (1 = fit to width). */
    var zoom = 1f
        private set

    private var pending = 1f
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            pending = 1f
            startX = detector.focusX
            startY = detector.focusY
            lastX = startX
            lastY = startY
            // The child was following the first finger: let it go.
            val now = detector.eventTime
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            super@ZoomContainer.dispatchTouchEvent(cancel)
            cancel.recycle()
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val content = getChildAt(0) ?: return true
            pending = (pending * detector.scaleFactor).coerceIn(1f / zoom, MAX_ZOOM / zoom)
            lastX = detector.focusX
            lastY = detector.focusY
            // Scale around the top-left corner, then move so that the point
            // that started under the fingers stays under them.
            content.pivotX = 0f
            content.pivotY = 0f
            content.scaleX = pending
            content.scaleY = pending
            content.translationX = lastX - startX * pending
            content.translationY = lastY - startY * pending
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            commit(zoom * pending, startX, startY, lastX, lastY)
        }
    }).apply { isQuickScaleEnabled = false }

    private val tapDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            val target = if (zoom > 1.05f) 1f else DOUBLE_TAP_ZOOM
            commit(target, e.x, e.y, e.x, e.y)
            return true
        }
    })

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        tapDetector.onTouchEvent(ev)
        val wasScaling = scaleDetector.isInProgress
        scaleDetector.onTouchEvent(ev)
        if (wasScaling || scaleDetector.isInProgress) return true
        return super.dispatchTouchEvent(ev)
    }

    fun resetZoom() {
        resetTransform()
        zoom = 1f
    }

    private fun resetTransform() {
        getChildAt(0)?.apply {
            scaleX = 1f
            scaleY = 1f
            translationX = 0f
            translationY = 0f
        }
        pending = 1f
    }

    private fun commit(target: Float, anchorX: Float, anchorY: Float, targetX: Float, targetY: Float) {
        resetTransform()
        val newZoom = target.coerceIn(1f, MAX_ZOOM)
        if (kotlin.math.abs(newZoom - zoom) < 0.01f) return
        val old = zoom
        zoom = newZoom
        listener?.onZoomChanged(old, newZoom, anchorX, anchorY, targetX, targetY)
    }

    companion object {
        const val MAX_ZOOM = 5f
        private const val DOUBLE_TAP_ZOOM = 2.5f
    }
}
