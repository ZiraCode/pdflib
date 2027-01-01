package io.github.ziracode.pdflib.internal

import io.github.ziracode.pdflib.PdfException

/** Attributes a page inherits from its ancestors in the page tree. */
internal class Inherited(
    val mediaBox: PdfObject?,
    val cropBox: PdfObject?,
    val rotate: PdfObject?,
    val resources: PdfObject?,
) {
    fun overriddenBy(file: PdfFile, d: PdfDict): Inherited = Inherited(
        pick(file.get(d, "MediaBox"), mediaBox),
        pick(file.get(d, "CropBox"), cropBox),
        pick(file.get(d, "Rotate"), rotate),
        pick(file.get(d, "Resources"), resources),
    )

    private fun pick(own: PdfObject, parent: PdfObject?): PdfObject? = if (own is PdfNull) parent else own
}

/** A page dictionary with its inherited attributes; [num] is its object number, or -1 if direct. */
internal class PageNode(val dict: PdfDict, val inherited: Inherited, val num: Int = -1)

/** Walks the page tree lazily, using `/Count` to skip subtrees when it can be trusted. */
internal class PageTree(private val file: PdfFile) {
    private var flat: List<PageNode>? = null

    private val root: PdfDict by lazy {
        val catalog = file.dictOf(file.trailer.map["Root"]) ?: throw corrupt("no catalog")
        file.dictOf(catalog.map["Pages"]) ?: throw corrupt("no page tree")
    }

    val count: Int by lazy {
        val c = file.getInt(root, "Count")
        if (c != null && c in 0..file.limits.maxPages) c else flatten().size
    }

    fun find(index: Int): PageNode {
        if (index < 0) throw IndexOutOfBoundsException("page $index")
        val fast = try {
            walk(root, Inherited(null, null, null, null), 0, HashSet(), intArrayOf(index))
        } catch (e: PdfException) {
            if (e.code != PdfException.Code.CORRUPT) throw e
            null
        }
        if (fast != null) return fast
        return flatten().getOrNull(index) ?: throw corrupt("page $index not found in page tree")
    }

    private fun isIntermediate(d: PdfDict): Boolean =
        file.get(d, "Kids") is PdfArray && file.getName(d, "Type") != "Page"

    private fun walk(
        node: PdfDict,
        inherited: Inherited,
        depth: Int,
        visited: HashSet<Int>,
        remaining: IntArray,
    ): PageNode? {
        if (depth > file.limits.maxNestingDepth) throw corrupt("page tree too deep")
        val inh = inherited.overriddenBy(file, node)
        val kids = file.get(node, "Kids") as? PdfArray ?: return null
        for (kid in kids.items) {
            if (kid is PdfRef && !visited.add(kid.num)) continue
            val d = file.dictOf(kid) ?: continue
            if (isIntermediate(d)) {
                val c = file.getInt(d, "Count")
                if (c != null && c >= 0 && remaining[0] >= c) {
                    remaining[0] -= c
                    continue
                }
                walk(d, inh, depth + 1, visited, remaining)?.let { return it }
            } else {
                if (remaining[0] == 0) return PageNode(d, inh.overriddenBy(file, d), (kid as? PdfRef)?.num ?: -1)
                remaining[0]--
            }
        }
        return null
    }

    private fun flatten(): List<PageNode> {
        flat?.let { return it }
        val out = ArrayList<PageNode>()
        collect(root, Inherited(null, null, null, null), 0, HashSet(), out)
        flat = out
        return out
    }

    private fun collect(node: PdfDict, inherited: Inherited, depth: Int, visited: HashSet<Int>, out: MutableList<PageNode>) {
        if (depth > file.limits.maxNestingDepth) throw corrupt("page tree too deep")
        val inh = inherited.overriddenBy(file, node)
        val kids = file.get(node, "Kids") as? PdfArray ?: return
        for (kid in kids.items) {
            if (out.size >= file.limits.maxPages) {
                throw PdfException(PdfException.Code.TOO_LARGE, "too many pages")
            }
            if (kid is PdfRef && !visited.add(kid.num)) continue
            val d = file.dictOf(kid) ?: continue
            if (isIntermediate(d)) {
                collect(d, inh, depth + 1, visited, out)
            } else {
                out.add(PageNode(d, inh.overriddenBy(file, d), (kid as? PdfRef)?.num ?: -1))
            }
        }
    }

    private var byNum: Map<Int, Int>? = null

    /** Page index of the page object [num], or null if it is not a page of this document. */
    fun indexOfObject(num: Int): Int? {
        val m = byNum ?: HashMap<Int, Int>().also { map ->
            flatten().forEachIndexed { i, n -> if (n.num >= 0) map.putIfAbsent(n.num, i) }
            byNum = map
        }
        return m[num]
    }
}
