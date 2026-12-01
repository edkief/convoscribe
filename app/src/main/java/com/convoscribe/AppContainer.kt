package com.convoscribe

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.os.BatteryManager
import androidx.core.content.getSystemService
import androidx.room.InvalidationTracker
import androidx.room.Room
import com.convoscribe.asr.TranscriberFactory
import com.convoscribe.asr.WhisperEngine
import com.convoscribe.asr.WhisperLiveFactory
import com.convoscribe.asr.server.ServerTranscriber
import com.convoscribe.audio.AudioCleanerFactory
import com.convoscribe.audio.AudioExporter
import com.convoscribe.audio.MediaCodecAudioDecoder
import com.convoscribe.audio.MicAudioSource
import com.convoscribe.backup.BackupUseCase
import com.convoscribe.data.AppDatabase
import com.convoscribe.data.EnrolledSpeakerRepository
import com.convoscribe.data.EnrolledSpeakerStore
import com.convoscribe.data.MIGRATION_15_16
import com.convoscribe.data.MIGRATION_18_19
import com.convoscribe.data.PresetRepository
import com.convoscribe.data.PresetStore
import com.convoscribe.data.SessionRepository
import com.convoscribe.data.SessionSearch
import com.convoscribe.data.SummaryTemplateRepository
import com.convoscribe.data.SummaryTemplateStore
import com.convoscribe.data.TalkingPointListRepository
import com.convoscribe.data.TalkingPointListStore
import com.convoscribe.decision.DecisionClient
import com.convoscribe.decision.HttpDecisionClient
import com.convoscribe.diarization.DiarizeSessionUseCase
import com.convoscribe.diarization.DiarizerFactory
import com.convoscribe.diarization.EnrollSpeakerUseCase
import com.convoscribe.diarization.PendingDiarizationRunner
import com.convoscribe.diarization.SpeakerEmbedderFactory
import com.convoscribe.engine.litert.LiteRtWhisperRecognizer
import com.convoscribe.engine.qnn.QnnWhisperRecognizer
import com.convoscribe.engine.sherpa.SherpaAudioCleanerFactory
import com.convoscribe.engine.sherpa.SherpaDiarizerFactory
import com.convoscribe.engine.sherpa.SherpaSpeakerEmbedderFactory
import com.convoscribe.engine.sherpa.SherpaTranscriberFactory
import com.convoscribe.engine.sherpa.SherpaVoiceDetector
import com.convoscribe.engine.sherpa.SherpaWhisperRecognizer
import com.convoscribe.enginecheck.NpuAvailability
import com.convoscribe.enginecheck.NpuProbeClient
import com.convoscribe.enginecheck.WhisperNpuAutoCheck
import com.convoscribe.enginecheck.WhisperNpuProbe
import com.convoscribe.enginecheck.currentSocModel
import com.convoscribe.enginecheck.whisperGpuState
import com.convoscribe.enginecheck.whisperSampleFile
import com.convoscribe.enginecheck.whisperState
import com.convoscribe.export.ExportFolder
import com.convoscribe.export.SafExportFolder
import com.convoscribe.export.SessionExportLoader
import com.convoscribe.export.SessionExporter
import com.convoscribe.llm.AutoTitler
import com.convoscribe.llm.ChatClient
import com.convoscribe.llm.JobChatClient
import com.convoscribe.llm.JobRoutingChatClient
import com.convoscribe.llm.LiveAssistant
import com.convoscribe.llm.LlmJobClient
import com.convoscribe.llm.MarkNotesWriter
import com.convoscribe.llm.OpenAiChatClient
import com.convoscribe.llm.SearchAssistSources
import com.convoscribe.llm.SessionSummariser
import com.convoscribe.llm.TalkingPointChecker
import com.convoscribe.llm.embedding.EmbeddingGemmaFactory
import com.convoscribe.llm.embedding.SemanticIndexRunner
import com.convoscribe.llm.embedding.SemanticSearch
import com.convoscribe.llm.embedding.TextEmbedderFactory
import com.convoscribe.models.ModelCatalog
import com.convoscribe.models.ModelDownloadManager
import com.convoscribe.models.ModelDownloader
import com.convoscribe.models.ModelStore
import com.convoscribe.models.NetworkWaiter
import com.convoscribe.recording.ConversationOptions
import com.convoscribe.recording.ImportAudioUseCase
import com.convoscribe.recording.PendingImport
import com.convoscribe.recording.RecordingController
import com.convoscribe.recording.RecordingPhase
import com.convoscribe.recording.RetranscribeUseCase
import com.convoscribe.recording.WhisperPass
import com.convoscribe.service.PendingDiarizationScheduler
import com.convoscribe.service.SemanticIndexScheduler
import com.convoscribe.service.SyncScheduler
import com.convoscribe.service.UpdateCheckScheduler
import com.convoscribe.service.UpdateDownloadService
import com.convoscribe.settings.EncryptedSecretStore
import com.convoscribe.settings.SettingsRepository
import com.convoscribe.sync.DeviceSignInClient
import com.convoscribe.sync.ServerConfigClient
import com.convoscribe.sync.ServerOfferRefresher
import com.convoscribe.sync.SyncEngine
import com.convoscribe.sync.SyncStatusStore
import com.convoscribe.ui.ask.AskAcrossJobs
import com.convoscribe.update.GitHubReleases
import com.convoscribe.update.InstalledApp
import com.convoscribe.update.PackageApkInspector
import com.convoscribe.update.PackageUpdateInstaller
import com.convoscribe.update.PrefsUpdateStore
import com.convoscribe.update.UpdateDownloader
import com.convoscribe.update.UpdateManager
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient

class AppContainer(val context: Context) {
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Where downloaded models live: `filesDir/models/<bundleId>/...`.
     * Constructed at startup so the downloader, recognizer and
     * diarizer all read paths from the same place.
     */
    val modelStore = ModelStore(File(context.filesDir, "models"))

    /**
     * Shared OkHttp client for the model downloader (and, later, the
     * LLM streaming client). Long read timeout because some model
     * downloads take minutes on slow networks; the 15 s connect timeout
     * still surfaces a dead server quickly.
     */
    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    /**
     * Downloads the model bundles the user picked in Settings. Bound
     * to [modelStore] so the files land in the same directory the
     * recognizer and diarizer read from. A transient failure waits for
     * the network to come back before it resumes (issue #10).
     */
    val modelDownloader = ModelDownloader(
        client = httpClient,
        store = modelStore,
        awaitNetwork = NetworkWaiter(context)::awaitNetwork
    )

    /**
     * The one model download that runs at a time, outside any screen
     * (issue #10). Started through
     * [com.convoscribe.service.ModelDownloadService]; its
     * [ModelDownloadManager.state] drives the setup screen and the
     * service notification.
     */
    val modelDownloadManager = ModelDownloadManager(modelDownloader, applicationScope)

    /**
     * What the NPU probe has seen on this device: a verified NPU, or
     * the QNN runtime killing its process. Written by the engine check's NPU
     * probe, read by [transcriberFactory] so a recording with the
     * NPU selected fails with a message instead of closing the app,
     * and by [settingsRepository] to pick the default engine. Built
     * first because the settings read it on construction.
     */
    val npuAvailability = NpuAvailability(
        context.getSharedPreferences(NpuAvailability.PREFS_NAME, Context.MODE_PRIVATE)
    )

    /**
     * The engine check's verdict on live noise cleanup per ASR engine
     * (issue #37); the Record screen and Settings warn from it.
     */
    val liveCleanup = com.convoscribe.enginecheck.LiveCleanupStore(
        context.getSharedPreferences(com.convoscribe.enginecheck.LiveCleanupStore.PREFS_NAME, Context.MODE_PRIVATE)
    )

    /**
     * Persists [com.convoscribe.settings.AppSettings] in
     * `settings` SharedPreferences and the LLM API key in an
     * encrypted file. Read by ASR (language, thread count),
     * diarization (speaker count, thresholds) and the LLM client
     * (base URL, model, API key).
     */
    val settingsRepository = SettingsRepository(
        prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE),
        secrets = EncryptedSecretStore(context),
        // CPU everywhere until the engine check has seen the NPU work
        // on this device (the Boox Note Air 6C has no usable NPU).
        defaultEngine = { if (npuAvailability.isVerified()) "npu" else "cpu" }
    )

    /**
     * Room database holding sessions, transcript segments, speaker
     * labels and LLM chat messages. The file lives at
     * `convoscribe.db` inside the app's data directory; the
     * generated schema is committed at `app/schemas/` for future
     * migrations.
     */
    val database: AppDatabase = Room.databaseBuilder(
        context,
        AppDatabase::class.java,
        AppDatabase.NAME
    ).addMigrations(MIGRATION_15_16, MIGRATION_18_19).build()

    /**
     * High-level session/store façade over [database]. Recordings
     * land in `filesDir/recordings/<id>.wav`; the repository owns
     * the lifetime of those files (created on session start,
     * removed on delete).
     */
    val sessionRepository: SessionRepository = SessionRepository(
        db = database,
        recordingsDir = File(context.filesDir, "recordings").apply { mkdirs() }
    )

    /** Cross-session search over titles, transcripts, speakers and summaries (issue #24). */
    val sessionSearch: SessionSearch = SessionSearch(database.searchDao())

    /** Built-in and user-written summary templates (issue #27). */
    val summaryTemplates: SummaryTemplateStore = SummaryTemplateRepository(database.summaryTemplateDao())

    /** Saved conversation options (issue #32). */
    val presets: PresetStore = PresetRepository(database)

    /** Talking-point lists (issue #102). */
    val talkingPointLists: TalkingPointListStore = TalkingPointListRepository(database.talkingPointListDao())

    /**
     * Encodes a session's WAV to M4A for sharing and saving. Exports
     * live in the cache directory, which the system may clear; the
     * FileProvider declared in the manifest serves `exports/` to the
     * share sheet.
     */
    val audioExporter: AudioExporter = AudioExporter(
        exportDir = File(context.cacheDir, "exports"),
        openOutput = { uri -> context.contentResolver.openOutputStream(uri) }
    )

    /** The folder exports are saved to, through the Storage Access Framework (issue #29). */
    val exportFolder: ExportFolder = SafExportFolder(context.contentResolver)

    /**
     * Exports a session's transcript, summary and questions (issue #29):
     * files to share go to `exports/transcripts/` in the cache, which the
     * FileProvider serves; saved ones to [exportFolder].
     */
    val sessionExporter: SessionExporter = SessionExporter(
        loader = SessionExportLoader(sessionRepository),
        folder = exportFolder,
        cacheDir = File(context.cacheDir, "exports/transcripts")
    )

    /**
     * V2: enrolled speakers (a name + a reference embedding) are
     * looked up after diarization to give a fresh recording
     * real speaker names. The store is exposed as the interface
     * so later tasks (enrollment UI, post-record name lookup)
     * only depend on `EnrolledSpeakerStore` and stay clear of
     * Room. Backed by the same [database] singleton as the
     * session repository, so an upgrade from v1 lands on v2 in
     * one shot.
     */
    val enrolledSpeakers: EnrolledSpeakerStore = EnrolledSpeakerRepository(
        dao = database.enrolledSpeakerDao()
    )

    /**
     * Factory the recording screen will use (in TASK-12) to ask for
     * a fresh streaming transcriber per session. Wired to the
     * sherpa-onnx engine because that's the only ASR we ship
     * today; the fun interface keeps the recording screen engine-
     * agnostic.
     */
    private val sherpaTranscriberFactory = SherpaTranscriberFactory(
        store = modelStore,
        settings = settingsRepository,
        // `nativeLibraryDir` is the absolute path the Android
        // runtime exposes for the app's packaged `.so` files (e.g.
        // `/data/app/~~XYZ/convoscribe-/lib/arm64-v8a`). The sherpa
        // factory forwards it to `QnnRuntime.ensurePrepared` so the
        // Hexagon DSP libraries can `dlopen` each other on the
        // first NPU build; the CPU engine never reads it.
        //
        // Robolectric leaves `ApplicationInfo.nativeLibraryDir` null
        // because the test process is not a packaged APK; in that
        // case we hand the factory a sentinel empty string. The
        // CPU recognizer is what every test fixture instantiates, so
        // the value is never used and the failure is benign.
        nativeLibraryDir = context.applicationInfo.nativeLibraryDir ?: "",
        npuBlockedReason = npuAvailability::blockedReason
    )

    val transcriberFactory: TranscriberFactory = sherpaTranscriberFactory

    /**
     * [transcriberFactory] pinned to [engine] (`"npu"` or `"cpu"`)
     * whatever Settings say. Used by the engine check, whose two
     * buttons must test their own engine; skips the
     * [npuAvailability] guard so the NPU can be re-checked.
     */
    fun transcriberFactoryFor(engine: String): TranscriberFactory = sherpaTranscriberFactory.withEngine(engine)

    /**
     * Builds the optional noise cleaner (issue #37) from the cleanup
     * model in [modelStore]; used live by [recordingController] and
     * over stored audio by [retranscribeUseCase].
     */
    val audioCleanerFactory: AudioCleanerFactory = SherpaAudioCleanerFactory(modelStore)

    /**
     * On-device Whisper Large-v3-Turbo on the CPU (issue #158), with the
     * Settings thread count.
     */
    val whisperCpuRecognizer: SherpaWhisperRecognizer = SherpaWhisperRecognizer(
        store = modelStore,
        numThreads = { settingsRepository.settings.value.numThreads }
    )

    /**
     * Whisper on the Hexagon NPU (issue #159) with Qualcomm's build for
     * this device's chip, when it has one.
     */
    val whisperNpuRecognizer: QnnWhisperRecognizer = QnnWhisperRecognizer(
        store = modelStore,
        socModel = ::currentSocModel,
        nativeLibraryDir = context.applicationInfo.nativeLibraryDir ?: ""
    )

    /**
     * Whisper on the GPU through LiteRT (issue #184, experimental): one
     * build for every chip; its decoder uses the Settings thread count.
     */
    val whisperGpuRecognizer: LiteRtWhisperRecognizer = LiteRtWhisperRecognizer(
        modelStore,
        gpuCacheDir = File(context.codeCacheDir, "whisper-gpu"),
        numThreads = { settingsRepository.settings.value.numThreads }
    )

    /**
     * On-device Whisper (issues #158, #159): the NPU once the probe has
     * run it cleanly on this chip, otherwise the CPU, with a failure on
     * the NPU recorded in [npuAvailability] and retried on the CPU. Word
     * times are borrowed from the streaming engine. Used after Stop, for
     * imports and for *Re-transcribe*. The processor chosen in Settings
     * (issues #183, #184) can keep it on the CPU model or move it to the
     * GPU, whose failures are recorded and retried the same way.
     */
    val whisperRecognizer: WhisperEngine = WhisperEngine(
        npu = whisperNpuRecognizer,
        cpu = whisperCpuRecognizer,
        npuChip = { whisperNpuRecognizer.asset()?.chipName },
        npuInstalled = whisperNpuRecognizer::isInstalled,
        cpuInstalled = whisperCpuRecognizer::isAvailable,
        npuState = npuAvailability.whisperState(),
        processor = { settingsRepository.settings.value.whisperProcessor },
        gpu = whisperGpuRecognizer,
        gpuInstalled = whisperGpuRecognizer::isInstalled,
        gpuState = npuAvailability.whisperGpuState()
    )

    /**
     * The recorder's transcriber factory: live Whisper when its
     * experimental setting is on and Whisper is downloaded (issue #160),
     * otherwise [transcriberFactory]. Only the recorder uses it; imports,
     * re-transcription and Whisper's borrowed word times keep the
     * streaming engine.
     */
    private val recorderTranscriberFactory: TranscriberFactory = WhisperLiveFactory(
        streaming = transcriberFactory,
        whisper = whisperRecognizer,
        enabled = { settingsRepository.settings.value.whisperLive },
        maxSeconds = { settingsRepository.settings.value.whisperLiveMaxSeconds },
        voiceDetector = { seconds ->
            SherpaVoiceDetector(modelStore.fileFor(ModelCatalog.VAD_SILERO, "silero_vad.onnx"), seconds.toFloat())
        }
    )

    /**
     * Drives a recording session: opens the mic, writes the WAV,
     * feeds the streaming ASR and persists each closed utterance
     * as it arrives. The screen (TASK-12) and the foreground
     * service (TASK-13) call [RecordingController.start] /
     * [RecordingController.stop]; they observe the live state
     * through [RecordingController.state]. A single-threaded
     * `limitedParallelism(1)` dispatcher keeps the recognizer's
     * native state sequential, matching the sherpa-onnx contract.
     */
    val recordingController: RecordingController = RecordingController(
        audioSource = MicAudioSource(),
        transcriberFactory = recorderTranscriberFactory,
        store = sessionRepository,
        defaultOptions = { ConversationOptions.fromSettings(settingsRepository.settings.value) },
        asrDispatcher = Dispatchers.Default.limitedParallelism(1),
        cleanerFactory = audioCleanerFactory
    )

    /**
     * Factory the post-recording pipeline (TASK-19) uses to ask
     * for a fresh diarizer per session. Wired to the
     * sherpa-onnx engine because that's the only diarizer we ship
     * today; the `fun interface` keeps the pipeline engine-
     * agnostic. The factory refuses to build a [com.convoscribe.diarization.Diarizer]
     * when either model file is missing on disk (it throws
     * `IllegalStateException("Model not installed: <id>")`) so
     * the post-record flow can surface a download hint.
     */
    val diarizerFactory: DiarizerFactory = SherpaDiarizerFactory(
        store = modelStore,
        settings = settingsRepository
    )

    /**
     * Factory the v2 enrollment screen (TASK-32) uses to ask for
     * a fresh speaker embedder each time a user records a voice
     * sample. Wired to the sherpa-onnx engine because that's
     * the only embedding extractor we ship today; the
     * `fun interface` keeps the enrollment screen engine-
     * agnostic. The factory refuses to build a
     * [com.convoscribe.diarization.SpeakerEmbedder] when the
     * `wespeaker_en_voxceleb_resnet34_LM.onnx` file is missing
     * on disk (it throws `IllegalStateException("Model not
     * installed: <id>")`) so the enrollment flow can surface a
     * download hint, mirroring the transcriber and diarizer
     * factories.
     */
    val speakerEmbedderFactory: SpeakerEmbedderFactory = SherpaSpeakerEmbedderFactory(
        store = modelStore,
        settings = settingsRepository
    )

    /**
     * Use case that owns the "turn a TRANSCRIBED session into a
     * DIARIZED one" pipeline. Called from the recording service
     * after the controller's stop() returns, and from the
     * crash-recovery loop on app start (TASK-19). Wired to the
     * sherpa-backed [diarizerFactory] today; the `readSamples`
     * parameter on the use case defaults to [com.convoscribe.audio.WavReader.readMono16k]
     * so the test suite can inject a trivial stub.
     *
     * The optional speaker-name pass (TASK-33) runs after the
     * diarizer completes: collect per-speaker audio, embed each
     * window through [speakerEmbedderFactory], and match the
     * resulting vectors against [enrolledSpeakers]. Wiring is
     * done here so production keeps the embedder model resident
     * for the duration of one diarization but never across
     * multiple sessions.
     *
     * The *Identify speakers* setting (issue #11) reads whether the
     * device is plugged in, and a session left pending schedules the
     * charging job through [pendingDiarizationScheduler].
     */
    val diarizeSessionUseCase: DiarizeSessionUseCase = DiarizeSessionUseCase(
        repository = sessionRepository,
        diarizerFactory = diarizerFactory,
        settings = settingsRepository,
        embedderFactory = speakerEmbedderFactory,
        enrolled = enrolledSpeakers,
        isCharging = ::isPluggedIn,
        onPending = { pendingDiarizationScheduler.sync() },
        onDiarized = { markNotesWriter.onDiarized(it) },
        onFinished = { sessionSummariser.onFinished(it) },
        onCancelled = { pendingDiarizationScheduler.hold() },
        recordingOpen = { recordingController.state.value.phase != RecordingPhase.IDLE }
    )

    /**
     * Completed once the app-start crash recovery has run (or was
     * skipped), see [ConvoApp]. The charging job waits for it, so
     * recovery cannot reset a session the job has just started.
     */
    val recoveryDone = CompletableDeferred<Unit>()

    /**
     * Uploads to the transcription server (issue #58): whole recordings,
     * so the read and write timeouts allow a long upload and a long
     * wait while the server transcribes.
     */
    val asrServerHttpClient: OkHttpClient = httpClient.newBuilder()
        .readTimeout(15, TimeUnit.MINUTES)
        .writeTimeout(15, TimeUnit.MINUTES)
        .build()

    /**
     * Transcribes stored recordings on the user's self-hosted server
     * (issue #58) or the sync server's (issue #94), whichever Settings →
     * Transcription server uses, read on every call.
     */
    val serverTranscriber: ServerTranscriber = ServerTranscriber(asrServerHttpClient) {
        settingsRepository.asrConfig()
    }

    /**
     * Runs Whisper on the NPU in the `:npuprobe` process (issue #159),
     * like the engine check's Nemotron probe; a dead probe or an error
     * keeps Whisper on the CPU.
     */
    val whisperNpuProbe: WhisperNpuProbe = NpuProbeClient(
        context = context.applicationContext,
        availability = npuAvailability,
        onVerified = settingsRepository::refreshDefaults
    )

    /**
     * Checks Whisper on the NPU as soon as its build is downloaded
     * (issue #159); started in the main process by [ConvoApp].
     */
    val whisperNpuAutoCheck = WhisperNpuAutoCheck(
        downloads = modelDownloadManager.state,
        probe = whisperNpuProbe,
        sample = { whisperSampleFile(context.filesDir, context.cacheDir) },
        scope = applicationScope
    )

    val whisperPass: WhisperPass = WhisperPass(
        recognizer = whisperRecognizer,
        available = whisperRecognizer::isAvailable,
        liveFactory = transcriberFactory
    )

    /**
     * Re-transcribes a session's stored audio in another language and
     * re-identifies its speakers (issue #6). Run by the foreground
     * service; its [RetranscribeUseCase.state] drives the session
     * screen's progress banner.
     */
    val retranscribeUseCase: RetranscribeUseCase = RetranscribeUseCase(
        repository = sessionRepository,
        transcriberFactory = transcriberFactory,
        diarize = diarizeSessionUseCase,
        cleanerFactory = audioCleanerFactory,
        server = serverTranscriber,
        serverAuto = { settingsRepository.settings.value.asrServerAutoActive },
        whisper = whisperPass,
        whisperAuto = { settingsRepository.settings.value.whisperAuto }
    )

    /**
     * Imports an audio file as a new session (issue #3): decodes it
     * with the platform codecs, transcribes it in the Settings
     * language (on the transcription server when *Improve recordings on
     * the server* is on, issue #58) and identifies speakers. Run by the foreground
     * service; its [ImportAudioUseCase.state] drives the home screen's
     * progress banner. Work files live in `cacheDir/imports/`.
     */
    val importAudioUseCase: ImportAudioUseCase = ImportAudioUseCase(
        repository = sessionRepository,
        transcriberFactory = transcriberFactory,
        diarize = diarizeSessionUseCase,
        decoder = MediaCodecAudioDecoder(),
        workDir = File(context.cacheDir, "imports"),
        defaultOptions = { ConversationOptions.fromSettings(settingsRepository.settings.value) },
        server = serverTranscriber,
        useServer = { settingsRepository.settings.value.asrServerAutoActive },
        whisper = whisperPass,
        useWhisper = { settingsRepository.settings.value.whisperAuto }
    )

    /**
     * Back up every session to one archive and restore one (issue #25),
     * run by [com.convoscribe.service.BackupService]. Recordings being
     * restored are staged in `cacheDir/backup/`. Restored sessions
     * waiting for their speakers are picked up by the charging job.
     */
    val backupUseCase: BackupUseCase = BackupUseCase(
        repository = sessionRepository,
        db = database,
        presets = presets,
        settings = settingsRepository,
        stagingDir = File(context.cacheDir, "backup"),
        appVersion = { installedApp.versionName },
        onRestored = { pendingDiarizationScheduler.sync() }
    )

    /** A recording, import or re-transcription runs; a backup or restore waits for it to end. */
    fun busyForBackup(): Boolean = recordingController.state.value.phase != RecordingPhase.IDLE ||
        importAudioUseCase.isRunning ||
        retranscribeUseCase.isRunning

    /**
     * The charging job's work (issue #11): pending sessions, oldest
     * first. Gives way to a recording, import or re-transcription.
     */
    val pendingDiarizationRunner: PendingDiarizationRunner = PendingDiarizationRunner(
        repository = sessionRepository,
        diarize = diarizeSessionUseCase,
        settings = settingsRepository,
        awaitRecovery = { recoveryDone.await() },
        busy = {
            recordingController.state.value.phase != RecordingPhase.IDLE ||
                retranscribeUseCase.isRunning ||
                importAudioUseCase.isRunning ||
                semanticIndexScheduler.jobRunning
        },
        held = { pendingDiarizationScheduler.held }
    )

    /**
     * Keeps the charging job scheduled while a session is pending
     * (issue #11); re-synced whenever the *Identify speakers* setting
     * changes.
     */
    val pendingDiarizationScheduler: PendingDiarizationScheduler = PendingDiarizationScheduler(
        context = context,
        settings = settingsRepository,
        runner = { pendingDiarizationRunner },
        scope = applicationScope,
        isCharging = ::isPluggedIn
    ).also { scheduler ->
        settingsRepository.settings
            .map { it.speakerIdMode }
            .distinctUntilChanged()
            .drop(1)
            .onEach { scheduler.sync() }
            .launchIn(applicationScope)
    }

    /** The optional semantic search model (issue #61). */
    val textEmbedderFactory: TextEmbedderFactory = EmbeddingGemmaFactory(modelStore)

    /**
     * The semantic search job's work (issue #61): sessions whose index
     * is missing or out of date, newest first. Gives way to a recording,
     * import, re-transcription or the speaker job, so the two models
     * are never loaded at once.
     */
    val semanticIndexRunner: SemanticIndexRunner = SemanticIndexRunner(
        search = database.searchDao(),
        index = database.semanticIndexDao(),
        segments = sessionRepository::getSegments,
        embedders = textEmbedderFactory,
        awaitRecovery = { recoveryDone.await() },
        busy = {
            recordingController.state.value.phase != RecordingPhase.IDLE ||
                retranscribeUseCase.isRunning ||
                importAudioUseCase.isRunning ||
                pendingDiarizationScheduler.jobRunning
        }
    )

    /**
     * Keeps the semantic search job scheduled while a session waits to
     * be indexed (issue #61). Any change to a transcript, its speakers,
     * its summary or the list of sessions re-syncs it, a few seconds
     * after the last change, so every way a transcript changes is
     * covered without hooking each one.
     */
    @OptIn(FlowPreview::class)
    val semanticIndexScheduler: SemanticIndexScheduler = SemanticIndexScheduler(
        context = context,
        settings = settingsRepository,
        runner = { semanticIndexRunner },
        scope = applicationScope
    ).also { scheduler ->
        val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        database.invalidationTracker.addObserver(
            object : InvalidationTracker.Observer(arrayOf("sessions", "segments", "speakers", "chat_messages")) {
                override fun onInvalidated(tables: Set<String>) {
                    changed.tryEmit(Unit)
                }
            }
        )
        changed.debounce(INDEX_SYNC_DEBOUNCE_MS).onEach { scheduler.sync() }.launchIn(applicationScope)
        settingsRepository.settings
            .map { it.semanticIndexMode }
            .distinctUntilChanged()
            .drop(1)
            .onEach { scheduler.sync() }
            .launchIn(applicationScope)
    }

    /** What Settings → Sync shows: last synced, sessions waiting, last error (issue #68). */
    val syncStatusStore: SyncStatusStore = SyncStatusStore(
        context.getSharedPreferences(SyncStatusStore.FILE_NAME, Context.MODE_PRIVATE)
    )

    /** Recording parts of about 8 MB go up in one request each, on slow networks too. */
    val syncHttpClient: OkHttpClient = httpClient.newBuilder()
        .readTimeout(5, TimeUnit.MINUTES)
        .writeTimeout(5, TimeUnit.MINUTES)
        .build()

    /**
     * Two-way sync with the self-hosted sync server (issues #68, #69).
     * Recordings download into `filesDir/sync-downloads`; once one is in
     * place, a session waiting for its speakers can be identified.
     */
    val syncEngine: SyncEngine = SyncEngine(
        db = database,
        repository = sessionRepository,
        settings = settingsRepository,
        http = syncHttpClient,
        status = syncStatusStore,
        isRecording = { recordingController.state.value.phase != RecordingPhase.IDLE },
        downloadDir = File(context.filesDir, "sync-downloads"),
        isMetered = { context.getSystemService<ConnectivityManager>()?.isActiveNetworkMetered ?: true },
        onRecordingAttached = { pendingDiarizationScheduler.sync() },
        vectors = semanticIndexRunner,
        baseDir = File(context.filesDir, "sync-base")
    )

    /**
     * Keeps the sync job scheduled (issue #68). Like
     * [semanticIndexScheduler], any change to a session or its rows
     * re-syncs it a few seconds after the last one, so no write path
     * is missed; so does turning sync on or changing its server.
     */
    @OptIn(FlowPreview::class)
    val syncScheduler: SyncScheduler = SyncScheduler(context, settingsRepository).also { scheduler ->
        val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        database.invalidationTracker.addObserver(
            object : InvalidationTracker.Observer(
                arrayOf(
                    "sessions",
                    "segments",
                    "speakers",
                    "chat_messages",
                    "marks",
                    "session_tags",
                    "tags",
                    // The library and the semantic index sync too (issue #70).
                    "enrolled_speakers",
                    "presets",
                    "summary_templates",
                    "session_index_state"
                )
            ) {
                override fun onInvalidated(tables: Set<String>) {
                    changed.tryEmit(Unit)
                }
            }
        )
        changed.debounce(SYNC_DEBOUNCE_MS).onEach { scheduler.sync() }.launchIn(applicationScope)
        settingsRepository.settings
            .map { it.syncActive to it.syncServerUrl }
            .distinctUntilChanged()
            .drop(1)
            .onEach { scheduler.sync() }
            .launchIn(applicationScope)
    }

    /**
     * Audio file handed to the app (share sheet, Open with, the home
     * screen's picker) and not yet started; the home screen consumes it.
     */
    val pendingImport = MutableStateFlow<PendingImport?>(null)

    /**
     * `true` while one of the app's activities is visible (from
     * `ProcessLifecycleOwner`, set in [ConvoApp]). The floating
     * recording control hides then (issue #7).
     */
    val appInForeground = MutableStateFlow(false)

    /**
     * `true` when the floating control or the Quick Settings tile asked
     * MainActivity to show the Record screen; the navigation graph
     * consumes it.
     */
    val pendingOpenRecord = MutableStateFlow(false)

    /** Back from approving a device sign-in in the browser (issue #95): open Settings on the Server page. */
    val pendingOpenSignIn = MutableStateFlow(false)

    /**
     * A preset picked from the Quick Settings tile's long-press that
     * could not start straight away (issue #32); the Record screen
     * applies it and clears this.
     */
    val pendingRecordPreset = MutableStateFlow<Long?>(null)

    /**
     * Use case that records a voice sample and enrolls it as a
     * named speaker, so a fresh recording can label matched
     * voices with the user's name in the diarized transcript
     * (TASK-32 will surface this on the enrollment screen, and
     * TASK-22 will thread the embeddings into
     * [com.convoscribe.diarization.SpeakerMatcher]). Wired to
     * the sherpa-backed [speakerEmbedderFactory] today; the
     * mic source is the same one [recordingController] uses so
     * the enrollment audio matches the recorder's quality and
     * gain.
     */
    val enrollSpeakerUseCase = EnrollSpeakerUseCase(
        audioSource = MicAudioSource(),
        embedderFactory = speakerEmbedderFactory,
        repo = enrolledSpeakers
    )

    /**
     * Use case that promotes a session's diarized speaker to a
     * named, enrolled speaker without a separate recording
     * step: it slices the speaker's audio out of the session's
     * WAV, embeds it through [speakerEmbedderFactory] and
     * saves the vector through [enrolledSpeakers] (TASK-34).
     * The same session row is renamed in the same call so the
     * transcript reflects the new label without a separate
     * "Rename" tap. Wired here so production keeps the
     * embedder model resident for the duration of one
     * promotion but never across multiple sessions.
     */
    val enrollFromSessionUseCase = com.convoscribe.diarization.EnrollFromSessionUseCase(
        repository = sessionRepository,
        embedderFactory = speakerEmbedderFactory,
        store = enrolledSpeakers
    )

    /**
     * Dedicated OkHttp client for the LLM streaming endpoint. The
     * shared [httpClient] is sized for model downloads (120 s read
     * timeout); an LLM stream can run for several minutes, so the
     * LLM client gets its own client with a five-minute read
     * timeout. Kept separate from [httpClient] so a slow model
     * download never starves the chat thread of sockets.
     */
    val llmHttpClient: OkHttpClient = httpClient.newBuilder()
        .readTimeout(300, TimeUnit.SECONDS)
        .build()

    /**
     * Talks to the user's OpenAI-compatible endpoint. Settings are
     * read lazily through a lambda so a fresh base URL / API key /
     * model from the Settings screen is picked up on the next
     * streaming call without rebuilding the client. The lambda
     * reads both [SettingsRepository.settings] (a `StateFlow`) and
     * [SettingsRepository.apiKey] (an encrypted store), so the
     * session-summary / Q&A screens (TASK-24+) can use the same
     * instance for the lifetime of the app.
     */
    val chatClient: ChatClient = OpenAiChatClient(llmHttpClient) {
        // The user's own endpoint or the sync server's (issue #94).
        settingsRepository.llmConfig()
    }

    /**
     * [chatClient] for talking-point checks: the same model, asked for
     * little reasoning (issue #136), the sync server's way or as the user
     * set it for their own. Every other call keeps the model's default.
     */
    val talkingPointChatClient: ChatClient = OpenAiChatClient(llmHttpClient) {
        settingsRepository.llmConfig(forTalkingPoints = true)
    }

    /**
     * The sync server's language-model jobs (issue #179): answers that
     * outlive a request, followed again after a dropped connection.
     */
    val llmJobClient: LlmJobClient = LlmJobClient(llmHttpClient, settingsRepository::llmJobsConfig)

    /**
     * [chatClient] for summaries, which can take minutes: run as jobs on
     * the sync server when it runs them (issue #179), else as before.
     */
    val summaryChatClient: ChatClient = JobRoutingChatClient(
        direct = chatClient,
        jobs = JobChatClient(llmJobClient, chatClient, applicationScope),
        useJobs = { settingsRepository.settings.value.llmJobsInUse }
    )

    /** *Ask across sessions* answers the sync server writes (issue #179), kept for the whole app. */
    val askAcrossJobs: AskAcrossJobs = AskAcrossJobs(sessionRepository, llmJobClient, applicationScope)

    /** The decision service in use (issue #101): a laya call takes well under a second. */
    val decisionHttpClient: OkHttpClient = httpClient.newBuilder()
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Talks to the decision service Settings uses, the user's own or the sync server's (issue #101). */
    val decisionClient: DecisionClient = HttpDecisionClient(decisionHttpClient) {
        settingsRepository.decisionConfig()
    }

    /** Asks the sync server what it provides (issue #94), for Settings and [serverOfferRefresher]. */
    val serverConfigClient: ServerConfigClient = ServerConfigClient(httpClient)

    /** Device sign-in through authz-proxy's key requests (issue #95). */
    val deviceSignInClient: DeviceSignInClient = DeviceSignInClient(httpClient)

    /**
     * Keeps the sync server's offer current while its services are on
     * (issue #94): on coming to the foreground, at most hourly, and when
     * Settings saves a new key.
     */
    val serverOfferRefresher: ServerOfferRefresher = ServerOfferRefresher(settingsRepository, serverConfigClient)

    /** One background LLM call at a time: the endpoint is often a single small server. */
    private val llmCalls: Mutex = Mutex()

    /**
     * Writes the full notes of marks (issue #48), after speakers are
     * identified ([diarizeSessionUseCase]) and from the Summary tab.
     */
    val markNotesWriter: MarkNotesWriter =
        MarkNotesWriter(sessionRepository, chatClient, settingsRepository, applicationScope, llmCalls)

    /** Names sessions from their summary (issue #32). */
    val autoTitler: AutoTitler =
        AutoTitler(sessionRepository, chatClient, settingsRepository, applicationScope, llmCalls)

    /**
     * Writes session summaries: from the Summary tab, and once a session
     * is finished when *Summarise automatically* is on (issue #29).
     */
    val sessionSummariser: SessionSummariser = SessionSummariser(
        sessionRepository,
        summaryChatClient,
        settingsRepository,
        summaryTemplates,
        autoTitler,
        applicationScope,
        llmCalls
    )

    /**
     * Ticks a recording's talking points as they come up (issue #103),
     * following [recordingController] for the life of the app.
     */
    val talkingPointChecker: TalkingPointChecker =
        TalkingPointChecker(
            sessionRepository,
            talkingPointChatClient,
            decisionClient,
            settingsRepository,
            applicationScope,
            llmCalls
        ).also {
            it.watch(recordingController.state)
        }

    /**
     * Answers questions asked aloud while recording (issue #50), with
     * the talking-point checks' low-reasoning client for speed,
     * following [recordingController] for the life of the app.
     */
    val liveAssistant: LiveAssistant =
        LiveAssistant(
            repository = sessionRepository,
            sources = SearchAssistSources(sessionSearch, sessionRepository) {
                SemanticSearch(database.semanticIndexDao(), textEmbedderFactory)
            },
            chatClient = talkingPointChatClient,
            settings = settingsRepository,
            mark = { note, atMs -> recordingController.mark(note, atMs) },
            scope = applicationScope,
            calls = llmCalls
        ).also {
            it.watch(recordingController.state)
        }

    /**
     * The installed version, from the package manager (`buildConfig`
     * is off). Robolectric has no versionName; the update check then
     * finds nothing to compare against and offers nothing.
     */
    val installedApp: InstalledApp by lazy {
        val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        InstalledApp(
            versionName = info?.versionName.orEmpty(),
            versionCode = info?.longVersionCode ?: 0L
        )
    }

    /** Update APKs in `filesDir/updates/<version>/`; also cleaned up after an update. */
    val updateDownloads = UpdateDownloader(
        client = httpClient,
        dir = File(context.filesDir, "updates"),
        awaitNetwork = NetworkWaiter(context)::awaitNetwork
    )

    /**
     * Looks for a newer GitHub release when the app comes to the
     * foreground, from the periodic job ([updateCheckScheduler]) and
     * from Settings › About, and downloads it to
     * `filesDir/updates/<version>/` with the model downloader's resume
     * and retries (issues #15, #41). Never checks automatically while a
     * session is open or an import / re-transcription runs. An update
     * found while no activity is visible is announced by a notification.
     */
    val updateManager = UpdateManager(
        source = GitHubReleases(httpClient, userAgent = "ConvoScribe/${installedApp.versionName}"),
        store = PrefsUpdateStore(context.getSharedPreferences(PrefsUpdateStore.PREFS_NAME, Context.MODE_PRIVATE)),
        downloads = updateDownloads,
        inspector = PackageApkInspector(context),
        installer = PackageUpdateInstaller(context),
        installed = { installedApp },
        autoCheck = { settingsRepository.settings.value.updateCheckAuto },
        includePrereleases = { settingsRepository.settings.value.updateIncludePrereleases },
        isBusy = {
            recordingController.state.value.phase != RecordingPhase.IDLE ||
                importAudioUseCase.isRunning ||
                retranscribeUseCase.isRunning
        },
        scope = applicationScope,
        notifyOffer = { offer -> !appInForeground.value && UpdateDownloadService.notifyAvailable(context, offer) }
    )

    /**
     * Keeps the periodic update check scheduled while *Check for updates
     * automatically* is on (issue #41); re-synced when it changes.
     */
    val updateCheckScheduler = UpdateCheckScheduler(context, settingsRepository, applicationScope).also { scheduler ->
        settingsRepository.settings
            .map { it.updateCheckAuto }
            .distinctUntilChanged()
            .drop(1)
            .onEach { scheduler.sync() }
            .launchIn(applicationScope)
    }

    /**
     * Whether the device is plugged in, from the sticky battery
     * broadcast (no receiver is registered). Plugged in with a full
     * battery counts, as it does for JobScheduler's charging constraint.
     */
    private fun isPluggedIn(): Boolean {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        return battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    private companion object {
        /** Wait this long after the last transcript change before checking the semantic index. */
        const val INDEX_SYNC_DEBOUNCE_MS = 5_000L

        /** Wait this long after the last session change before syncing it. */
        const val SYNC_DEBOUNCE_MS = 10_000L
    }
}
