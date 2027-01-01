package io.github.ziracode.pdflib.internal

import io.github.ziracode.pdflib.PdfException
import java.security.GeneralSecurityException
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Primitives used by the standard security handler. RC4 is written here (it is
 * tiny and not guaranteed by every JCA provider); MD5, SHA-2 and AES come from
 * the platform, which has them on every Android version and JVM.
 */
internal object Crypto {

    fun md5(vararg parts: ByteArray): ByteArray = digest("MD5", parts)

    fun sha256(vararg parts: ByteArray): ByteArray = digest("SHA-256", parts)

    fun sha384(data: ByteArray): ByteArray = digest("SHA-384", arrayOf(data))

    fun sha512(data: ByteArray): ByteArray = digest("SHA-512", arrayOf(data))

    private fun digest(algorithm: String, parts: Array<out ByteArray>): ByteArray = platform {
        val md = MessageDigest.getInstance(algorithm)
        for (p in parts) md.update(p)
        md.digest()
    }

    /** RC4 (ARCFOUR). Encrypting and decrypting are the same operation. */
    fun rc4(key: ByteArray, data: ByteArray): ByteArray {
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0 until 256) {
            j = (j + s[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
            val t = s[i]; s[i] = s[j]; s[j] = t
        }
        val out = ByteArray(data.size)
        var a = 0
        var b = 0
        for (k in data.indices) {
            a = (a + 1) and 0xFF
            b = (b + s[a]) and 0xFF
            val t = s[a]; s[a] = s[b]; s[b] = t
            out[k] = (data[k].toInt() xor s[(s[a] + s[b]) and 0xFF]).toByte()
        }
        return out
    }

    /** AES-CBC without padding; [data] must be a multiple of 16 bytes. */
    fun aesCbc(encrypt: Boolean, key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray = platform {
        val c = Cipher.getInstance("AES/CBC/NoPadding")
        c.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        c.doFinal(data)
    }

    /**
     * Decrypts PDF AES data: a 16-byte IV followed by CBC blocks with PKCS#7
     * padding. Damaged input is tolerated: a ragged tail is dropped and bad
     * padding is left in place.
     */
    fun aesDecryptWithIv(key: ByteArray, data: ByteArray): ByteArray {
        if (data.size < 32) return ByteArray(0) // IV plus at least one block
        val body = (data.size - 16) / 16 * 16
        val plain = aesCbc(false, key, data.copyOfRange(0, 16), data.copyOfRange(16, 16 + body))
        val pad = plain.last().toInt() and 0xFF
        if (pad in 1..16 && pad <= plain.size && (plain.size - pad until plain.size).all { (plain[it].toInt() and 0xFF) == pad }) {
            return plain.copyOf(plain.size - pad)
        }
        return plain
    }

    private inline fun <T> platform(block: () -> T): T = try {
        block()
    } catch (e: GeneralSecurityException) {
        throw PdfException(PdfException.Code.UNSUPPORTED, "cryptography not available: $e", e)
    }
}
