package io.github.ziracode.pdflib.view

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import io.github.ziracode.pdflib.PdfAction
import io.github.ziracode.pdflib.PdfDestination
import io.github.ziracode.pdflib.PdfLink
import io.github.ziracode.pdflib.PdfSearchHit
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/** Renders only rows still bound to their original request when the worker reaches them. */
internal class PdfPageAdapter(
    val source: PdfViewSource,
    val sizes: List<Pair<Int, Int>>,
    private val worker: Executor,
    private val cache: LruCache<String, Bitmap>,
    private val gap: Int,
    private val describePage: (Int) -> String,
    private val onLink: (PdfAction) -> Unit,
) : RecyclerView.Adapter<PdfPageAdapter.Holder>() {
    private val main = Handler(Looper.getMainLooper())
    private val linkCache = LruCache<Int, List<PdfLink>>(12)
    @Volatile var closed = false
    var pageWidth = 1
        set(value) {
            if (value == field) return
            field = value
            notifyItemRangeChanged(0, itemCount)
        }
    var night = false
        set(value) {
            field = value
            notifyItemRangeChanged(0, itemCount, Unit)
        }

    private var hits: List<PdfSearchHit> = emptyList()
    private var byPage: Map<Int, List<PdfSearchHit>> = emptyMap()
    private var current: PdfSearchHit? = null

    fun highlight(results: List<PdfSearchHit>, index: Int) {
        val old = current
        current = results.getOrNull(index)
        if (hits !== results) {
            hits = results
            byPage = hits.groupBy { it.pageIndex }
            notifyItemRangeChanged(0, itemCount, Unit)
        } else {
            for (p in listOfNotNull(old?.pageIndex, current?.pageIndex).distinct()) {
                if (p in sizes.indices) notifyItemChanged(p, Unit)
            }
        }
    }

    init { setHasStableIds(true) }

    fun target(destination: PdfDestination, callback: (PageTarget) -> Unit) {
        val size = sizes[destination.pageIndex]
        val explicit = PageTarget.resolve(destination, size, null)
        if (explicit.x > 0 && explicit.y > 0) {
            callback(explicit)
            return
        }
        try {
            worker.execute {
                if (closed) return@execute
                val target = try {
                    PageTarget.resolve(destination, size, source.text(destination.pageIndex))
                } catch (_: Exception) {
                    explicit
                } catch (_: OutOfMemoryError) {
                    explicit
                }
                main.post { if (!closed) callback(target) }
            }
        } catch (_: RejectedExecutionException) {
            // The host closed the document.
        }
    }

    class Holder(val image: PageImageView) : RecyclerView.ViewHolder(image) {
        @Volatile var request: Any? = null
        var shownPage = -1
    }

    override fun getItemId(position: Int): Long = position.toLong()
    override fun getItemCount(): Int = sizes.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(PageImageView(parent.context).apply { scaleType = ImageView.ScaleType.FIT_XY })

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) onBindViewHolder(holder, position) else overlays(holder.image, position)
    }

    private fun overlays(image: PageImageView, position: Int) {
        image.setBackgroundColor(if (night) Color.BLACK else Color.WHITE)
        image.colorFilter = if (night) INVERT else null
        image.matches = byPage[position].orEmpty().flatMap { it.rects }
        image.current = current?.takeIf { it.pageIndex == position }?.rects.orEmpty()
        image.invalidate()
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val image = holder.image
        val request = Any()
        holder.request = request
        val size = PageGeometry(pageWidth, sizes[position])
        image.clearSelection()
        image.layoutParams = RecyclerView.LayoutParams(pageWidth, size.height).apply { bottomMargin = gap }
        image.contentDescription = describePage(position)
        image.points = sizes[position]
        image.onLink = onLink
        overlays(image, position)

        fun valid() = !closed && holder.request === request
        fun <T> load(read: () -> T, display: (T) -> Unit) {
            try {
                worker.execute {
                    if (!valid()) return@execute
                    val value = try {
                        read()
                    } catch (_: Exception) {
                        return@execute
                    } catch (_: OutOfMemoryError) {
                        return@execute
                    }
                    if (valid()) main.post { if (valid()) display(value) }
                }
            } catch (_: RejectedExecutionException) {
                // The host closed the document.
            }
        }

        image.loadText = { callback -> load({ source.text(position) }, callback) }
        val key = "pdf:$position@${size.bitmapWidth}x${size.bitmapHeight}"
        fun show(bitmap: Bitmap) {
            image.setImageBitmap(bitmap)
            holder.shownPage = position
        }
        val cached = cache.get(key)
        if (cached != null) {
            show(cached)
        } else {
            if (holder.shownPage != position) {
                image.setImageDrawable(null)
                holder.shownPage = -1
            }
            load({
                cache.get(key) ?: Bitmap.createBitmap(size.bitmapWidth, size.bitmapHeight, Bitmap.Config.ARGB_8888).also {
                    source.render(position, it)
                    cache.put(key, it)
                }
            }, ::show)
        }
        val links = linkCache.get(position)
        image.links = links.orEmpty()
        if (links == null) load({ source.links(position) }) {
            linkCache.put(position, it)
            image.links = it
        }
    }

    override fun onViewRecycled(holder: Holder) {
        holder.request = null
        holder.shownPage = -1
        with(holder.image) {
            clearSelection()
            setImageDrawable(null)
            links = emptyList()
            matches = emptyList()
            current = emptyList()
            onLink = null
            loadText = null
        }
    }

    private companion object {
        val INVERT = ColorMatrixColorFilter(floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        ))
    }
}
