package com.modelhub.app.core.tokenizer

import com.modelhub.app.core.gguf.GgufMetadata.getBool
import com.modelhub.app.core.gguf.GgufMetadata.getInt
import com.modelhub.app.core.gguf.GgufMetadata.getString
import com.modelhub.app.core.gguf.GgufValue
import java.nio.charset.StandardCharsets
import java.util.regex.Pattern

/** Thrown when a GGUF tokenizer uses a scheme this build does not implement. */
class UnsupportedTokenizerException(message: String) : Exception(message)

/**
 * GGUF tokenizer (llama.cpp "tokenizer.ggml.*" metadata).
 *
 * Supported schemes:
 *  - model == "llama": SentencePiece-style longest-match tokenization with
 *    byte fallback (LLaMA 1/2, Mistral, ...).
 *  - model == "gpt2": byte-level BPE with GPT-2 or GPT-4 ("llama3" pre-type)
 *    pre-tokenization (Qwen2/3, LLaMA 3, Phi-3, ...).
 *
 * Special/control tokens are matched before ordinary segmentation, mirroring
 * llama.cpp. Decoding reverses encoding: BPE byte-to-unicode mapping is
 * inverted, SPM "▁" becomes a space and byte pieces are reassembled.
 */
class Tokenizer(
    val tokens: List<String>,
    private val merges: List<Pair<String, String>>,
    private val tokenTypes: IntArray?,
    val model: String,
    private val preType: String?,
    val bosId: Int,
    val eosId: Int,
    val eotId: Int,
    val unkId: Int,
    val addBos: Boolean,
    private val addSpacePrefix: Boolean,
) {
    val vocabSize: Int get() = tokens.size

    /** Token ids that should stop generation (eos plus end-of-turn when present). */
    val stopTokenIds: Set<Int> get() = buildSet {
        if (eosId >= 0) add(eosId)
        if (eotId >= 0) add(eotId)
    }

    private val tokenToId: Map<String, Int> = buildMap(vocabSize) {
        tokens.forEachIndexed { idx, tok -> if (!containsKey(tok)) put(tok, idx) }
    }

    // Special (control/user-defined) tokens matched verbatim before segmentation.
    private val specialByText: List<Pair<String, Int>> = buildList {
        tokens.forEachIndexed { idx, tok ->
            val type = tokenTypes?.getOrNull(idx)
            val isSpecial = when {
                type != null -> type == TOKEN_CONTROL || type == TOKEN_USER_DEFINED
                else -> looksLikeSpecial(tok)
            }
            if (isSpecial && tok.isNotEmpty()) add(tok to idx)
        }
    }.sortedByDescending { it.first.length }

    private val byteTokenId: IntArray = IntArray(256) { -1 }.also { arr ->
        tokens.forEachIndexed { idx, tok ->
            if (tok.length == 6 && tok.startsWith("<0x") && tok.endsWith(">")) {
                val v = tok.substring(3, 5).toIntOrNull(16)
                if (v != null && v in 0..255 && arr[v] == -1) arr[v] = idx
            }
        }
    }

    private val mergeRanks: Map<Pair<String, String>, Int> =
        merges.withIndex().associate { it.value to it.index }

    private val isSpm: Boolean get() = model == "llama"

    /** Encodes text. When [addSpecial] is true and the model metadata requests it, BOS is prepended. */
    fun encode(text: String, addSpecial: Boolean = true): IntArray {
        val out = ArrayList<Int>()
        if (addSpecial && addBos && bosId >= 0) out.add(bosId)
        for (segment in splitSpecials(text)) {
            when (segment) {
                is Segment.Special -> out.add(segment.id)
                is Segment.Plain -> {
                    if (isSpm) encodeSpm(segment.text, out) else encodeBpe(segment.text, out)
                }
            }
        }
        return out.toIntArray()
    }

    fun decode(ids: IntArray): String {
        val text = String(decodeBytes(ids), StandardCharsets.UTF_8)
        return if (isSpm) text.replace('▁', ' ') else text
    }

    fun decode(id: Int): String = decode(intArrayOf(id))

    /**
     * Raw decoded bytes WITHOUT UTF-8 finalization (byte-fallback pieces are
     * merged, pieces are concatenated). Feed these to a [TokenStreamDecoder]
     * so streaming text never shows transient broken characters (U+FFFD)
     * while a multi-byte character is still arriving (brief §13).
     */
    fun decodeBytes(ids: IntArray): ByteArray {
        val bytes = ArrayList<Byte>(ids.size * 4)
        for (id in ids) {
            if (id !in tokens.indices) continue
            val piece = tokens[id]
            if (isSpm) {
                if (isBytePiece(id)) {
                    val v = piece.substring(3, 5).toIntOrNull(16)
                    if (v != null) bytes.add(v.toByte())
                    continue
                }
                for (b in piece.toByteArray(StandardCharsets.UTF_8)) bytes.add(b)
            } else {
                for (ch in piece) {
                    val byte = UNICODE_TO_BYTE[ch.toString()]
                    if (byte != null) {
                        bytes.add(byte.toByte())
                    } else {
                        for (b in ch.toString().toByteArray(StandardCharsets.UTF_8)) bytes.add(b)
                    }
                }
            }
        }
        return ByteArray(bytes.size) { bytes[it] }
    }

    /** Incremental decoder tuned to this tokenizer's space handling. */
    fun streamDecoder(): TokenStreamDecoder = TokenStreamDecoder(isSpm)

    // ------------------------------------------------------------------ SPM

    private fun encodeSpm(text: String, out: MutableList<Int>) {
        var s = text.replace(' ', '▁')
        if (addSpacePrefix) s = "▁$s"
        val bytes = s.toByteArray(StandardCharsets.UTF_8)
        var i = 0
        while (i < bytes.size) {
            var matchedLen = 0
            var matchedId = -1
            // Longest piece (in bytes) that is a prefix of the remaining input.
            val maxLen = minOf(MAX_PIECE_BYTES, bytes.size - i)
            var len = maxLen
            while (len >= 1) {
                val candidate = String(bytes, i, len, StandardCharsets.UTF_8)
                val id = tokenToId[candidate]
                if (id != null && !isSpecialId(id) && !isBytePiece(id)) {
                    matchedLen = len
                    matchedId = id
                    break
                }
                len--
            }
            if (matchedId >= 0) {
                out.add(matchedId)
                i += matchedLen
            } else {
                val b = bytes[i].toInt() and 0xFF
                val id = byteTokenId[b]
                out.add(if (id >= 0) id else unkId)
                i++
            }
        }
    }

    private fun decodeSpm(ids: IntArray): String =
        String(decodeBytes(ids), StandardCharsets.UTF_8).replace('▁', ' ')

    private fun isBytePiece(id: Int): Boolean {
        if (id !in tokens.indices) return false
        val t = tokens[id]
        return t.length == 6 && t.startsWith("<0x") && t.endsWith(">")
    }

    private fun isSpecialId(id: Int): Boolean {
        val type = tokenTypes?.getOrNull(id) ?: return false
        return type == TOKEN_CONTROL || type == TOKEN_USER_DEFINED || type == TOKEN_UNUSED
    }

    // ------------------------------------------------------------------ BPE

    private val preTokenPattern: Pattern by lazy {
        val pattern = if (preType == "llama3" || preType == "llama4" || preType == "gpt4") GPT4_PATTERN else GPT2_PATTERN
        Pattern.compile(pattern, Pattern.UNICODE_CHARACTER_CLASS)
    }

    private fun encodeBpe(text: String, out: MutableList<Int>) {
        val matcher = preTokenPattern.matcher(text)
        while (matcher.find()) {
            val chunk = matcher.group()
            if (chunk.isEmpty()) continue
            val symbols = chunk.toByteArray(StandardCharsets.UTF_8)
                .map { BYTE_TO_UNICODE[it.toInt() and 0xFF]!! }
                .toMutableList()
            if (symbols.size > 1 && merges.isNotEmpty()) {
                applyMerges(symbols)
            }
            for (sym in symbols) {
                val id = tokenToId[sym]
                if (id != null) {
                    out.add(id)
                } else {
                    // Inconsistent merges/vocab: fall back to per-character ids (or unk).
                    for (ch in sym) {
                        val cid = tokenToId[ch.toString()]
                        out.add(cid ?: unkId)
                    }
                }
            }
        }
    }

    private fun applyMerges(symbols: MutableList<String>) {
        while (symbols.size >= 2) {
            var bestRank = Int.MAX_VALUE
            var bestPair: Pair<String, String>? = null
            for (i in 0 until symbols.size - 1) {
                val rank = mergeRanks[symbols[i] to symbols[i + 1]] ?: continue
                if (rank < bestRank) {
                    bestRank = rank
                    bestPair = symbols[i] to symbols[i + 1]
                }
            }
            if (bestPair == null) return
            var i = 0
            while (i < symbols.size - 1) {
                if (symbols[i] == bestPair.first && symbols[i + 1] == bestPair.second) {
                    symbols[i] = symbols[i] + symbols[i + 1]
                    symbols.removeAt(i + 1)
                } else {
                    i++
                }
            }
        }
    }

    private fun decodeBpe(ids: IntArray, sb: StringBuilder): String {
        sb.append(String(decodeBytes(ids), StandardCharsets.UTF_8))
        return sb.toString()
    }

    // --------------------------------------------------------------- specials

    private fun looksLikeSpecial(token: String): Boolean {
        if (token.startsWith("<|") && token.endsWith("|>")) return true
        return token == "<s>" || token == "</s>" || token == "<unk>"
    }

    private sealed interface Segment {
        data class Special(val id: Int) : Segment
        data class Plain(val text: String) : Segment
    }

    private fun splitSpecials(text: String): List<Segment> {
        if (specialByText.isEmpty()) return listOf(Segment.Plain(text))
        val result = ArrayList<Segment>()
        var i = 0
        val plain = StringBuilder()
        while (i < text.length) {
            var hit: Pair<String, Int>? = null
            for (candidate in specialByText) {
                if (text.startsWith(candidate.first, i)) {
                    hit = candidate
                    break
                }
            }
            if (hit != null) {
                if (plain.isNotEmpty()) {
                    result.add(Segment.Plain(plain.toString()))
                    plain.clear()
                }
                result.add(Segment.Special(hit.second))
                i += hit.first.length
            } else {
                plain.append(text[i])
                i++
            }
        }
        if (plain.isNotEmpty()) result.add(Segment.Plain(plain.toString()))
        return result
    }

    companion object {
        // llama.cpp token types (tokenizer.ggml.token_type / .types)
        const val TOKEN_UNDEFINED = 0
        const val TOKEN_NORMAL = 1
        const val TOKEN_UNKNOWN = 2
        const val TOKEN_CONTROL = 3
        const val TOKEN_USER_DEFINED = 4
        const val TOKEN_UNUSED = 5
        const val TOKEN_BYTE = 6

        private const val MAX_PIECE_BYTES = 64

        private const val GPT2_PATTERN =
            "'(?:s|t|re|ve|m|ll|d)| ?\\p{L}+| ?\\p{N}+| ?[^\\s\\p{L}\\p{N}]+|\\s+(?!\\S)|\\s+"
        private const val GPT4_PATTERN =
            "(?i:'s|'t|'re|'ve|'re|'m|'ll|'d)|[^\\r\\n\\p{L}\\p{N}]?\\p{L}+|\\p{N}{1,3}| ?[^\\s\\p{L}\\p{N}]+[\\r\\n]*|\\s*[\\r\\n]|\\s+(?!\\S)|\\s+"

        /** byte -> unicode char table used by GPT-2 style BPE (unicode codepoints). */
        val BYTE_TO_UNICODE: Map<Int, String> = buildMap {
            val bs = ArrayList<Int>()
            for (c in '!'.code..'~'.code) bs.add(c)
            for (c in 0xA1..0xAC) bs.add(c)
            for (c in 0xAE..0xFF) bs.add(c)
            val cs = ArrayList<Int>(bs)
            var n = 0
            for (b in 0..255) {
                if (b !in bs) {
                    bs.add(b)
                    cs.add(256 + n)
                    n++
                }
            }
            for (idx in bs.indices) put(bs[idx], cs[idx].toChar().toString())
        }

        val UNICODE_TO_BYTE: Map<String, Int> = BYTE_TO_UNICODE.entries.associate { it.value to it.key }

        fun fromMetadata(metadata: Map<String, GgufValue>): Tokenizer {
            val tokensValue = metadata["tokenizer.ggml.tokens"]
                ?: throw UnsupportedTokenizerException(
                    "This GGUF file has no tokenizer.ggml.tokens metadata. " +
                        "Models that store only a Hugging Face tokenizer.json are not supported yet."
                )
            val tokens = tokensValue.asStringArray()
            val types = (metadata["tokenizer.ggml.token_type"] ?: metadata["tokenizer.ggml.types"])
                ?.let { runCatching { it.asIntArray() }.getOrNull() }
            val model = metadata.getString("tokenizer.ggml.model")
                ?: throw UnsupportedTokenizerException("GGUF metadata is missing tokenizer.ggml.model")
            if (model != "llama" && model != "gpt2") {
                throw UnsupportedTokenizerException(
                    "Unsupported tokenizer type '$model'. Model Hub supports SentencePiece (llama) and GPT-2 BPE tokenizers."
                )
            }
            val merges = metadata["tokenizer.ggml.merges"]?.let { v ->
                runCatching {
                    v.asStringArray().map { entry ->
                        val sp = entry.indexOf(' ')
                        if (sp <= 0) null else entry.substring(0, sp) to entry.substring(sp + 1)
                    }.filterNotNull()
                }.getOrDefault(emptyList())
            } ?: emptyList()
            val isSpm = model == "llama"
            return Tokenizer(
                tokens = tokens,
                merges = merges,
                tokenTypes = types,
                model = model,
                preType = metadata.getString("tokenizer.ggml.pre"),
                bosId = metadata.getInt("tokenizer.ggml.bos_token_id") ?: -1,
                eosId = metadata.getInt("tokenizer.ggml.eos_token_id") ?: -1,
                eotId = metadata.getInt("tokenizer.ggml.eot_token_id") ?: -1,
                unkId = metadata.getInt("tokenizer.ggml.unknown_token_id") ?: 0,
                addBos = metadata.getBool("tokenizer.ggml.add_bos_token") ?: false,
                addSpacePrefix = metadata.getBool("tokenizer.ggml.add_space_prefix") ?: isSpm,
            )
        }
    }
}
