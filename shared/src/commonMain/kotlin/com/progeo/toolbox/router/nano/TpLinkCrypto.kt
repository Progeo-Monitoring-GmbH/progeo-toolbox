package com.progeo.toolbox.router.nano

/**
 * The cryptography of TP-Link's "GDPR" web login (TL-WR802N V4 and relatives), in plain Kotlin
 * so Android and iOS behave the same: MD5 for the credentials hash, AES-128-CBC/PKCS#7 for the
 * request bodies and the router's raw (unpadded) 512-bit RSA for the signature. None of this is
 * strong - it is what the router speaks, not a choice.
 */
internal object TpLinkCrypto {
    fun md5Hex(text: String): String = Md5.digest(text.encodeToByteArray()).toHex()

    /** AES-128-CBC with PKCS#7 padding. */
    fun aesCbcEncrypt(key: ByteArray, iv: ByteArray, plain: ByteArray): ByteArray {
        val aes = Aes128(key)
        val pad = 16 - plain.size % 16
        val data = plain + ByteArray(pad) { pad.toByte() }
        var prev = iv.copyOf()
        for (off in data.indices step 16) {
            for (i in 0 until 16) data[off + i] = (data[off + i].toInt() xor prev[i].toInt()).toByte()
            aes.encryptBlock(data, off)
            prev = data.copyOfRange(off, off + 16)
        }
        return data
    }

    /** Reverses [aesCbcEncrypt]; [IllegalArgumentException] on bad length or padding. */
    fun aesCbcDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
        require(data.isNotEmpty() && data.size % 16 == 0) { "AES data length ${data.size}" }
        val aes = Aes128(key)
        val out = data.copyOf()
        var prev = iv.copyOf()
        for (off in out.indices step 16) {
            val cipherBlock = out.copyOfRange(off, off + 16)
            aes.decryptBlock(out, off)
            for (i in 0 until 16) out[off + i] = (out[off + i].toInt() xor prev[i].toInt()).toByte()
            prev = cipherBlock
        }
        val pad = out.last().toInt() and 0xff
        require(pad in 1..16 && (out.size - pad until out.size).all { (out[it].toInt() and 0xff) == pad }) { "AES padding" }
        return out.copyOf(out.size - pad)
    }

    /**
     * The router's RSA: the UTF-8 [text] cut into key-sized chunks, each zero-padded on the right
     * (no PKCS#1), raised to [eHex] modulo [nHex]; the results as fixed-width hex, concatenated.
     */
    fun rsaNoPadding(text: String, nHex: String, eHex: String): String {
        val n = BigNat.fromHex(nHex)
        val e = BigNat.fromHex(eHex)
        val size = (nHex.trimStart('0').length + 1) / 2
        val bytes = text.encodeToByteArray()
        val out = StringBuilder()
        var pos = 0
        while (pos < bytes.size) {
            val chunk = ByteArray(size)
            bytes.copyInto(chunk, 0, pos, minOf(pos + size, bytes.size))
            out.append(BigNat.fromBytes(chunk).modPow(e, n).toHex().padStart(size * 2, '0'))
            pos += size
        }
        return out.toString()
    }

    fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}

/** MD5 (RFC 1321). */
private object Md5 {
    private val S = intArrayOf(
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
        5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
        4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
        6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    )
    private val K = IntArray(64) { i ->
        (kotlin.math.abs(kotlin.math.sin((i + 1).toDouble())) * 4294967296.0).toLong().toInt()
    }

    fun digest(message: ByteArray): ByteArray {
        val bitLen = message.size.toLong() * 8
        val padLen = ((56 - (message.size + 1) % 64) + 64) % 64
        val data = message + byteArrayOf(0x80.toByte()) + ByteArray(padLen) + ByteArray(8) { (bitLen ushr (8 * it)).toByte() }
        var a0 = 0x67452301
        var b0 = 0xefcdab89.toInt()
        var c0 = 0x98badcfe.toInt()
        var d0 = 0x10325476
        val m = IntArray(16)
        for (off in data.indices step 64) {
            for (i in 0 until 16) {
                val p = off + i * 4
                m[i] = (data[p].toInt() and 0xff) or ((data[p + 1].toInt() and 0xff) shl 8) or
                    ((data[p + 2].toInt() and 0xff) shl 16) or ((data[p + 3].toInt() and 0xff) shl 24)
            }
            var a = a0
            var b = b0
            var c = c0
            var d = d0
            for (i in 0 until 64) {
                val f: Int
                val g: Int
                when (i / 16) {
                    0 -> { f = (b and c) or (b.inv() and d); g = i }
                    1 -> { f = (d and b) or (d.inv() and c); g = (5 * i + 1) % 16 }
                    2 -> { f = b xor c xor d; g = (3 * i + 5) % 16 }
                    else -> { f = c xor (b or d.inv()); g = (7 * i) % 16 }
                }
                val t = d
                d = c
                c = b
                b += (a + f + K[i] + m[g]).rotateLeft(S[i])
                a = t
            }
            a0 += a
            b0 += b
            c0 += c
            d0 += d
        }
        return intArrayOf(a0, b0, c0, d0).flatMap { v -> (0 until 4).map { (v ushr (8 * it)).toByte() } }.toByteArray()
    }
}

/** AES with a 128-bit key (FIPS 197), one block at a time. */
private class Aes128(key: ByteArray) {
    private val w = IntArray(44)

    init {
        require(key.size == 16) { "AES-128 needs a 16-byte key" }
        for (i in 0 until 4) w[i] = word(key, i * 4)
        var rcon = 1
        for (i in 4 until 44) {
            var t = w[i - 1]
            if (i % 4 == 0) {
                t = subWord(t.rotateLeft(8)) xor (rcon shl 24)
                rcon = xtime(rcon)
            }
            w[i] = w[i - 4] xor t
        }
    }

    fun encryptBlock(b: ByteArray, off: Int) {
        val s = IntArray(16) { b[off + it].toInt() and 0xff }
        addRoundKey(s, 0)
        for (round in 1..10) {
            for (i in 0 until 16) s[i] = SBOX[s[i]]
            shiftRows(s)
            if (round != 10) mixColumns(s)
            addRoundKey(s, round)
        }
        for (i in 0 until 16) b[off + i] = s[i].toByte()
    }

    fun decryptBlock(b: ByteArray, off: Int) {
        val s = IntArray(16) { b[off + it].toInt() and 0xff }
        addRoundKey(s, 10)
        for (round in 9 downTo 0) {
            invShiftRows(s)
            for (i in 0 until 16) s[i] = INV_SBOX[s[i]]
            addRoundKey(s, round)
            if (round != 0) invMixColumns(s)
        }
        for (i in 0 until 16) b[off + i] = s[i].toByte()
    }

    private fun addRoundKey(s: IntArray, round: Int) {
        for (c in 0 until 4) {
            val k = w[round * 4 + c]
            for (r in 0 until 4) s[c * 4 + r] = s[c * 4 + r] xor ((k ushr (24 - 8 * r)) and 0xff)
        }
    }

    private fun shiftRows(s: IntArray) {
        val t = s.copyOf()
        for (c in 0 until 4) for (r in 0 until 4) s[c * 4 + r] = t[((c + r) % 4) * 4 + r]
    }

    private fun invShiftRows(s: IntArray) {
        val t = s.copyOf()
        for (c in 0 until 4) for (r in 0 until 4) s[((c + r) % 4) * 4 + r] = t[c * 4 + r]
    }

    private fun mixColumns(s: IntArray) {
        for (c in 0 until 4) {
            val a0 = s[c * 4]
            val a1 = s[c * 4 + 1]
            val a2 = s[c * 4 + 2]
            val a3 = s[c * 4 + 3]
            s[c * 4] = mul(a0, 2) xor mul(a1, 3) xor a2 xor a3
            s[c * 4 + 1] = a0 xor mul(a1, 2) xor mul(a2, 3) xor a3
            s[c * 4 + 2] = a0 xor a1 xor mul(a2, 2) xor mul(a3, 3)
            s[c * 4 + 3] = mul(a0, 3) xor a1 xor a2 xor mul(a3, 2)
        }
    }

    private fun invMixColumns(s: IntArray) {
        for (c in 0 until 4) {
            val a0 = s[c * 4]
            val a1 = s[c * 4 + 1]
            val a2 = s[c * 4 + 2]
            val a3 = s[c * 4 + 3]
            s[c * 4] = mul(a0, 14) xor mul(a1, 11) xor mul(a2, 13) xor mul(a3, 9)
            s[c * 4 + 1] = mul(a0, 9) xor mul(a1, 14) xor mul(a2, 11) xor mul(a3, 13)
            s[c * 4 + 2] = mul(a0, 13) xor mul(a1, 9) xor mul(a2, 14) xor mul(a3, 11)
            s[c * 4 + 3] = mul(a0, 11) xor mul(a1, 13) xor mul(a2, 9) xor mul(a3, 14)
        }
    }

    private companion object {
        val SBOX = IntArray(256)
        val INV_SBOX = IntArray(256)

        init {
            // The S-box from the multiplicative inverse in GF(2^8) and the affine transform.
            var p = 1
            var q = 1
            do {
                p = p xor (p shl 1) xor (if (p and 0x80 != 0) 0x1b else 0)
                p = p and 0xff
                q = (q xor (q shl 1)) and 0xff
                q = (q xor (q shl 2)) and 0xff
                q = (q xor (q shl 4)) and 0xff
                if (q and 0x80 != 0) q = q xor 0x09
                val x = q xor rotl8(q, 1) xor rotl8(q, 2) xor rotl8(q, 3) xor rotl8(q, 4)
                SBOX[p] = (x xor 0x63) and 0xff
            } while (p != 1)
            SBOX[0] = 0x63
            for (i in 0 until 256) INV_SBOX[SBOX[i]] = i
        }

        fun rotl8(x: Int, n: Int) = ((x shl n) or (x ushr (8 - n))) and 0xff

        fun xtime(x: Int) = ((x shl 1) xor (if (x and 0x80 != 0) 0x1b else 0)) and 0xff

        fun mul(a: Int, b: Int): Int {
            var x = a
            var y = b
            var r = 0
            while (y != 0) {
                if (y and 1 != 0) r = r xor x
                x = xtime(x)
                y = y ushr 1
            }
            return r
        }

        fun word(b: ByteArray, off: Int) = ((b[off].toInt() and 0xff) shl 24) or ((b[off + 1].toInt() and 0xff) shl 16) or
            ((b[off + 2].toInt() and 0xff) shl 8) or (b[off + 3].toInt() and 0xff)

        fun subWord(w: Int) = (SBOX[(w ushr 24) and 0xff] shl 24) or (SBOX[(w ushr 16) and 0xff] shl 16) or
            (SBOX[(w ushr 8) and 0xff] shl 8) or SBOX[w and 0xff]
    }
}

/** A minimal unsigned big integer for [TpLinkCrypto.rsaNoPadding]: 32-bit limbs, least significant first. */
internal class BigNat private constructor(private val limbs: IntArray) {
    private val size: Int get() = limbs.indexOfLast { it != 0 } + 1

    private fun bitLength(): Int {
        val s = size
        return if (s == 0) 0 else (s - 1) * 32 + (32 - limbs[s - 1].countLeadingZeroBits())
    }

    private fun testBit(i: Int): Boolean = i / 32 < limbs.size && (limbs[i / 32] ushr (i % 32)) and 1 == 1

    private fun times(o: BigNat): BigNat {
        val a = size
        val b = o.size
        val r = LongArray(a + b + 1)
        for (i in 0 until a) {
            var carry = 0L
            val x = limbs[i].toLong() and MASK
            for (j in 0 until b) {
                val t = r[i + j] + x * (o.limbs[j].toLong() and MASK) + carry
                r[i + j] = t and MASK
                carry = t ushr 32
            }
            var k = i + b
            while (carry != 0L) {
                val t = r[k] + carry
                r[k] = t and MASK
                carry = t ushr 32
                k++
            }
        }
        return BigNat(IntArray(r.size) { r[it].toInt() })
    }

    /** this mod [m], bit by bit (shift and subtract): slow but tiny, and 512-bit RSA needs only a few. */
    private fun mod(m: BigNat): BigNat {
        val words = m.size + 1
        val r = IntArray(words)
        for (i in bitLength() - 1 downTo 0) {
            // r = r * 2 + bit
            var carry = if (testBit(i)) 1 else 0
            for (k in 0 until words) {
                val v = r[k]
                r[k] = (v shl 1) or carry
                carry = v ushr 31
            }
            if (compare(r, m.limbs) >= 0) subtract(r, m.limbs)
        }
        return BigNat(r)
    }

    fun modPow(e: BigNat, m: BigNat): BigNat {
        var result = BigNat(intArrayOf(1)).mod(m)
        val base = mod(m)
        for (i in e.bitLength() - 1 downTo 0) {
            result = result.times(result).mod(m)
            if (e.testBit(i)) result = result.times(base).mod(m)
        }
        return result
    }

    fun toHex(): String {
        val s = size
        if (s == 0) return "0"
        val sb = StringBuilder()
        sb.append((limbs[s - 1].toLong() and MASK).toString(16))
        for (i in s - 2 downTo 0) sb.append((limbs[i].toLong() and MASK).toString(16).padStart(8, '0'))
        return sb.toString()
    }

    companion object {
        private const val MASK = 0xffffffffL

        fun fromHex(hex: String): BigNat {
            val h = hex.trimStart('0').ifEmpty { "0" }
            val n = (h.length + 7) / 8
            return BigNat(IntArray(n) { i -> h.substring(maxOf(0, h.length - 8 * (i + 1)), h.length - 8 * i).toLong(16).toInt() })
        }

        /** Big-endian bytes. */
        fun fromBytes(bytes: ByteArray): BigNat {
            val n = (bytes.size + 3) / 4
            return BigNat(IntArray(n) { i ->
                var v = 0
                for (k in 0 until 4) {
                    val idx = bytes.size - 1 - (i * 4 + k)
                    if (idx >= 0) v = v or ((bytes[idx].toInt() and 0xff) shl (8 * k))
                }
                v
            })
        }

        /** a <=> b as unsigned numbers of any limb count. */
        private fun compare(a: IntArray, b: IntArray): Int {
            for (i in maxOf(a.size, b.size) - 1 downTo 0) {
                val x = if (i < a.size) a[i].toLong() and MASK else 0L
                val y = if (i < b.size) b[i].toLong() and MASK else 0L
                if (x != y) return if (x > y) 1 else -1
            }
            return 0
        }

        /** a -= b in place (a >= b). */
        private fun subtract(a: IntArray, b: IntArray) {
            var borrow = 0L
            for (i in a.indices) {
                val t = (a[i].toLong() and MASK) - (if (i < b.size) b[i].toLong() and MASK else 0L) - borrow
                a[i] = t.toInt()
                borrow = if (t < 0) 1 else 0
            }
        }
    }
}
