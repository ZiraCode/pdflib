package io.github.ziracode.pdflib.view

import android.content.Context
import android.graphics.Bitmap
import android.util.AttributeSet
import android.util.LruCache
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.ziracode.pdflib.PdfAction
import io.github.ziracode.pdflib.PdfDestination
import io.github.ziracode.pdflib.PdfSearchHit
import java.util.concurrent.Executor

/**
 * Vertical page viewer with pinch and double-tap zoom, link callbacks, search
 * overlays and long-press text selection. Call its methods on the UI thread.
 * All page indices are zero-based. The host owns the source and executor.
 */
public class PdfView @JvmOverloads public constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    private val gap = (8 * resources.displayMetrics.density).toInt()
    private val container = ZoomContainer(context)
    private val scroll = PanViewport(context)
    private val list = scroll.list
    private val manager = LinearLayoutManager(context)
    private var pages: PdfPageAdapter? = null
    private var pendingScrollX: Int? = null
    private var navigation = 0L

    /** Receives untrusted actions. The host decides whether to navigate or open a URI. */
    public var onLink: ((PdfAction) -> Unit)? = null

    /** Called with the page under the viewport center. */
    public var onPageChanged: ((Int) -> Unit)? = null

    /** Invert page colors without re-rendering. */
    public var nightMode: Boolean = false
        set(value) {
            field = value
            pages?.night = value
        }

    /** Zoom factor, from 1 (fit width) to 5. */
    public val zoom: Float get() = container.zoom

    /** First visible page, or zero before layout. */
    public val firstVisiblePage: Int get() = manager.findFirstVisibleItemPosition().coerceAtLeast(0)

    init {
        addView(container, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        container.addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        list.layoutManager = manager
        list.itemAnimator = null
        list.clipToPadding = false
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val child = list.findChildViewUnder(scroll.scrollX + scroll.width / 2f, scroll.height / 2f)
                val page = child?.let { list.getChildAdapterPosition(it) } ?: return
                if (page >= 0) onPageChanged?.invoke(page)
            }
        })
        container.listener = ZoomContainer.Listener { _, factor, ax, ay, tx, ty ->
            resize(factor, ax, ay, tx, ty)
        }
    }

    /**
     * Shows [source] using displayed [pageSizes] (width and height in points).
     * Supply the same single background [executor] for rendering, search and close.
     * An optional [cache] in bytes can survive rotation and must belong only to
     * this document. [bottomInsetPx] leaves space below the final page.
     */
    public fun bind(
        source: PdfViewSource,
        pageSizes: List<Pair<Int, Int>>,
        executor: Executor,
        initialPage: Int = 0,
        cache: LruCache<String, Bitmap>? = null,
        bottomInsetPx: Int = 0,
        describePage: (Int) -> String = { "${it + 1} / ${pageSizes.size}" },
    ) {
        require(pageSizes.size in 1..100_000 && pageSizes.all { it.first > 0 && it.second > 0 })
        require(initialPage in pageSizes.indices)
        unbind()
        val bitmaps = cache ?: object : LruCache<String, Bitmap>(
            (Runtime.getRuntime().maxMemory() / 6).coerceIn(1L, 64L * 1024 * 1024).toInt(),
        ) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }
        val adapter = PdfPageAdapter(source, pageSizes.toList(), executor, bitmaps, gap, describePage) {
            onLink?.invoke(it)
        }
        pages = adapter
        adapter.night = nightMode
        setWidth(container.width.coerceAtLeast(1))
        list.setPadding(0, gap, 0, bottomInsetPx.coerceAtLeast(0))
        list.adapter = adapter
        scroll.scrollTo(0, 0)
        goToPage(initialPage)
    }

    /** Stops delivering results and releases the binding. Enqueue close on the executor afterwards. */
    public fun unbind() {
        navigation++
        scroll.stop()
        pages?.closed = true
        pages = null
        pendingScrollX = null
        list.adapter = null
        list.recycledViewPool.clear()
        container.resetZoom()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) navigation++
        return super.dispatchTouchEvent(ev)
    }

    /** Scrolls to the top left of [index] while preserving the current zoom. */
    public fun goToPage(index: Int) {
        if (index !in 0 until (pages?.itemCount ?: 0)) return
        navigation++
        scroll.stop()
        pendingScrollX = null
        scroll.scrollTo(0, 0)
        manager.scrollToPositionWithOffset(index, 0)
    }

    /**
     * Aligns an internal link's target with the top left of the viewport, within
     * the scroll limits. Keeps the reader's zoom and uses the first text line
     * for missing coordinates. A new gesture cancels pending text lookup.
     */
    public fun goToDestination(destination: PdfDestination) {
        val adapter = pages ?: return
        val index = destination.pageIndex
        val size = adapter.sizes.getOrNull(index) ?: return
        val request = ++navigation
        scroll.stop()
        pendingScrollX = null
        adapter.target(destination) { target ->
            if (request != navigation || pages !== adapter) return@target
            val w = adapter.pageWidth
            val h = PageGeometry(w, size).height
            val x = (target.x * w / size.first).toInt()
            val y = (target.y * h / size.second).toInt()
            scroll.scrollTo((x - gap).coerceAtLeast(0), 0)
            manager.scrollToPositionWithOffset(index, -y)
        }
    }

    /** Shows an immutable list of [hits]. Pass an empty list to clear all highlights. */
    public fun setHighlights(hits: List<PdfSearchHit>, currentIndex: Int = -1) {
        pages?.highlight(hits, currentIndex)
    }

    /** Brings the first line of [hit] into view, including when zoomed horizontally. */
    public fun reveal(hit: PdfSearchHit) {
        val adapter = pages ?: return
        val size = adapter.sizes.getOrNull(hit.pageIndex) ?: return
        navigation++
        scroll.stop()
        pendingScrollX = null
        val box = hit.rects.firstOrNull() ?: return goToPage(hit.pageIndex)
        val y = (box.top * PageGeometry(adapter.pageWidth, size).height / size.second).toInt()
        val top = manager.findViewByPosition(hit.pageIndex)?.top?.plus(y)
        if (top == null || top !in list.height / 8..list.height * 3 / 4) {
            manager.scrollToPositionWithOffset(hit.pageIndex, list.height / 4 - y - list.paddingTop)
        }
        val x = (box.left * adapter.pageWidth / size.first).toInt()
        val right = (box.right * adapter.pageWidth / size.first).toInt()
        if (x < scroll.scrollX || right > scroll.scrollX + scroll.width) {
            scroll.scrollTo((x - scroll.width / 8).coerceAtLeast(0), 0)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        if (available > 0) setWidth((available * zoom).toInt())
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun setWidth(width: Int) {
        pages?.pageWidth = width
        list.layoutParams.width = width
    }

    private fun resize(factor: Float, ax: Float, ay: Float, tx: Float, ty: Float) {
        val adapter = pages ?: return
        scroll.stop()
        val width = (container.width * factor).toInt().coerceAtLeast(1)
        val ratio = width.toFloat() / adapter.pageWidth
        val x = scroll.scrollX + ax
        val page = list.findChildViewUnder(x, ay) ?: manager.findViewByPosition(firstVisiblePage)
        val position = page?.let { list.getChildAdapterPosition(it) } ?: firstVisiblePage
        val offset = if (page == null) 0f else ay - page.top
        setWidth(width)
        list.requestLayout()
        manager.scrollToPositionWithOffset(position.coerceAtLeast(0), (ty - offset * ratio - list.paddingTop).toInt())
        pendingScrollX = (x * ratio - tx).toInt().coerceAtLeast(0)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        pendingScrollX?.let { scroll.scrollTo(it, 0) }
        pendingScrollX = null
    }
}
