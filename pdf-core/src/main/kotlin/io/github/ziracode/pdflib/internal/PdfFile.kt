package io.github.ziracode.pdflib.internal

import io.github.ziracode.pdflib.ByteArraySource
import io.github.ziracode.pdflib.PdfException
import io.github.ziracode.pdflib.PdfLimits
import io.github.ziracode.pdflib.RandomAccessSource

/** Cross-reference entry: [type] 0 free, 1 at offset [a], 2 inside object stream [a] at index [b]. */
internal class XrefEntry(val type: Int, val a: Long, val b: Int)

/** A decoded object stream, ready for lookups. */
private class ObjStm(val bytes: ByteArray, val first: Int, val nums: IntArray, val offsets: IntArray)

private class Section(val entries: HashMap<Int, XrefEntry>, val trailer: PdfDict)

/**
 * Structure of one PDF file: cross-reference data, lazy object loading, stream
 * decoding and repair. Everything bounded by [PdfLimits].
 */
internal class PdfFile(val source: RandomAccessSource, val limits: PdfLimits, private val password: String? = null) {
    private val xref = HashMap<Int, XrefEntry>()
    private val cache = HashMap<Int, PdfObject>()
    private val loading = HashSet<Int>()
    private val budget = Budget(limits)
    private val objStmCache = object : LinkedHashMap<Int, ObjStm>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ObjStm>?): Boolean = size > 8
    }
    private var repaired = false

    /** Set when the document is encrypted and the password was accepted. */
    var security: SecurityHandler? = null
        private set
    private var encryptNum = -1

    var trailer: PdfDict = PdfDict(emptyMap())
        private set

    /** Header version such as `1.7`, or null if unreadable. */
    var version: String? = null
        private set

    /** Called at the start of each public operation: the inflate limit is per operation. */
    fun startOperation() {
        budget.reset()
    }

    // ---------------------------------------------------------------- open

    fun open() {
        if (source.length <= 0) throw corrupt("empty file")
        readHeader()
        var ok = false
        try {
            readXrefChain()
            setupSecurity()
            ok = validateRoot()
        } catch (e: PdfException) {
            if (e.code != PdfException.Code.CORRUPT) throw e
        }
        if (!ok) {
            repair()
            setupSecurity()
            if (!validateRoot()) throw corrupt("no usable document catalog")
        }
    }

    /**
     * Reads `/Encrypt` and checks the password. Objects read before this point
     * were not decrypted, so the caches are dropped. The encryption dictionary
     * itself is never decrypted.
     */
    private fun setupSecurity() {
        if (security != null) return
        val enc = trailer.map["Encrypt"] ?: return
        if (enc is PdfNull) return
        encryptNum = (enc as? PdfRef)?.num ?: -1
        val dict = dictOf(enc) ?: throw corrupt("unreadable encryption dictionary")
        val id0 = ((resolve(trailer.map["ID"]) as? PdfArray)?.items?.firstOrNull() as? PdfString)?.bytes ?: ByteArray(0)
        security = SecurityHandler.create(this, dict, id0, password)
        cache.clear()
        objStmCache.clear()
    }

    private fun readHeader() {
        val lx = Lexer(source, limits)
        val max = minOf(1024L, source.length - 5)
        var i = 0L
        while (i <= max) {
            if (lx.matches("%PDF-", i)) {
                val sb = StringBuilder()
                var p = i + 5
                while (sb.length < 8 && isRegular(lx.byteAt(p))) sb.append(lx.byteAt(p++).toChar())
                version = sb.toString().takeIf { it.isNotEmpty() }
                return
            }
            i++
        }
        throw corrupt("missing %PDF- header")
    }

    private fun validateRoot(): Boolean = try {
        val root = dictOf(trailer.map["Root"])
        root != null && dictOf(root.map["Pages"]) != null
    } catch (e: PdfException) {
        if (e.code != PdfException.Code.CORRUPT) throw e
        false
    }

    // ---------------------------------------------------------------- xref

    private fun findStartXref(): Long {
        val lx = Lexer(source, limits)
        val len = source.length
        val low = maxOf(0L, len - 4096)
        var p = len - 9
        while (p >= low) {
            if (lx.matches("startxref", p)) {
                lx.pos = p + 9
                val n = lx.readObject(false)
                if (n is PdfNumber && n.isInteger && n.long in 0 until len) return n.long
                throw corrupt("bad startxref")
            }
            p--
        }
        throw corrupt("no startxref")
    }

    private fun readXrefChain() {
        var off: Long? = findStartXref()
        val visited = HashSet<Long>()
        var first = true
        val merged = LinkedHashMap<String, PdfObject>()
        while (off != null) {
            if (!visited.add(off)) throw corrupt("cycle in xref chain")
            if (visited.size > limits.maxXrefSections) {
                throw PdfException(PdfException.Code.TOO_LARGE, "too many xref sections")
            }
            val section = readXrefSection(off)
            val tr = section.trailer
            for ((k, v) in tr.map) if (first || !merged.containsKey(k)) merged.putIfAbsent(k, v)
            first = false
            val hybrid = tr.map["XRefStm"] as? PdfNumber
            val entries = section.entries
            if (hybrid != null && hybrid.long in 0 until source.length && visited.add(hybrid.long)) {
                for ((num, e) in readXrefSection(hybrid.long).entries) {
                    val existing = entries[num]
                    if (existing == null || existing.type == 0) entries[num] = e
                }
            }
            for ((num, e) in entries) xref.putIfAbsent(num, e)
            val prev = tr.map["Prev"] as? PdfNumber
            off = if (prev != null && prev.long in 0 until source.length) prev.long else null
        }
        trailer = PdfDict(merged)
    }

    private fun readXrefSection(offset: Long): Section {
        val lx = Lexer(source, limits, offset)
        lx.skipWhitespace()
        return if (lx.matches("xref")) readXrefTable(lx) else readXrefStream(offset)
    }

    private fun readXrefTable(lx: Lexer): Section {
        lx.pos += 4
        val entries = HashMap<Int, XrefEntry>()
        while (true) {
            lx.skipWhitespace()
            if (lx.matches("trailer")) {
                lx.pos += 7
                break
            }
            val start = lx.readObject(false)
            val count = lx.readObject(false)
            if (start !is PdfNumber || count !is PdfNumber || !start.isInteger || !count.isInteger ||
                start.long < 0 || count.long < 0
            ) {
                throw corrupt("bad xref subsection")
            }
            if (count.long * 20 > source.length - lx.pos + 20) throw corrupt("xref subsection too long")
            for (i in 0 until count.long.toInt()) {
                val off = lx.readObject(false)
                val gen = lx.readObject(false)
                val kw = lx.readObject(false)
                if (off !is PdfNumber || gen !is PdfNumber || kw !is PdfKeyword) throw corrupt("bad xref entry")
                val num = start.long + i
                if (num > limits.maxObjectNumber) throw corrupt("object number too large")
                val entry = when (kw.text) {
                    "n" -> XrefEntry(1, off.long, gen.int)
                    "f" -> XrefEntry(0, 0, gen.int)
                    else -> throw corrupt("bad xref entry type")
                }
                entries.putIfAbsent(num.toInt(), entry)
            }
        }
        val tr = lx.readObject(true)
        if (tr !is PdfDict) throw corrupt("missing trailer dictionary")
        return Section(entries, tr)
    }

    private fun readXrefStream(offset: Long): Section {
        val (_, obj) = readObjectAt(offset, null)
        if (obj !is PdfStream || (obj.dict.map["Type"] as? PdfName)?.name != "XRef") {
            throw corrupt("xref section is neither a table nor an xref stream")
        }
        val dict = obj.dict
        val w = (dict.map["W"] as? PdfArray)?.items?.map { (it as? PdfNumber)?.int ?: -1 }
            ?: throw corrupt("xref stream without /W")
        if (w.size < 3 || w.any { it < 0 || it > 8 }) throw corrupt("bad /W")
        val size = (dict.map["Size"] as? PdfNumber)?.int ?: 0
        val index = (dict.map["Index"] as? PdfArray)?.items?.map { (it as? PdfNumber)?.long ?: -1L }
            ?: listOf(0L, size.toLong())
        val data = decodeStream(obj)
        val entryLen = w[0] + w[1] + w[2]
        if (entryLen == 0) throw corrupt("empty xref entries")
        val entries = HashMap<Int, XrefEntry>()
        var p = 0
        var k = 0
        while (k + 1 < index.size) {
            val start = index[k]
            val count = index[k + 1]
            k += 2
            if (start < 0 || count < 0) throw corrupt("bad /Index")
            var i = 0L
            while (i < count && p + entryLen <= data.size) {
                val type = if (w[0] == 0) 1L else field(data, p, w[0])
                val f2 = field(data, p + w[0], w[1])
                val f3 = field(data, p + w[0] + w[1], w[2])
                p += entryLen
                val num = start + i
                i++
                if (num > limits.maxObjectNumber) throw corrupt("object number too large")
                val entry = when (type) {
                    0L -> XrefEntry(0, 0, f3.toInt())
                    1L -> XrefEntry(1, f2, f3.toInt())
                    2L -> XrefEntry(2, f2, f3.toInt())
                    else -> null
                } ?: continue
                entries.putIfAbsent(num.toInt(), entry)
            }
        }
        return Section(entries, dict)
    }

    private fun field(data: ByteArray, at: Int, width: Int): Long {
        var v = 0L
        for (i in 0 until width) v = (v shl 8) or (data[at + i].toLong() and 0xFF)
        return v
    }

    // ------------------------------------------------------------- objects

    /** Reads `n g obj ...` at [offset]. With [expectNum], a different number is corrupt. */
    private fun readObjectAt(offset: Long, expectNum: Int?): Pair<Int, PdfObject> {
        if (offset < 0 || offset >= source.length) throw corrupt("offset out of range")
        val lx = Lexer(source, limits, offset)
        val n = lx.readObject(false)
        val g = lx.readObject(false)
        val kw = lx.readObject(false)
        if (n !is PdfNumber || !n.isInteger || g !is PdfNumber || kw !is PdfKeyword || kw.text != "obj") {
            throw corrupt("bad object header at $offset")
        }
        if (expectNum != null && n.long != expectNum.toLong()) throw corrupt("object number mismatch")
        var value = lx.readObject(true)
        if (value is PdfKeyword || value is PdfEof) return Pair(n.int, PdfNull)
        val sec = security
        if (sec != null && n.int != encryptNum && !(value is PdfDict && value.map["Type"].isName("XRef"))) {
            value = sec.decryptObject(value, n.int, g.int)
        }
        if (value is PdfDict) {
            val start = lx.tryStreamStart()
            if (start != null) return Pair(n.int, PdfStream(value, start, n.int, g.int))
        }
        return Pair(n.int, value)
    }

    fun loadObject(num: Int): PdfObject {
        cache[num]?.let { return it }
        if (!loading.add(num)) return PdfNull
        try {
            var obj = tryLoad(num)
            if (obj == null) {
                if (!repaired) {
                    repair()
                    obj = tryLoad(num)
                }
                if (obj == null) obj = PdfNull
            }
            cache[num] = obj
            return obj
        } finally {
            loading.remove(num)
        }
    }

    /** Returns the object, [PdfNull] if it is free/unknown, or null if the file is inconsistent. */
    private fun tryLoad(num: Int): PdfObject? {
        val e = xref[num] ?: return PdfNull
        return try {
            when (e.type) {
                1 -> readObjectAt(e.a, num).second
                2 -> loadFromObjStm(e.a.toInt(), num, e.b)
                else -> PdfNull
            }
        } catch (ex: PdfException) {
            if (ex.code == PdfException.Code.CORRUPT) null else throw ex
        }
    }

    private fun loadFromObjStm(stmNum: Int, num: Int, index: Int): PdfObject {
        val stm = objStmCache[stmNum] ?: parseObjStm(stmNum)?.also { objStmCache[stmNum] = it }
            ?: return PdfNull
        val idx = if (index in stm.nums.indices && stm.nums[index] == num) index else stm.nums.indexOf(num)
        if (idx < 0) return PdfNull
        val at = stm.first.toLong() + stm.offsets[idx]
        if (at < 0 || at >= stm.bytes.size) throw corrupt("object stream offset out of range")
        val lx = Lexer(ByteArraySource(stm.bytes), limits, at)
        val o = lx.readObject(true)
        return if (o is PdfKeyword || o is PdfEof) PdfNull else o
    }

    private fun parseObjStm(stmNum: Int): ObjStm? {
        val s = loadObject(stmNum) as? PdfStream ?: return null
        val n = (resolve(s.dict.map["N"]) as? PdfNumber)?.int ?: return null
        val first = (resolve(s.dict.map["First"]) as? PdfNumber)?.int ?: return null
        if (n < 0 || n > limits.maxObjStmObjects || first < 0) throw corrupt("bad object stream")
        val bytes = decodeStream(s)
        val lx = Lexer(ByteArraySource(bytes), limits)
        val nums = IntArray(n)
        val offs = IntArray(n)
        for (i in 0 until n) {
            val a = lx.readObject(false)
            val b = lx.readObject(false)
            if (a !is PdfNumber || b !is PdfNumber) throw corrupt("bad object stream header")
            nums[i] = a.int
            offs[i] = b.int
        }
        return ObjStm(bytes, first, nums, offs)
    }

    // ------------------------------------------------------------- helpers

    fun resolve(o: PdfObject?): PdfObject {
        var cur = o ?: return PdfNull
        var hops = 0
        while (cur is PdfRef) {
            if (++hops > 32) return PdfNull
            cur = loadObject(cur.num)
        }
        return cur
    }

    /** Dictionary of a dictionary or stream object, or null. */
    fun dictOf(o: PdfObject?): PdfDict? = when (val r = resolve(o)) {
        is PdfDict -> r
        is PdfStream -> r.dict
        else -> null
    }

    fun get(d: PdfDict, key: String): PdfObject = resolve(d.map[key])

    fun getInt(d: PdfDict, key: String): Int? = (get(d, key) as? PdfNumber)?.int

    fun getName(d: PdfDict, key: String): String? = (get(d, key) as? PdfName)?.name

    private fun PdfObject?.isName(name: String): Boolean = (this as? PdfName)?.name == name

    // ------------------------------------------------------------- streams

    private fun rawStreamData(s: PdfStream): ByteArray {
        val lx = Lexer(source, limits)
        val start = s.dataOffset
        val declared = (resolve(s.dict.map["Length"]) as? PdfNumber)?.takeIf { it.isInteger }?.long ?: -1L
        var len = -1L
        if (declared >= 0 && start + declared <= source.length) {
            lx.pos = start + declared
            lx.skipWhitespace()
            if (lx.matches("endstream") || lx.matches("endobj")) len = declared
        }
        if (len < 0) len = scanForEndStream(lx, start)
        if (len > limits.maxRawStreamBytes) {
            throw PdfException(PdfException.Code.TOO_LARGE, "raw stream too large")
        }
        val out = ByteArray(len.toInt())
        var n = 0
        while (n < out.size) {
            val r = source.read(start + n, out, n, out.size - n)
            if (r <= 0) break
            n += r
        }
        return if (n == out.size) out else out.copyOf(n)
    }

    private fun scanForEndStream(lx: Lexer, start: Long): Long {
        var p = start
        val end = source.length
        while (p < end) {
            if (lx.byteAt(p) == 'e'.code && lx.matches("endstream", p)) {
                var e = p
                if (lx.byteAt(e - 1) == 10) e--
                if (lx.byteAt(e - 1) == 13) e--
                return maxOf(0L, e - start)
            }
            p++
        }
        return end - start
    }

    /** Fully decodes (and decrypts) a stream. Image filters throw UNSUPPORTED. */
    fun decodeStream(s: PdfStream): ByteArray {
        var data = rawStreamData(s)
        val filterObj = resolve(s.dict.map["Filter"])
        val names = when (filterObj) {
            is PdfName -> listOf(filterObj.name)
            is PdfArray -> filterObj.items.map { (resolve(it) as? PdfName)?.name ?: throw corrupt("bad /Filter") }
            else -> emptyList()
        }
        if (names.size > limits.maxFilters) throw corrupt("too many filters")
        val parmsObj = resolve(s.dict.map["DecodeParms"])
        val parmsList: List<PdfDict?> = when (parmsObj) {
            is PdfDict -> listOf(parmsObj)
            is PdfArray -> parmsObj.items.map { dictOf(it) }
            else -> emptyList()
        }
        data = decrypt(s, data, names, parmsList)
        for ((i, name) in names.withIndex()) {
            if (name == "Crypt") continue // handled by decrypt
            data = Filters.decode(name, data, parmsFrom(parmsList.getOrNull(i)), limits, budget)
        }
        return data
    }

    private fun decrypt(s: PdfStream, data: ByteArray, names: List<String>, parms: List<PdfDict?>): ByteArray {
        val sec = security ?: return data
        if (s.num < 0 || s.num == encryptNum) return data
        when (getName(s.dict, "Type")) {
            "XRef" -> return data // cross-reference streams are never encrypted
            "Metadata" -> if (!sec.encryptMetadata) return data
        }
        val crypt = names.indexOf("Crypt")
        if (crypt >= 0) {
            val name = parms.getOrNull(crypt)?.let { getName(it, "Name") } ?: "Identity"
            return sec.decryptStream(s.num, s.gen, data, sec.filter(name))
        }
        return sec.decryptStream(s.num, s.gen, data)
    }

    private fun parmsFrom(d: PdfDict?): Filters.Parms {
        if (d == null) return Filters.Parms()
        return Filters.Parms(
            predictor = getInt(d, "Predictor") ?: 1,
            colors = getInt(d, "Colors") ?: 1,
            bitsPerComponent = getInt(d, "BitsPerComponent") ?: 8,
            columns = getInt(d, "Columns") ?: 1,
            earlyChange = getInt(d, "EarlyChange") ?: 1,
        )
    }

    // -------------------------------------------------------------- repair

    private class Found(val num: Int, val gen: Int, val offset: Long)

    /** Rebuilds the cross-reference data by scanning the whole file. Runs at most once. */
    private fun repair() {
        repaired = true
        val oldTrailer = trailer
        xref.clear()
        cache.clear()
        objStmCache.clear()

        val lx = Lexer(source, limits)
        val found = ArrayList<Found>()
        val trailerPositions = ArrayList<Long>()
        val len = source.length
        var p = 0L
        while (p < len) {
            val c = lx.byteAt(p)
            if (c == 'o'.code) {
                if (lx.byteAt(p + 1) == 'b'.code && lx.byteAt(p + 2) == 'j'.code &&
                    !isRegular(lx.byteAt(p + 3)) && p > 0 && isWhitespace(lx.byteAt(p - 1))
                ) {
                    scanBack(lx, p)?.let { if (found.size < limits.maxObjectNumber) found.add(it) }
                    p += 3
                    continue
                }
            } else if (c == 't'.code && lx.matches("trailer", p) && p > 0 && !isRegular(lx.byteAt(p - 1))) {
                trailerPositions.add(p)
                p += 7
                continue
            }
            p++
        }

        for (f in found) xref[f.num] = XrefEntry(1, f.offset, f.gen)

        var catalogNum = -1
        val objStms = ArrayList<Pair<Int, Long>>()
        val merged = LinkedHashMap<String, PdfObject>()
        for (f in found) {
            val o = try {
                readObjectAt(f.offset, f.num).second
            } catch (e: PdfException) {
                if (e.code != PdfException.Code.CORRUPT) throw e
                continue
            }
            val dict = when (o) {
                is PdfDict -> o
                is PdfStream -> o.dict
                else -> continue
            }
            when ((dict.map["Type"] as? PdfName)?.name) {
                "Catalog" -> catalogNum = f.num
                "XRef" -> for ((k, v) in dict.map) merged[k] = v
                "ObjStm" -> if (o is PdfStream) objStms.add(Pair(f.num, f.offset))
            }
        }
        for (tp in trailerPositions) {
            val tl = Lexer(source, limits, tp + 7)
            val d = try {
                tl.readObject(true)
            } catch (e: PdfException) {
                if (e.code != PdfException.Code.CORRUPT) throw e
                continue
            }
            if (d is PdfDict) for ((k, v) in d.map) merged[k] = v
        }
        for ((k, v) in oldTrailer.map) merged.putIfAbsent(k, v)
        trailer = PdfDict(merged)
        setupSecurity()

        for ((stmNum, stmOff) in objStms) {
            val stm = try {
                parseObjStm(stmNum)
            } catch (e: PdfException) {
                if (e.code == PdfException.Code.TOO_LARGE) throw e
                null
            } ?: continue
            for (i in stm.nums.indices) {
                val num = stm.nums[i]
                if (num < 0 || num > limits.maxObjectNumber) continue
                val existing = xref[num]
                val existingPos = when (existing?.type) {
                    1 -> existing.a
                    2 -> xref[existing.a.toInt()]?.a ?: -1L
                    else -> -1L
                }
                if (existing == null || stmOff > existingPos) xref[num] = XrefEntry(2, stmNum.toLong(), i)
            }
        }
        cache.clear()

        if (!validateRoot() && catalogNum >= 0) {
            val m = LinkedHashMap(trailer.map)
            m["Root"] = PdfRef(catalogNum, 0)
            trailer = PdfDict(m)
        }
    }

    /** Given the position of `obj`, reads `num gen` backwards. */
    private fun scanBack(lx: Lexer, objPos: Long): Found? {
        var j = objPos - 1
        while (j >= 0 && isWhitespace(lx.byteAt(j))) j--
        val genEnd = j
        while (j >= 0 && lx.byteAt(j) in '0'.code..'9'.code) j--
        if (j == genEnd || j < 0 || !isWhitespace(lx.byteAt(j))) return null
        val genStart = j + 1
        while (j >= 0 && isWhitespace(lx.byteAt(j))) j--
        val numEnd = j
        while (j >= 0 && lx.byteAt(j) in '0'.code..'9'.code) j--
        if (j == numEnd) return null
        val numStart = j + 1
        if (numEnd - numStart > 9 || genEnd - genStart > 9) return null
        var num = 0L
        for (k in numStart..numEnd) num = num * 10 + (lx.byteAt(k) - '0'.code)
        var gen = 0L
        for (k in genStart..genEnd) gen = gen * 10 + (lx.byteAt(k) - '0'.code)
        if (num > limits.maxObjectNumber || gen > 65535) return null
        return Found(num.toInt(), gen.toInt(), numStart)
    }
}
