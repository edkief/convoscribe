package com.convoscribe.engine.litert

import com.convoscribe.asr.WhisperGreedyDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Tensor names and sizes of the LiteRT Whisper build (issue #184), as
 * `scripts/whisper_litert/convert.py` writes them, and the check of its
 * `metadata.json`.
 */
internal object WhisperLiteRtLayout {
    const val FORMAT = "convoscribe-whisper-litert-1"
    const val LAYERS = 4
    private const val HEADS = 20
    private const val HEAD_DIM = 64
    private const val ENCODED = 1_500

    const val INPUT_FEATURES = "input_features"
    const val INPUT_IDS = "input_ids"
    const val POSITION_IDS = "position_ids"
    const val ATTENTION_MASK = "attention_mask"
    const val LOGITS = "logits"

    /** Floats in one self-attention cache (`20×1×64×199`). */
    const val SELF_CACHE_SIZE = HEADS * HEAD_DIM * (WhisperGreedyDecoder.MAX_TOKENS - 1)

    /** Floats in one cross-attention cache (`20×1×64×1500`). */
    const val CROSS_CACHE_SIZE = HEADS * HEAD_DIM * ENCODED

    /** Whisper Large-v3's vocabulary, the logits' size. */
    const val VOCAB = 51_866

    private val selfNames = (0 until LAYERS).flatMap { i -> listOf("k_cache_self_$i", "v_cache_self_$i") }

    val crossNames: List<String> = (0 until LAYERS).flatMap { i -> listOf("k_cache_cross_$i", "v_cache_cross_$i") }
    val selfInputs: List<String> = selfNames.map { "${it}_in" }

    /** Each decoder output cache and the input it becomes on the next step. */
    val selfCarry: List<Pair<String, String>> = selfNames.map { "${it}_in" to "${it}_out" }

    val decoderInputs: List<String> = listOf(INPUT_IDS, POSITION_IDS, ATTENTION_MASK) + selfInputs + crossNames
    val decoderOutputs: List<String> = listOf(LOGITS) + selfNames.map { "${it}_out" }

    private val json = Json { ignoreUnknownKeys = true }

    /** Throws unless [metadata] describes this layout. */
    fun check(metadata: String) {
        val root = runCatching { json.parseToJsonElement(metadata).jsonObject }.getOrNull()
            ?: throw IllegalStateException("Whisper GPU model: metadata.json is not valid JSON")
        val format = root["format"]?.jsonPrimitive?.contentOrNull
        check(format == FORMAT) { "Whisper GPU model: unknown format $format, expected $FORMAT" }
        val layers = root["layers"]?.jsonPrimitive?.int
        val maxTokens = root["max_tokens"]?.jsonPrimitive?.int
        check(layers == LAYERS && maxTokens == WhisperGreedyDecoder.MAX_TOKENS) {
            "Whisper GPU model: $layers layers and $maxTokens tokens, " +
                "expected $LAYERS and ${WhisperGreedyDecoder.MAX_TOKENS}"
        }
    }
}
