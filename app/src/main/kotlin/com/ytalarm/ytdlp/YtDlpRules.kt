package com.ytalarm.ytdlp

/**
 * Decisions about yt-dlp updates: reading release versions and checksum files.
 * Kept free of Android calls so plain JVM unit tests can check them (app/src/test). The Android
 * code gathers the inputs and acts on the answers.
 */
object YtDlpRules {
    /**
     * A yt-dlp release name as numbers: `2026.12.06` (stable, sometimes with a fourth part for a fix) or
     * `2026.12.06.003813` (nightly). Null if it isn't one.
     */
    fun ytDlpVersion(name: String): List<Long>? {
        if (!Regex("""^\d{4}\.\d{1,2}\.\d{1,2}(\.\d+)?$""").matches(name)) return null
        return name.split('.').map { it.toLong() }
    }

    /**
     * Whether release [candidate] is newer than [installed]: by date, then the fourth part, where none
     * counts as older. So a nightly from the same day as a stable release is newer, and a stable release
     * replaces an installed nightly only when it's from a later day. Not newer if either isn't a version.
     */
    fun isNewerYtDlp(candidate: String, installed: String): Boolean {
        val a = ytDlpVersion(candidate) ?: return false
        val b = ytDlpVersion(installed) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { -1 }
            val y = b.getOrElse(i) { -1 }
            if (x != y) return x > y
        }
        return false
    }

    /** The SHA-256 a `SHA2-256SUMS` file lists for [file] (lines of `<hash>  <name>`), lower case, or null. */
    fun checksumOf(sums: String, file: String): String? = sums.lines().firstNotNullOfOrNull { line ->
        Regex("""^([0-9a-fA-F]{64}) [ *](.+)$""").find(line.trimEnd())
            ?.takeIf { it.groupValues[2] == file }?.groupValues?.get(1)?.lowercase()
    }
}
