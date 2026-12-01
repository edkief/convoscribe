package com.convoscribe.engine.litert

import com.convoscribe.asr.WhisperFeatures
import com.convoscribe.asr.WhisperGreedyDecoder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate

/**
 * Whisper Large-v3-Turbo converted for LiteRT (issue #184,
 * `scripts/convert-whisper-litert.sh`), run on the GPU: both graphs go
 * to LiteRT's GPU delegate with fp16 arithmetic. The only ops it does
 * not take, the decoder's two embedding lookups at its start, stay on
 * the CPU. A phone whose GPU LiteRT does not support, or a delegate that
 * fails to apply, is an exception here; nothing quietly runs the whole
 * model on the CPU instead.
 *
 * The converted model follows the interface of Qualcomm's NPU build
 * ([com.convoscribe.engine.qnn.WhisperQnnSession]) in float32, so
 * [WhisperGreedyDecoder] drives both:
 *  - encoder: `input_features` (1×128×3000) → `k_cache_cross_i`
 *    (20×1×64×1500) and `v_cache_cross_i` (20×1×1500×64), i = 0..3;
 *  - decoder: `input_ids` (int32 1×1), `position_ids` (int32 1),
 *    `attention_mask` (1×1×1×200), `k/v_cache_self_i_in` (20×1×64×199,
 *    20×1×199×64) and the cross caches → `logits` (1×51866) and
 *    `k/v_cache_self_i_out`.
 *
 * Tensors are bound by name ([WhisperLiteRtLayout]) to direct buffers
 * allocated once; each step's output self caches are the next step's
 * inputs (two sets, swapped). The compiled GPU programs are cached in
 * [cacheDir], so loading is quicker after the first time.
 *
 * Not thread-safe; one window at a time.
 */
internal class WhisperLiteRtSession private constructor(
    private val encoder: Interpreter,
    private val decoder: Interpreter,
    private val delegates: List<GpuDelegate>
) : AutoCloseable {

    private val features = floats(WhisperFeatures.MEL_BINS * WhisperFeatures.FRAMES)
    private val cross = WhisperLiteRtLayout.crossNames.associateWith { floats(WhisperLiteRtLayout.CROSS_CACHE_SIZE) }
    private var selfIn = WhisperLiteRtLayout.selfInputs.associateWith { floats(WhisperLiteRtLayout.SELF_CACHE_SIZE) }
    private var selfOut = selfIn.keys.associateWith { floats(WhisperLiteRtLayout.SELF_CACHE_SIZE) }
    private val tokenIds = ints(1)
    private val positions = ints(1)
    private val mask = floats(WhisperGreedyDecoder.MAX_TOKENS)
    private val logits = floats(WhisperLiteRtLayout.VOCAB)
    private val logitsOut = FloatArray(WhisperLiteRtLayout.VOCAB)

    /** Token ids Whisper predicts for one window of at most 30 s, after [prompt]. */
    fun transcribe(samples: FloatArray, prompt: IntArray): List<Int> {
        features.clear()
        features.asFloatBuffer().put(WhisperFeatures.compute(samples))
        cross.values.forEach(ByteBuffer::clear)
        encoder.runSignature(mapOf(WhisperLiteRtLayout.INPUT_FEATURES to features), cross)
        selfIn.values.forEach(::zero)
        return WhisperGreedyDecoder.decode(prompt) { token, position, openSlots -> step(token, position, openSlots) }
    }

    private fun step(token: Int, position: Int, openSlots: FloatArray): FloatArray {
        tokenIds.clear()
        tokenIds.putInt(0, token)
        positions.clear()
        positions.putInt(0, position)
        mask.clear()
        mask.asFloatBuffer().put(openSlots)
        val inputs = HashMap<String, Any>(WhisperLiteRtLayout.decoderInputs.size)
        inputs[WhisperLiteRtLayout.INPUT_IDS] = tokenIds
        inputs[WhisperLiteRtLayout.POSITION_IDS] = positions
        inputs[WhisperLiteRtLayout.ATTENTION_MASK] = mask
        selfIn.forEach { (name, buffer) -> inputs[name] = buffer.rewind() }
        cross.forEach { (name, buffer) -> inputs[name] = buffer.rewind() }
        val outputs = HashMap<String, Any>(WhisperLiteRtLayout.decoderOutputs.size)
        logits.clear()
        outputs[WhisperLiteRtLayout.LOGITS] = logits
        for ((input, output) in WhisperLiteRtLayout.selfCarry) outputs[output] = selfOut.getValue(input).clear()
        decoder.runSignature(inputs, outputs)
        // This step's outputs are the next step's inputs.
        selfIn = selfOut.also { selfOut = selfIn }
        logits.rewind()
        logits.asFloatBuffer().get(logitsOut)
        return logitsOut
    }

    override fun close() {
        decoder.close()
        encoder.close()
        delegates.forEach(GpuDelegate::close)
    }

    companion object {
        private fun floats(count: Int): ByteBuffer = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder())
        private fun ints(count: Int): ByteBuffer = floats(count)

        private fun zero(buffer: ByteBuffer) {
            buffer.clear()
            while (buffer.remaining() >= 8) buffer.putLong(0L)
            while (buffer.hasRemaining()) buffer.put(0)
            buffer.clear()
        }

        /**
         * Load `encoder.tflite` and `decoder.tflite` from [modelDir] on the
         * GPU, after checking `metadata.json` names the layout this session
         * reads. The first load compiles the GPU programs (slow) and keeps
         * them in [cacheDir]; a failure is thrown.
         */
        fun open(modelDir: File, cacheDir: File?): WhisperLiteRtSession {
            WhisperLiteRtLayout.check(File(modelDir, "metadata.json").readText())
            val supported = CompatibilityList().use { it.isDelegateSupportedOnThisDevice }
            check(supported) { "LiteRT does not support this phone's GPU" }
            cacheDir?.mkdirs()
            val delegates = mutableListOf<GpuDelegate>()
            val opened = mutableListOf<Interpreter>()
            try {
                for (part in listOf("encoder", "decoder")) {
                    val file = File(modelDir, "$part.tflite")
                    val gpuOptions = GpuDelegate.Options().apply {
                        setPrecisionLossAllowed(true)
                        setInferencePreference(GpuDelegate.Options.INFERENCE_PREFERENCE_SUSTAINED_SPEED)
                        if (cacheDir != null) setSerializationParams(cacheDir.absolutePath, cacheToken(part, file))
                    }
                    val delegate = GpuDelegate(gpuOptions).also(delegates::add)
                    opened += Interpreter(file, Interpreter.Options().addDelegate(delegate))
                }
            } catch (t: Throwable) {
                opened.forEach(Interpreter::close)
                delegates.forEach(GpuDelegate::close)
                throw t
            }
            return WhisperLiteRtSession(opened[0], opened[1], delegates)
        }

        /** Names one build of one graph, so a new build is compiled afresh. */
        private fun cacheToken(part: String, file: File): String =
            "whisper-$part-${WhisperLiteRtLayout.FORMAT}-${file.length()}-${file.lastModified()}"
    }
}
