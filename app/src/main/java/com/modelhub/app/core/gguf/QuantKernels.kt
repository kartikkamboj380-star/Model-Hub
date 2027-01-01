package com.modelhub.app.core.gguf

import java.nio.ByteBuffer

/** Thrown when a tensor uses a quantization format this build cannot decode. */
class UnsupportedQuantException(message: String) : Exception(message)

/**
 * ggml tensor types supported by [QuantKernels]. Ids match the ggml_type enum.
 * IQ-family and Q2_K/Q3_K types are intentionally not listed in v1: loading a
 * model that uses them produces a clear error instead of wrong results.
 */
enum class GgmlType(val id: Int, val blockSizeBytes: Int, val blockElements: Int, val displayName: String) {
    F32(0, 4, 1, "F32"),
    F16(1, 2, 1, "F16"),
    Q4_0(2, 18, 32, "Q4_0"),
    Q4_1(3, 20, 32, "Q4_1"),
    Q5_0(6, 22, 32, "Q5_0"),
    Q5_1(7, 24, 32, "Q5_1"),
    Q8_0(8, 34, 32, "Q8_0"),
    Q4_K(12, 144, 256, "Q4_K"),
    Q5_K(13, 176, 256, "Q5_K"),
    Q6_K(14, 210, 256, "Q6_K"),
    BF16(30, 2, 1, "BF16");

    companion object {
        fun fromId(id: Int): GgmlType? = entries.firstOrNull { it.id == id }

        /** Human-readable name for any ggml type id (for error messages). */
        fun nameForId(id: Int): String = fromId(id)?.displayName ?: when (id) {
            4 -> "Q4_2"; 5 -> "Q4_3"; 9 -> "Q8_1"; 10 -> "Q2_K"; 11 -> "Q3_K"
            16 -> "IQ2_XXS"; 17 -> "IQ2_XS"; 18 -> "IQ3_XXS"; 19 -> "IQ1_S"
            20 -> "IQ4_NL"; 21 -> "IQ3_S"; 22 -> "IQ2_S"; 23 -> "IQ4_XS"
            24 -> "I8"; 25 -> "I16"; 26 -> "I32"; 27 -> "I64"; 28 -> "F64"
            29 -> "IQ1_M"; 31 -> "TQ1_0"; 32 -> "TQ2_0"; 33 -> "MXFP4"
            else -> "type#$id"
        }

        val supportedNames: String get() = entries.joinToString(", ") { it.displayName }
    }
}

/**
 * Dequantizing dot-product kernels following the ggml block layouts
 * (see ggml/src/ggml-quants.c in llama.cpp). Buffers are little-endian and
 * accessed with absolute gets; `rowOffset` is the byte offset of the row
 * inside the buffer, `x` is the activation vector.
 */
object QuantKernels {

    fun halfToFloat(h: Int): Float {
        val sign = (h shr 15) and 1
        var exp = (h shr 10) and 0x1F
        var frac = h and 0x3FF
        if (exp == 0x1F) {
            // Inf / NaN
            return java.lang.Float.intBitsToFloat((sign shl 31) or (0xFF shl 23) or (frac shl 13))
        }
        if (exp == 0) {
            if (frac == 0) return if (sign == 1) -0.0f else 0.0f
            // Subnormal: normalize.
            exp = 1
            var f = frac
            while ((f and 0x400) == 0) {
                f = f shl 1
                exp--
            }
            frac = f and 0x3FF
        }
        return java.lang.Float.intBitsToFloat((sign shl 31) or ((exp + 112) shl 23) or (frac shl 13))
    }

    private fun halfAt(buf: ByteBuffer, pos: Int): Float =
        halfToFloat(buf.getShort(pos).toInt() and 0xFFFF)

    /** Reads one 6-bit (scale, min) pair of a K-quant super-block, j in 0..7. Layout per ggml get_scale_min_k4. */
    private fun scaleMinK4(buf: ByteBuffer, scalesOffset: Int, j: Int): Pair<Int, Int> {
        return if (j < 4) {
            val sc = buf.get(scalesOffset + j).toInt() and 0x3F
            val m = buf.get(scalesOffset + j + 4).toInt() and 0x3F
            sc to m
        } else {
            val b0 = buf.get(scalesOffset + j + 4).toInt() and 0xFF
            val b1 = buf.get(scalesOffset + j - 4).toInt() and 0xFF
            val b2 = buf.get(scalesOffset + j).toInt() and 0xFF
            val sc = (b0 and 0xF) or ((b1 shr 6) shl 4)
            val m = (b0 shr 4) or ((b2 shr 6) shl 4)
            sc to m
        }
    }

    /**
     * Dot product of one weight row (dequantized on the fly) with activation
     * vector slice x[xOffset .. xOffset+n).
     */
    fun dot(buf: ByteBuffer, rowOffset: Int, type: GgmlType, x: FloatArray, xOffset: Int, n: Int): Float {
        return when (type) {
            GgmlType.F32 -> {
                var s = 0f
                var p = rowOffset
                for (i in 0 until n) {
                    s += buf.getFloat(p) * x[xOffset + i]
                    p += 4
                }
                s
            }
            GgmlType.F16 -> {
                var s = 0f
                var p = rowOffset
                for (i in 0 until n) {
                    s += halfAt(buf, p) * x[xOffset + i]
                    p += 2
                }
                s
            }
            GgmlType.BF16 -> {
                var s = 0f
                var p = rowOffset
                for (i in 0 until n) {
                    val bits = (buf.getShort(p).toInt() and 0xFFFF) shl 16
                    s += java.lang.Float.intBitsToFloat(bits) * x[xOffset + i]
                    p += 2
                }
                s
            }
            GgmlType.Q8_0 -> {
                var s = 0f
                var p = rowOffset
                var i = 0
                while (i < n) {
                    val d = halfAt(buf, p)
                    var acc = 0f
                    for (j in 0 until 32) {
                        acc += (buf.get(p + 2 + j).toInt()) * x[xOffset + i + j]
                    }
                    s += acc * d
                    p += 34
                    i += 32
                }
                s
            }
            GgmlType.Q4_0 -> {
                var s = 0f
                var p = rowOffset
                var i = 0
                while (i < n) {
                    val d = halfAt(buf, p)
                    var acc = 0f
                    for (j in 0 until 16) {
                        val byte = buf.get(p + 2 + j).toInt() and 0xFF
                        acc += ((byte and 0xF) - 8) * x[xOffset + i + j]
                        acc += (((byte shr 4) and 0xF) - 8) * x[xOffset + i + 16 + j]
                    }
                    s += acc * d
                    p += 18
                    i += 32
                }
                s
            }
            GgmlType.Q5_0 -> {
                var s = 0f
                var p = rowOffset
                var i = 0
                while (i < n) {
                    val d = halfAt(buf, p)
                    var acc = 0f
                    for (j in 0 until 16) {
                        val byte = buf.get(p + 2 + j).toInt() and 0xFF
                        val h0 = (buf.get(p + 18 + (j shr 3)).toInt() shr (j and 7)) and 1
                        val h1 = (buf.get(p + 18 + ((j + 16) shr 3)).toInt() shr ((j + 16) and 7)) and 1
                        acc += (((byte and 0xF) or (h0 shl 4)) - 16) * x[xOffset + i + j]
                        acc += ((((byte shr 4) and 0xF) or (h1 shl 4)) - 16) * x[xOffset + i + 16 + j]
                    }
                    s += acc * d
                    p += 22
                    i += 32
                }
                s
            }
            GgmlType.Q4_1 -> {
                var s = 0f
                var p = rowOffset
                var i = 0
                while (i < n) {
                    val d = halfAt(buf, p)
                    val m = halfAt(buf, p + 2)
                    var accQ = 0f
                    var accX = 0f
                    for (j in 0 until 16) {
                        val byte = buf.get(p + 4 + j).toInt() and 0xFF
                        accQ += (byte and 0xF) * x[xOffset + i + j]
                        accX += x[xOffset + i + j]
                        accQ += ((byte shr 4) and 0xF) * x[xOffset + i + 16 + j]
                        accX += x[xOffset + i + 16 + j]
                    }
                    s += d * accQ + m * accX
                    p += 20
                    i += 32
                }
                s
            }
            GgmlType.Q5_1 -> {
                var s = 0f
                var p = rowOffset
                var i = 0
                while (i < n) {
                    val d = halfAt(buf, p)
                    val m = halfAt(buf, p + 2)
                    var accQ = 0f
                    var accX = 0f
                    for (j in 0 until 16) {
                        val byte = buf.get(p + 4 + j).toInt() and 0xFF
                        val h0 = (buf.get(p + 20 + (j shr 3)).toInt() shr (j and 7)) and 1
                        val h1 = (buf.get(p + 20 + ((j + 16) shr 3)).toInt() shr ((j + 16) and 7)) and 1
                        val v0 = (byte and 0xF) or (h0 shl 4)
                        val v1 = ((byte shr 4) and 0xF) or (h1 shl 4)
                        accQ += v0 * x[xOffset + i + j] + v1 * x[xOffset + i + 16 + j]
                        accX += x[xOffset + i + j] + x[xOffset + i + 16 + j]
                    }
                    s += d * accQ + m * accX
                    p += 24
                    i += 32
                }
                s
            }
            GgmlType.Q4_K -> {
                var s = 0f
                var p = rowOffset
                var i = 0
                while (i < n) {
                    val d = halfAt(buf, p)
                    val dmin = halfAt(buf, p + 2)
                    val scalesOff = p + 4
                    val qsOff = p + 16
                    var acc = 0f
                    for (g in 0 until 4) {
                        for (sub in 0 until 2) {
                            val j = g * 2 + sub
                            val (sc, m) = scaleMinK4(buf, scalesOff, j)
                            val dd = d * sc
                            val mm = dmin * m
                            val xBase = xOffset + i + g * 64 + sub * 32
                            var accQ = 0f
                            var accX = 0f
                            for (l in 0 until 32) {
                                val byte = buf.get(qsOff + g * 32 + l).toInt() and 0xFF
                                val v = if (sub == 0) (byte and 0xF) else (byte shr 4)
                                accQ += v * x[xBase + l]
                                accX += x[xBase + l]
                            }
                            acc += dd * accQ - mm * accX
                        }
                    }
                    s += acc
                    p += 144
                    i += 256
                }
                s
            }
            GgmlType.Q5_K -> {
                var s = 0f
                var p = rowOffset
                var i = 0
                while (i < n) {
                    val d = halfAt(buf, p)
                    val dmin = halfAt(buf, p + 2)
                    val scalesOff = p + 4
                    val qhOff = p + 16
                    val qsOff = p + 48
                    var acc = 0f
                    for (g in 0 until 4) {
                        for (sub in 0 until 2) {
                            val j = g * 2 + sub
                            val (sc, m) = scaleMinK4(buf, scalesOff, j)
                            val dd = d * sc
                            val mm = dmin * m
                            val mask = 1 shl j
                            val xBase = xOffset + i + g * 64 + sub * 32
                            var accQ = 0f
                            var accX = 0f
                            for (l in 0 until 32) {
                                val byte = buf.get(qsOff + g * 32 + l).toInt() and 0xFF
                                var v = if (sub == 0) (byte and 0xF) else (byte shr 4)
                                if (buf.get(qhOff + l).toInt() and mask != 0) v += 16
                                accQ += v * x[xBase + l]
                                accX += x[xBase + l]
                            }
                            acc += dd * accQ - mm * accX
                        }
                    }
                    s += acc
                    p += 176
                    i += 256
                }
                s
            }
            GgmlType.Q6_K -> {
                var s = 0f
                var p = rowOffset
                var i = 0
                while (i < n) {
                    val d = halfAt(buf, p + 208)
                    var acc = 0f
                    for (half in 0 until 2) {
                        val qlBase = p + half * 64
                        val qhBase = p + 128 + half * 32
                        val scBase = p + 192 + half * 8
                        val xBase = xOffset + i + half * 128
                        for (l in 0 until 32) {
                            val isx = l shr 4
                            val ql0 = buf.get(qlBase + l).toInt() and 0xFF
                            val ql1 = buf.get(qlBase + 32 + l).toInt() and 0xFF
                            val qh = buf.get(qhBase + l).toInt() and 0xFF
                            val q1 = ((ql0 and 0xF) or (((qh shr 0) and 3) shl 4)) - 32
                            val q2 = ((ql1 and 0xF) or (((qh shr 2) and 3) shl 4)) - 32
                            val q3 = ((ql0 shr 4) or (((qh shr 4) and 3) shl 4)) - 32
                            val q4 = ((ql1 shr 4) or (((qh shr 6) and 3) shl 4)) - 32
                            val sc0 = buf.get(scBase + isx).toInt()
                            val sc2 = buf.get(scBase + isx + 2).toInt()
                            val sc4 = buf.get(scBase + isx + 4).toInt()
                            val sc6 = buf.get(scBase + isx + 6).toInt()
                            acc += d * sc0 * q1 * x[xBase + l]
                            acc += d * sc2 * q2 * x[xBase + 32 + l]
                            acc += d * sc4 * q3 * x[xBase + 64 + l]
                            acc += d * sc6 * q4 * x[xBase + 96 + l]
                        }
                    }
                    s += acc
                    p += 210
                    i += 256
                }
                s
            }
        }
    }

    /**
     * Dequantizes one weight row into [out] starting at [outOffset].
     * Used for embedding lookups and small norm/bias tensors.
     */
    fun dequantizeRow(buf: ByteBuffer, rowOffset: Int, type: GgmlType, n: Int, out: FloatArray, outOffset: Int) {
        when (type) {
            GgmlType.F32 -> for (i in 0 until n) out[outOffset + i] = buf.getFloat(rowOffset + i * 4)
            GgmlType.F16 -> for (i in 0 until n) out[outOffset + i] = halfAt(buf, rowOffset + i * 2)
            GgmlType.BF16 -> for (i in 0 until n) {
                val bits = (buf.getShort(rowOffset + i * 2).toInt() and 0xFFFF) shl 16
                out[outOffset + i] = java.lang.Float.intBitsToFloat(bits)
            }
            GgmlType.Q8_0 -> {
                var p = rowOffset
                var i = 0
                while (i < n) {
                    val d = halfAt(buf, p)
                    for (j in 0 until 32) out[outOffset + i + j] = buf.get(p + 2 + j) * d
                    p += 34; i += 32
                }
            }
            GgmlType.Q4_0 -> {
                var p = rowOffset
                var i = 0
                while (i < n) {
                    val d = halfAt(buf, p)
                    for (j in 0 until 16) {
                        val byte = buf.get(p + 2 + j).toInt() and 0xFF
                        out[outOffset + i + j] = ((byte and 0xF) - 8) * d
                        out[outOffset + i + 16 + j] = (((byte shr 4) and 0xF) - 8) * d
                    }
                    p += 18; i += 32
                }
            }
            GgmlType.Q5_0 -> {
                var p = rowOffset
                var i = 0
                while (i < n) {
                    val d = halfAt(buf, p)
                    for (j in 0 until 16) {
                        val byte = buf.get(p + 2 + j).toInt() and 0xFF
                        val h0 = (buf.get(p + 18 + (j shr 3)).toInt() shr (j and 7)) and 1
                        val h1 = (buf.get(p + 18 + ((j + 16) shr 3)).toInt() shr ((j + 16) and 7)) and 1
                        out[outOffset + i + j] = (((byte and 0xF) or (h0 shl 4)) - 16) * d
                        out[outOffset + i + 16 + j] = ((((byte shr 4) and 0xF) or (h1 shl 4)) - 16) * d
                    }
                    p += 22; i += 32
                }
            }
            GgmlType.Q4_1 -> {
                var p = rowOffset
                var i = 0
                while (i < n) {
                    val d = halfAt(buf, p)
                    val m = halfAt(buf, p + 2)
                    for (j in 0 until 16) {
                        val byte = buf.get(p + 4 + j).toInt() and 0xFF
                        out[outOffset + i + j] = (byte and 0xF) * d + m
                        out[outOffset + i + 16 + j] = ((byte shr 4) and 0xF) * d + m
                    }
                    p += 20; i += 32
                }
            }
            GgmlType.Q5_1 -> {
                var p = rowOffset
                var i = 0
                while (i < n) {
                    val d = halfAt(buf, p)
                    val m = halfAt(buf, p + 2)
                    for (j in 0 until 16) {
                        val byte = buf.get(p + 4 + j).toInt() and 0xFF
                        val h0 = (buf.get(p + 20 + (j shr 3)).toInt() shr (j and 7)) and 1
                        val h1 = (buf.get(p + 20 + ((j + 16) shr 3)).toInt() shr ((j + 16) and 7)) and 1
                        out[outOffset + i + j] = ((byte and 0xF) or (h0 shl 4)) * d + m
                        out[outOffset + i + 16 + j] = (((byte shr 4) and 0xF) or (h1 shl 4)) * d + m
                    }
                    p += 24; i += 32
                }
            }
            GgmlType.Q4_K -> {
                var p = rowOffset
                var i = 0
                while (i < n) {
                    val d = halfAt(buf, p)
                    val dmin = halfAt(buf, p + 2)
                    for (g in 0 until 4) {
                        for (sub in 0 until 2) {
                            val j = g * 2 + sub
                            val (sc, m) = scaleMinK4(buf, p + 4, j)
                            val dd = d * sc
                            val mm = dmin * m
                            for (l in 0 until 32) {
                                val byte = buf.get(p + 16 + g * 32 + l).toInt() and 0xFF
                                val v = if (sub == 0) (byte and 0xF) else (byte shr 4)
                                out[outOffset + i + g * 64 + sub * 32 + l] = dd * v - mm
                            }
                        }
                    }
                    p += 144; i += 256
                }
            }
            GgmlType.Q5_K -> {
                var p = rowOffset
                var i = 0
                while (i < n) {
                    val d = halfAt(buf, p)
                    val dmin = halfAt(buf, p + 2)
                    for (g in 0 until 4) {
                        for (sub in 0 until 2) {
                            val j = g * 2 + sub
                            val (sc, m) = scaleMinK4(buf, p + 4, j)
                            val dd = d * sc
                            val mm = dmin * m
                            val mask = 1 shl j
                            for (l in 0 until 32) {
                                val byte = buf.get(p + 48 + g * 32 + l).toInt() and 0xFF
                                var v = if (sub == 0) (byte and 0xF) else (byte shr 4)
                                if (buf.get(p + 16 + l).toInt() and mask != 0) v += 16
                                out[outOffset + i + g * 64 + sub * 32 + l] = dd * v - mm
                            }
                        }
                    }
                    p += 176; i += 256
                }
            }
            GgmlType.Q6_K -> {
                var p = rowOffset
                var i = 0
                while (i < n) {
                    val d = halfAt(buf, p + 208)
                    for (half in 0 until 2) {
                        val qlBase = p + half * 64
                        val qhBase = p + 128 + half * 32
                        val scBase = p + 192 + half * 8
                        val oBase = outOffset + i + half * 128
                        for (l in 0 until 32) {
                            val isx = l shr 4
                            val ql0 = buf.get(qlBase + l).toInt() and 0xFF
                            val ql1 = buf.get(qlBase + 32 + l).toInt() and 0xFF
                            val qh = buf.get(qhBase + l).toInt() and 0xFF
                            val q1 = ((ql0 and 0xF) or (((qh shr 0) and 3) shl 4)) - 32
                            val q2 = ((ql1 and 0xF) or (((qh shr 2) and 3) shl 4)) - 32
                            val q3 = ((ql0 shr 4) or (((qh shr 4) and 3) shl 4)) - 32
                            val q4 = ((ql1 shr 4) or (((qh shr 6) and 3) shl 4)) - 32
                            out[oBase + l] = d * buf.get(scBase + isx) * q1
                            out[oBase + 32 + l] = d * buf.get(scBase + isx + 2) * q2
                            out[oBase + 64 + l] = d * buf.get(scBase + isx + 4) * q3
                            out[oBase + 96 + l] = d * buf.get(scBase + isx + 6) * q4
                        }
                    }
                    p += 210; i += 256
                }
            }
        }
    }

    /** Byte size of one row of [n] elements of [type] (rows are contiguous and block-aligned). */
    fun rowByteSize(type: GgmlType, n: Int): Int {
        return if (type.blockElements == 1) n * type.blockSizeBytes
        else (n / type.blockElements) * type.blockSizeBytes
    }

    fun requireSupported(info: GgufTensorInfo): GgmlType {
        return info.type ?: throw UnsupportedQuantException(
            "Tensor '${info.name}' uses quantization ${GgmlType.nameForId(info.typeId)}, which Model Hub cannot decode yet. " +
                "Supported formats: ${GgmlType.supportedNames}."
        )
    }
}

/**
 * THE single source of truth for which quantization labels this build can
 * actually load and run. The UI (variant rows, suggested version), the
 * download planner (ModelSupport) and the loader (GgmlType) all read this —
 * the app must never offer a download the engine cannot run.
 * (Brief §10: this closes the IQ / Q2_K / Q3_K download-then-fail gap.)
 */
object QuantSupport {
    /** Filename quantization labels that are loadable, ordered best-first for suggestions. */
    val SUPPORTED_LABELS: List<String> = listOf(
        "Q4_K_M", "Q5_K_M", "Q4_K_S", "Q4_K", "Q5_0", "Q4_0", "Q6_K", "Q8_0", "Q5_K_S", "Q5_1", "F16", "BF16", "F32",
    )

    private val supportedSet = SUPPORTED_LABELS.toSet()

    fun isSupported(label: String?): Boolean = label != null && label in supportedSet

    /** Preference order used when suggesting one version (already filtered to supported). */
    fun preferenceIndex(label: String): Int {
        val i = SUPPORTED_LABELS.indexOf(label)
        return if (i >= 0) i else SUPPORTED_LABELS.size
    }
}
