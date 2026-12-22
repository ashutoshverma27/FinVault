package com.finvault.app.invest

/** Minimal zip reader (stored + deflate) so price files unzip the same way on every platform. */
object Zip {

    /** Bytes of the first entry whose name matches [accept], or null. */
    fun firstEntry(zip: ByteArray, maxBytes: Int = Int.MAX_VALUE, accept: (String) -> Boolean): ByteArray? {
        // Central directory has reliable sizes even when local headers use data descriptors.
        val eocd = (zip.size - 22 downTo maxOf(0, zip.size - 65_557)).firstOrNull { u32(zip, it) == 0x06054b50L }
            ?: return null
        var p = u32(zip, eocd + 16).toInt()
        repeat(u16(zip, eocd + 10)) {
            if (u32(zip, p) != 0x02014b50L) return null
            val method = u16(zip, p + 10)
            val compressed = u32(zip, p + 20).toInt()
            val size = u32(zip, p + 24).toInt()
            val nameLen = u16(zip, p + 28)
            val extraLen = u16(zip, p + 30)
            val commentLen = u16(zip, p + 32)
            val local = u32(zip, p + 42).toInt()
            val name = zip.copyOfRange(p + 46, p + 46 + nameLen).decodeToString()
            if (accept(name)) {
                require(size in 0..maxBytes && compressed in 0..zip.size)
                val start = local + 30 + u16(zip, local + 26) + u16(zip, local + 28)
                val data = zip.copyOfRange(start, start + compressed)
                return when (method) {
                    0 -> data.also { require(it.size <= maxBytes) }
                    8 -> Inflater(data, size, maxBytes).inflate()
                    else -> error("Unsupported zip compression $method")
                }
            }
            p += 46 + nameLen + extraLen + commentLen
        }
        return null
    }

    private fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8)
    private fun u32(b: ByteArray, i: Int) = u16(b, i).toLong() or (u16(b, i + 2).toLong() shl 16)
}

/** Raw DEFLATE (RFC 1951) decoder. */
internal class Inflater(private val input: ByteArray, sizeHint: Int, private val maxBytes: Int = Int.MAX_VALUE) {
    private var pos = 0
    private var bitBuf = 0
    private var bitCnt = 0
    private var out = ByteArray(maxOf(sizeHint, 1024))
    private var outLen = 0

    fun inflate(): ByteArray {
        do {
            val last = bits(1)
            when (bits(2)) {
                0 -> stored()
                1 -> block(FIXED_LIT, FIXED_DIST)
                2 -> dynamic()
                else -> error("Bad deflate block")
            }
        } while (last == 0)
        return out.copyOf(outLen)
    }

    private fun bits(n: Int): Int {
        while (bitCnt < n) {
            check(pos < input.size) { "Truncated deflate data" }
            bitBuf = bitBuf or ((input[pos++].toInt() and 0xff) shl bitCnt)
            bitCnt += 8
        }
        val v = bitBuf and ((1 shl n) - 1)
        bitBuf = bitBuf ushr n
        bitCnt -= n
        return v
    }

    private fun put(b: Byte) {
        require(outLen < maxBytes)
        if (outLen == out.size) out = out.copyOf(out.size * 2)
        out[outLen++] = b
    }

    private fun stored() {
        bitBuf = 0; bitCnt = 0
        val len = (input[pos].toInt() and 0xff) or ((input[pos + 1].toInt() and 0xff) shl 8)
        pos += 4
        repeat(len) { put(input[pos++]) }
    }

    private class Huffman(lengths: IntArray) {
        val counts = IntArray(16)
        val symbols = IntArray(lengths.size)

        init {
            lengths.forEach { counts[it]++ }
            counts[0] = 0
            val offs = IntArray(16)
            for (i in 1 until 16) offs[i] = offs[i - 1] + counts[i - 1]
            lengths.forEachIndexed { sym, len -> if (len != 0) symbols[offs[len]++] = sym }
        }
    }

    private fun decode(h: Huffman): Int {
        var code = 0; var first = 0; var index = 0
        for (len in 1 until 16) {
            code = code or bits(1)
            val count = h.counts[len]
            if (code - count < first) return h.symbols[index + (code - first)]
            index += count; first += count
            first = first shl 1; code = code shl 1
        }
        error("Bad Huffman code")
    }

    private fun block(lit: Huffman, dist: Huffman) {
        while (true) {
            val sym = decode(lit)
            when {
                sym < 256 -> put(sym.toByte())
                sym == 256 -> return
                else -> {
                    val li = sym - 257
                    val len = LEN_BASE[li] + bits(LEN_EXTRA[li])
                    val di = decode(dist)
                    val d = DIST_BASE[di] + bits(DIST_EXTRA[di])
                    check(d <= outLen) { "Bad deflate distance" }
                    repeat(len) { put(out[outLen - d]) }
                }
            }
        }
    }

    private fun dynamic() {
        val hlit = bits(5) + 257
        val hdist = bits(5) + 1
        val hclen = bits(4) + 4
        val clens = IntArray(19)
        for (i in 0 until hclen) clens[CL_ORDER[i]] = bits(3)
        val cl = Huffman(clens)
        val lengths = IntArray(hlit + hdist)
        var i = 0
        while (i < hlit + hdist) {
            when (val sym = decode(cl)) {
                in 0..15 -> lengths[i++] = sym
                16 -> { val prev = lengths[i - 1]; repeat(3 + bits(2)) { lengths[i++] = prev } }
                17 -> repeat(3 + bits(3)) { lengths[i++] = 0 }
                else -> repeat(11 + bits(7)) { lengths[i++] = 0 }
            }
        }
        block(Huffman(lengths.copyOfRange(0, hlit)), Huffman(lengths.copyOfRange(hlit, hlit + hdist)))
    }

    private companion object {
        val CL_ORDER = intArrayOf(16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15)
        val LEN_BASE = intArrayOf(3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258)
        val LEN_EXTRA = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0)
        val DIST_BASE = intArrayOf(1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577)
        val DIST_EXTRA = intArrayOf(0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13)
        val FIXED_LIT = Huffman(IntArray(288) { when { it < 144 -> 8; it < 256 -> 9; it < 280 -> 7; else -> 8 } })
        val FIXED_DIST = Huffman(IntArray(30) { 5 })
    }
}
