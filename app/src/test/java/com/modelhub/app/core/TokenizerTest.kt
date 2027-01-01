package com.modelhub.app.core

import com.modelhub.app.core.gguf.GgufParser
import com.modelhub.app.core.tokenizer.Tokenizer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class TokenizerTest {

    private fun tokenizerFor(fixture: String): Tokenizer {
        val bytes = javaClass.getResourceAsStream("/fixtures/$fixture")!!.readBytes()
        val file = GgufParser.parse(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN))
        return Tokenizer.fromMetadata(file.metadata)
    }

    @Test
    fun spmEncodesKnownPrompt() {
        val tok = tokenizerFor("tiny-llama-spm-f32.gguf")
        // BOS prepended because metadata add_bos_token=true; "▁hello"=259, "▁world"=260
        assertArrayEquals(intArrayOf(1, 259, 260), tok.encode("hello world"))
        assertArrayEquals(intArrayOf(259, 260), tok.encode("hello world", addSpecial = false))
        assertEquals(" hello world", tok.decode(intArrayOf(259, 260)))
    }

    @Test
    fun spmByteFallbackRoundTripsUnknownCharacters() {
        val tok = tokenizerFor("tiny-llama-spm-f32.gguf")
        val text = "héllo"
        val ids = tok.encode(text, addSpecial = false)
        assertEquals(" $text", tok.decode(ids))
        // 'é' (U+00E9) is two UTF-8 bytes 0xC3 0xA9 -> byte token ids 3+195=198, 3+169=172
        assertEquals(true, ids.contains(198), "expected byte token 198 in ${ids.contentToString()}")
        assertEquals(true, ids.contains(172), "expected byte token 172 in ${ids.contentToString()}")
    }

    @Test
    fun spmSpecialTokensAreMatchedVerbatim() {
        val tok = tokenizerFor("tiny-llama-spm-f32.gguf")
        assertArrayEquals(intArrayOf(1, 2), tok.encode("</s>"))
    }

    @Test
    fun bpeEncodesKnownPrompt() {
        val tok = tokenizerFor("tiny-qwen2-bpe-quants.gguf")
        // Reference (tools/make_tiny_gguf.py) encodes "hello model" as [74, 64, 97, 13]
        assertArrayEquals(intArrayOf(74, 64, 97, 13), tok.encode("hello model"))
        assertEquals("hello model", tok.decode(intArrayOf(74, 64, 97, 13)))
    }

    @Test
    fun bpeMergesProduceWholeWordTokens() {
        val tok = tokenizerFor("tiny-qwen2-bpe-quants.gguf")
        val helloId = tok.tokens.indexOf("hello")
        assertArrayEquals(intArrayOf(helloId), tok.encode("hello"))
        // " hello" tokenizes as [Ġ, hello]: no merge ("Ġ","hello") exists in this vocab.
        val spaceId = tok.tokens.indexOf("Ġ")
        assertArrayEquals(intArrayOf(spaceId, helloId), tok.encode(" hello"))
    }

    @Test
    fun bpeSpecialTokensAreMatchedVerbatim() {
        val tok = tokenizerFor("tiny-qwen2-bpe-quants.gguf")
        // "<|im_end|>" is id 1 and a control token; no BOS is added for this model.
        assertArrayEquals(intArrayOf(1), tok.encode("<|im_end|>"))
        tok.encode("<|im_end|>hi").let { ids ->
            assertEquals(1, ids[0])
        }
    }

    @Test
    fun bpeRoundTripsArbitraryAscii() {
        val tok = tokenizerFor("tiny-qwen2-bpe-quants.gguf")
        for (text in listOf("Hello, model! The cat sat 42 times.", "test model 0123456789")) {
            val decoded = tok.decode(tok.encode(text))
            assertEquals(text, decoded, "roundtrip failed for '$text'")
        }
    }

    @Test
    fun rejectsUnsupportedTokenizerModel() {
        val tok = Tokenizer(
            tokens = listOf("<unk>", "a"),
            merges = emptyList(),
            tokenTypes = intArrayOf(2, 1),
            model = "t5",
            preType = null,
            bosId = -1, eosId = -1, eotId = -1, unkId = 0,
            addBos = false, addSpacePrefix = false,
        )
        assertNotNull(tok) // construction is fine; metadata loading is what rejects
        assertThrows(com.modelhub.app.core.tokenizer.UnsupportedTokenizerException::class.java) {
            // Simulate metadata-driven loading with an unsupported model name.
            val meta = mapOf(
                "tokenizer.ggml.tokens" to com.modelhub.app.core.gguf.GgufValue(
                    com.modelhub.app.core.gguf.GgufValueType.ARRAY,
                    elementType = com.modelhub.app.core.gguf.GgufValueType.STRING,
                    arrayValue = listOf(
                        com.modelhub.app.core.gguf.GgufValue(com.modelhub.app.core.gguf.GgufValueType.STRING, stringValue = "<unk>"),
                    ),
                ),
                "tokenizer.ggml.model" to com.modelhub.app.core.gguf.GgufValue(
                    com.modelhub.app.core.gguf.GgufValueType.STRING, stringValue = "t5",
                ),
            )
            Tokenizer.fromMetadata(meta)
        }
    }
}
