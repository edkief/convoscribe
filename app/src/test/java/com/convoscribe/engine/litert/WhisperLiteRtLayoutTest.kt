package com.convoscribe.engine.litert

import com.convoscribe.asr.WhisperGreedyDecoder
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The LiteRT Whisper build's tensor names and `metadata.json` check (issue #184). */
class WhisperLiteRtLayoutTest {

    /** What `scripts/whisper_litert/convert.py` writes, trimmed to the keys the check reads. */
    private fun metadata(format: String = WhisperLiteRtLayout.FORMAT, layers: Int = 4, maxTokens: Int = 200) =
        """{"model": "openai/whisper-large-v3-turbo", "format": "$format", """ +
            """"layers": $layers, "max_tokens": $maxTokens}"""

    @Test
    fun theConverterOutput_passes() {
        WhisperLiteRtLayout.check(metadata())
    }

    @Test
    fun anotherFormatOrShape_isRefused() {
        for (bad in listOf(metadata(format = "other"), metadata(layers = 32), metadata(maxTokens = 448), "not json")) {
            assertThrows(IllegalStateException::class.java) { WhisperLiteRtLayout.check(bad) }
        }
    }

    @Test
    fun decoderNames_matchTheConverter() {
        assertEquals(3 + 8 + 8, WhisperLiteRtLayout.decoderInputs.size)
        assertEquals(1 + 8, WhisperLiteRtLayout.decoderOutputs.size)
        assertTrue("k_cache_self_3_in" in WhisperLiteRtLayout.decoderInputs)
        assertTrue("v_cache_cross_0" in WhisperLiteRtLayout.decoderInputs)
        assertEquals("k_cache_self_0_in" to "k_cache_self_0_out", WhisperLiteRtLayout.selfCarry.first())
        assertEquals(20 * 64 * 199, WhisperLiteRtLayout.SELF_CACHE_SIZE)
    }

    @Test
    fun theConverterWritesTheSameNames() {
        // The scripts that make the build share layout.py; this keeps the
        // two sides from drifting apart.
        val dir = listOf(File("../scripts/whisper_litert"), File("scripts/whisper_litert")).first { it.isDirectory }
        val layout = File(dir, "layout.py").readText()
        assertTrue(layout.contains("FORMAT = \"${WhisperLiteRtLayout.FORMAT}\""))
        assertTrue(layout.contains("MAX_TOKENS = ${WhisperGreedyDecoder.MAX_TOKENS}"))
        val static = File(dir, "whisper_static.py").readText()
        for (name in listOf("input_ids", "position_ids", "attention_mask", "logits", "input_features")) {
            assertTrue(name, static.contains("\"$name\""))
        }
    }
}
