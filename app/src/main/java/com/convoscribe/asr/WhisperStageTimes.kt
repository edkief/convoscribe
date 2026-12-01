package com.convoscribe.asr

/**
 * Time Whisper spent in its encoder (once per window of at most 30 s)
 * and in its decoder (once per token), since its [WhisperDecoder] was
 * opened. The engine check reports them apart, which tells a slow
 * encoder from a slow decoder at a glance (issue #184).
 */
data class WhisperStageTimes(
    val windows: Int,
    val encoderMs: Long,
    val steps: Int,
    val decoderMs: Long
) {
    /** Mean encoder time per window; `0` before the first. */
    val encoderMsPerWindow: Long get() = if (windows == 0) 0L else encoderMs / windows

    /** Mean decoder time per token; `0.0` before the first. */
    val decoderMsPerStep: Double get() = if (steps == 0) 0.0 else decoderMs.toDouble() / steps
}

/**
 * Adds up the time of the encoder and decoder calls run through it.
 * Not thread-safe, like the sessions that use it.
 */
internal class WhisperStageClock(private val nanos: () -> Long = System::nanoTime) {
    private var windows = 0
    private var encoderNs = 0L
    private var steps = 0
    private var decoderNs = 0L

    fun <T> encoder(block: () -> T): T {
        val start = nanos()
        try {
            return block()
        } finally {
            encoderNs += nanos() - start
            windows++
        }
    }

    fun <T> step(block: () -> T): T {
        val start = nanos()
        try {
            return block()
        } finally {
            decoderNs += nanos() - start
            steps++
        }
    }

    fun times(): WhisperStageTimes =
        WhisperStageTimes(windows, encoderNs / 1_000_000L, steps, decoderNs / 1_000_000L)
}
