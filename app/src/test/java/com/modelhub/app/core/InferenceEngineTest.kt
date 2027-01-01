package com.modelhub.app.core

import com.modelhub.app.core.gguf.ByteArrayDataSource
import com.modelhub.app.core.gguf.GgufParser
import com.modelhub.app.core.inference.InferenceEngine
import com.modelhub.app.core.inference.ModelConfig
import com.modelhub.app.core.inference.Samplers
import com.modelhub.app.core.inference.TextGenerator
import com.modelhub.app.core.inference.UnsupportedModelException
import com.modelhub.app.core.tokenizer.Tokenizer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * End-to-end generation tests. Expected values come from the independent
 * NumPy reference implementation in tools/make_tiny_gguf.py, which runs on
 * the dequantized fixture weights. Fixture regeneration:
 *   python3 tools/make_tiny_gguf.py
 */
class InferenceEngineTest {

    private fun loadFixture(name: String): Triple<InferenceEngine, Tokenizer, ModelConfig> {
        val bytes = javaClass.getResourceAsStream("/fixtures/$name")!!.readBytes()
        val file = GgufParser.parse(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN))
        val config = ModelConfig.fromGguf(file)
        val tokenizer = Tokenizer.fromMetadata(file.metadata)
        val engine = InferenceEngine(ByteArrayDataSource(bytes), file, config, config.contextLength)
        return Triple(engine, tokenizer, config)
    }

    @Test
    fun llamaSpmF32FixtureGeneratesReferenceTokens() {
        val (engine, tokenizer, _) = loadFixture("tiny-llama-spm-f32.gguf")
        engine.use {
            val promptIds = tokenizer.encode("hello world")
            assertArrayEquals(intArrayOf(1, 259, 260), promptIds)
            val generated = TextGenerator(engine, tokenizer).generate(
                promptIds, maxNewTokens = 10, sampler = Samplers.greedy(),
            )
            assertEquals(
                listOf(101, 101, 105, 105, 105, 105, 105, 105, 105, 105),
                generated,
            )
        }
    }

    @Test
    fun llamaSpmF32FixtureFirstLogitsMatchReference() {
        val (engine, tokenizer, _) = loadFixture("tiny-llama-spm-f32.gguf")
        engine.use {
            var logits: FloatArray? = null
            tokenizer.encode("hello world").forEachIndexed { pos, id ->
                logits = engine.forward(id, pos)
            }
            assertNotNull(logits)
            assertEquals(101, Samplers.argmax(logits!!))
            assertEquals(1.7964f, logits[101], 2e-3f)
        }
    }

    @Test
    fun qwenBpeQuantFixtureGeneratesReferenceTokens() {
        val (engine, tokenizer, _) = loadFixture("tiny-qwen2-bpe-quants.gguf")
        engine.use {
            val promptIds = tokenizer.encode("hello model")
            assertArrayEquals(intArrayOf(74, 64, 97, 13), promptIds)
            // first-step logits: top token 109 at 1.8792
            var logits: FloatArray? = null
            promptIds.forEachIndexed { pos, id -> logits = engine.forward(id, pos) }
            assertEquals(109, Samplers.argmax(logits!!))
            assertEquals(1.8792f, logits!![109], 2e-3f)

            val generated = TextGenerator(engine, tokenizer).generate(
                promptIds, maxNewTokens = 10, sampler = Samplers.greedy(),
            )
            assertEquals(
                listOf(109, 54, 54, 54, 54, 54, 54, 54, 54, 54),
                generated,
            )
        }
    }

    @Test
    fun kQuantFixtureGeneratesReferenceTokens() {
        val (engine, tokenizer, _) = loadFixture("tiny-llama-kquants.gguf")
        engine.use {
            val promptIds = tokenizer.encode("hello world")
            assertArrayEquals(intArrayOf(1, 259, 260), promptIds)
            var logits: FloatArray? = null
            promptIds.forEachIndexed { pos, id -> logits = engine.forward(id, pos) }
            assertEquals(223, Samplers.argmax(logits!!))
            assertEquals(2.8084f, logits!![223], 3e-3f)

            val generated = TextGenerator(engine, tokenizer).generate(
                promptIds, maxNewTokens = 10, sampler = Samplers.greedy(),
            )
            assertEquals(
                listOf(223, 165, 71, 26, 233, 71, 71, 71, 71, 71),
                generated,
            )
        }
    }

    @Test
    fun unsupportedArchitectureIsRejectedClearly() {
        val bytes = buildMinimalGguf(arch = "gemma3")
        val file = GgufParser.parse(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN))
        val ex = assertThrows(UnsupportedModelException::class.java) { ModelConfig.fromGguf(file) }
        assertEquals(true, ex.message!!.contains("gemma3"), "message was: ${ex.message}")
    }

    @Test
    fun outOfRangeTokenIsRejected() {
        val (engine, _, config) = loadFixture("tiny-llama-spm-f32.gguf")
        engine.use {
            assertThrows(IllegalArgumentException::class.java) {
                engine.forward(config.vocabSize + 5, 0)
            }
        }
    }

    /** Builds a minimal valid GGUF header (version 3, one metadata string) for negative tests. */
    private fun buildMinimalGguf(arch: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun u32(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF); out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF) }
        fun u64(v: Long) { for (i in 0 until 8) out.write(((v shr (8 * i)) and 0xFF).toInt()) }
        fun str(s: String) { val b = s.toByteArray(Charsets.UTF_8); u64(b.size.toLong()); out.write(b) }
        u32(0x46554747)
        u32(3)
        u64(0) // tensor count
        u64(1) // kv count
        str("general.architecture")
        u32(8) // STRING
        str(arch)
        return out.toByteArray()
    }
}
