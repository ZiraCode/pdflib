package io.github.ziracode.pdflib.view

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.OverScroller
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * At fit width RecyclerView handles vertical gestures as usual. While zoomed
 * we own the entire drag, including changes of direction at a page edge.
 * Selection can still disallow interception and the parent handles pinches.
 */
@SuppressLint("ClickableViewAccessibility")
internal class PanViewport(context: Context) : FrameLayout(context) {
    val list = RecyclerView(context)
    private val config = ViewConfiguration.get(context)
    private val flingX = OverScroller(context)
    private val velocity = VelocityTracker.obtain()
    private var lastX = 0f
    private var lastY = 0f
    private val limit get() = (list.width - width).coerceAtLeast(0)

    init {
        layoutDirection = LAYOUT_DIRECTION_LTR
        addView(list, LayoutParams(1, LayoutParams.MATCH_PARENT))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        scrollTo(scrollX, 0)
    }

    override fun scrollTo(x: Int, y: Int) {
        super.scrollTo(x.coerceIn(0, limit), 0)
    }

    fun stop() {
        flingX.forceFinished(true)
        list.stopScroll()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (limit == 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stop()
                velocity.clear()
                velocity.addMovement(event)
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_MOVE -> if (event.pointerCount == 1) {
                val dx = lastX - event.x
                val dy = lastY - event.y
                val slop = config.scaledTouchSlop.toFloat()
                if (dx * dx + dy * dy > slop * slop) {
                    move(event)
                    return true
                }
            }
        }
        return false
    }

    private fun move(event: MotionEvent) {
        velocity.addMovement(event)
        val dx = (lastX - event.x).roundToInt()
        val dy = (lastY - event.y).roundToInt()
        lastX -= dx
        lastY -= dy
        scrollBy(dx, 0)
        list.scrollBy(0, dy)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (limit == 0) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (event.pointerCount == 1) move(event)
            MotionEvent.ACTION_UP -> {
                velocity.addMovement(event)
                velocity.computeCurrentVelocity(1000, config.scaledMaximumFlingVelocity.toFloat())
                val vx = -velocity.xVelocity.roundToInt()
                val vy = -velocity.yVelocity.roundToInt()
                if (abs(vx) >= config.scaledMinimumFlingVelocity) {
                    flingX.fling(scrollX, 0, vx, 0, 0, limit, 0, 0)
                    postInvalidateOnAnimation()
                }
                list.fling(0, vy)
            }
            MotionEvent.ACTION_CANCEL -> stop()
        }
        return true
    }

    override fun computeScroll() {
        if (flingX.computeScrollOffset()) {
            scrollTo(flingX.currX, 0)
            postInvalidateOnAnimation()
        }
    }
}
