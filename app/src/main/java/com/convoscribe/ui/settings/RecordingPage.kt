package com.convoscribe.ui.settings

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.convoscribe.R
import com.convoscribe.asr.WhisperProcessor
import com.convoscribe.asr.WhisperStatus
import com.convoscribe.enginecheck.LiveCleanupVerdict
import com.convoscribe.models.ModelCatalog
import com.convoscribe.settings.FloatingShape
import com.convoscribe.settings.ServiceSource
import com.convoscribe.settings.SettingsRepository
import com.convoscribe.settings.isUnencryptedUrl
import com.convoscribe.ui.components.ChoiceGroup
import com.convoscribe.ui.components.Disclosure
import com.convoscribe.ui.components.ErrorBanner
import com.convoscribe.ui.components.FieldLabel
import com.convoscribe.ui.components.InlineProgress
import com.convoscribe.ui.components.NavRow
import com.convoscribe.ui.components.NoticeText
import com.convoscribe.ui.components.SectionCard
import com.convoscribe.ui.components.SupportingText
import com.convoscribe.ui.components.SwitchRow
import com.convoscribe.ui.theme.AppTheme
import kotlin.math.roundToInt

/**
 * "Recording" section: the floating control over other apps (issue
 * #7) and, while it is on, its shape (issue #21; [floatingShape]
 * `null` shows the device default). While it is on but the permission
 * is missing, says so and offers to open the system page.
 */
@Composable
internal fun RecordingSection(
    floatingControl: Boolean,
    floatingShape: String?,
    overlayGranted: Boolean,
    onFloatingControlChange: (Boolean) -> Unit,
    onFloatingShapeChange: (String) -> Unit,
    onAllowOverlay: () -> Unit
) {
    SectionCard(
        modifier = Modifier.widthIn(max = AppTheme.sizes.contentMaxWidth),
        title = stringResource(R.string.settings_section_recording)
    ) {
        SwitchRow(
            label = stringResource(R.string.settings_floating_control_label),
            help = stringResource(R.string.settings_floating_control_help),
            checked = floatingControl,
            onCheckedChange = onFloatingControlChange
        )
        if (floatingControl) {
            FieldLabel(text = stringResource(R.string.settings_floating_shape_label))
            ChoiceGroup(
                options = FLOATING_SHAPES.map { (shape, label) -> shape.key to stringResource(label) },
                selected = FloatingShape.resolve(floatingShape, AppTheme.isEink).key,
                onSelect = onFloatingShapeChange
            )
            SupportingText(text = stringResource(R.string.settings_floating_shape_help))
        }
        if (floatingControl && !overlayGranted) {
            NoticeText(text = stringResource(R.string.settings_floating_control_needs_permission))
            TextButton(onClick = onAllowOverlay) {
                Text(text = stringResource(R.string.settings_floating_control_allow))
            }
        }
    }
}

private val FLOATING_SHAPES = listOf(
    FloatingShape.MINIMAL to R.string.settings_floating_shape_minimal,
    FloatingShape.STANDARD to R.string.settings_floating_shape_standard,
    FloatingShape.EXPANDED to R.string.settings_floating_shape_expanded
)

/**
 * "Language and engine": the default language with its model status
 * (and *Delete French model* whenever that bundle is on disk, in use or
 * not, as it is worth ≈71 MB), the speech engine, and Engine check. All
 * written immediately.
 */
@Composable
internal fun TranscriptionSection(
    engine: String,
    language: String,
    frenchModelInstalled: Boolean,
    selectedLanguageModelInstalled: Boolean,
    selectedLanguageModelMissingBytes: Long,
    onEngineChange: (String) -> Unit,
    onLanguageChange: (String) -> Unit,
    onEngineCheck: () -> Unit,
    onDeleteFrenchModel: () -> Unit
) {
    SectionCard(
        modifier = Modifier.widthIn(max = AppTheme.sizes.contentMaxWidth),
        title = stringResource(R.string.settings_section_transcription)
    ) {
        FieldLabel(text = stringResource(R.string.settings_transcription_language_label))
        SupportingText(text = stringResource(R.string.settings_defaults_help))
        ChoiceGroup(
            options = listOf(
                "en" to stringResource(R.string.settings_transcription_language_en),
                "fr" to stringResource(R.string.settings_transcription_language_fr)
            ),
            selected = if (language == "en") "en" else "fr",
            onSelect = onLanguageChange
        )
        if (selectedLanguageModelInstalled) {
            SupportingText(text = stringResource(R.string.settings_transcription_language_model_installed))
        } else {
            SupportingText(
                text = stringResource(
                    R.string.settings_transcription_language_model_missing,
                    (selectedLanguageModelMissingBytes / 1_000_000L).toInt()
                )
            )
        }
        if (frenchModelInstalled) {
            TextButton(onClick = onDeleteFrenchModel) {
                Text(text = stringResource(R.string.settings_transcription_language_delete_fr))
            }
        }
        FieldLabel(text = stringResource(R.string.settings_transcription_engine))
        ChoiceGroup(
            options = listOf(
                "npu" to stringResource(R.string.settings_transcription_engine_npu),
                "cpu" to stringResource(R.string.settings_transcription_engine_cpu)
            ),
            selected = if (engine == "npu") "npu" else "cpu",
            onSelect = onEngineChange
        )
        SupportingText(text = stringResource(R.string.settings_transcription_engine_help))
        if (language == "fr") {
            // French only runs on the CPU engine; the selector keeps its value for English.
            SupportingText(text = stringResource(R.string.settings_transcription_french_uses_cpu))
        }
        NavRow(
            label = stringResource(R.string.settings_transcription_engine_check),
            onClick = onEngineCheck
        )
    }
}

/** The page's expert setting: CPU threads. */
@Composable
internal fun RecordingAdvanced(threads: Int, onThreadsChange: (Int) -> Unit) {
    Disclosure(
        title = stringResource(R.string.settings_advanced),
        summary = stringResource(R.string.settings_recording_advanced_summary, threads),
        modifier = Modifier.widthIn(max = AppTheme.sizes.contentMaxWidth)
    ) {
        FieldLabel(text = stringResource(R.string.settings_transcription_threads_label))
        Slider(
            value = threads.toFloat(),
            onValueChange = { onThreadsChange(it.toInt().coerceIn(1, 8)) },
            valueRange = 1f..8f,
            steps = 6,
            modifier = Modifier.fillMaxWidth()
        )
        Text(text = threads.toString(), style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * "Noise cleanup" section (issue #37): the optional cleanup model,
 * downloaded or removed here, and whether new conversations clean
 * their audio live ([cleanByDefault], written immediately; the Record
 * screen can change it per conversation). A finished session can be
 * cleaned afterwards from its menu either way.
 */
@Composable
internal fun NoiseCleanupSection(
    installed: Boolean,
    downloading: Boolean,
    cleanByDefault: Boolean,
    liveVerdict: LiveCleanupVerdict?,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onCleanByDefaultChange: (Boolean) -> Unit
) {
    SectionCard(
        modifier = Modifier.widthIn(max = AppTheme.sizes.contentMaxWidth),
        title = stringResource(R.string.settings_section_cleanup)
    ) {
        SupportingText(text = stringResource(R.string.settings_cleanup_help))
        when {
            downloading -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.s)
            ) {
                InlineProgress()
                NoticeText(text = stringResource(R.string.settings_cleanup_downloading))
            }
            installed -> {
                SupportingText(text = stringResource(R.string.settings_cleanup_installed))
                TextButton(onClick = onDelete) {
                    Text(text = stringResource(R.string.settings_cleanup_delete))
                }
            }
            else -> OutlinedButton(onClick = onDownload) {
                Text(
                    text = stringResource(
                        R.string.settings_cleanup_download,
                        ModelCatalog.CLEANUP.totalBytes.toFloat() / 1_000_000f
                    )
                )
            }
        }
        SwitchRow(
            label = stringResource(R.string.settings_cleanup_default_label),
            help = stringResource(R.string.settings_cleanup_default_help),
            checked = cleanByDefault && installed,
            enabled = installed,
            onCheckedChange = onCleanByDefaultChange
        )
        if (installed) {
            when (liveVerdict) {
                null -> SupportingText(text = stringResource(R.string.settings_cleanup_not_checked))
                LiveCleanupVerdict.RECOMMENDED -> SupportingText(
                    text = stringResource(R.string.enginecheck_cleanup_verdict_ok)
                )
                else -> NoticeText(text = stringResource(R.string.conversation_cleanup_slow), isError = true)
            }
        }
    }
}

/**
 * "Whisper Large-v3-Turbo" section (issues #158, #159): the optional
 * on-device Whisper model, downloaded or removed here, and *Transcribe
 * again with Whisper* ([auto], written immediately, enabled once
 * installed): each stopped recording and each import is transcribed
 * again on the phone, after the server if that is on too. A finished
 * session can use Whisper from *Re-transcribe* either way. Live captions
 * keep the streaming engine unless *Transcribe while recording*
 * ([live], experimental, issue #160) is on; its *Longest segment*
 * slider ([liveMaxSeconds]) shows under it then.
 *
 * On a chip with a published Qualcomm build ([WhisperStatus.npuChip])
 * the download is that NPU build; the card then says whether Whisper
 * runs on the NPU or the CPU and why, offers to check the NPU again
 * ([onCheckNpu], [checking] while the probe runs) and, when the NPU
 * cannot be used, to download the CPU model ([onDownloadCpu]). Elsewhere
 * the download is the CPU model, as before.
 *
 * On such a chip the CPU model can also be downloaded directly. *Run
 * Whisper on* ([processor], issues #183, #184) picks the NPU (on such a
 * chip), the GPU (experimental, one LiteRT build for every chip,
 * downloaded with [onDownloadGpu]) or the CPU, e.g. to compare their
 * speed in Engine check. Which buttons show is [whisperActions].
 */
@Composable
internal fun WhisperSection(
    status: WhisperStatus,
    downloading: Boolean,
    checking: Boolean,
    auto: Boolean,
    onDownload: () -> Unit,
    onDownloadCpu: () -> Unit,
    onCheckNpu: () -> Unit,
    onDelete: () -> Unit,
    onAutoChange: (Boolean) -> Unit,
    live: Boolean = false,
    liveMaxSeconds: Int = SettingsRepository.DEFAULT_WHISPER_LIVE_MAX_SECONDS,
    onLiveChange: (Boolean) -> Unit = {},
    onLiveMaxSecondsChange: (Int) -> Unit = {},
    processor: WhisperProcessor? = null,
    onProcessorChange: (WhisperProcessor) -> Unit = {},
    onDownloadGpu: () -> Unit = {}
) {
    val actions = whisperActions(status, checking)
    SectionCard(
        modifier = Modifier.widthIn(max = AppTheme.sizes.contentMaxWidth),
        title = stringResource(R.string.settings_section_whisper)
    ) {
        SupportingText(text = stringResource(R.string.settings_whisper_help))
        when {
            downloading -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.s)
            ) {
                InlineProgress()
                NoticeText(text = stringResource(R.string.settings_whisper_downloading))
            }
            !status.anyInstalled -> {
                SupportingText(text = whisperWhereText(status))
                if (actions.downloadGpu) {
                    OutlinedButton(onClick = onDownloadGpu) {
                        Text(text = whisperGpuDownloadLabel())
                    }
                } else {
                    OutlinedButton(onClick = onDownload) {
                        Text(text = whisperDownloadLabel(status.npuSupported))
                    }
                }
                if (actions.downloadCpu) {
                    TextButton(onClick = onDownloadCpu) {
                        Text(text = whisperDownloadLabel(npu = false, direct = true))
                    }
                }
            }
            else -> {
                if (checking) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.s)
                    ) {
                        InlineProgress()
                        NoticeText(text = stringResource(R.string.settings_whisper_checking_npu))
                    }
                } else {
                    SupportingText(text = whisperWhereText(status))
                }
                if (actions.downloadGpu) {
                    OutlinedButton(onClick = onDownloadGpu) {
                        Text(text = whisperGpuDownloadLabel())
                    }
                }
                if (actions.downloadNpu) {
                    OutlinedButton(onClick = onDownload) {
                        Text(text = whisperDownloadLabel(npu = true))
                    }
                }
                if (actions.checkNpu) {
                    TextButton(onClick = onCheckNpu) {
                        Text(text = stringResource(R.string.settings_whisper_check_npu))
                    }
                }
                if (actions.downloadCpu) {
                    OutlinedButton(onClick = onDownloadCpu) {
                        Text(
                            text = whisperDownloadLabel(
                                npu = false,
                                fallback = actions.cpuAsFallback,
                                direct = !actions.cpuAsFallback
                            )
                        )
                    }
                }
                TextButton(onClick = onDelete) {
                    Text(text = stringResource(R.string.settings_whisper_delete))
                }
            }
        }
        SwitchRow(
            label = stringResource(R.string.settings_whisper_auto_label),
            help = stringResource(R.string.settings_whisper_auto_help),
            checked = auto && status.anyInstalled,
            enabled = status.anyInstalled,
            onCheckedChange = onAutoChange
        )
        FieldLabel(text = stringResource(R.string.settings_whisper_processor_label))
        ChoiceGroup(
            options = whisperProcessorOptions(status).map { it to whisperProcessorLabel(it) },
            selected = processor ?: defaultWhisperProcessor(status),
            onSelect = onProcessorChange
        )
        SupportingText(text = stringResource(R.string.settings_whisper_processor_help))
        SwitchRow(
            label = stringResource(R.string.settings_whisper_live_label),
            help = stringResource(R.string.settings_whisper_live_help),
            checked = live && status.anyInstalled,
            enabled = status.anyInstalled,
            onCheckedChange = onLiveChange
        )
        if (live && status.anyInstalled) {
            WhisperLiveMaxSlider(seconds = liveMaxSeconds, onChange = onLiveMaxSecondsChange)
        }
    }
}

/**
 * Live Whisper's *Longest segment* (issue #160): how long a segment may
 * grow while someone talks without a pause. Written when the slider is
 * let go.
 */
@Composable
private fun WhisperLiveMaxSlider(seconds: Int, onChange: (Int) -> Unit) {
    val min = SettingsRepository.MIN_WHISPER_LIVE_MAX_SECONDS
    val max = SettingsRepository.MAX_WHISPER_LIVE_MAX_SECONDS
    var value by remember(seconds) { mutableIntStateOf(seconds) }
    FieldLabel(text = stringResource(R.string.settings_whisper_live_max_label, value))
    Slider(
        value = value.toFloat(),
        onValueChange = { value = it.roundToInt().coerceIn(min, max) },
        onValueChangeFinished = { onChange(value) },
        valueRange = min.toFloat()..max.toFloat(),
        steps = max - min - 1,
        modifier = Modifier.fillMaxWidth()
    )
    SupportingText(text = stringResource(R.string.settings_whisper_live_max_help))
}

/**
 * Which of the Whisper section's actions show (issues #159, #183), apart
 * from the first download and Delete.
 *
 * @property downloadNpu the NPU build can be downloaded (an NPU chip
 *   with the CPU model only).
 * @property downloadCpu the CPU model can be downloaded: on an NPU chip,
 *   whatever the NPU's state, until it is.
 * @property cpuAsFallback that download is labelled as the way round an
 *   NPU that cannot be used yet (failed or unchecked).
 * @property checkNpu the NPU can be checked again: downloaded but not
 *   verified, or failed since.
 * @property downloadGpu the GPU build (issue #184) can be downloaded:
 *   the GPU is chosen and its build is not downloaded yet.
 */
internal data class WhisperActions(
    val downloadNpu: Boolean,
    val downloadCpu: Boolean,
    val cpuAsFallback: Boolean,
    val checkNpu: Boolean,
    val downloadGpu: Boolean
)

internal fun whisperActions(status: WhisperStatus, checking: Boolean): WhisperActions {
    val npuUsable = status.npuInstalled && status.npuVerified && status.npuBlockedReason == null
    val installed = status.anyInstalled
    return WhisperActions(
        downloadNpu = installed && status.npuSupported && !status.npuInstalled,
        // Elsewhere the first download is the CPU model; once the GPU build
        // is there, the CPU model is its fallback.
        downloadCpu = (status.npuSupported || installed) && !status.cpuInstalled && !checking,
        cpuAsFallback = status.npuInstalled && !npuUsable,
        checkNpu = status.npuInstalled && !npuUsable && !checking,
        downloadGpu = status.gpuChosen && !status.gpuInstalled
    )
}

/** The processors *Run Whisper on* offers (issue #184): the NPU only on a chip with a build. */
internal fun whisperProcessorOptions(status: WhisperStatus): List<WhisperProcessor> =
    if (status.npuSupported) WhisperProcessor.entries else listOf(WhisperProcessor.GPU, WhisperProcessor.CPU)

/** What the default (nothing chosen) amounts to: the NPU on a chip with a build, else the CPU. */
internal fun defaultWhisperProcessor(status: WhisperStatus): WhisperProcessor =
    if (status.npuSupported) WhisperProcessor.NPU else WhisperProcessor.CPU

@Composable
private fun whisperProcessorLabel(processor: WhisperProcessor): String = stringResource(
    when (processor) {
        WhisperProcessor.NPU -> R.string.settings_whisper_processor_npu
        WhisperProcessor.GPU -> R.string.settings_whisper_processor_gpu
        WhisperProcessor.CPU -> R.string.settings_whisper_processor_cpu
    }
)

@Composable
private fun whisperGpuDownloadLabel(): String = stringResource(
    R.string.settings_whisper_download_gpu,
    ModelCatalog.whisperGpuBundles.sumOf { it.downloadBytes }.toFloat() / 1_000_000_000f
)

/**
 * Where Whisper runs, or would run, and why (issues #159, #184); also on
 * Engine check. With the GPU chosen but not in use, why not comes first.
 */
@Composable
internal fun whisperWhereText(status: WhisperStatus): String {
    if (status.engine == "gpu") return stringResource(R.string.settings_whisper_runs_gpu)
    val base = whisperWhereTextWithoutGpu(status)
    if (!status.gpuChosen) return base
    val gpu = status.gpuBlockedReason?.let { stringResource(R.string.settings_whisper_gpu_failed, it) }
        ?: stringResource(R.string.settings_whisper_gpu_not_downloaded)
    return if (status.anyInstalled) "$gpu $base" else gpu
}

@Composable
private fun whisperWhereTextWithoutGpu(status: WhisperStatus): String {
    val chip = status.npuChip
    return when {
        status.cpuChosen && chip != null -> stringResource(R.string.settings_whisper_runs_cpu_chosen, chip)
        status.engine == "npu" && chip != null -> stringResource(R.string.settings_whisper_runs_npu, chip)
        chip == null && status.cpuInstalled -> stringResource(R.string.settings_whisper_runs_cpu_no_build)
        chip == null -> stringResource(R.string.settings_whisper_cpu_no_build)
        !status.anyInstalled -> stringResource(R.string.settings_whisper_npu_available, chip)
        !status.npuInstalled -> stringResource(R.string.settings_whisper_runs_cpu_npu_not_downloaded, chip)
        status.npuBlockedReason != null && status.cpuInstalled ->
            stringResource(R.string.settings_whisper_runs_cpu_npu_failed, status.npuBlockedReason)
        status.npuBlockedReason != null ->
            stringResource(R.string.settings_whisper_npu_failed_no_cpu, status.npuBlockedReason)
        status.cpuInstalled -> stringResource(R.string.settings_whisper_runs_cpu_npu_unchecked)
        else -> stringResource(R.string.settings_whisper_npu_unchecked_no_cpu)
    }
}

@Composable
private fun whisperDownloadLabel(npu: Boolean, fallback: Boolean = false, direct: Boolean = false): String {
    val bundles = if (npu) {
        // Every chip's build is about the same size; show the largest.
        listOf(ModelCatalog.whisperNpuAssets.maxOf { it.bundle.downloadBytes }) +
            listOf(ModelCatalog.WHISPER_TOKENS, ModelCatalog.VAD_SILERO).map { it.downloadBytes }
    } else {
        ModelCatalog.whisperBundles.map { it.downloadBytes }
    }
    val gb = bundles.sum().toFloat() / 1_000_000_000f
    return stringResource(
        when {
            npu -> R.string.settings_whisper_download_npu
            fallback -> R.string.settings_whisper_download_cpu_fallback
            direct -> R.string.settings_whisper_download_cpu
            else -> R.string.settings_whisper_download
        },
        gb
    )
}

/**
 * "Transcription server" section (issue #58): the base URL (with a
 * warning under a plain `http://` one), API key and
 * model, saved by Save like the LLM's, a Test that lists the server's
 * models, and *Improve recordings on the server* (written immediately,
 * enabled once a server is set up). While the sync server's services
 * are on (issue #94) it starts with the choice between the sync
 * server's transcription and the user's own, whose fields show only
 * when it is chosen.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun TranscriptionServerSection(state: SettingsUiState, actions: SettingsActions) {
    val form = state.form
    val onFormChange = actions.onFormChange
    var keyVisible by rememberSaveable { mutableStateOf(false) }
    SectionCard(
        modifier = Modifier.widthIn(max = AppTheme.sizes.contentMaxWidth),
        title = stringResource(R.string.settings_section_server)
    ) {
        SupportingText(text = stringResource(R.string.settings_server_help))
        if (state.serverServicesEnabled) {
            ServiceSourceChoice(
                source = state.asrSource,
                offered = state.serverOffer?.transcription,
                unavailableText = stringResource(R.string.service_source_asr_unavailable),
                onSourceChange = actions.onAsrSourceChange
            )
        }
        // The user's own server, kept while the sync server's is used (issue #94).
        if (!state.serverServicesEnabled || state.asrSource == ServiceSource.OWN) {
            Disclosure(
                title = stringResource(R.string.settings_server_own),
                summary = form.serverUrl.takeIf { it.isNotBlank() }?.let { serverHost(it) }
                    ?: stringResource(R.string.settings_server_own_none),
                outlined = false
            ) {
                OutlinedTextField(
                    value = form.serverUrl,
                    onValueChange = { onFormChange(form.copy(serverUrl = it)) },
                    label = { Text(text = stringResource(R.string.settings_llm_base_url_label)) },
                    placeholder = { Text(text = stringResource(R.string.settings_server_url_placeholder)) },
                    singleLine = true,
                    supportingText = if (isUnencryptedUrl(form.serverUrl)) {
                        { Text(text = stringResource(R.string.settings_server_url_cleartext)) }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = form.serverKey,
                    onValueChange = { onFormChange(form.copy(serverKey = it)) },
                    label = { Text(text = stringResource(R.string.settings_server_key_label)) },
                    singleLine = true,
                    visualTransformation = if (keyVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { keyVisible = !keyVisible }) {
                            Text(
                                text = stringResource(
                                    if (keyVisible) {
                                        R.string.settings_llm_api_key_hide
                                    } else {
                                        R.string.settings_llm_api_key_show
                                    }
                                ),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = form.serverModel,
                    onValueChange = { onFormChange(form.copy(serverModel = it)) },
                    label = { Text(text = stringResource(R.string.settings_llm_model_label)) },
                    placeholder = { Text(text = stringResource(R.string.settings_server_model_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.m)
                ) {
                    OutlinedButton(
                        onClick = actions.onTestServer,
                        enabled = !state.serverTesting && form.serverUrl.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(text = stringResource(R.string.settings_llm_test))
                    }
                    if (state.serverTesting) InlineProgress()
                }
                when (val result = state.serverTestResult) {
                    is ConnectionTestResult.Connected -> NoticeText(
                        text = pluralStringResource(
                            R.plurals.settings_test_connected,
                            result.count,
                            result.count,
                            result.models.joinToString(", ")
                        )
                    )
                    is ConnectionTestResult.Failed -> ErrorBanner(
                        message = stringResource(R.string.settings_test_failed, result.message)
                    )
                    null -> Unit
                }
                if (state.serverModels.isNotEmpty()) {
                    androidx.compose.foundation.layout.FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.s),
                        verticalArrangement = Arrangement.spacedBy(AppTheme.spacing.xs)
                    ) {
                        state.serverModels.forEach { id ->
                            SuggestionChip(
                                onClick = { onFormChange(form.copy(serverModel = id)) },
                                label = { Text(text = id) }
                            )
                        }
                    }
                }
            }
        }
        SwitchRow(
            label = stringResource(R.string.settings_server_auto_label),
            help = stringResource(R.string.settings_server_auto_help),
            checked = state.serverAuto && state.serverConfigured,
            enabled = state.serverConfigured,
            onCheckedChange = actions.onServerAutoChange
        )
    }
}
