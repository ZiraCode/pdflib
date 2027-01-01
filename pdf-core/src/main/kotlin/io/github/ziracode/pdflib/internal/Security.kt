package io.github.ziracode.pdflib.internal

import io.github.ziracode.pdflib.PdfException

/** How one class of data (strings, streams, a named crypt filter) is encrypted. */
internal enum class CryptMethod { NONE, RC4, AESV2, AESV3 }

/**
 * The standard security handler (`/Filter /Standard`): RC4 40–128 bits
 * (revisions 2–4), AES-128 (`AESV2`, revision 4) and AES-256 (`AESV3`,
 * revisions 5 and 6). Built once the password has been checked; after that it
 * only decrypts. Permissions are read, never enforced.
 */
internal class SecurityHandler private constructor(
    val revision: Int,
    private val key: ByteArray,
    private val stringMethod: CryptMethod,
    private val streamMethod: CryptMethod,
    private val filters: Map<String, CryptMethod>,
    /** False when `/EncryptMetadata false`: XMP metadata streams are stored in clear. */
    val encryptMetadata: Boolean,
    /** The `/P` flags. */
    val permissionBits: Int,
    /** True when the document was opened with its owner password. */
    val ownerAccess: Boolean,
) {

    /** Method of a crypt filter named in a stream's `/Crypt` filter; unknown names fail. */
    fun filter(name: String): CryptMethod =
        if (name == "Identity") CryptMethod.NONE else filters[name] ?: throw unsupported("crypt filter /$name")

    fun decryptString(num: Int, gen: Int, data: ByteArray): ByteArray = decrypt(stringMethod, num, gen, data)

    fun decryptStream(num: Int, gen: Int, data: ByteArray, method: CryptMethod = streamMethod): ByteArray =
        decrypt(method, num, gen, data)

    /** Decrypts every string inside an indirect object read from the file. */
    fun decryptObject(o: PdfObject, num: Int, gen: Int): PdfObject {
        if (stringMethod == CryptMethod.NONE) return o
        return when (o) {
            is PdfString -> PdfString(decryptString(num, gen, o.bytes))
            is PdfArray -> PdfArray(o.items.map { decryptObject(it, num, gen) })
            is PdfDict -> PdfDict(o.map.mapValues { decryptObject(it.value, num, gen) })
            else -> o
        }
    }

    private fun decrypt(method: CryptMethod, num: Int, gen: Int, data: ByteArray): ByteArray = when (method) {
        CryptMethod.NONE -> data
        CryptMethod.RC4 -> Crypto.rc4(objectKey(num, gen, false), data)
        CryptMethod.AESV2 -> Crypto.aesDecryptWithIv(objectKey(num, gen, true), data)
        CryptMethod.AESV3 -> Crypto.aesDecryptWithIv(key, data)
    }

    /** Algorithm 1: per-object key from the file key, object number and generation. */
    private fun objectKey(num: Int, gen: Int, aes: Boolean): ByteArray {
        val extra = byteArrayOf(num.toByte(), (num shr 8).toByte(), (num shr 16).toByte(), gen.toByte(), (gen shr 8).toByte())
        val h = if (aes) Crypto.md5(key, extra, SALT) else Crypto.md5(key, extra)
        return h.copyOf(minOf(key.size + 5, 16))
    }

    companion object {
        /** The 32-byte padding string of Algorithm 2. */
        val PAD: ByteArray = intArrayOf(
            0x28, 0xBF, 0x4E, 0x5E, 0x4E, 0x75, 0x8A, 0x41, 0x64, 0x00, 0x4E, 0x56, 0xFF, 0xFA, 0x01, 0x08,
            0x2E, 0x2E, 0x00, 0xB6, 0xD0, 0x68, 0x3E, 0x80, 0x2F, 0x0C, 0xA9, 0xFE, 0x64, 0x53, 0x69, 0x7A,
        ).map { it.toByte() }.toByteArray()

        private val SALT = byteArrayOf(0x73, 0x41, 0x6C, 0x54) // "sAlT"

        /**
         * Checks [password] against the encryption dictionary [enc] and returns
         * a handler. With no password, only an empty user (or owner) password
         * opens the file, otherwise [PdfException.Code.ENCRYPTED]. A given
         * password is tried as user password, then as owner password; if both
         * fail but the document opens without one, it is opened anyway,
         * otherwise [PdfException.Code.WRONG_PASSWORD].
         */
        fun create(file: PdfFile, enc: PdfDict, id0: ByteArray, password: String?): SecurityHandler {
            val filter = file.getName(enc, "Filter")
            if (filter != "Standard") throw unsupported("security handler /${filter ?: "?"}")
            val v = file.getInt(enc, "V") ?: 0
            val r = file.getInt(enc, "R") ?: throw corrupt("encryption dictionary without /R")
            val p = (file.get(enc, "P") as? PdfNumber)?.long?.toInt() ?: -4
            val o = bytes(file, enc, "O")
            val u = bytes(file, enc, "U")
            val encryptMetadata = (file.get(enc, "EncryptMetadata") as? PdfBool)?.value ?: true

            var stringMethod = CryptMethod.RC4
            var streamMethod = CryptMethod.RC4
            val filters = HashMap<String, CryptMethod>()
            val keyLength = when (v) {
                1 -> 5
                2 -> lengthBytes(file, enc)
                4, 5 -> {
                    val cf = file.dictOf(enc.map["CF"])
                    if (cf != null) {
                        for ((name, value) in cf.map) {
                            val d = file.dictOf(value) ?: continue
                            filters[name] = when (file.getName(d, "CFM")) {
                                null, "None" -> CryptMethod.NONE
                                "V2" -> CryptMethod.RC4
                                "AESV2" -> CryptMethod.AESV2
                                "AESV3" -> CryptMethod.AESV3
                                else -> throw unsupported("crypt filter method ${file.getName(d, "CFM")}")
                            }
                        }
                    }
                    fun method(key: String): CryptMethod {
                        val name = file.getName(enc, key) ?: "Identity"
                        return if (name == "Identity") CryptMethod.NONE else filters[name] ?: throw unsupported("crypt filter /$name")
                    }
                    stringMethod = method("StrF")
                    streamMethod = method("StmF")
                    if (v == 5) 32 else 16
                }
                else -> throw unsupported("encryption version /V $v")
            }

            val handler = { key: ByteArray, owner: Boolean ->
                SecurityHandler(r, key, stringMethod, streamMethod, filters, encryptMetadata, p, owner)
            }
            if (r >= 5) {
                if (v != 5) throw unsupported("revision $r with /V $v")
                val oe = bytes(file, enc, "OE")
                val ue = bytes(file, enc, "UE")
                if (o.size < 48 || u.size < 48 || oe.size < 32 || ue.size < 32) throw corrupt("bad AES-256 encryption dictionary")
                val r6 = Aes256(r, o.copyOf(48), u.copyOf(48), oe.copyOf(32), ue.copyOf(32))
                for (pw in candidates(password)) {
                    r6.open(pw)?.let { (key, owner) -> return handler(key, owner) }
                }
            } else {
                if (r < 2) throw unsupported("revision $r")
                if (o.size < 32 || u.size < 32) throw corrupt("bad encryption dictionary")
                val legacy = Legacy(r, keyLength, o.copyOf(32), u.copyOf(32), p, id0, encryptMetadata)
                for (pw in candidates(password)) {
                    legacy.open(pw)?.let { (key, owner) -> return handler(key, owner) }
                }
            }
            if (password.isNullOrEmpty()) throw PdfException(PdfException.Code.ENCRYPTED, "a password is required")
            throw PdfException(PdfException.Code.WRONG_PASSWORD, "the password is not correct")
        }

        /** Passwords to try: the given one, then the empty one. */
        private fun candidates(password: String?): List<String> =
            if (password.isNullOrEmpty()) listOf("") else listOf(password, "")

        private fun bytes(file: PdfFile, d: PdfDict, key: String): ByteArray =
            (file.get(d, key) as? PdfString)?.bytes ?: ByteArray(0)

        private fun lengthBytes(file: PdfFile, enc: PdfDict): Int {
            val bits = file.getInt(enc, "Length") ?: 40
            if (bits < 40 || bits > 128 || bits % 8 != 0) throw corrupt("bad key length $bits")
            return bits / 8
        }

        private fun unsupported(what: String) = PdfException(PdfException.Code.UNSUPPORTED, "unsupported encryption: $what")
    }

    /** Revisions 2–4 (RC4 and AES-128): Algorithms 2, 4, 5 and 7. */
    private class Legacy(
        val r: Int,
        val n: Int,
        val o: ByteArray,
        val u: ByteArray,
        val p: Int,
        val id0: ByteArray,
        val encryptMetadata: Boolean,
    ) {
        /** Returns the file key and whether it came from the owner password, or null. */
        fun open(password: String): Pair<ByteArray, Boolean>? {
            val pw = pad(latin1(password))
            userKey(pw)?.let { return it to false }
            return userKey(userPasswordFromOwner(pw))?.let { it to true }
        }

        private fun userKey(paddedPassword: ByteArray): ByteArray? {
            val key = fileKey(paddedPassword)
            val expected = if (r == 2) {
                Crypto.rc4(key, PAD)
            } else {
                var x = Crypto.rc4(key, Crypto.md5(PAD, id0))
                for (i in 1..19) x = Crypto.rc4(xorKey(key, i), x)
                x
            }
            val cmp = if (r == 2) 32 else 16
            for (i in 0 until cmp) if (expected[i] != u[i]) return null
            return key
        }

        /** Algorithm 2. */
        private fun fileKey(paddedPassword: ByteArray): ByteArray {
            val pBytes = byteArrayOf(p.toByte(), (p shr 8).toByte(), (p shr 16).toByte(), (p shr 24).toByte())
            val noMeta = if (r >= 4 && !encryptMetadata) byteArrayOf(-1, -1, -1, -1) else ByteArray(0)
            var h = Crypto.md5(paddedPassword, o, pBytes, id0, noMeta)
            if (r >= 3) repeat(50) { h = Crypto.md5(h.copyOf(n)) }
            return h.copyOf(if (r == 2) 5 else n)
        }

        /** Algorithm 7, steps a–b: decrypts /O with a key derived from the owner password. */
        private fun userPasswordFromOwner(paddedOwner: ByteArray): ByteArray {
            var h = Crypto.md5(paddedOwner)
            if (r >= 3) repeat(50) { h = Crypto.md5(h) }
            val key = h.copyOf(if (r == 2) 5 else n)
            if (r == 2) return Crypto.rc4(key, o)
            var x = o
            for (i in 19 downTo 0) x = Crypto.rc4(xorKey(key, i), x)
            return x
        }

        private fun xorKey(key: ByteArray, i: Int) = ByteArray(key.size) { (key[it].toInt() xor i).toByte() }

        private fun pad(pw: ByteArray): ByteArray = ByteArray(32) { if (it < pw.size) pw[it] else PAD[it - pw.size] }

        /** PDFDocEncoding matches Latin-1 for everything a typed password usually holds. */
        private fun latin1(s: String): ByteArray = ByteArray(s.length) { s[it].code.let { c -> if (c < 256) c else '?'.code }.toByte() }
    }

    /** Revisions 5 and 6 (AES-256): Algorithms 2.A and 2.B. */
    private class Aes256(val r: Int, val o: ByteArray, val u: ByteArray, val oe: ByteArray, val ue: ByteArray) {
        fun open(password: String): Pair<ByteArray, Boolean>? {
            val pw = password.toByteArray(Charsets.UTF_8).let { if (it.size > 127) it.copyOf(127) else it }
            val u48 = u.copyOf(48)
            if (hash(pw, o.copyOfRange(32, 40), u48).contentEquals(o.copyOf(32))) {
                return unwrap(hash(pw, o.copyOfRange(40, 48), u48), oe) to true
            }
            if (hash(pw, u.copyOfRange(32, 40), ByteArray(0)).contentEquals(u.copyOf(32))) {
                return unwrap(hash(pw, u.copyOfRange(40, 48), ByteArray(0)), ue) to false
            }
            return null
        }

        private fun unwrap(intermediate: ByteArray, wrapped: ByteArray): ByteArray =
            Crypto.aesCbc(false, intermediate, ByteArray(16), wrapped)

        /** Algorithm 2.B (revision 6); plain SHA-256 for revision 5. */
        private fun hash(pw: ByteArray, salt: ByteArray, udata: ByteArray): ByteArray {
            var k = Crypto.sha256(pw, salt, udata)
            if (r == 5) return k
            var round = 0
            var e: ByteArray
            while (true) {
                val block = pw + k + udata
                val k1 = ByteArray(block.size * 64)
                for (i in 0 until 64) System.arraycopy(block, 0, k1, i * block.size, block.size)
                e = Crypto.aesCbc(true, k.copyOf(16), k.copyOfRange(16, 32), k1)
                var sum = 0
                for (i in 0 until 16) sum += e[i].toInt() and 0xFF
                k = when (sum % 3) {
                    0 -> Crypto.sha256(e)
                    1 -> Crypto.sha384(e)
                    else -> Crypto.sha512(e)
                }
                round++
                if (round >= 64 && (e.last().toInt() and 0xFF) <= round - 32) break
            }
            return k.copyOf(32)
        }
    }
}
