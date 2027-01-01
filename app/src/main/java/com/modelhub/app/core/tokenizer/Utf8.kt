package com.modelhub.app.core.tokenizer

import java.nio.charset.StandardCharsets

/**
 * Incremental UTF-8 decoder for streaming model output (pure, unit-tested).
 *
 * Tokens can split a multi-byte character across ids (SPM byte-fallback
 * pieces, byte-level BPE). Decoding the accumulated bytes after every token
 * shows a transient U+FFFD until the sequence completes. This decoder holds
 * the incomplete tail bytes and emits only complete characters, so streamed
 * text never shows broken characters (brief §13: "Buffer partial UTF-8
 * bytes so broken characters never appear").
 *
 * Stray/invalid bytes (never part of a valid sequence) are emitted as one
 * replacement character each, matching Java's String decoder, so a corrupt
 * stream cannot stall the display.
 */
class TokenStreamDecoder(private val spmSpaces: Boolean) {

    private var pending: ByteArray = ByteArray(0)

    /** Feeds new decoded bytes and returns the text that is now complete. */
    fun feed(chunk: ByteArray): String {
        val all = if (pending.isEmpty()) chunk else pending + chunk
        var end = 0
        var i = 0
        while (i < all.size) {
            val b = all[i].toInt() and 0xFF
            val seqLen = when {
                b < 0x80 -> 1
                b and 0xE0 == 0xC0 -> 2
                b and 0xF0 == 0xE0 -> 3
                b and 0xF8 == 0xF0 -> 4
                else -> {
                    // Stray continuation/invalid byte: consume it alone (String
                    // renders it as U+FFFD) and keep the stream moving.
                    i += 1
                    end = i
                    continue
                }
            }
            if (i + seqLen > all.size) break // incomplete sequence: hold for the next feed
            var valid = true
            for (k in 1 until seqLen) {
                if ((all[i + k].toInt() and 0xC0) != 0x80) {
                    valid = false
                    break
                }
            }
            if (!valid) {
                // Corrupt sequence: emit what completed before it and drop the lead byte.
                i += 1
                end = i
                continue
            }
            i += seqLen
            end = i
        }
        val text = if (end > 0) String(all, 0, end, StandardCharsets.UTF_8) else ""
        pending = if (end < all.size) all.copyOfRange(end, all.size) else ByteArray(0)
        return if (spmSpaces) text.replace('▁', ' ') else text
    }

    /** Bytes currently held back (for tests/diagnostics). */
    fun heldByteCount(): Int = pending.size
}
