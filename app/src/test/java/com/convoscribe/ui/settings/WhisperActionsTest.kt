package com.convoscribe.ui.settings

import com.convoscribe.asr.WhisperProcessor
import com.convoscribe.asr.WhisperStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which Whisper actions Settings offers (issues #159, #183, #184). */
class WhisperActionsTest {

    private fun status(
        chip: String? = "Snapdragon 8 Gen 3",
        npu: Boolean = false,
        verified: Boolean = false,
        blocked: String? = null,
        cpu: Boolean = false,
        cpuChosen: Boolean = false,
        processor: WhisperProcessor? = if (cpuChosen) WhisperProcessor.CPU else null,
        gpu: Boolean = false
    ): WhisperStatus {
        val engine = when {
            processor == WhisperProcessor.GPU && gpu -> "gpu"
            cpuChosen -> "cpu"
            npu && verified && blocked == null -> "npu"
            cpu -> "cpu"
            else -> null
        }
        return WhisperStatus(engine, chip, npu, verified, blocked, cpu, cpuChosen, processor, gpu)
    }

    @Test
    fun chipWithoutAnNpuBuild_offersNothingExtra() {
        val none = WhisperActions(
            downloadNpu = false,
            downloadCpu = false,
            cpuAsFallback = false,
            checkNpu = false,
            downloadGpu = false
        )
        assertEquals(none, whisperActions(status(chip = null), checking = false))
        assertEquals(none, whisperActions(status(chip = null, cpu = true), checking = false))
    }

    @Test
    fun npuChip_nothingDownloaded_offersTheCpuModelToo() {
        val actions = whisperActions(status(), checking = false)
        assertEquals(true, actions.downloadCpu)
        assertEquals(false, actions.cpuAsFallback)
        assertEquals(false, actions.downloadGpu)
    }

    @Test
    fun verifiedNpu_stillOffersTheCpuModel_asAPlainDownload() {
        val actions = whisperActions(status(npu = true, verified = true), checking = false)
        assertEquals(true, actions.downloadCpu)
        assertEquals(false, actions.cpuAsFallback)
        assertEquals(false, actions.checkNpu)
        assertEquals(false, actions.downloadNpu)
    }

    @Test
    fun failedOrUncheckedNpu_offersTheCpuModelAsTheFallback_andACheck() {
        for (s in listOf(status(npu = true), status(npu = true, verified = true, blocked = "died"))) {
            val actions = whisperActions(s, checking = false)
            assertEquals(true, actions.downloadCpu)
            assertEquals(true, actions.cpuAsFallback)
            assertEquals(true, actions.checkNpu)
        }
    }

    @Test
    fun whileTheNpuIsChecked_noCpuDownloadNorCheck() {
        val actions = whisperActions(status(npu = true), checking = true)
        assertEquals(false, actions.downloadCpu)
        assertEquals(false, actions.checkNpu)
    }

    @Test
    fun cpuOnly_offersTheNpuBuild() {
        val actions = whisperActions(status(cpu = true), checking = false)
        assertEquals(true, actions.downloadNpu)
        assertEquals(false, actions.downloadCpu)
    }

    @Test
    fun bothDownloaded_andCpuChosen_offersNoDownloads() {
        val both = status(npu = true, verified = true, cpu = true, cpuChosen = true)
        val actions = whisperActions(both, checking = false)
        assertEquals(
            WhisperActions(
                downloadNpu = false,
                downloadCpu = false,
                cpuAsFallback = false,
                checkNpu = false,
                downloadGpu = false
            ),
            actions
        )
    }

    @Test
    fun gpuChosen_offersItsBuild_untilDownloaded() {
        for (chip in listOf("Snapdragon 8 Gen 3", null)) {
            assertEquals(true, whisperActions(status(chip = chip, processor = WhisperProcessor.GPU), false).downloadGpu)
            assertEquals(
                false,
                whisperActions(status(chip = chip, processor = WhisperProcessor.GPU, gpu = true), false).downloadGpu
            )
        }
    }

    @Test
    fun gpuOnly_onAChipWithoutAnNpuBuild_offersTheCpuModelAsItsFallback() {
        val actions = whisperActions(status(chip = null, processor = WhisperProcessor.GPU, gpu = true), false)
        assertEquals(true, actions.downloadCpu)
        assertEquals(false, actions.downloadNpu)
    }

    @Test
    fun processorChoice_offersTheNpuOnlyOnAChipWithABuild() {
        assertEquals(WhisperProcessor.entries, whisperProcessorOptions(status()))
        assertEquals(listOf(WhisperProcessor.GPU, WhisperProcessor.CPU), whisperProcessorOptions(status(chip = null)))
        assertEquals(WhisperProcessor.NPU, defaultWhisperProcessor(status()))
        assertEquals(WhisperProcessor.CPU, defaultWhisperProcessor(status(chip = null)))
    }
}
