package com.ytalarm.ytdlp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The checks on a yt-dlp update that need no Android: release names, the checksum file, and the
 * signature, with a real `SHA2-256SUMS` and `SHA2-256SUMS.sig` from yt-dlp's 2026.12.06 release.
 */
class YtDlpRulesTest {
    private val sums = javaClass.getResource("/ytdlp/SHA2-256SUMS")!!.readBytes()
    private val sig = javaClass.getResource("/ytdlp/SHA2-256SUMS.sig")!!.readBytes()
    // Gradle runs unit tests in the module's folder.
    private fun key() = File("src/main/res/raw/ytdlp_signing_key.asc").inputStream()

    // --- release names ---

    @Test fun releaseNames() {
        assertEquals(listOf(2026L, 12L, 6L), YtDlpRules.ytDlpVersion("2026.12.06"))
        assertEquals(listOf(2026L, 12L, 6L, 3813L), YtDlpRules.ytDlpVersion("2026.12.06.003813"))
        assertNull(YtDlpRules.ytDlpVersion("v2026.12.06"))
        assertNull(YtDlpRules.ytDlpVersion("2026.12"))
        assertNull(YtDlpRules.ytDlpVersion("latest"))
        assertNull(YtDlpRules.ytDlpVersion(""))
    }

    @Test fun neverBackwards() {
        assertTrue(YtDlpRules.isNewerYtDlp("2026.12.06", "2025.11.12"))
        assertFalse(YtDlpRules.isNewerYtDlp("2025.11.12", "2026.12.06"))
        assertFalse("the same", YtDlpRules.isNewerYtDlp("2026.12.06", "2026.12.06"))
        assertTrue("dates compare as numbers", YtDlpRules.isNewerYtDlp("2026.12.06", "2026.9.30"))
        assertTrue("a fix to a stable release", YtDlpRules.isNewerYtDlp("2026.12.06.1", "2026.12.06"))
    }

    @Test fun nightlyAndStable() {
        assertTrue("nightly from the same day", YtDlpRules.isNewerYtDlp("2026.12.06.003813", "2026.12.06"))
        assertFalse("stable doesn't replace a same-day nightly", YtDlpRules.isNewerYtDlp("2026.12.06", "2026.12.06.003813"))
        assertTrue("stable from a later day does", YtDlpRules.isNewerYtDlp("2026.12.20", "2026.12.06.003813"))
    }

    @Test fun notAVersionIsNeverNewer() {
        assertFalse(YtDlpRules.isNewerYtDlp("9999.99.99-evil", "2025.11.12"))
        assertFalse(YtDlpRules.isNewerYtDlp("2026.12.06", "unknown"))
    }

    // --- the checksum file ---

    @Test fun checksumOfRealFile() {
        assertEquals("72dc239eb5d7706361f166198753981d5353ef2d44672d0a5034a57ce595b26d", YtDlpRules.checksumOf(String(sums), "yt-dlp"))
        assertNull("only the exact name", YtDlpRules.checksumOf(String(sums), "yt-dl"))
    }

    @Test fun checksumFormats() {
        val h = "AB".repeat(32)
        assertEquals(h.lowercase(), YtDlpRules.checksumOf("$h *yt-dlp\r\n", "yt-dlp"))
        assertNull(YtDlpRules.checksumOf("abc  yt-dlp", "yt-dlp"))
        assertNull(YtDlpRules.checksumOf("", "yt-dlp"))
    }

    // --- the signature ---

    @Test fun realSignatureVerifies() {
        assertTrue(YtDlpSignature.verify(sums, sig, key()))
    }

    @Test fun tamperedChecksumsFail() {
        val tampered = String(sums).replaceFirst("72dc239e", "72dc239f").toByteArray()
        assertFalse(YtDlpSignature.verify(tampered, sig, key()))
    }

    @Test fun otherFingerprintFails() {
        assertFalse(YtDlpSignature.verify(sums, sig, key(), fingerprint = "0".repeat(40)))
    }

    @Test fun damagedSignatureFails() {
        val damaged = sig.copyOf().also { it[it.size - 10] = (it[it.size - 10] + 1).toByte() }
        assertFalse(YtDlpSignature.verify(sums, damaged, key()))
        assertFalse(YtDlpSignature.verify(sums, ByteArray(0), key()))
        assertFalse(YtDlpSignature.verify(sums, "not a signature".toByteArray(), key()))
    }

    @Test fun builtInKeyIsYtDlps() {
        val text = key().use { String(it.readBytes()) }
        assertTrue(text.startsWith("-----BEGIN PGP PUBLIC KEY BLOCK-----"))
        assertEquals("AC0CBBE6848D6A873464AF4E57CF65933B5A7581", YtDlpSignature.FINGERPRINT)
    }
}
