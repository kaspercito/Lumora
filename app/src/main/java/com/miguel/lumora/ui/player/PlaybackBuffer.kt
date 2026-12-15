package com.lagradost.cloudstream3.ui.player

internal class PlaybackBuffer(
    tv: Boolean,
    lowMemory: Boolean,
    requestedBytes: Long,
    requestedMs: Long,
    defaultBytes: Int,
    defaultMinMs: Int,
    defaultMaxMs: Int,
    startupMs: Int,
    resumeMs: Int,
) {
    private val constrained = tv && lowMemory
    val targetBytes = when {
        requestedBytes > 0 -> requestedBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        constrained -> 32 * 1024 * 1024
        tv -> 64 * 1024 * 1024
        else -> defaultBytes
    }
    val backMs = when {
        constrained -> 0
        tv -> 5_000
        else -> 30_000
    }
    // Media3 requires both playback thresholds <= min <= max, even for custom durations.
    val maxMs = when {
        requestedMs > 0 -> requestedMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        constrained -> 25_000
        else -> defaultMaxMs
    }.coerceAtLeast(maxOf(startupMs, resumeMs))
    val minMs = defaultMinMs.coerceIn(maxOf(startupMs, resumeMs), maxMs)
}
