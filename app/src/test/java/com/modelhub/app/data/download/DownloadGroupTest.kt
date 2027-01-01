package com.modelhub.app.data.download

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Verification and multi-file (group) progress logic: a download must never
 * appear successful unless size, GGUF magic and (when published) SHA-256 all
 * pass; group status must reflect the worst truthful state of its files.
 */
class DownloadGroupTest {

    @TempDir
    lateinit var tmp: File

    @Test
    fun sha256MatchesKnownVector() {
        val f = File(tmp, "abc.bin").apply { writeText("abc") }
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            DownloadVerification.sha256Hex(f),
        )
    }

    @Test
    fun ggufMagicIsDetectedAndRejected() {
        val good = File(tmp, "model.gguf").apply {
            writeBytes(byteArrayOf(0x47, 0x47, 0x55, 0x46, 0x02, 0x00))
        }
        assertTrue(DownloadVerification.looksLikeGguf(good))
        val bad = File(tmp, "error.html").apply { writeText("<html>rate limited</html>") }
        assertFalse(DownloadVerification.looksLikeGguf(bad))
        assertFalse(DownloadVerification.looksLikeGguf(File(tmp, "empty").apply { writeBytes(byteArrayOf()) }))
    }

    @Test
    fun unsafeRepoPathsAreRejected() {
        assertNull(DownloadVerification.safeRelativeName("..%2F..%2F".replace("%2F", "/") ))
        assertNull(DownloadVerification.safeRelativeName("../escape.gguf"))
        assertNull(DownloadVerification.safeRelativeName("a/../../escape.gguf"))
        assertNull(DownloadVerification.safeRelativeName(""))
        assertEquals("sub/dir/model.gguf", DownloadVerification.safeRelativeName("sub/dir/model.gguf"))
        assertEquals("model.gguf", DownloadVerification.safeRelativeName("/model.gguf"))
    }

    private fun rec(
        id: String,
        status: DownloadStatus,
        total: Long = 100,
        done: Long = 0,
        error: String? = null,
        group: String = "g1",
    ) = DownloadRecord(
        id = id, modelId = "m", filename = "$id.gguf", url = "https://x/$id.gguf",
        totalBytes = total, downloadedBytes = done, status = status, errorMessage = error,
        createdAtMillis = 1L, localRelativePath = "m/$id.gguf", groupId = group,
    )

    @Test
    fun groupIsCompletedOnlyWhenEveryFileIs() {
        val state = GroupProgress.aggregate(
            listOf(
                rec("a", DownloadStatus.COMPLETED, 100, 100),
                rec("b", DownloadStatus.COMPLETED, 100, 100),
            ),
        )!!
        assertEquals(DownloadStatus.COMPLETED, state.status)
        assertEquals(2, state.filesTotal)
        assertEquals(2, state.filesCompleted)
        assertEquals(200L, state.downloadedBytes)
        assertEquals(200L, state.totalBytes)
        assertEquals(1f, state.fraction)
    }

    @Test
    fun groupFailureSurfacesFileMessage() {
        val state = GroupProgress.aggregate(
            listOf(
                rec("a", DownloadStatus.COMPLETED, 100, 100),
                rec("b", DownloadStatus.FAILED, 100, 40, "Checksum mismatch: the download is corrupted"),
            ),
        )!!
        assertEquals(DownloadStatus.FAILED, state.status)
        assertTrue(state.errorMessage!!.contains("Checksum mismatch"))
        assertEquals(140L, state.downloadedBytes)
    }

    @Test
    fun groupRunningPausedQueuedStates() {
        val running = GroupProgress.aggregate(listOf(rec("a", DownloadStatus.RUNNING, 100, 60), rec("b", DownloadStatus.QUEUED)))!!
        assertEquals(DownloadStatus.RUNNING, running.status)
        assertEquals(0.3f, running.fraction, 0.001f)
        assertEquals(DownloadStatus.PAUSED, GroupProgress.aggregate(listOf(rec("a", DownloadStatus.PAUSED), rec("b", DownloadStatus.PAUSED)))!!.status)
        assertEquals(DownloadStatus.QUEUED, GroupProgress.aggregate(listOf(rec("a", DownloadStatus.QUEUED), rec("b", DownloadStatus.QUEUED)))!!.status)
        assertNull(GroupProgress.aggregate(emptyList()))
    }
}
