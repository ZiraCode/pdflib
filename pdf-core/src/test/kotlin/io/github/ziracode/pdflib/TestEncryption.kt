package io.github.ziracode.pdflib

import io.github.ziracode.pdflib.internal.Crypto
import java.security.MessageDigest

/**
 * Writer side of the standard security handler, for tests only: computes
 * /O, /U (and /OE, /UE, /Perms for AES-256) from the passwords and encrypts
 * strings and streams. Written from the specification independently of the
 * reader in `Security.kt`; the RC4 path is also checked against LibreOffice
 * files in the corpus.
 */
class TestEncryption(
    val method: Method,
    val user: String,
    val owner: String,
    val p: Int = -4,
    val encryptMetadata: Boolean = true,
) {
    enum class Method { RC4_40, RC4_128, AES_128, AES_256 }

    val id0: ByteArray = ByteArray(16) { (it * 7 + 3).toByte() }
    private val r = when (method) {
        Method.RC4_40 -> 2
        Method.RC4_128 -> 3
        Method.AES_128 -> 4
        Method.AES_256 -> 6
    }
    private val n = if (method == Method.RC4_40) 5 else 16

    private val key: ByteArray
    private val o: ByteArray
    private val u: ByteArray
    private var oe = ByteArray(0)
    private var ue = ByteArray(0)
    private var perms = ByteArray(0)

    init {
        if (method == Method.AES_256) {
            key = ByteArray(32) { (it * 11 + 5).toByte() }
            val uvs = ByteArray(8) { (0x10 + it).toByte() }
            val uks = ByteArray(8) { (0x20 + it).toByte() }
            val ovs = ByteArray(8) { (0x30 + it).toByte() }
            val oks = ByteArray(8) { (0x40 + it).toByte() }
            val up = utf8(user)
            val op = utf8(owner)
            u = hash6(up, uvs, ByteArray(0)) + uvs + uks
            ue = Crypto.aesCbc(true, hash6(up, uks, ByteArray(0)), ByteArray(16), key)
            o = hash6(op, ovs, u) + ovs + oks
            oe = Crypto.aesCbc(true, hash6(op, oks, u), ByteArray(16), key)
            val pb = le32(p) + byteArrayOf(-1, -1, -1, -1) +
                byteArrayOf((if (encryptMetadata) 'T' else 'F').code.toByte(), 'a'.code.toByte(), 'd'.code.toByte(), 'b'.code.toByte()) +
                byteArrayOf(1, 2, 3, 4)
            perms = Crypto.aesCbc(true, key, ByteArray(16), pb)
        } else {
            // Algorithm 3: /O from the owner password
            var h = md5(padded(owner))
            if (r >= 3) repeat(50) { h = md5(h) }
            val ok = h.copyOf(n)
            var x = Crypto.rc4(ok, padded(user))
            if (r >= 3) for (i in 1..19) x = Crypto.rc4(xor(ok, i), x)
            o = x
            // Algorithm 2: file key from the user password
            val meta = if (r >= 4 && !encryptMetadata) byteArrayOf(-1, -1, -1, -1) else ByteArray(0)
            var k = md5(padded(user) + o + le32(p) + id0 + meta)
            if (r >= 3) repeat(50) { k = md5(k.copyOf(n)) }
            key = k.copyOf(n)
            // Algorithms 4 and 5: /U
            u = if (r == 2) {
                Crypto.rc4(key, PAD)
            } else {
                var y = Crypto.rc4(key, md5(PAD + id0))
                for (i in 1..19) y = Crypto.rc4(xor(key, i), y)
                y + ByteArray(16)
            }
        }
    }

    /** The `/Encrypt` dictionary, written directly into the trailer. */
    fun dictionary(): String {
        val common = "/Filter /Standard /O ${hex(o)} /U ${hex(u)} /P $p"
        val meta = if (encryptMetadata) "" else " /EncryptMetadata false"
        return when (method) {
            Method.RC4_40 -> "<< $common /V 1 /R 2 >>"
            Method.RC4_128 -> "<< $common /V 2 /R 3 /Length 128 >>"
            Method.AES_128 -> "<< $common /V 4 /R 4 /Length 128 /CF << /StdCF << /CFM /AESV2 /AuthEvent /DocOpen /Length 16 >> >> /StmF /StdCF /StrF /StdCF$meta >>"
            Method.AES_256 -> "<< $common /V 5 /R 6 /Length 256 /CF << /StdCF << /CFM /AESV3 /AuthEvent /DocOpen /Length 32 >> >> " +
                "/StmF /StdCF /StrF /StdCF /OE ${hex(oe)} /UE ${hex(ue)} /Perms ${hex(perms)}$meta >>"
        }
    }

    /** Trailer entries: `/Encrypt` and `/ID`. */
    fun trailer(): String = "/Encrypt ${dictionary()} /ID [${hex(id0)} ${hex(id0)}]"

    fun encrypt(num: Int, gen: Int, data: ByteArray): ByteArray = when (method) {
        Method.RC4_40, Method.RC4_128 -> Crypto.rc4(objectKey(num, gen, false), data)
        Method.AES_128 -> aes(objectKey(num, gen, true), data)
        Method.AES_256 -> aes(key, data)
    }

    private fun aes(k: ByteArray, data: ByteArray): ByteArray {
        val iv = ByteArray(16) { (data.size + it * 13).toByte() }
        val pad = 16 - data.size % 16
        return iv + Crypto.aesCbc(true, k, iv, data + ByteArray(pad) { pad.toByte() })
    }

    private fun objectKey(num: Int, gen: Int, aes: Boolean): ByteArray {
        val b = key + byteArrayOf(num.toByte(), (num shr 8).toByte(), (num shr 16).toByte(), gen.toByte(), (gen shr 8).toByte()) +
            (if (aes) "sAlT".toByteArray() else ByteArray(0))
        return md5(b).copyOf(minOf(n + 5, 16))
    }

    /** ISO 32000-2 Algorithm 2.B. */
    private fun hash6(pw: ByteArray, salt: ByteArray, udata: ByteArray): ByteArray {
        var k = sha("SHA-256", pw + salt + udata)
        var i = 0
        while (true) {
            val one = pw + k + udata
            val k1 = ByteArray(0).let { var acc = it; repeat(64) { acc += one }; acc }
            val e = Crypto.aesCbc(true, k.copyOf(16), k.copyOfRange(16, 32), k1)
            val mod = e.copyOf(16).fold(0) { s, b -> s + (b.toInt() and 0xFF) } % 3
            k = sha(arrayOf("SHA-256", "SHA-384", "SHA-512")[mod], e)
            i++
            if (i >= 64 && (e[e.size - 1].toInt() and 0xFF) <= i - 32) break
        }
        return k.copyOf(32)
    }

    private fun padded(pw: String): ByteArray {
        val b = pw.toByteArray(Charsets.ISO_8859_1)
        return ByteArray(32) { if (it < b.size) b[it] else PAD[it - b.size] }
    }

    private fun utf8(s: String) = s.toByteArray(Charsets.UTF_8)
    private fun md5(b: ByteArray) = sha("MD5", b)
    private fun sha(alg: String, b: ByteArray): ByteArray = MessageDigest.getInstance(alg).digest(b)
    private fun xor(k: ByteArray, i: Int) = ByteArray(k.size) { (k[it].toInt() xor i).toByte() }
    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    companion object {
        val PAD: ByteArray = "28BF4E5E4E758A4164004E56FFFA01082E2E00B6D0683E802F0CA9FE6453697A"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()

        fun hex(b: ByteArray): String = b.joinToString("", "<", ">") { "%02X".format(it.toInt() and 0xFF) }
    }
}
