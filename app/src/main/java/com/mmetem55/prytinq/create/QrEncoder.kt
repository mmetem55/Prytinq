package com.mmetem55.prytinq.create

/** Error-correction level of a QR Code symbol. [formatBits] is the 2-bit code stored in the format information. */
enum class QrEcc(val formatBits: Int) { LOW(1), MEDIUM(0), QUARTILE(3), HIGH(2) }

/**
 * A QR Code (model 2) symbol, versions 1-40, numeric / alphanumeric / byte (UTF-8) modes, all four error-correction levels and the eight masks. Pure
 * Kotlin so the same code runs on the host in unit tests.
 */
class QrCode private constructor(
    val version: Int,
    val ecc: QrEcc,
    val mask: Int,
    private val modules: BooleanArray,
) {
    val size: Int = version * 4 + 17

    /** True for a dark module; false outside the symbol. */
    fun isDark(x: Int, y: Int): Boolean = x in 0 until size && y in 0 until size && modules[y * size + x]

    companion object {
        const val MIN_VERSION = 1
        const val MAX_VERSION = 40

        /** Encodes [text]: numeric mode for digits only, alphanumeric mode for 0-9 A-Z and " $%*+-./:", else UTF-8 bytes. */
        fun encodeText(text: String, ecc: QrEcc = QrEcc.MEDIUM, boostEcc: Boolean = true, forceMask: Int = -1, minVersion: Int = MIN_VERSION): QrCode {
            val seg = when {
                text.isNotEmpty() && text.all { it in '0'..'9' } -> Segment.numeric(text)
                text.isNotEmpty() && text.all { ALNUM.indexOf(it) >= 0 } -> Segment.alphanumeric(text)
                else -> Segment.bytes(text.toByteArray(Charsets.UTF_8))
            }
            return encodeSegment(seg, ecc, boostEcc, forceMask, minVersion)
        }

        fun encodeBytes(data: ByteArray, ecc: QrEcc = QrEcc.MEDIUM, boostEcc: Boolean = true, forceMask: Int = -1): QrCode =
            encodeSegment(Segment.bytes(data), ecc, boostEcc, forceMask, MIN_VERSION)

        /** True when [text] fits a version-40 symbol at [ecc]. */
        fun fits(text: String, ecc: QrEcc): Boolean = runCatching { encodeText(text, ecc, false) }.isSuccess

        // ---- segments -----------------------------------------------------------------------

        private const val ALNUM = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"

        private class Segment(val mode: Int, val charCount: Int, val bits: BitBuffer) {
            companion object {
                fun numeric(s: String): Segment {
                    val b = BitBuffer()
                    var i = 0
                    while (i < s.length) {
                        val n = minOf(3, s.length - i)
                        b.append(s.substring(i, i + n).toInt(), n * 3 + 1)
                        i += n
                    }
                    return Segment(0x1, s.length, b)
                }

                fun alphanumeric(s: String): Segment {
                    val b = BitBuffer()
                    var i = 0
                    while (i + 1 < s.length) {
                        b.append(ALNUM.indexOf(s[i]) * 45 + ALNUM.indexOf(s[i + 1]), 11)
                        i += 2
                    }
                    if (i < s.length) b.append(ALNUM.indexOf(s[i]), 6)
                    return Segment(0x2, s.length, b)
                }

                fun bytes(d: ByteArray): Segment {
                    val b = BitBuffer()
                    for (x in d) b.append(x.toInt() and 0xFF, 8)
                    return Segment(0x4, d.size, b)
                }
            }

            fun countBits(version: Int): Int {
                val tier = if (version <= 9) 0 else if (version <= 26) 1 else 2
                return when (mode) {
                    0x1 -> intArrayOf(10, 12, 14)[tier]
                    0x2 -> intArrayOf(9, 11, 13)[tier]
                    else -> intArrayOf(8, 16, 16)[tier]
                }
            }
        }

        private class BitBuffer {
            private var data = ByteArray(64)
            var length = 0
                private set

            fun append(value: Int, len: Int) {
                for (i in len - 1 downTo 0) {
                    if ((length ushr 3) >= data.size) data = data.copyOf(data.size * 2)
                    if (((value ushr i) and 1) != 0) data[length ushr 3] = (data[length ushr 3].toInt() or (0x80 ushr (length and 7))).toByte()
                    length++
                }
            }

            fun appendAll(o: BitBuffer) {
                for (i in 0 until o.length) append(o.bit(i), 1)
            }

            fun bit(i: Int): Int = (data[i ushr 3].toInt() ushr (7 - (i and 7))) and 1

            fun toBytes(): ByteArray = data.copyOf((length + 7) / 8)
        }

        // ---- tables (ISO 18004 table 9) ------------------------------------------------------

        // Index [ecc ordinal in LOW, MEDIUM, QUARTILE, HIGH order][version]; version 0 is unused.
        private val ECC_PER_BLOCK = arrayOf(
            intArrayOf(-1, 7, 10, 15, 20, 26, 18, 20, 24, 30, 18, 20, 24, 26, 30, 22, 24, 28, 30, 28, 28, 28, 28, 30, 30, 26, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30),
            intArrayOf(-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26, 26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28),
            intArrayOf(-1, 13, 22, 18, 26, 18, 24, 18, 22, 20, 24, 28, 26, 24, 20, 30, 24, 28, 28, 26, 30, 28, 30, 30, 30, 30, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30),
            intArrayOf(-1, 17, 28, 22, 16, 22, 28, 26, 26, 24, 28, 24, 28, 22, 24, 24, 30, 28, 28, 26, 28, 30, 24, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30),
        )
        private val NUM_BLOCKS = arrayOf(
            intArrayOf(-1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 4, 4, 4, 4, 4, 6, 6, 6, 6, 7, 8, 8, 9, 9, 10, 12, 12, 12, 13, 14, 15, 16, 17, 18, 19, 19, 20, 21, 22, 24, 25),
            intArrayOf(-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16, 17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31, 33, 35, 37, 38, 40, 43, 45, 47, 49),
            intArrayOf(-1, 1, 1, 2, 2, 4, 4, 6, 6, 8, 8, 8, 10, 12, 16, 12, 17, 16, 18, 21, 20, 23, 23, 25, 27, 29, 34, 34, 35, 38, 40, 43, 45, 48, 51, 53, 56, 59, 62, 65, 68),
            intArrayOf(-1, 1, 1, 2, 4, 4, 4, 5, 6, 8, 8, 11, 11, 16, 16, 18, 16, 19, 21, 25, 25, 25, 34, 30, 32, 35, 37, 40, 42, 45, 48, 51, 54, 57, 60, 63, 66, 70, 74, 77, 81),
        )

        private fun rawModules(ver: Int): Int {
            var r = (16 * ver + 128) * ver + 64
            if (ver >= 2) {
                val n = ver / 7 + 2
                r -= (25 * n - 10) * n - 55
                if (ver >= 7) r -= 36
            }
            return r
        }

        private fun dataCodewords(ver: Int, ecc: QrEcc): Int =
            rawModules(ver) / 8 - ECC_PER_BLOCK[ecc.ordinal][ver] * NUM_BLOCKS[ecc.ordinal][ver]

        /** Number of data codewords of [ver] at [ecc]; exposed for tests. */
        fun capacityCodewords(ver: Int, ecc: QrEcc): Int = dataCodewords(ver, ecc)

        // ---- encoding ------------------------------------------------------------------------

        private fun encodeSegment(seg: Segment, eccIn: QrEcc, boost: Boolean, forceMask: Int, minVersion: Int): QrCode {
            var version = minVersion.coerceIn(MIN_VERSION, MAX_VERSION)
            while (true) {
                val cap = dataCodewords(version, eccIn) * 8
                val used = 4 + seg.countBits(version) + seg.bits.length
                val countFits = seg.charCount < (1 shl seg.countBits(version))
                if (countFits && used <= cap) break
                if (version >= MAX_VERSION) throw IllegalArgumentException("Data too long for a QR Code")
                version++
            }
            var ecc = eccIn
            if (boost) for (candidate in arrayOf(QrEcc.MEDIUM, QrEcc.QUARTILE, QrEcc.HIGH)) {
                if (candidate.ordinal > ecc.ordinal && 4 + seg.countBits(version) + seg.bits.length <= dataCodewords(version, candidate) * 8) ecc = candidate
            }

            val bb = BitBuffer()
            bb.append(seg.mode, 4)
            bb.append(seg.charCount, seg.countBits(version))
            bb.appendAll(seg.bits)
            val capBits = dataCodewords(version, ecc) * 8
            bb.append(0, minOf(4, capBits - bb.length))
            bb.append(0, (8 - bb.length % 8) % 8)
            var pad = 0xEC
            while (bb.length < capBits) { bb.append(pad, 8); pad = pad xor (0xEC xor 0x11) }

            val all = interleave(bb.toBytes(), version, ecc)
            return build(version, ecc, all, forceMask)
        }

        private fun interleave(data: ByteArray, ver: Int, ecc: QrEcc): ByteArray {
            val numBlocks = NUM_BLOCKS[ecc.ordinal][ver]
            val eccLen = ECC_PER_BLOCK[ecc.ordinal][ver]
            val raw = rawModules(ver) / 8
            val numShort = numBlocks - raw % numBlocks
            val shortLen = raw / numBlocks
            val div = rsDivisor(eccLen)
            val dataBlocks = ArrayList<ByteArray>()
            val eccBlocks = ArrayList<ByteArray>()
            var k = 0
            for (i in 0 until numBlocks) {
                val len = shortLen - eccLen + (if (i < numShort) 0 else 1)
                val d = data.copyOfRange(k, k + len)
                k += len
                dataBlocks.add(d)
                eccBlocks.add(rsRemainder(d, div))
            }
            val out = ByteArray(raw)
            var o = 0
            for (i in 0 until shortLen - eccLen + 1) for (b in dataBlocks) if (i < b.size) out[o++] = b[i]
            for (i in 0 until eccLen) for (b in eccBlocks) out[o++] = b[i]
            check(o == raw)
            return out
        }

        private fun gfMul(x: Int, y: Int): Int {
            var z = 0
            for (i in 7 downTo 0) {
                z = (z shl 1) xor ((z ushr 7) * 0x11D)
                z = z xor (((y ushr i) and 1) * x)
            }
            return z
        }

        private fun rsDivisor(degree: Int): ByteArray {
            val r = ByteArray(degree)
            r[degree - 1] = 1
            var root = 1
            for (i in 0 until degree) {
                for (j in 0 until degree) {
                    r[j] = gfMul(r[j].toInt() and 0xFF, root).toByte()
                    if (j + 1 < degree) r[j] = (r[j].toInt() xor r[j + 1].toInt()).toByte()
                }
                root = gfMul(root, 0x02)
            }
            return r
        }

        private fun rsRemainder(data: ByteArray, div: ByteArray): ByteArray {
            val r = ByteArray(div.size)
            for (b in data) {
                val f = (b.toInt() xor r[0].toInt()) and 0xFF
                System.arraycopy(r, 1, r, 0, r.size - 1)
                r[r.size - 1] = 0
                for (i in r.indices) r[i] = (r[i].toInt() xor gfMul(div[i].toInt() and 0xFF, f)).toByte()
            }
            return r
        }

        // ---- matrix --------------------------------------------------------------------------

        private fun alignPositions(ver: Int): IntArray {
            if (ver == 1) return IntArray(0)
            val n = ver / 7 + 2
            val step = if (ver == 32) 26 else (ver * 4 + n * 2 + 1) / (n * 2 - 2) * 2
            val r = IntArray(n)
            r[0] = 6
            var pos = ver * 4 + 17 - 7
            for (i in n - 1 downTo 1) { r[i] = pos; pos -= step }
            return r
        }

        private class Grid(val size: Int) {
            val dark = BooleanArray(size * size)
            val fn = BooleanArray(size * size)
            fun setFn(x: Int, y: Int, v: Boolean) { if (x in 0 until size && y in 0 until size) { dark[y * size + x] = v; fn[y * size + x] = true } }
        }

        private fun bitAt(v: Int, i: Int) = ((v ushr i) and 1) != 0

        private fun build(ver: Int, ecc: QrEcc, codewords: ByteArray, forceMask: Int): QrCode {
            val size = ver * 4 + 17
            val g = Grid(size)
            for (i in 0 until size) { g.setFn(6, i, i % 2 == 0); g.setFn(i, 6, i % 2 == 0) }
            for ((cx, cy) in listOf(3 to 3, size - 4 to 3, 3 to size - 4)) {
                for (dy in -4..4) for (dx in -4..4) {
                    val d = maxOf(Math.abs(dx), Math.abs(dy))
                    g.setFn(cx + dx, cy + dy, d != 2 && d != 4)
                }
            }
            val ap = alignPositions(ver)
            for (i in ap.indices) for (j in ap.indices) {
                if ((i == 0 && j == 0) || (i == 0 && j == ap.size - 1) || (i == ap.size - 1 && j == 0)) continue
                for (dy in -2..2) for (dx in -2..2) g.setFn(ap[i] + dx, ap[j] + dy, maxOf(Math.abs(dx), Math.abs(dy)) != 1)
            }
            drawFormat(g, ecc, 0)   // reserve the area
            if (ver >= 7) {
                var rem = ver
                for (i in 0 until 12) rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25)
                val bits = (ver shl 12) or rem
                for (i in 0 until 18) {
                    val c = bitAt(bits, i)
                    val a = size - 11 + i % 3
                    val b = i / 3
                    g.setFn(a, b, c); g.setFn(b, a, c)
                }
            }
            // zig-zag data placement
            var bitIdx = 0
            var right = size - 1
            while (right >= 1) {
                if (right == 6) right = 5
                for (vert in 0 until size) for (j in 0..1) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (!g.fn[y * size + x] && bitIdx < codewords.size * 8) {
                        g.dark[y * size + x] = bitAt(codewords[bitIdx ushr 3].toInt(), 7 - (bitIdx and 7))
                        bitIdx++
                    }
                }
                right -= 2
            }

            var bestMask = forceMask
            if (bestMask < 0) {
                var minPenalty = Int.MAX_VALUE
                for (m in 0 until 8) {
                    applyMask(g, m)
                    drawFormat(g, ecc, m)
                    val p = penalty(g)
                    if (p < minPenalty) { minPenalty = p; bestMask = m }
                    applyMask(g, m)   // undo (xor)
                }
            }
            applyMask(g, bestMask)
            drawFormat(g, ecc, bestMask)
            return QrCode(ver, ecc, bestMask, g.dark)
        }

        private fun drawFormat(g: Grid, ecc: QrEcc, mask: Int) {
            val size = g.size
            val data = (ecc.formatBits shl 3) or mask
            var rem = data
            for (i in 0 until 10) rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
            val bits = ((data shl 10) or rem) xor 0x5412
            for (i in 0..5) g.setFn(8, i, bitAt(bits, i))
            g.setFn(8, 7, bitAt(bits, 6)); g.setFn(8, 8, bitAt(bits, 7)); g.setFn(7, 8, bitAt(bits, 8))
            for (i in 9..14) g.setFn(14 - i, 8, bitAt(bits, i))
            for (i in 0..7) g.setFn(size - 1 - i, 8, bitAt(bits, i))
            for (i in 8..14) g.setFn(8, size - 15 + i, bitAt(bits, i))
            g.setFn(8, size - 8, true)
        }

        private fun applyMask(g: Grid, mask: Int) {
            val size = g.size
            for (y in 0 until size) for (x in 0 until size) {
                val inv = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (x / 3 + y / 2) % 2 == 0
                    5 -> x * y % 2 + x * y % 3 == 0
                    6 -> (x * y % 2 + x * y % 3) % 2 == 0
                    else -> ((x + y) % 2 + x * y % 3) % 2 == 0
                }
                if (inv && !g.fn[y * size + x]) g.dark[y * size + x] = !g.dark[y * size + x]
            }
        }

        private fun penalty(g: Grid): Int {
            val n = g.size
            val d = g.dark
            var score = 0
            // rule 1: runs of 5+ in rows and columns
            for (line in 0 until n) for (vertical in 0..1) {
                var run = 1
                for (i in 1 until n) {
                    val a = if (vertical == 0) d[line * n + i] else d[i * n + line]
                    val b = if (vertical == 0) d[line * n + i - 1] else d[(i - 1) * n + line]
                    if (a == b) { run++; if (run == 5) score += 3 else if (run > 5) score++ } else run = 1
                }
            }
            // rule 2: 2x2 blocks
            for (y in 0 until n - 1) for (x in 0 until n - 1) {
                val c = d[y * n + x]
                if (c == d[y * n + x + 1] && c == d[(y + 1) * n + x] && c == d[(y + 1) * n + x + 1]) score += 3
            }
            // rule 3: finder-like 1:1:3:1:1 with four light modules on a side
            val p1 = booleanArrayOf(true, false, true, true, true, false, true, false, false, false, false)
            val p2 = booleanArrayOf(false, false, false, false, true, false, true, true, true, false, true)
            for (line in 0 until n) for (vertical in 0..1) for (s in 0..n - 11) {
                var m1 = true; var m2 = true
                for (k in 0 until 11) {
                    val v = if (vertical == 0) d[line * n + s + k] else d[(s + k) * n + line]
                    if (v != p1[k]) m1 = false
                    if (v != p2[k]) m2 = false
                    if (!m1 && !m2) break
                }
                if (m1) score += 40
                if (m2) score += 40
            }
            // rule 4: dark/light balance
            var dark = 0
            for (v in d) if (v) dark++
            val total = n * n
            val k = (Math.abs(dark * 20 - total * 10) + total - 1) / total - 1
            score += k * 10
            return score
        }
    }
}
