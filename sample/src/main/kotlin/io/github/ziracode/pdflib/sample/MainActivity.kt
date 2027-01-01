package io.github.ziracode.pdflib.sample

import android.app.Activity
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import io.github.ziracode.pdflib.PdfAction
import io.github.ziracode.pdflib.PdfDocument
import io.github.ziracode.pdflib.view.PdfRendererSource
import io.github.ziracode.pdflib.view.PdfView
import java.io.File
import java.util.concurrent.Executors

/** Shows a bundled CC0 document, its internal links and a three-hit search. */
class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var viewer: PdfView
    private var document: PdfDocument? = null
    private var renderer: PdfRenderer? = null
    private var match = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        match = savedInstanceState?.getInt("match", -1) ?: -1
        val next = Button(this).apply {
            setText(R.string.next_match)
            isEnabled = false
        }
        viewer = PdfView(this).apply {
            setBackgroundColor(Color.LTGRAY)
            onLink = { action ->
                if (action is PdfAction.GoTo) goToDestination(action.destination)
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(next, LinearLayout.LayoutParams(-1, -2))
            addView(viewer, LinearLayout.LayoutParams(-1, 0, 1f))
            if (android.os.Build.VERSION.SDK_INT >= 35) {
                setOnApplyWindowInsetsListener { v, insets ->
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                    insets
                }
            }
        })
        worker.execute {
            try {
                val file = File.createTempFile("example", ".pdf", cacheDir)
                val source = try {
                    assets.open("libreoffice-links.pdf").use { input -> file.outputStream().use { input.copyTo(it) } }
                    val doc = PdfDocument.open(file).also { document = it }
                    val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    val system = try {
                        PdfRenderer(fd).also { renderer = it }
                    } catch (e: Exception) {
                        fd.close()
                        throw e
                    }
                    PdfRendererSource(system, doc)
                } finally {
                    file.delete() // Both readers now hold their own open file descriptors.
                }
                val hits = checkNotNull(document).search("cafe de especialidad").toList()
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    viewer.bind(source, source.pageSizes, worker, savedInstanceState?.getInt("page") ?: 0)
                    viewer.setHighlights(hits, match)
                    next.isEnabled = hits.isNotEmpty()
                    next.setOnClickListener {
                        match = (match + 1) % hits.size
                        viewer.setHighlights(hits, match)
                        viewer.reveal(hits[match])
                    }
                }
            } catch (_: Exception) {
                runOnUiThread {
                    if (!isDestroyed) Toast.makeText(this, R.string.open_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("page", viewer.firstVisiblePage)
        outState.putInt("match", match)
    }

    override fun onDestroy() {
        viewer.unbind()
        worker.execute {
            try { renderer?.close() } finally { document?.close() }
        }
        worker.shutdown()
        super.onDestroy()
    }
}
