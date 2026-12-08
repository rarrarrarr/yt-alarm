package com.ytalarm.videos

import kotlin.random.Random

/**
 * Decisions about saved videos: which one wakes you, which can be deleted, and reading links.
 * Kept free of Android calls so plain JVM unit tests can check them (app/src/test). The Android
 * code gathers the inputs and acts on the answers.
 */
object VideoRules {
    /** Accepts a full YouTube link, a youtu.be link or a bare 11-character id. */
    fun parseVideoId(input: String): String? {
        val s = input.trim()
        Regex("""^[\w-]{11}$""").find(s)?.let { return it.value }
        Regex("""(?:v=|youtu\.be/|/shorts/|/embed/|/live/)([\w-]{11})""").find(s)?.let { return it.groupValues[1] }
        return null
    }

    /**
     * Where a link says to start, in seconds: its `t=` (or `start=`), as YouTube writes it: `57`, `57s`, `1m30s`,
     * `1h2m3s`. Null when it has none, or says 0.
     */
    fun parseStartSeconds(input: String): Int? {
        val t = Regex("""[?&#](?:t|start)=([0-9hms]+)""").find(input.trim())?.groupValues?.get(1) ?: return null
        val m = Regex("""^(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s?)?$""").find(t) ?: return null
        fun part(i: Int) = m.groupValues[i].toLongOrNull() ?: 0L
        val seconds = part(1) * 3600 + part(2) * 60 + part(3)
        return seconds.takeIf { it in 1..Int.MAX_VALUE }?.toInt()
    }

    /**
     * Where the alarm starts video [e], in seconds: its start, unless that's at or past its end (when its length is
     * known), where there'd be nothing to play. 0 for the beginning.
     */
    fun startOf(e: VideoLibrary.Entry?): Int {
        val start = e?.startSeconds ?: return 0
        return if (e.lengthSeconds != null && start >= e.lengthSeconds) 0 else start
    }

    /**
     * Which saved video to wake to, from [saved] (the ids that can play now). Null when none of them
     * should: the alarm then streams [selected] instead.
     * - Shuffle off: [selected], if it's saved.
     * - Shuffle on: any saved video not in [excluded], at random, but not [lastPlayed] again unless
     *   it's the only one. With every saved video excluded, [selected] if it's saved.
     */
    fun pickVideo(
        saved: List<String>,
        selected: String,
        shuffle: Boolean,
        excluded: Set<String>,
        lastPlayed: String?,
        random: Random,
    ): String? {
        val fallback = selected.takeIf { it in saved }
        if (!shuffle) return fallback
        val pool = shufflePool(saved, excluded)
        if (pool.isEmpty()) return fallback
        val fresh = pool.filter { it != lastPlayed }
        return (fresh.ifEmpty { pool }).random(random)
    }

    /** The saved videos shuffle picks from. */
    fun shufflePool(saved: List<String>, excluded: Set<String>) = saved.filter { it !in excluded }

    /**
     * Whether video [id] can be deleted from the list ([all]: every id in it, [saved]: those that can
     * play). The last one never can. With shuffle off the wake-up video ([selected]) can't be; with it
     * on, any can, as long as one saved video stays in the shuffle.
     */
    fun canDelete(
        id: String,
        all: List<String>,
        saved: List<String>,
        selected: String,
        shuffle: Boolean,
        excluded: Set<String>,
    ): Boolean {
        if (all.none { it != id }) return false
        if (!shuffle) return id != selected
        val pool = shufflePool(saved, excluded)
        return id !in pool || pool.size > 1
    }

    /** Whether video [id] can be unchecked in the shuffle: one saved video has to stay in it. */
    fun canLeaveShuffle(id: String, saved: List<String>, excluded: Set<String>) =
        shufflePool(saved, excluded).any { it != id }
}
