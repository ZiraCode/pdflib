package io.github.ziracode.pdflib.view

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.ActionMode
import android.view.GestureDetector
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import io.github.ziracode.pdflib.PdfAction
import io.github.ziracode.pdflib.PdfLink
import io.github.ziracode.pdflib.PdfPageText
import io.github.ziracode.pdflib.PdfRect
import io.github.ziracode.pdflib.view.TextSelection.Handle

/** Coordinates for touch, highlighting and copying all refer to the displayed page. */
@SuppressLint("AppCompatCustomView", "ClickableViewAccessibility")
internal class PageImageView(context: Context) : ImageView(context) {
    var points = 1 to 1
    var matches: List<PdfRect> = emptyList()
    var current: List<PdfRect> = emptyList()
    var links: List<PdfLink> = emptyList()
    var onLink: ((PdfAction) -> Unit)? = null
    var loadText: (((PdfPageText?) -> Unit) -> Unit)? = null
    private val paint = Paint()
    private var selection: TextSelection? = null
    private var boxes: List<PdfRect> = emptyList()
    private var mode: ActionMode? = null
    private var gesture = 0
    private var selecting = false
    private var released = false
    private var dragX = 0f
    private var dragY = 0f
    private val dp = resources.displayMetrics.density
    private val visible = Rect()
    private val lens = RectF()
    private val clip = Path()
    private val accent = Paint(Paint.ANTI_ALIAS_FLAG)
    private var handle: Handle? = null
    private var fingerOffsetX = 0f
    private var fingerOffsetY = 0f
    private var focusX = 0f
    private var focusY = 0f

    private fun px(x: Float) = x.toDouble() * points.first / width.coerceAtLeast(1)
    private fun py(y: Float) = y.toDouble() * points.second / height.coerceAtLeast(1)
    private fun screenX(x: Double) = (x * width / points.first).toFloat()
    private fun screenY(y: Double) = (y * height / points.second).toFloat()

    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val x = px(e.x)
            val y = py(e.y)
            val link = links.firstOrNull {
                x in it.bounds.left..it.bounds.right && y in it.bounds.top..it.bounds.bottom
            } ?: return false
            onLink?.invoke(link.action)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            val token = gesture
            val x = px(e.x)
            val y = py(e.y)
            selecting = true
            parent?.requestDisallowInterceptTouchEvent(true)
            loadText?.invoke { page ->
                if (token == gesture && isAttachedToWindow) {
                    selection = page?.let { TextSelection.at(it, x, y) }
                    if (selection == null) {
                        selecting = false
                        parent?.requestDisallowInterceptTouchEvent(false)
                    } else {
                        updateSelection()
                        if (released) showCopy()
                    }
                }
            }
        }
    })

    override fun onTouchEvent(event: MotionEvent): Boolean {
        dragX = event.x
        dragY = event.y
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val grabbed = handleAt(dragX, dragY)
            if (grabbed != null) {
                handle = grabbed
                val box = checkNotNull(selection).endpoint(grabbed)
                focusX = screenX((box.left + box.right) / 2)
                focusY = screenY((box.top + box.bottom) / 2)
                fingerOffsetX = dragX - focusX
                fingerOffsetY = dragY - focusY
                selecting = true
                mode?.hide(2000L)
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return true
            }
            clearSelection()
            released = false
        }
        if (handle == null) taps.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (selecting) updateSelection()
            MotionEvent.ACTION_UP -> {
                released = true
                handle = null
                if (selection != null) showCopy()
            }
            MotionEvent.ACTION_CANCEL -> clearSelection()
        }
        return true
    }

    private fun updateSelection() {
        val active = selection ?: return
        val grabbed = handle
        if (grabbed == null) {
            focusX = dragX
            focusY = dragY
            active.extend(px(focusX), py(focusY))
        } else {
            mode?.hide(2000L)
            focusX = dragX - fingerOffsetX
            focusY = dragY - fingerOffsetY
            active.move(grabbed, px(focusX), py(focusY))
        }
        boxes = active.rectangles()
        invalidate()
    }

    private fun showCopy() {
        selecting = false
        invalidate()
        mode?.let {
            it.invalidateContentRect()
            it.hide(0L)
            return
        }
        mode = startActionMode(object : ActionMode.Callback2() {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.add(android.R.string.copy).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                return true
            }

            override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
                val box = boxes.firstOrNull { screenY(it.bottom) >= scrollTop() }
                    ?: return super.onGetContentRect(mode, view, outRect)
                outRect.set((box.left * width / points.first).toInt(), (box.top * height / points.second).toInt(),
                    (box.right * width / points.first).toInt(), (box.bottom * height / points.second).toInt())
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                val text = selection?.text() ?: return false
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("PDF", text))
                mode.finish()
                return true
            }

            override fun onDestroyActionMode(mode: ActionMode) {
                if (this@PageImageView.mode === mode) {
                    this@PageImageView.mode = null
                    clearSelection()
                }
            }
        }, ActionMode.TYPE_FLOATING)
    }

    fun clearSelection() {
        gesture++
        handle = null
        selecting = false
        selection = null
        boxes = emptyList()
        val old = mode
        mode = null
        old?.finish()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        clearSelection()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (matches.isEmpty() && current.isEmpty() && boxes.isEmpty()) return
        drawOverlays(canvas)
        val active = selection ?: return
        for (end in Handle.entries) drawHandle(canvas, active.endpoint(end), end)
        if (selecting) drawLens(canvas)
    }

    private fun drawOverlays(canvas: Canvas) {
        canvas.save()
        canvas.scale(width.toFloat() / points.first, height.toFloat() / points.second)
        drawRects(canvas, matches, 0x66FFC107)
        drawRects(canvas, current, 0x99FF6D00.toInt())
        drawRects(canvas, boxes, 0x805192FF.toInt())
        canvas.restore()
    }

    private fun scrollTop(): Int = if (getLocalVisibleRect(visible)) visible.top else 0

    private fun edge(box: PdfRect, end: Handle): Float =
        screenX(if (end == Handle.START) box.left else box.right)

    private fun knobX(box: PdfRect, end: Handle): Float {
        val x = edge(box, end) + (if (end == Handle.START) -8f else 8f) * dp
        return x.coerceIn(0f, width.toFloat())
    }

    private fun knobY(box: PdfRect) = (screenY(box.bottom) + 10 * dp).coerceAtMost(height.toFloat())

    private fun handleAt(x: Float, y: Float): Handle? {
        val active = selection ?: return null
        var best = 24 * dp * 24 * dp
        var result: Handle? = null
        for (end in Handle.entries) {
            val box = active.endpoint(end)
            val dx = x - knobX(box, end)
            val dy = y - knobY(box)
            val distance = dx * dx + dy * dy
            if (distance <= best) {
                result = end
                best = distance
            }
        }
        return result
    }

    private fun drawHandle(canvas: Canvas, box: PdfRect, end: Handle) {
        val x = edge(box, end)
        val y = knobY(box)
        val cx = knobX(box, end)
        accent.color = 0xFF1769D2.toInt()
        accent.strokeWidth = 2 * dp
        canvas.drawLine(x, screenY(box.top), x, y, accent)
        canvas.drawCircle(cx, y, 9 * dp, accent)
        accent.style = Paint.Style.STROKE
        accent.strokeWidth = dp
        accent.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(cx, y, 9 * dp, accent)
        accent.style = Paint.Style.FILL
    }

    /** Redraw a small region of the existing bitmap, including the selected range. */
    private fun drawLens(canvas: Canvas) {
        if (!getLocalVisibleRect(visible) || drawable == null) return
        val w = minOf(144 * dp, visible.width() - 8 * dp)
        val h = minOf(58 * dp, visible.height() - 8 * dp)
        if (w < 40 * dp || h < 24 * dp) return
        val left = (focusX - w / 2).coerceIn(visible.left.toFloat(), visible.right - w)
        val above = minOf(focusY, dragY) - h - 36 * dp
        val top = if (above >= visible.top) above else
            (maxOf(focusY, dragY) + 44 * dp).coerceAtMost(visible.bottom - h)
        lens.set(left, top, left + w, top + h)
        val radius = 14 * dp
        clip.rewind()
        clip.addRoundRect(lens, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawColor(if (colorFilter == null) 0xFFFFFFFF.toInt() else 0xFF000000.toInt())
        canvas.translate(lens.centerX(), lens.centerY())
        canvas.scale(1.85f, 1.85f)
        canvas.translate(-focusX, -focusY)
        canvas.save()
        canvas.concat(imageMatrix)
        drawable.draw(canvas)
        canvas.restore()
        drawOverlays(canvas)
        canvas.restore()
        accent.color = 0xFF1769D2.toInt()
        accent.style = Paint.Style.STROKE
        accent.strokeWidth = 1.5f * dp
        canvas.drawRoundRect(lens, radius, radius, accent)
        canvas.drawLine(lens.centerX(), top + 5 * dp, lens.centerX(), top + h - 5 * dp, accent)
        accent.style = Paint.Style.FILL
    }

    private fun drawRects(canvas: Canvas, rects: List<PdfRect>, color: Int) {
        paint.color = color
        for (r in rects) canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), paint)
    }
}
