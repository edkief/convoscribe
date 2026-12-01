package com.convoscribe.engine.litert

import com.convoscribe.asr.EngineInfo
import com.convoscribe.asr.SpeechChunker
import com.convoscribe.asr.TextNormalizer
import com.convoscribe.asr.TranscriptEvent
import com.convoscribe.asr.WhisperDecoder
import com.convoscribe.asr.WhisperRecognizer
import com.convoscribe.asr.WhisperTokens
import com.convoscribe.engine.sherpa.SherpaVoiceDetector
import com.convoscribe.models.ModelCatalog
import com.convoscribe.models.ModelStore
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * On-device Whisper Large-v3-Turbo on the GPU through LiteRT (issue
 * #184, experimental; the encoder on the GPU, the decoder on the CPU,
 * see [WhisperLiteRtSession]): a [WhisperRecognizer] over
 * [ModelCatalog.WHISPER_GPU], one build for every chip. Like the NPU
 * recognizer ([com.convoscribe.engine.qnn.QnnWhisperRecognizer]),
 * Silero VAD cuts the recording into speech segments of at most 28 s
 * ([SpeechChunker]) and each one becomes one line.
 *
 * The model (about 1.6 GB) is loaded for each call and released
 * afterwards (the first load also compiles it for this GPU, which is
 * then cached); live Whisper keeps it loaded through [openDecoder]. A
 * failure to load or run it is thrown; [com.convoscribe.asr.WhisperEngine]
 * then records it and falls back to the CPU.
 */
class LiteRtWhisperRecognizer(
    private val store: ModelStore,
    /** Where the compiled GPU program is kept between loads. */
    private val gpuCacheDir: File? = null,
    /** CPU threads for the decoder, read at each load (the Settings thread count). */
    private val numThreads: () -> Int = { 4 },
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default
) : WhisperRecognizer {

    /** The GPU build, the token table and the VAD are downloaded. */
    fun isInstalled(): Boolean = ModelCatalog.whisperGpuBundles.all(store::isInstalled)

    override suspend fun transcribe(
        file: File,
        language: String,
        onProgress: (Float) -> Unit
    ): List<TranscriptEvent.Final> = withContext(dispatcher) {
        openDecoder(language).use { transcribeWith(it, file, onProgress) }
    }

    override suspend fun transcribeWith(
        decoder: WhisperDecoder,
        file: File,
        onProgress: (Float) -> Unit
    ): List<TranscriptEvent.Final> = withContext(dispatcher) {
        SherpaVoiceDetector(store.fileFor(ModelCatalog.VAD_SILERO, "silero_vad.onnx")).use { vad ->
            val finals = mutableListOf<TranscriptEvent.Final>()
            SpeechChunker.chunk(file, vad, onProgress = onProgress) { span ->
                currentCoroutineContext().ensureActive()
                span.lineOf(decoder.decode(span.samples))?.let(finals::add)
            }
            finals
        }
    }

    override fun openDecoder(language: String): WhisperDecoder {
        ModelCatalog.whisperGpuBundles.firstOrNull { !store.isInstalled(it) }?.let {
            throw IllegalStateException("Model not installed: ${it.id}")
        }
        val prompt = WhisperTokens.prompt(language)
        val tokens = WhisperTokens.load(store.fileFor(ModelCatalog.WHISPER_TOKENS, "turbo-tokens.txt"))
        val session = WhisperLiteRtSession.open(store.bundleDir(ModelCatalog.WHISPER_GPU), gpuCacheDir, numThreads())
        return object : WhisperDecoder {
            override val info = describe()

            override val stageTimes get() = session.stageTimes

            override fun decode(samples: FloatArray): String =
                TextNormalizer.normalize(tokens.decode(session.transcribe(samples, prompt)))

            override fun close() = session.close()
        }
    }

    override fun describe(): EngineInfo = EngineInfo(engine = "gpu", model = ModelCatalog.WHISPER_GPU.id)
}
