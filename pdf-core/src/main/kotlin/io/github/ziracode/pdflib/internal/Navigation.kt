package io.github.ziracode.pdflib.internal

import io.github.ziracode.pdflib.PdfAction
import io.github.ziracode.pdflib.PdfBox
import io.github.ziracode.pdflib.PdfDestination
import io.github.ziracode.pdflib.PdfDestinationKind
import io.github.ziracode.pdflib.PdfException
import io.github.ziracode.pdflib.PdfLink
import io.github.ziracode.pdflib.PdfOutlineItem
import io.github.ziracode.pdflib.PdfPage
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Reads a `[x1 y1 x2 y2]` rectangle; null if malformed or empty. */
internal fun readBox(file: PdfFile, o: PdfObject?): PdfBox? {
    val arr = file.resolve(o) as? PdfArray ?: return null
    if (arr.items.size < 4) return null
    val v = DoubleArray(4)
    for (i in 0 until 4) {
        val n = file.resolve(arr.items[i]) as? PdfNumber ?: return null
        if (!n.value.isFinite()) return null
        v[i] = n.value
    }
    val b = PdfBox(minOf(v[0], v[2]), minOf(v[1], v[3]), maxOf(v[0], v[2]), maxOf(v[1], v[3]))
    return if (b.width > 0 && b.height > 0) b else null
}

/**
 * Links, destinations and outline. Everything here is best effort: an entry
 * that cannot be understood is dropped instead of failing the whole list.
 */
internal class Navigation(
    private val file: PdfFile,
    private val tree: PageTree,
    private val pageCount: () -> Int,
    private val pageAt: (Int) -> PdfPage,
) {
    private val limits = file.limits
    private var nameBudget = 0
    private val namedCache = HashMap<String, PdfObject?>()

    private val catalog: PdfDict? get() = file.dictOf(file.trailer.map["Root"])

    // ------------------------------------------------------------- links

    fun links(index: Int): List<PdfLink> {
        nameBudget = limits.maxNameTreeNodes
        val node = tree.find(index)
        val page = pageAt(index)
        val annots = file.get(node.dict, "Annots") as? PdfArray ?: return emptyList()
        val out = ArrayList<PdfLink>()
        for ((i, item) in annots.items.withIndex()) {
            if (i >= limits.maxAnnotationsPerPage) break
            val d = file.dictOf(item) ?: continue
            if (file.getName(d, "Subtype") != "Link") continue
            val flags = file.getInt(d, "F") ?: 0
            if (flags and (HIDDEN or NO_VIEW) != 0) continue
            val rect = readBox(file, d.map["Rect"]) ?: continue
            val action = safe { actionOrDest(d) } ?: continue
            out.add(PdfLink(page.displayRect(rect), action))
        }
        return out
    }

    // ------------------------------------------------------------- outline

    fun outline(): List<PdfOutlineItem> {
        nameBudget = limits.maxNameTreeNodes
        val root = file.dictOf(catalog?.map?.get("Outlines")) ?: return emptyList()
        return siblings(root.map["First"], 0, HashSet(), intArrayOf(limits.maxOutlineItems))
    }

    private fun siblings(first: PdfObject?, depth: Int, visited: HashSet<Int>, budget: IntArray): List<PdfOutlineItem> {
        if (depth > limits.maxNestingDepth) return emptyList()
        val out = ArrayList<PdfOutlineItem>()
        var cur: PdfObject? = first
        while (cur != null && cur !is PdfNull) {
            if (cur is PdfRef && !visited.add(cur.num)) break
            val d = file.dictOf(cur) ?: break
            if (budget[0]-- <= 0) break
            val title = (file.get(d, "Title") as? PdfString)?.let { TextStrings.decode(it.bytes) } ?: ""
            val children = siblings(d.map["First"], depth + 1, visited, budget)
            val count = (file.get(d, "Count") as? PdfNumber)?.long
            out.add(PdfOutlineItem(title, safe { actionOrDest(d) }, children, count == null || count >= 0))
            cur = d.map["Next"]
        }
        return out
    }

    // ------------------------------------------------------------- actions

    /** `/A` if it is understood, otherwise `/Dest`. */
    private fun actionOrDest(d: PdfDict): PdfAction? {
        d.map["A"]?.let { a -> actionOf(a)?.let { return it } }
        if (d.map.containsKey("Dest")) return destinationOf(d.map["Dest"], 0)?.let { PdfAction.GoTo(it) }
        return null
    }

    private fun actionOf(o: PdfObject?): PdfAction? {
        val a = file.dictOf(o) ?: return null
        return when (file.getName(a, "S")) {
            "URI" -> (file.get(a, "URI") as? PdfString)?.let { s ->
                if (s.bytes.size > MAX_URI) null else PdfAction.Uri(decodeUri(s.bytes))
            }
            "GoTo" -> destinationOf(a.map["D"], 0)?.let { PdfAction.GoTo(it) }
            "GoToR" -> remote(a)
            else -> null
        }
    }

    private fun remote(a: PdfDict): PdfAction? {
        val f = file.get(a, "F")
        val name = when (f) {
            is PdfString -> TextStrings.decode(f.bytes)
            is PdfDict -> ((file.get(f, "UF") as? PdfString) ?: (file.get(f, "F") as? PdfString))
                ?.let { TextStrings.decode(it.bytes) }
            else -> null
        }
        var pageIndex: Int? = null
        var named: String? = null
        when (val d = file.get(a, "D")) {
            is PdfArray -> (file.resolve(d.items.firstOrNull()) as? PdfNumber)?.let {
                if (it.long in 0..Int.MAX_VALUE) pageIndex = it.int
            }
            is PdfString -> named = latin1(d.bytes)
            is PdfName -> named = d.name
            else -> Unit
        }
        if (name == null && pageIndex == null && named == null) return null
        return PdfAction.GoToRemote(name, pageIndex, named)
    }

    // ------------------------------------------------------------- destinations

    private fun destinationOf(o: PdfObject?, depth: Int): PdfDestination? {
        if (depth > MAX_NAMED_HOPS) return null
        return when (val r = file.resolve(o)) {
            is PdfArray -> fromArray(r)
            is PdfName -> named(r.name, depth)
            is PdfString -> named(latin1(r.bytes), depth)
            is PdfDict -> destinationOf(r.map["D"], depth + 1)
            else -> null
        }
    }

    private fun named(key: String, depth: Int): PdfDestination? {
        val cat = catalog ?: return null
        val direct = file.dictOf(cat.map["Dests"])?.map?.get(key)
        val target = direct ?: lookupNameTree(key)
        return destinationOf(target, depth + 1)
    }

    private fun lookupNameTree(key: String): PdfObject? {
        if (namedCache.containsKey(key)) return namedCache[key]
        val names = file.dictOf(catalog?.map?.get("Names")) ?: return null
        val rootTree = file.dictOf(names.map["Dests"]) ?: return null
        var found = searchTree(rootTree, key, true, HashSet(), 0)
        if (found == null) found = searchTree(rootTree, key, false, HashSet(), 0)
        if (namedCache.size < MAX_NAMED_CACHE) namedCache[key] = found
        return found
    }

    private fun searchTree(node: PdfDict, key: String, useLimits: Boolean, visited: HashSet<Int>, depth: Int): PdfObject? {
        if (depth > limits.maxNestingDepth || nameBudget <= 0) return null
        nameBudget--
        (file.get(node, "Names") as? PdfArray)?.let { arr ->
            var i = 0
            while (i + 1 < arr.items.size) {
                val k = file.resolve(arr.items[i]) as? PdfString
                if (k != null && latin1(k.bytes) == key) return arr.items[i + 1]
                i += 2
            }
        }
        val kids = file.get(node, "Kids") as? PdfArray ?: return null
        for (kid in kids.items) {
            if (nameBudget <= 0) return null
            if (kid is PdfRef && !visited.add(kid.num)) continue
            val d = file.dictOf(kid) ?: continue
            if (useLimits && outsideLimits(d, key)) continue
            searchTree(d, key, useLimits, visited, depth + 1)?.let { return it }
        }
        return null
    }

    private fun outsideLimits(d: PdfDict, key: String): Boolean {
        val lim = file.get(d, "Limits") as? PdfArray ?: return false
        if (lim.items.size < 2) return false
        val lo = file.resolve(lim.items[0]) as? PdfString ?: return false
        val hi = file.resolve(lim.items[1]) as? PdfString ?: return false
        return key < latin1(lo.bytes) || key > latin1(hi.bytes)
    }

    private fun fromArray(arr: PdfArray): PdfDestination? {
        val first = arr.items.firstOrNull() ?: return null
        val pageIndex = when (val p = if (first is PdfRef) first else file.resolve(first)) {
            is PdfRef -> tree.indexOfObject(p.num)
            is PdfNumber -> p.int.takeIf { p.long in 0 until pageCount() }
            else -> null
        } ?: return null
        val type = (file.resolve(arr.items.getOrNull(1)) as? PdfName)?.name
        fun num(i: Int): Double? = (file.resolve(arr.items.getOrNull(i)) as? PdfNumber)?.value?.takeIf { it.isFinite() }

        // user-space left / top of the target; null when the destination leaves it open
        val kind: PdfDestinationKind
        var left: Double? = null
        var top: Double? = null
        var zoom: Double? = null
        when (type) {
            "XYZ" -> { kind = PdfDestinationKind.XYZ; left = num(2); top = num(3); zoom = num(4)?.takeIf { it > 0 } }
            "Fit" -> kind = PdfDestinationKind.FIT
            "FitH" -> { kind = PdfDestinationKind.FIT_H; top = num(2) }
            "FitV" -> { kind = PdfDestinationKind.FIT_V; left = num(2) }
            "FitR" -> { kind = PdfDestinationKind.FIT_R; left = num(2); top = num(5) }
            "FitB" -> kind = PdfDestinationKind.FIT_B
            "FitBH" -> { kind = PdfDestinationKind.FIT_BH; top = num(2) }
            "FitBV" -> { kind = PdfDestinationKind.FIT_BV; left = num(2) }
            else -> kind = PdfDestinationKind.XYZ
        }
        if (left == null && top == null) return PdfDestination(pageIndex, kind, null, null, zoom)
        val page = pageAt(pageIndex)
        val (dx, dy) = page.display(left ?: page.cropBox.left, top ?: page.cropBox.top)
        // display x follows the user-space x on 0/180 degrees and the y on 90/270 (and vice versa)
        val swapped = page.rotation == 90 || page.rotation == 270
        val xKnown = if (swapped) top != null else left != null
        val yKnown = if (swapped) left != null else top != null
        return PdfDestination(pageIndex, kind, dx.takeIf { xKnown }, dy.takeIf { yKnown }, zoom)
    }

    // ------------------------------------------------------------- helpers

    /** Drops one broken entry instead of the whole list; I/O errors still propagate. */
    private inline fun <T> safe(block: () -> T): T? = try {
        block()
    } catch (e: PdfException) {
        if (e.code == PdfException.Code.IO_ERROR) throw e
        null
    }

    private fun latin1(b: ByteArray): String = String(b, Charsets.ISO_8859_1)

    private fun decodeUri(b: ByteArray): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(b)).toString()
    } catch (e: java.nio.charset.CharacterCodingException) {
        latin1(b)
    }

    private companion object {
        const val HIDDEN = 2
        const val NO_VIEW = 32
        const val MAX_URI = 32 * 1024
        const val MAX_NAMED_HOPS = 4
        const val MAX_NAMED_CACHE = 10_000
    }
}
