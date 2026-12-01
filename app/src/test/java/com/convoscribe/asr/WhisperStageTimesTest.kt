package com.convoscribe.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WhisperStageTimesTest {

    @Test
    fun clock_addsUpEncoderAndDecoderCallsApart() {
        var now = 0L
        val clock = WhisperStageClock { now }
        clock.encoder { now += 2_000_000_000L }
        repeat(4) { clock.step { now += 25_000_000L } }
        assertEquals(WhisperStageTimes(windows = 1, encoderMs = 2_000, steps = 4, decoderMs = 100), clock.times())
        assertEquals(25.0, clock.times().decoderMsPerStep, 1e-9)
        assertEquals(2_000L, clock.times().encoderMsPerWindow)
    }

    @Test
    fun clock_countsACallThatThrows() {
        var now = 0L
        val clock = WhisperStageClock { now }
        assertThrows(IllegalStateException::class.java) {
            clock.step<Unit> {
                now += 5_000_000L
                error("decoder failed")
            }
        }
        assertEquals(1, clock.times().steps)
        assertEquals(5L, clock.times().decoderMs)
    }

    @Test
    fun noCalls_meanZero() {
        val times = WhisperStageClock { 0L }.times()
        assertEquals(0L, times.encoderMsPerWindow)
        assertEquals(0.0, times.decoderMsPerStep, 1e-9)
    }
}
