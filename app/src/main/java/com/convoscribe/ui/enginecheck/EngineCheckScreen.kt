package com.convoscribe.ui.enginecheck

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.convoscribe.ConvoApp
import com.convoscribe.R
import com.convoscribe.enginecheck.CleanupCheckResult
import com.convoscribe.enginecheck.DeviceInfo
import com.convoscribe.enginecheck.EngineCheckResult
import com.convoscribe.enginecheck.LiveCleanupVerdict
import com.convoscribe.enginecheck.NpuProbeClient
import com.convoscribe.enginecheck.WHISPER_GPU_ENGINE
import com.convoscribe.enginecheck.measureCleanup
import com.convoscribe.enginecheck.measureSemantic
import com.convoscribe.enginecheck.measureWhisper
import com.convoscribe.ui.components.ErrorBanner
import com.convoscribe.ui.components.InfoRow
import com.convoscribe.ui.components.NoticeText
import com.convoscribe.ui.components.ProgressBlock
import com.convoscribe.ui.components.ScreenScaffold
import com.convoscribe.ui.components.SectionCard
import com.convoscribe.ui.components.SupportingText
import com.convoscribe.ui.settings.whisperWhereText
import com.convoscribe.ui.theme.AppTheme
import java.io.File

/**
 * Diagnostics screen that lets the owner confirm the NPU works,
 * measure how fast it is, and compare it with the CPU engine.
 *
 * Layout:
 *  - device-info card (manufacturer, model, SoC, free storage,
 *    CDSP / HTP skel presence);
 *  - storage warning above the buttons when the device would
 *    struggle to prepare the NPU model;
 *  - "Check NPU" and "Check CPU" buttons (or "Download the
 *    `<engine>` model first" when the bundle is missing);
 *  - one result card per engine with the verdict prominent;
 *  - "Copy report" / share row at the bottom.
 *
 * The checks are gated on the recording state: while a session is
 * active the buttons read as "Stop the recording first" and the
 * check itself is suppressed (the recognizer would conflict with
 * the live one).
 */
@Composable
fun EngineCheckScreen(navController: androidx.navigation.NavHostController) {
    val context = LocalContext.current
    val container = (context.applicationContext as ConvoApp).container
    val vm: EngineCheckViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                EngineCheckViewModel(
                    context = context.applicationContext,
                    recordingController = container.recordingController,
                    runnerFactory = EngineCheckRunnerFactory { engine, sampleFile, clock ->
                        com.convoscribe.enginecheck.EngineCheckRunner(
                            factory = container.transcriberFactoryFor(engine),
                            loadSamples = { readEngineCheckSamples(sampleFile) },
                            clock = clock
                        )
                    },
                    npuProbe = NpuProbeClient(
                        context = context.applicationContext,
                        availability = container.npuAvailability,
                        onVerified = container.settingsRepository::refreshDefaults
                    ).let { client -> NpuProbe { sampleFile -> client.run(sampleFile) } },
                    cleanupProbe = object : CleanupProbe {
                        override fun isAvailable() = container.audioCleanerFactory.isAvailable()
                        override fun run(sampleFile: File) = try {
                            measureCleanup(
                                cleaner = container.audioCleanerFactory.create(),
                                samples = readEngineCheckSamples(sampleFile),
                                clock = { System.nanoTime() / 1_000_000L }
                            )
                        } catch (e: Exception) {
                            CleanupCheckResult(audioMs = 0L, processMs = 0L, error = e.message ?: e.toString())
                        }
                    },
                    liveCleanup = container.liveCleanup,
                    currentEngine = { container.settingsRepository.settings.value.asrEngine },
                    semanticProbe = object : SemanticProbe {
                        override fun isAvailable() = container.textEmbedderFactory.isAvailable()
                        override fun run() = measureSemantic(
                            create = container.textEmbedderFactory::create,
                            clock = { System.nanoTime() / 1_000_000L }
                        )
                    },
                    whisperProbe = object : WhisperProbe {
                        override fun isAvailable() = container.whisperRecognizer.status().anyInstalled

                        // The NPU build runs in the probe process, so a native
                        // crash cannot close the app, and its verdict decides
                        // whether recordings use the NPU (issue #159). With
                        // the GPU chosen (issue #184) its build is timed in
                        // the app, and a failure or a success here decides
                        // whether recordings use it; with the CPU chosen
                        // (issue #183) the CPU model is, to compare them.
                        override suspend fun run(sampleFile: File): EngineCheckResult {
                            val status = container.whisperRecognizer.status()
                            return if (status.gpuChosen && status.gpuInstalled) {
                                measureWhisper(
                                    recognizer = container.whisperGpuRecognizer,
                                    sampleFile = sampleFile,
                                    engine = WHISPER_GPU_ENGINE,
                                    clock = { System.nanoTime() / 1_000_000L }
                                ).also { result ->
                                    val availability = container.npuAvailability
                                    result.error?.let(availability::markWhisperGpuFailed)
                                        ?: availability.clearWhisperGpu()
                                }
                            } else if (status.npuInstalled && !status.cpuChosen) {
                                container.whisperNpuProbe.runWhisper(sampleFile)
                            } else {
                                measureWhisper(
                                    recognizer = container.whisperCpuRecognizer,
                                    sampleFile = sampleFile,
                                    clock = { System.nanoTime() / 1_000_000L }
                                )
                            }
                        }

                        override fun status() = container.whisperRecognizer.status()
                    }
                )
            }
        }
    )
    val state by vm.state.collectAsStateWithLifecycle()

    // Read the device snapshot once on first composition so the
    // card does not flash empty.
    LaunchedEffect(Unit) { vm.ensureDeviceInfo() }

    EngineCheckBody(
        state = state,
        storageLow = vm.storageLow,
        onBack = { navController.popBackStack() },
        onRunCheck = vm::runCheck,
        onRunCleanupCheck = vm::runCleanupCheck,
        onRunSemanticCheck = vm::runSemanticCheck,
        onRunWhisperCheck = vm::runWhisperCheck,
        onOpenSetup = { engine -> navController.navigate("setup?engine=$engine") },
        onCopyReport = { copyToClipboard(context, vm.buildReport()) },
        onShareReport = { shareText(context, vm.buildReport()) }
    )
}

/** Render-only body of [EngineCheckScreen] for previews and screenshot tests. */
@Composable
internal fun EngineCheckBody(
    state: EngineCheckUiState,
    storageLow: Boolean,
    onBack: () -> Unit,
    onRunCheck: (String) -> Unit,
    onOpenSetup: (String) -> Unit,
    onCopyReport: () -> Unit,
    onShareReport: () -> Unit,
    onRunCleanupCheck: () -> Unit = {},
    onRunSemanticCheck: () -> Unit = {},
    onRunWhisperCheck: () -> Unit = {}
) {
    val spacing = AppTheme.spacing
    ScreenScaffold(title = stringResource(R.string.enginecheck_title), onBack = onBack) { innerPadding: PaddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.screen, vertical = spacing.s),
            verticalArrangement = Arrangement.spacedBy(spacing.m),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val width = Modifier.widthIn(max = AppTheme.sizes.contentMaxWidth)
            DeviceInfoCard(
                info = state.deviceInfo,
                htpSkelCount = state.deviceInfo?.htpSkelLibs?.size ?: 0,
                modifier = width
            )
            SectionCard(modifier = width, title = stringResource(R.string.enginecheck_checks_title)) {
                if (storageLow) ErrorBanner(message = stringResource(R.string.enginecheck_storage_low))
                if (state.recordingBlocked) {
                    ErrorBanner(
                        message = stringResource(R.string.enginecheck_stop_recording_first)
                    )
                }
                val missingEngine = state.missingEngine
                if (state.modelMissing && missingEngine != null) {
                    NoticeText(text = stringResource(R.string.enginecheck_download_model_first, missingEngine))
                    OutlinedButton(onClick = { onOpenSetup(missingEngine) }) {
                        Text(text = stringResource(R.string.enginecheck_open_setup))
                    }
                } else {
                    if (state.runningEngine != null) {
                        val running = if (state.runningEngine == "npu") {
                            R.string.enginecheck_running_npu
                        } else {
                            R.string.enginecheck_running
                        }
                        ProgressBlock(message = stringResource(running))
                    }
                    CheckButtons(
                        enabled = state.runningEngine == null && !state.cleanupRunning,
                        onCheckNpu = { onRunCheck("npu") },
                        onCheckCpu = { onRunCheck("cpu") }
                    )
                }
            }
            state.results["npu"]?.let { ResultCard(it, modifier = width) }
            state.results["cpu"]?.let { ResultCard(it, modifier = width) }
            if (state.cleanupAvailable) {
                CleanupCard(state = state, onRun = onRunCleanupCheck, modifier = width)
            }
            if (state.semanticAvailable) {
                SemanticCard(state = state, onRun = onRunSemanticCheck, modifier = width)
            }
            if (state.whisperAvailable) {
                WhisperCard(state = state, onRun = onRunWhisperCheck, modifier = width)
            }
            ActionRow(
                enabled = state.results.isNotEmpty() || state.whisper != null,
                onCopy = onCopyReport,
                onShare = onShareReport,
                modifier = width
            )
        }
    }
}

/** "Check NPU" and "Check CPU", side by side. */
@Composable
private fun CheckButtons(enabled: Boolean, onCheckNpu: () -> Unit, onCheckCpu: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.m)
    ) {
        Button(modifier = Modifier.weight(1f), enabled = enabled, onClick = onCheckNpu) {
            Text(text = stringResource(R.string.enginecheck_check_npu))
        }
        Button(modifier = Modifier.weight(1f), enabled = enabled, onClick = onCheckCpu) {
            Text(text = stringResource(R.string.enginecheck_check_cpu))
        }
    }
}

/** Top card: who am I running on, and is the NPU even plausible? */
@Composable
private fun DeviceInfoCard(info: DeviceInfo?, htpSkelCount: Int, modifier: Modifier = Modifier) {
    SectionCard(modifier = modifier, title = stringResource(R.string.enginecheck_device_title)) {
        if (info == null) {
            ProgressBlock(message = stringResource(R.string.enginecheck_device_loading))
        } else {
            InfoRow(stringResource(R.string.enginecheck_device_manufacturer), info.manufacturer)
            InfoRow(stringResource(R.string.enginecheck_device_model), info.model)
            InfoRow(stringResource(R.string.enginecheck_device_soc), "${info.socManufacturer} ${info.socModel}")
            InfoRow(stringResource(R.string.enginecheck_device_hardware), info.hardware)
            InfoRow(stringResource(R.string.enginecheck_device_android), info.androidVersion)
            InfoRow(stringResource(R.string.enginecheck_device_cdsp), yesNo(info.cdspLibraryPresent))
            InfoRow(stringResource(R.string.enginecheck_device_htp), htpSkelCount.toString())
            InfoRow(
                stringResource(R.string.enginecheck_device_free_storage),
                stringResource(R.string.unit_gigabytes, info.freeStorageBytes / 1_000_000_000.0)
            )
        }
    }
}

/** One result card per checked engine. Verdict is the headline. */
@Composable
private fun ResultCard(result: EngineCheckResult, modifier: Modifier = Modifier) {
    SectionCard(modifier = modifier, title = result.engine.uppercase()) {
        Text(
            text = verdictText(result),
            style = MaterialTheme.typography.titleLarge,
            color = when {
                result.error != null -> MaterialTheme.colorScheme.error
                result.realTimeFactor < 0.5 -> MaterialTheme.colorScheme.primary
                result.realTimeFactor < 1.0 -> MaterialTheme.colorScheme.tertiary
                else -> MaterialTheme.colorScheme.error
            }
        )
        InfoRow(stringResource(R.string.enginecheck_result_first_run), yesNo(result.firstRun))
        InfoRow(
            stringResource(R.string.enginecheck_result_init),
            stringResource(R.string.unit_milliseconds, result.initMs)
        )
        InfoRow(
            stringResource(R.string.enginecheck_result_audio),
            stringResource(R.string.unit_milliseconds, result.audioMs)
        )
        InfoRow(
            stringResource(R.string.enginecheck_result_process),
            stringResource(R.string.unit_milliseconds, result.processMs)
        )
        InfoRow(stringResource(R.string.enginecheck_result_rtf), "%.2f".format(result.realTimeFactor))
        if (result.error != null) {
            ErrorBanner(message = stringResource(R.string.enginecheck_result_error, result.error))
            if (result.diagnostics != null) {
                SupportingText(text = stringResource(R.string.enginecheck_result_diagnostics_hint))
            }
        } else if (result.text.isNotBlank()) {
            SupportingText(text = stringResource(R.string.enginecheck_result_text, result.text))
        }
    }
}

/**
 * Live noise cleanup (issue #37): times the cleaner and adds it to
 * the selected engine's real-time factor, since live cleaning runs
 * both on one thread. The verdict says whether to clean live or
 * afterwards.
 */
@Composable
private fun CleanupCard(state: EngineCheckUiState, onRun: () -> Unit, modifier: Modifier = Modifier) {
    SectionCard(modifier = modifier, title = stringResource(R.string.enginecheck_cleanup_title)) {
        SupportingText(text = stringResource(R.string.enginecheck_cleanup_help))
        val verdict = state.liveVerdict
        val cleanup = state.cleanup
        if (state.cleanupRunning) {
            ProgressBlock(message = stringResource(R.string.enginecheck_cleanup_running))
        } else if (cleanup != null) {
            if (cleanup.error != null) {
                ErrorBanner(message = stringResource(R.string.enginecheck_result_error, cleanup.error))
            } else if (verdict != null) {
                Text(
                    text = stringResource(
                        when (verdict) {
                            LiveCleanupVerdict.RECOMMENDED -> R.string.enginecheck_cleanup_verdict_ok
                            LiveCleanupVerdict.MARGINAL -> R.string.enginecheck_cleanup_verdict_marginal
                            LiveCleanupVerdict.NOT_RECOMMENDED -> R.string.enginecheck_cleanup_verdict_slow
                        }
                    ),
                    style = MaterialTheme.typography.titleLarge,
                    color = when (verdict) {
                        LiveCleanupVerdict.RECOMMENDED -> MaterialTheme.colorScheme.primary
                        LiveCleanupVerdict.MARGINAL -> MaterialTheme.colorScheme.tertiary
                        LiveCleanupVerdict.NOT_RECOMMENDED -> MaterialTheme.colorScheme.error
                    }
                )
            }
            InfoRow(stringResource(R.string.enginecheck_cleanup_rtf), "%.2f".format(cleanup.realTimeFactor))
            state.combinedRtf?.let { combined ->
                InfoRow(
                    stringResource(R.string.enginecheck_cleanup_combined, state.cleanupEngine.orEmpty().uppercase()),
                    "%.2f".format(combined)
                )
            }
        }
        Button(
            modifier = Modifier.fillMaxWidth(),
            enabled = state.runningEngine == null && !state.cleanupRunning,
            onClick = onRun
        ) {
            Text(text = stringResource(R.string.enginecheck_cleanup_check))
        }
    }
}

/**
 * Semantic search (issue #61): how long the model takes to load, per
 * passage when indexing, and per question, and how much memory the app
 * uses with it loaded, to judge it on a CPU-only device.
 */
@Composable
private fun SemanticCard(state: EngineCheckUiState, onRun: () -> Unit, modifier: Modifier = Modifier) {
    SectionCard(modifier = modifier, title = stringResource(R.string.enginecheck_semantic_title)) {
        SupportingText(text = stringResource(R.string.enginecheck_semantic_help))
        val semantic = state.semantic
        if (state.semanticRunning) {
            ProgressBlock(message = stringResource(R.string.enginecheck_semantic_running))
        } else if (semantic != null) {
            if (semantic.error != null) {
                ErrorBanner(message = stringResource(R.string.enginecheck_result_error, semantic.error))
            } else {
                InfoRow(
                    stringResource(R.string.enginecheck_semantic_load),
                    stringResource(R.string.enginecheck_ms, semantic.loadMs)
                )
                InfoRow(
                    stringResource(R.string.enginecheck_semantic_passage),
                    stringResource(R.string.enginecheck_ms, semantic.passageMs)
                )
                InfoRow(
                    stringResource(R.string.enginecheck_semantic_query),
                    stringResource(R.string.enginecheck_ms, semantic.queryMs)
                )
            }
            semantic.memoryBeforeMb?.let {
                InfoRow(
                    stringResource(R.string.enginecheck_semantic_memory_before),
                    stringResource(R.string.enginecheck_mb, it)
                )
            }
            semantic.peakMemoryMb?.let {
                InfoRow(
                    stringResource(R.string.enginecheck_semantic_memory_peak),
                    stringResource(R.string.enginecheck_mb, it)
                )
            }
        }
        Button(
            modifier = Modifier.fillMaxWidth(),
            enabled = state.runningEngine == null && !state.cleanupRunning && !state.semanticRunning,
            onClick = onRun
        ) {
            Text(text = stringResource(R.string.enginecheck_semantic_check))
        }
    }
}

/**
 * On-device Whisper (issue #158): where it runs, NPU or CPU, and why
 * (issue #159), then the time to load the model, the time to transcribe
 * the sample clip, its real-time factor, the encoder's time per window
 * and the decoder's per token where the engine times them (issue #184),
 * and the text it heard.
 */
@Composable
private fun WhisperCard(state: EngineCheckUiState, onRun: () -> Unit, modifier: Modifier = Modifier) {
    SectionCard(modifier = modifier, title = stringResource(R.string.enginecheck_whisper_title)) {
        SupportingText(text = stringResource(R.string.enginecheck_whisper_help))
        state.whisperStatus?.let { NoticeText(text = whisperWhereText(it)) }
        val whisper = state.whisper
        if (state.whisperRunning) {
            ProgressBlock(message = stringResource(R.string.enginecheck_whisper_running))
        } else if (whisper != null) {
            if (whisper.error != null) {
                ErrorBanner(message = stringResource(R.string.enginecheck_result_error, whisper.error))
            } else {
                InfoRow(
                    stringResource(R.string.enginecheck_whisper_load),
                    stringResource(R.string.enginecheck_ms, whisper.initMs)
                )
                InfoRow(
                    stringResource(R.string.enginecheck_whisper_time),
                    stringResource(R.string.enginecheck_ms, whisper.processMs)
                )
                InfoRow(
                    stringResource(R.string.enginecheck_whisper_rtf),
                    "%.2f".format(whisper.realTimeFactor)
                )
                whisper.stages?.let { stages ->
                    InfoRow(
                        stringResource(R.string.enginecheck_whisper_encoder),
                        stringResource(
                            R.string.enginecheck_whisper_encoder_value,
                            stages.encoderMsPerWindow,
                            stages.windows
                        )
                    )
                    InfoRow(
                        stringResource(R.string.enginecheck_whisper_decoder),
                        stringResource(
                            R.string.enginecheck_whisper_decoder_value,
                            stages.decoderMsPerStep,
                            stages.steps
                        )
                    )
                }
                SupportingText(text = whisper.text.ifBlank { "—" })
            }
        }
        Button(modifier = Modifier.fillMaxWidth(), enabled = !state.busy, onClick = onRun) {
            Text(text = stringResource(R.string.enginecheck_whisper_check))
        }
    }
}

/** Copy + share buttons. Disabled when no check has run yet. */
@Composable
private fun ActionRow(enabled: Boolean, onCopy: () -> Unit, onShare: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(enabled = enabled, onClick = onCopy) {
            Text(text = stringResource(R.string.enginecheck_copy_report))
        }
        IconButton(enabled = enabled, onClick = onShare) {
            Icon(
                imageVector = Icons.Filled.Share,
                contentDescription = stringResource(R.string.enginecheck_share_report)
            )
        }
    }
}

@Composable
private fun yesNo(value: Boolean): String = stringResource(if (value) R.string.common_yes else R.string.common_no)

/** The verdict headline in the UI language; the copied report keeps [verdict]'s English. */
@Composable
private fun verdictText(result: EngineCheckResult): String = stringResource(
    when {
        result.error != null -> R.string.enginecheck_verdict_failed
        result.realTimeFactor < 0.5 -> R.string.enginecheck_verdict_ok
        result.realTimeFactor < 1.0 -> R.string.enginecheck_verdict_marginal
        else -> R.string.enginecheck_verdict_too_slow
    }
)

/** Clipboard helper: copies [text] into the system clipboard. */
private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.enginecheck_copy_report), text))
}

/** Share helper: fires an `ACTION_SEND` chooser for [text]. */
private fun shareText(context: Context, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(intent, context.getString(R.string.enginecheck_share_report))
    chooser.flags = Intent.FLAG_ACTIVITY_NEW_TASK
    context.startActivity(chooser)
}
