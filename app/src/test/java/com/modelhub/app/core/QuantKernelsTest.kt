package com.modelhub.app.core

import com.modelhub.app.core.gguf.GgmlType
import com.modelhub.app.core.gguf.QuantKernels
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Kernel tests with hand-crafted ggml blocks. fp16 bit patterns used:
 * 0.5 = 0x3800, 1.0 = 0x3C00, 2.0 = 0x4000, -1.0 = 0xBC00.
 */
class QuantKernelsTest {

    private fun bufferOf(bytes: ByteArray): ByteBuffer =
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    private fun putHalf(buf: ByteBuffer, pos: Int, bits: Int) {
        buf.putShort(pos, bits.toShort())
    }

    @Test
    fun halfToFloatBasics() {
        assertEquals(1.0f, QuantKernels.halfToFloat(0x3C00))
        assertEquals(-2.0f, QuantKernels.halfToFloat(0xC000))
        assertEquals(0.5f, QuantKernels.halfToFloat(0x3800))
        assertEquals(0.0f, QuantKernels.halfToFloat(0x0000))
        assertEquals(65504.0f, QuantKernels.halfToFloat(0x7BFF))
        // smallest subnormal: 2^-24
        assertEquals(5.9604645e-8f, QuantKernels.halfToFloat(0x0001), 1e-12f)
    }

    @Test
    fun q8_0Dot() {
        // block: d=0.5, qs = 1..32 (signed bytes), x = all ones -> 0.5 * (1+...+32) = 264
        val buf = ByteBuffer.allocate(34).order(ByteOrder.LITTLE_ENDIAN)
        putHalf(buf, 0, 0x3800)
        for (j in 0 until 32) buf.put(2 + j, (j + 1).toByte())
        val x = FloatArray(32) { 1f }
        val out = QuantKernels.dot(buf, 0, GgmlType.Q8_0, x, 0, 32)
        assertEquals(264.0f, out, 1e-4f)
    }

    @Test
    fun q4_0DotUsesSplitHalvesLayout() {
        // d=1.0. byte0: low nibble 9 -> elem0 val 1; high nibble 6 -> elem16 val -2.
        // all other bytes 0x88 -> val 0. x = ones -> dot = 1 + (-2) = -1.
        val buf = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN)
        putHalf(buf, 0, 0x3C00)
        for (j in 0 until 16) buf.put(2 + j, 0x88.toByte())
        buf.put(2, 0x69.toByte()) // low=9, high=6
        val x = FloatArray(32) { 1f }
        val out = QuantKernels.dot(buf, 0, GgmlType.Q4_0, x, 0, 32)
        assertEquals(-1.0f, out, 1e-4f)
        // dequantized row: elem0=1, elem16=-2, others 0
        val row = FloatArray(32)
        QuantKernels.dequantizeRow(buf, 0, GgmlType.Q4_0, 32, row, 0)
        assertEquals(1.0f, row[0], 1e-6f)
        assertEquals(-2.0f, row[16], 1e-6f)
        assertEquals(0.0f, row[1], 1e-6f)
    }

    @Test
    fun q5_0DotHighBitsComeFromQhBitfield() {
        // d=1.0. qs all zero, qh: bit0 set -> elem0 value = 16-16 = 0; others -16.
        // dot with ones = 31 * (-16) + 0 = -496.
        val buf = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
        putHalf(buf, 0, 0x3C00)
        buf.put(18, 0x01.toByte())
        val x = FloatArray(32) { 1f }
        val out = QuantKernels.dot(buf, 0, GgmlType.Q5_0, x, 0, 32)
        assertEquals(-496.0f, out, 1e-3f)
    }

    @Test
    fun q4_1DotAppliesScaleAndMin() {
        // d=1.0, m=0.5. all nibbles 0 -> each value 0.5. dot(ones) = 32*0.5 = 16
        val buf = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
        putHalf(buf, 0, 0x3C00)
        putHalf(buf, 2, 0x3800)
        val x = FloatArray(32) { 1f }
        val out = QuantKernels.dot(buf, 0, GgmlType.Q4_1, x, 0, 32)
        assertEquals(16.0f, out, 1e-4f)
    }

    @Test
    fun q4_KDotScaleMinUnpacking() {
        // Super-block: d=1.0, dmin=1.0; scales[0]=10 (sc0), scales[4]=5 (m0), rest 0.
        // qs bytes 0..31 low nibbles = 1 (sub-block 0), everything else 0.
        // sub-block 0 values: 10*1 - 5 = 5 (32 elems); other sub-blocks: 0.
        // dot with ones(256) = 160.
        val buf = ByteBuffer.allocate(144).order(ByteOrder.LITTLE_ENDIAN)
        putHalf(buf, 0, 0x3C00)
        putHalf(buf, 2, 0x3C00)
        buf.put(4, 10.toByte())
        buf.put(8, 5.toByte())
        for (l in 0 until 32) buf.put(16 + l, 0x01.toByte())
        val x = FloatArray(256) { 1f }
        val out = QuantKernels.dot(buf, 0, GgmlType.Q4_K, x, 0, 256)
        assertEquals(160.0f, out, 1e-3f)
        // High nibbles belong to sub-block 1 (sc=0,m=0) so they contribute 0 here,
        // but set sc1/m1: scales[1]=10 -> sc1=10, scales[5]=5 -> m1=5.
        buf.put(5, 10.toByte())
        buf.put(9, 5.toByte())
        // now high nibbles are all 0 -> sub-block1 values = 0*10-5 = -5 each (32) = -160; total 0.
        val out2 = QuantKernels.dot(buf, 0, GgmlType.Q4_K, x, 0, 256)
        assertEquals(0.0f, out2, 1e-3f)
    }

    @Test
    fun q6_KDotAllMaxValues() {
        // d=1.0 (at offset 208), scales all 1, ql/qh all 0xFF -> every q = 63-32 = 31.
        // dot with ones(256) = 31*256 = 7936.
        val buf = ByteBuffer.allocate(210).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 192) buf.put(i, 0xFF.toByte())
        for (i in 0 until 16) buf.put(192 + i, 1.toByte())
        putHalf(buf, 208, 0x3C00)
        val x = FloatArray(256) { 1f }
        val out = QuantKernels.dot(buf, 0, GgmlType.Q6_K, x, 0, 256)
        assertEquals(7936.0f, out, 1e-2f)
        // all-zero blocks -> q = -32 -> dot = -8192
        val buf2 = ByteBuffer.allocate(210).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 16) buf2.put(192 + i, 1.toByte())
        putHalf(buf2, 208, 0x3C00)
        val out2 = QuantKernels.dot(buf2, 0, GgmlType.Q6_K, x, 0, 256)
        assertEquals(-8192.0f, out2, 1e-2f)
    }

    @Test
    fun f32AndF16Dot() {
        val buf32 = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        buf32.putFloat(0, 1f); buf32.putFloat(4, 2f); buf32.putFloat(8, -1f); buf32.putFloat(12, 0.5f)
        val x = floatArrayOf(10f, 10f, 10f, 10f)
        assertEquals(25.0f, QuantKernels.dot(buf32, 0, GgmlType.F32, x, 0, 4), 1e-5f)

        val buf16 = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        putHalf(buf16, 0, 0x3C00) // 1.0
        putHalf(buf16, 2, 0x4000) // 2.0
        putHalf(buf16, 4, 0xBC00) // -1.0
        putHalf(buf16, 6, 0x3800) // 0.5
        assertEquals(25.0f, QuantKernels.dot(buf16, 0, GgmlType.F16, x, 0, 4), 1e-5f)
    }
}
