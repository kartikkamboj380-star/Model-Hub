package com.modelhub.app.core.tokenizer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets

/**
 * Brief §13: partial UTF-8 bytes must be buffered so broken characters
 * (U+FFFD) never appear while streaming.
 */
class Utf8StreamTest {

    private fun utf8(s: String): ByteArray = s.toByteArray(StandardCharsets.UTF_8)

    @Test
    fun multiByteCharSplitAcrossFeedsNeverShowsReplacement() {
        val d = TokenStreamDecoder(spmSpaces = false)
        val bytes = utf8("café") // é = C3 A9
        var shown = ""
        for (b in bytes) shown += d.feed(byteArrayOf(b))
        assertEquals("café", shown)
        assertFalse(shown.contains('\uFFFD'))
        assertEquals(0, d.heldByteCount())
    }

    @Test
    fun fourByteEmojiSurvivesChunkBoundaries() {
        val d = TokenStreamDecoder(spmSpaces = false)
        var shown = d.feed(utf8("hi \uD83D\uDE00")) // "hi 😀" (4-byte emoji)
        shown += d.feed(byteArrayOf())
        assertEquals("hi \uD83D\uDE00", shown)
        assertEquals(0, d.heldByteCount())
    }

    @Test
    fun incompleteTailIsHeldThenCompleted() {
        val d = TokenStreamDecoder(spmSpaces = false)
        val bytes = utf8("héllo")
        assertEquals("h", d.feed(bytes.copyOfRange(0, 1)))
        assertEquals("", d.feed(bytes.copyOfRange(1, 2))) // holds half of é
        assertEquals("é", d.feed(bytes.copyOfRange(2, 3)))
        assertEquals("llo", d.feed(bytes.copyOfRange(3, 6)))
    }

    @Test
    fun strayContinuationByteDoesNotStallTheStream() {
        val d = TokenStreamDecoder(spmSpaces = false)
        val out = d.feed(byteArrayOf('a'.code.toByte(), 0x80.toByte(), 'b'.code.toByte()))
        // The stray byte becomes one replacement char; 'a' and 'b' stay intact.
        assertEquals("a\uFFFDb", out)
        assertEquals(0, d.heldByteCount())
    }

    @Test
    fun spmUnderscoreIsRenderedAsSpace() {
        val d = TokenStreamDecoder(spmSpaces = true)
        val out = d.feed(utf8("▁hello▁world"))
        assertEquals(" hello world", out)
    }

    @Test
    fun asciiStreamIdenticalToPlainDecode() {
        val d = TokenStreamDecoder(spmSpaces = false)
        var shown = ""
        for (b in utf8("The quick brown fox 123")) shown += d.feed(byteArrayOf(b))
        assertEquals("The quick brown fox 123", shown)
    }
}
