package com.convoscribe.engine.litert

import com.convoscribe.asr.WhisperFeatures
import com.convoscribe.asr.WhisperGreedyDecoder
import com.convoscribe.asr.WhisperStageClock
import com.convoscribe.asr.WhisperStageTimes
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.File

/**
 * Whisper Large-v3-Turbo converted for LiteRT (issue #184,
 * `scripts/convert-whisper-litert.sh`), run through LiteRT 2.x's
 * [CompiledModel] (#186): the encoder on the GPU with fp16 arithmetic, the
 * decoder on the CPU (XNNPack) with numThreads threads.
 *
 * The decoder stays off the GPU on purpose. It runs once per token, and on
 * LiteRT 1.4.2 copying its inputs to the GPU and its outputs back on every
 * call (about 70 MB of caches in and 8 MB out per token) cost more than
 * the GPU saved: 25 ms a token against 17 ms on four CPU cores on a
 * Snapdragon 8 Elite. LiteRT 2.x can keep buffers on the GPU between
 * calls, which may change that; it has not been timed. The encoder runs
 * once per window, so its copies do not matter. A phone whose GPU LiteRT
 * does not support, or an encoder op the GPU cannot run, is an exception
 * here (CPU fallback is disabled); nothing quietly runs the encoder on
 * the CPU instead.
 *
 * The converted model follows the interface of Qualcomm's NPU build
 * ([com.convoscribe.engine.qnn.WhisperQnnSession]) in float32, so
 * [WhisperGreedyDecoder] drives both:
 *  - encoder: `input_features` (1×128×3000) → `k_cache_cross_i`
 *    (1×20×64×1500) and `v_cache_cross_i` (1×20×1500×64), i = 0..3:
 *    the bytes of the decoder's 20×1×… cross inputs;
 *  - decoder: `input_ids` (int32 1×1), `position_ids` (int32 1),
 *    `attention_mask` (1×1×1×200), `k/v_cache_self_i_in` (20×1×64×199,
 *    20×1×199×64) and the cross caches → `logits` (1×51866) and
 *    `k/v_cache_self_i_out`.
 *
 * Tensors are bound by name ([WhisperLiteRtLayout]) to [TensorBuffer]s
 * created once. After the encoder runs, each cross cache is copied from
 * its (GPU) output into the decoder's (CPU) input, once per window. Each
 * decoder step's output self caches are the next step's inputs: two sets
 * of buffers, swapped, so nothing is copied between steps. The compiled
 * GPU program is cached in [cacheDir], so loading is quicker after the
 * first time.
 *
 * Not thread-safe; one window at a time.
 */
internal class WhisperLiteRtSession private constructor(
    private val env: Environment,
    private val encoder: CompiledModel,
    private val decoder: CompiledModel
) : AutoCloseable {

    private val clock = WhisperStageClock()

    /** Encoder and decoder time since the session was opened. */
    val stageTimes: WhisperStageTimes get() = clock.times()

    private val buffers = mutableListOf<TensorBuffer>()
    private fun TensorBuffer.owned(): TensorBuffer = also(buffers::add)

    private val features = encoder.createInputBuffer(WhisperLiteRtLayout.INPUT_FEATURES).owned()
    private val crossOut = WhisperLiteRtLayout.crossNames.associateWith { encoder.createOutputBuffer(it).owned() }
    private val crossIn = WhisperLiteRtLayout.crossNames.associateWith { decoder.createInputBuffer(it).owned() }

    // Both sets are made as the `_in` tensors' buffers, so either can be bound as input or output.
    private var selfIn = WhisperLiteRtLayout.selfInputs.associateWith { decoder.createInputBuffer(it).owned() }
    private var selfOut = WhisperLiteRtLayout.selfInputs.associateWith { decoder.createInputBuffer(it).owned() }
    private val tokenIds = decoder.createInputBuffer(WhisperLiteRtLayout.INPUT_IDS).owned()
    private val positions = decoder.createInputBuffer(WhisperLiteRtLayout.POSITION_IDS).owned()
    private val mask = decoder.createInputBuffer(WhisperLiteRtLayout.ATTENTION_MASK).owned()
    private val logits = decoder.createOutputBuffer(WhisperLiteRtLayout.LOGITS).owned()

    private val tokenValue = IntArray(1)
    private val positionValue = IntArray(1)
    private val zeroSelf = FloatArray(WhisperLiteRtLayout.SELF_CACHE_SIZE)

    /** Token ids Whisper predicts for one window of at most 30 s, after [prompt]. */
    fun transcribe(samples: FloatArray, prompt: IntArray): List<Int> {
        features.writeFloat(WhisperFeatures.compute(samples))
        clock.encoder {
            encoder.run(mapOf(WhisperLiteRtLayout.INPUT_FEATURES to features), crossOut)
            for ((name, out) in crossOut) crossIn.getValue(name).writeFloat(out.readFloat())
        }
        selfIn.values.forEach { it.writeFloat(zeroSelf) }
        return WhisperGreedyDecoder.decode(prompt) { token, position, openSlots -> step(token, position, openSlots) }
    }

    private fun step(token: Int, position: Int, openSlots: FloatArray): FloatArray {
        tokenValue[0] = token
        tokenIds.writeInt(tokenValue)
        positionValue[0] = position
        positions.writeInt(positionValue)
        mask.writeFloat(openSlots)
        val inputs = HashMap<String, TensorBuffer>(WhisperLiteRtLayout.decoderInputs.size)
        inputs[WhisperLiteRtLayout.INPUT_IDS] = tokenIds
        inputs[WhisperLiteRtLayout.POSITION_IDS] = positions
        inputs[WhisperLiteRtLayout.ATTENTION_MASK] = mask
        inputs.putAll(selfIn)
        inputs.putAll(crossIn)
        val outputs = HashMap<String, TensorBuffer>(WhisperLiteRtLayout.decoderOutputs.size)
        outputs[WhisperLiteRtLayout.LOGITS] = logits
        for ((input, output) in WhisperLiteRtLayout.selfCarry) outputs[output] = selfOut.getValue(input)
        clock.step { decoder.run(inputs, outputs) }
        // This step's outputs are the next step's inputs.
        selfIn = selfOut.also { selfOut = selfIn }
        return logits.readFloat()
    }

    override fun close() {
        buffers.forEach(TensorBuffer::close)
        decoder.close()
        encoder.close()
        env.close()
    }

    companion object {
        /**
         * Load `encoder.tflite` from [modelDir] on the GPU and
         * `decoder.tflite` on the CPU with [numThreads] threads, after
         * checking `metadata.json` names the layout this session reads.
         * The first load compiles the encoder's GPU program (slow) and
         * keeps it in [cacheDir]; a failure is thrown.
         */
        fun open(modelDir: File, cacheDir: File?, numThreads: Int): WhisperLiteRtSession {
            WhisperLiteRtLayout.check(File(modelDir, "metadata.json").readText())
            val env = Environment.create()
            var encoder: CompiledModel? = null
            var decoder: CompiledModel? = null
            try {
                check(Accelerator.GPU in env.getAvailableAccelerators()) { "LiteRT does not support this phone's GPU" }
                cacheDir?.mkdirs()
                val encoderFile = File(modelDir, "encoder.tflite")
                val gpu = CompiledModel.GpuOptions(
                    precision = CompiledModel.GpuOptions.Precision.FP16,
                    serializationDir = cacheDir?.absolutePath,
                    modelCacheKey = cacheDir?.let { cacheToken("encoder", encoderFile) },
                    serializeProgramCache = cacheDir != null
                )
                encoder = CompiledModel.create(
                    encoderFile.absolutePath,
                    CompiledModel.Options(Accelerator.GPU).apply { gpuOptions = gpu }.disableAutoFallbackToCpu(),
                    env
                )
                decoder = CompiledModel.create(
                    File(modelDir, "decoder.tflite").absolutePath,
                    CompiledModel.Options(Accelerator.CPU).apply {
                        cpuOptions = CompiledModel.CpuOptions(numThreads = numThreads)
                    },
                    env
                )
                return WhisperLiteRtSession(env, encoder, decoder)
            } catch (t: Throwable) {
                decoder?.close()
                encoder?.close()
                env.close()
                throw t
            }
        }

        /** Names one build of one graph for LiteRT 2.x, so a new build is compiled afresh. */
        private fun cacheToken(part: String, file: File): String =
            "whisper-$part-litert2-${WhisperLiteRtLayout.FORMAT}-${file.length()}-${file.lastModified()}"
    }
}
