package com.modelhub.app.core

import com.modelhub.app.core.gguf.GgufParser
import com.modelhub.app.core.gguf.GgufParseException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GgufParserTest {

    private fun fixture(name: String): ByteArray {
        val stream = javaClass.getResourceAsStream("/fixtures/$name")
        assertNotNull(stream, "missing test fixture $name")
        return stream!!.readBytes()
    }

    @Test
    fun parsesLlamaSpmFixtureHeader() {
        val buf = ByteBuffer.wrap(fixture("tiny-llama-spm-f32.gguf")).order(ByteOrder.LITTLE_ENDIAN)
        val file = GgufParser.parse(buf)
        assertEquals(3, file.version)
        assertEquals("llama", file.architecture)
        assertEquals("tiny-llama-spm-f32", file.modelName)
        assertEquals(282, file.metadata["llama.vocab_size"]!!.asInt())
        assertEquals(32, file.metadata["llama.embedding_length"]!!.asInt())
        assertEquals(2, file.metadata["llama.block_count"]!!.asInt())
        assertEquals(true, file.metadata["tokenizer.ggml.add_bos_token"]!!.asBoolean())
        assertEquals("llama", file.metadata["tokenizer.ggml.model"]!!.asString())
        assertTrue(file.hasTensor("token_embd"))
        assertTrue(file.hasTensor("blk.0.attn_q"))
        assertTrue(file.hasTensor("blk.1.ffn_down"))
        assertEquals(282, file.tensor("token_embd")!!.dims[1].toInt())
        val info = file.headerInfo()
        assertEquals(2, info.blockCount)
        assertEquals(4, info.headCount)
        assertEquals(2, info.headCountKv)
        assertTrue(info.paramCount > 0)
    }

    @Test
    fun parsesQwenQuantFixtureHeaderAndMerges() {
        val buf = ByteBuffer.wrap(fixture("tiny-qwen2-bpe-quants.gguf")).order(ByteOrder.LITTLE_ENDIAN)
        val file = GgufParser.parse(buf)
        assertEquals("qwen2", file.architecture)
        assertEquals(111, file.headerInfo().vocabSize)
        val merges = file.metadata["tokenizer.ggml.merges"]!!.asStringArray()
        assertTrue(merges.isNotEmpty())
        assertEquals("gpt2", file.metadata["tokenizer.ggml.model"]!!.asString())
        assertEquals(1000000.0, file.metadata["qwen2.rope.freq_base"]!!.asDouble(), 0.0)
    }

    @Test
    fun parsesKQuantFixtureTensorTypes() {
        val buf = ByteBuffer.wrap(fixture("tiny-llama-kquants.gguf")).order(ByteOrder.LITTLE_ENDIAN)
        val file = GgufParser.parse(buf)
        assertEquals(12, file.tensor("blk.0.attn_q")!!.typeId) // Q4_K
        assertEquals(13, file.tensor("blk.0.attn_k")!!.typeId) // Q5_K
        assertEquals(14, file.tensor("blk.0.attn_v")!!.typeId) // Q6_K
        assertEquals(8, file.tensor("token_embd")!!.typeId) // Q8_0
        assertTrue(file.metadata["tokenizer.chat_template"] == null)
    }

    @Test
    fun qwenFixtureCarriesChatTemplateAndBiasTensors() {
        val buf = ByteBuffer.wrap(fixture("tiny-qwen2-bpe-quants.gguf")).order(ByteOrder.LITTLE_ENDIAN)
        val file = GgufParser.parse(buf)
        assertEquals(7, file.tensor("blk.0.attn_q")!!.typeId) // Q5_1
        assertEquals(2, file.tensor("blk.0.attn_k")!!.typeId) // Q4_0
        assertEquals(6, file.tensor("blk.0.attn_v")!!.typeId) // Q5_0
        assertEquals(3, file.tensor("blk.0.ffn_gate")!!.typeId) // Q4_1
        assertTrue(file.hasTensor("blk.0.attn_q.bias"))
        assertTrue(file.hasTensor("output")) // untied embeddings
        val template = file.metadata["tokenizer.chat_template"]!!.asString()
        assertTrue(template.contains("<|im_start|>"))
    }

    @Test
    fun rejectsNonGgufData() {
        val junk = ByteArray(64)
        val buf = ByteBuffer.wrap(junk).order(ByteOrder.LITTLE_ENDIAN)
        assertThrows(GgufParseException::class.java) { GgufParser.parse(buf) }
    }

    @Test
    fun rejectsTruncatedFile() {
        val bytes = fixture("tiny-llama-spm-f32.gguf").copyOf(100)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertThrows(GgufParseException::class.java) { GgufParser.parse(buf) }
    }

    @Test
    fun rejectsUnsupportedVersion() {
        val bytes = fixture("tiny-llama-spm-f32.gguf")
        // version field at offset 4
        bytes[4] = 99
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val ex = assertThrows(GgufParseException::class.java) { GgufParser.parse(buf) }
        assertTrue(ex.message!!.contains("version"), "unexpected message: ${ex.message}")
    }
}
