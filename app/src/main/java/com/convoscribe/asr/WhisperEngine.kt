package com.convoscribe.asr

import android.util.Log
import com.convoscribe.TAG
import java.io.File
import kotlinx.coroutines.CancellationException

/**
 * What is on record about Whisper on the NPU (issue #159), written by the
 * NPU probe and by [WhisperEngine] itself
 * ([com.convoscribe.enginecheck.NpuAvailability] in the app).
 */
interface WhisperNpuState {
    /** Why Whisper must not use the NPU, or `null`. */
    fun blockedReason(): String?

    /** The probe ran Whisper cleanly on the NPU. */
    fun isVerified(): Boolean

    fun markFailed(reason: String)
}

/**
 * Whisper's last failure on the GPU (issue #184), written by
 * [WhisperEngine] and cleared when the GPU is chosen again.
 */
interface WhisperGpuState {
    /** Why Whisper is not using the GPU, or `null`. */
    fun blockedReason(): String?

    fun markFailed(reason: String)

    /** No GPU on record: nothing ever fails. */
    object None : WhisperGpuState {
        override fun blockedReason(): String? = null
        override fun markFailed(reason: String) = Unit
    }
}

/**
 * The processor the user chose for Whisper (issue #184), or `null` in
 * the settings for the default: the NPU once it is verified, otherwise
 * the CPU. [NPU] behaves like the default; it is there to be picked.
 */
enum class WhisperProcessor { NPU, GPU, CPU }

/** Which recognizer Whisper uses on this device right now, and why (issues #159, #184). */
data class WhisperStatus(
    /** `"npu"`, `"gpu"`, `"cpu"`, or `null` when Whisper cannot run. */
    val engine: String?,
    /** The chip's marketing name when it has a published NPU build. */
    val npuChip: String?,
    val npuInstalled: Boolean,
    val npuVerified: Boolean,
    val npuBlockedReason: String?,
    val cpuInstalled: Boolean,
    /**
     * *CPU* is chosen (issue #183), the CPU model is downloaded and the
     * chip has an NPU build: the CPU is used by choice.
     */
    val cpuChosen: Boolean = false,
    /** The processor chosen in the settings, `null` for the default. */
    val processor: WhisperProcessor? = null,
    /** The GPU build (issue #184) is downloaded. */
    val gpuInstalled: Boolean = false,
    /** Why the GPU is not used although it is chosen, or `null`. */
    val gpuBlockedReason: String? = null
) {
    /** The chip has an NPU build, so the NPU download is offered. */
    val npuSupported: Boolean get() = npuChip != null

    /** Anything of Whisper is downloaded. */
    val anyInstalled: Boolean get() = npuInstalled || cpuInstalled || gpuInstalled

    /** *GPU* is chosen. */
    val gpuChosen: Boolean get() = processor == WhisperProcessor.GPU
}

/**
 * On-device Whisper (issues #158, #159, #184): the GPU build when *GPU*
 * is chosen ([processor]) and it is downloaded, with no failure on
 * record; otherwise the NPU build when this chip has one, it is
 * downloaded and the NPU probe ran it cleanly (and no failure is on
 * record since); otherwise the CPU model when it is downloaded. *CPU*
 * (issue #183) uses the CPU model whenever that is downloaded.
 *
 * A failure on the GPU or the NPU is recorded ([gpuState], [npuState]),
 * so later calls skip it, and the same call is retried on the next
 * recognizer in that order; when none is left it is rethrown and the
 * caller keeps its live transcript. [describe] names the recognizer that
 * produced the last result, so the session records `gpu`, `npu` or `cpu`.
 *
 * Choosing *CPU* keeps what is on record about the NPU, so choosing it
 * again goes back to the NPU without a new check.
 */
class WhisperEngine(
    private val npu: WhisperRecognizer,
    private val cpu: WhisperRecognizer,
    private val npuChip: () -> String?,
    private val npuInstalled: () -> Boolean,
    private val cpuInstalled: () -> Boolean,
    private val npuState: WhisperNpuState,
    private val processor: () -> WhisperProcessor? = { null },
    private val gpu: WhisperRecognizer? = null,
    private val gpuInstalled: () -> Boolean = { false },
    private val gpuState: WhisperGpuState = WhisperGpuState.None
) : FileRecognizer {

    @Volatile
    private var lastUsed: FileRecognizer? = null

    fun status(): WhisperStatus {
        val chip = npuChip()
        val choice = processor()
        val npuOn = chip != null && npuInstalled()
        val blocked = npuState.blockedReason()
        val verified = npuState.isVerified()
        val cpuOn = cpuInstalled()
        val gpuOn = gpu != null && gpuInstalled()
        val gpuBlocked = gpuState.blockedReason()
        val cpuChosen = chip != null && cpuOn && choice == WhisperProcessor.CPU
        val engine = when {
            choice == WhisperProcessor.GPU && gpuOn && gpuBlocked == null -> GPU
            cpuChosen -> CPU
            npuOn && verified && blocked == null -> NPU
            cpuOn -> CPU
            else -> null
        }
        return WhisperStatus(
            engine = engine,
            npuChip = chip,
            npuInstalled = npuOn,
            npuVerified = verified,
            npuBlockedReason = blocked,
            cpuInstalled = cpuOn,
            cpuChosen = cpuChosen,
            processor = choice,
            gpuInstalled = gpuOn,
            gpuBlockedReason = gpuBlocked.takeIf { choice == WhisperProcessor.GPU }
        )
    }

    /** Whisper can transcribe now, on the GPU, the NPU or the CPU. */
    fun isAvailable(): Boolean = status().engine != null

    override suspend fun transcribe(
        file: File,
        language: String,
        onProgress: (Float) -> Unit
    ): List<TranscriptEvent.Final> {
        // At most GPU, then NPU, then CPU: each failure takes one off.
        while (true) {
            val engine = status().engine ?: throw IllegalStateException("Whisper is not downloaded")
            val recognizer = recognizer(engine)
            if (engine == CPU) return recognizer.transcribe(file, language, onProgress).also { lastUsed = recognizer }
            try {
                return recognizer.transcribe(file, language, onProgress).also { lastUsed = recognizer }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                failed(engine, t)
                onProgress(0f)
            }
        }
    }

    /**
     * Whisper kept loaded for a live recording (issue #160), on the
     * recognizer [transcribe] would use. A failure to open or decode on
     * the GPU or the NPU is recorded like one in [transcribe], and the
     * decoder carries on with the next recognizer (retrying the segment)
     * when there is one; otherwise the failure is thrown.
     */
    fun openDecoder(language: String): WhisperDecoder {
        val engine = status().engine ?: throw IllegalStateException("Whisper is not downloaded")
        if (engine == CPU) return cpu.openDecoder(language)
        val first = try {
            recognizer(engine).openDecoder(language)
        } catch (t: Throwable) {
            null.also { failed(engine, t) }
        }
        return first?.let { FallbackDecoder(it, engine, language) } ?: openDecoder(language)
    }

    private fun recognizer(engine: String): WhisperRecognizer = when (engine) {
        GPU -> requireNotNull(gpu)
        NPU -> npu
        else -> cpu
    }

    /**
     * Record a failure on [engine] (the GPU or the NPU); throws when no
     * other recognizer is left to fall back to.
     */
    private fun failed(engine: String, t: Throwable) {
        val reason = t.message ?: t.toString()
        val label = engine.uppercase()
        Log.w(TAG, "Whisper failed on the $label; not using it from now on", t)
        if (engine == GPU) gpuState.markFailed(reason) else npuState.markFailed(reason)
        if (status().engine == null) {
            throw IllegalStateException(
                "Whisper failed on the $label ($reason). Download the CPU model in Settings to use it instead.",
                t
            )
        }
    }

    /** A GPU or NPU decoder, swapped for the next recognizer's on its first failure. */
    private inner class FallbackDecoder(
        private var current: WhisperDecoder,
        private val engine: String,
        private val language: String
    ) : WhisperDecoder {
        private var onFirst = true

        override val info: EngineInfo get() = current.info

        override fun decode(samples: FloatArray): String {
            if (!onFirst) return current.decode(samples)
            return try {
                current.decode(samples)
            } catch (t: Throwable) {
                // Throws when nothing is left; [close] still releases
                // this decoder then.
                failed(engine, t)
                runCatching { current.close() }
                onFirst = false
                current = openDecoder(language)
                current.decode(samples)
            }
        }

        override fun close() = current.close()
    }

    override fun describe(): EngineInfo = (lastUsed ?: recognizer(status().engine ?: CPU)).describe()

    private companion object {
        const val GPU = "gpu"
        const val NPU = "npu"
        const val CPU = "cpu"
    }
}
