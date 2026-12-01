package com.convoscribe.ui.settings

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.convoscribe.TAG
import com.convoscribe.asr.WhisperProcessor
import com.convoscribe.asr.WhisperStatus
import com.convoscribe.asr.server.ServerAsrException
import com.convoscribe.data.SummaryTemplateStore
import com.convoscribe.llm.ChatClient
import com.convoscribe.llm.SummaryTemplate
import com.convoscribe.llm.SummaryTemplates
import com.convoscribe.llm.embedding.IndexProgress
import com.convoscribe.llm.embedding.SemanticIndexRunner
import com.convoscribe.llm.toUserMessage
import com.convoscribe.models.ModelCatalog
import com.convoscribe.models.ModelStore
import com.convoscribe.settings.AppSettings
import com.convoscribe.settings.DEFAULT_DIARIZATION_EMBEDDING
import com.convoscribe.settings.DEFAULT_DIARIZATION_STEP_SECONDS
import com.convoscribe.settings.DisplayMode
import com.convoscribe.settings.PendingSignIn
import com.convoscribe.settings.SemanticIndexMode
import com.convoscribe.settings.ServerOffer
import com.convoscribe.settings.ServiceSource
import com.convoscribe.settings.SettingsRepository
import com.convoscribe.settings.SpeakerIdMode
import com.convoscribe.sync.DeviceSignInApi
import com.convoscribe.sync.KeyRequestResult
import com.convoscribe.sync.ServerConfigResult
import com.convoscribe.sync.SignInOffer
import com.convoscribe.sync.StartResult
import com.convoscribe.sync.SyncStatus
import java.security.SecureRandom
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Editable form state captured by the Settings screen. The screen
 * hands each `OutlinedTextField` a string so the user can edit
 * even invalid intermediate values (for example an empty "Max
 * transcript characters"); the ViewModel rejects the bad value
 * on [SettingsViewModel.save] by falling back to the previous
 * `AppSettings.maxTranscriptChars` when the parsed int is `null`.
 *
 * The numeric sliders and segmented buttons populate `numThreads`,
 * `numSpeakers` and `clusterThreshold` directly because their
 * controls only produce valid values.
 *
 * `baseUrl` and `apiKey` are strings even though the repository
 * persists them as String; an empty base URL is the documented
 * "LLM not configured" sentinel.
 */
data class SettingsForm(
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val maxChars: String = "24000",
    /** Seconds between talking-point checks while recording (issue #103); 0 is off. */
    val talkingPointSeconds: String = SettingsRepository.DEFAULT_TALKING_POINT_CHECK_SECONDS.toString(),
    /** Talking-point checks ask the user's own language model for low reasoning, with these extra JSON fields (issue #136). */
    val talkingPointLowReasoning: Boolean = false,
    val talkingPointExtraFields: String = "",
    val numThreads: Int = 4,
    val numSpeakers: Int = -1,
    val clusterThreshold: Float = SettingsRepository.DEFAULT_CLUSTER_THRESHOLD,
    val speakerMatchThreshold: Float = 0.5f,
    /** Transcription server (issue #58): base URL, API key and model, saved by Save like the LLM's. */
    val serverUrl: String = "",
    val serverKey: String = "",
    val serverModel: String = "",
    /** Sync server (issue #68): address and API key, saved by Save. */
    val syncUrl: String = "",
    val syncKey: String = "",
    /** Decision service (issue #101): address, API key and laya model, saved by Save. */
    val decisionUrl: String = "",
    val decisionKey: String = "",
    val decisionModel: String = ""
) {
    /**
     * Build a [SettingsForm] from a persisted [AppSettings]. The
     * API key lives in [com.convoscribe.settings.SecretStore], not
     * on the [AppSettings] object, so it is read separately and
     * pre-filled here for editing.
     */
    companion object {
        fun from(
            settings: AppSettings,
            apiKey: String,
            serverKey: String = "",
            syncKey: String = "",
            decisionKey: String = ""
        ): SettingsForm = SettingsForm(
            decisionUrl = settings.decisionBaseUrl,
            decisionKey = decisionKey,
            decisionModel = settings.decisionModel,
            baseUrl = settings.llmBaseUrl,
            apiKey = apiKey,
            serverUrl = settings.asrServerUrl,
            serverKey = serverKey,
            serverModel = settings.asrServerModel,
            syncUrl = settings.syncServerUrl,
            syncKey = syncKey,
            model = settings.llmModel,
            maxChars = settings.maxTranscriptChars.toString(),
            talkingPointSeconds = settings.talkingPointCheckSeconds.toString(),
            talkingPointLowReasoning = settings.talkingPointLowReasoning,
            talkingPointExtraFields = settings.talkingPointExtraFields,
            numThreads = settings.numThreads,
            numSpeakers = settings.numSpeakers,
            clusterThreshold = settings.clusterThreshold,
            speakerMatchThreshold = settings.speakerMatchThreshold
        )
    }
}

/**
 * Outcome of "Test connection". The screen words it; [Failed.message]
 * is the client's own error text (see [com.convoscribe.llm.toUserMessage]).
 */
sealed interface ConnectionTestResult {
    /** [count] models were listed; [models] holds the first few ids. */
    data class Connected(val count: Int, val models: List<String>) : ConnectionTestResult

    data class Failed(val message: String) : ConnectionTestResult
}

/**
 * Turning on *Use this server's services* (issue #94): asking the
 * server what it provides, then one confirmation naming it.
 */
sealed interface ServicesCheck {
    /** Asking the server. */
    data object Checking : ServicesCheck

    /** The user is asked to accept [offer]; nothing is used before they do. */
    data class Confirm(val offer: ServerOffer) : ServicesCheck

    /** The server refused the sync key. */
    data object Refused : ServicesCheck

    /** The server was not reached or answered something unexpected. */
    data class Failed(val message: String) : ServicesCheck
}

/** Where a device sign-in through the browser stands (issue #95). */
sealed interface SignInPhase {
    data object Idle : SignInPhase

    /** Asking the proxy for a key request. */
    data object Starting : SignInPhase

    /** The user is approving in the browser; the app checks every few seconds. */
    data object Waiting : SignInPhase

    /** The key arrived and is saved. */
    data object SignedIn : SignInPhase
    data object Declined : SignInPhase

    /** The user did not answer in time, or the request is gone. */
    data object Expired : SignInPhase
    data class Failed(val message: String) : SignInPhase
}

/**
 * Device sign-in (issue #95). [offer] is how the server at [checkedUrl]
 * lets a device sign in, `null` when it offers no sign-in and a key is
 * pasted. [approvalUrl] is set once, for the screen to open in the
 * browser, then cleared by [SettingsViewModel.signInBrowserOpened].
 */
data class SignInUi(
    val offer: SignInOffer? = null,
    val checkedUrl: String = "",
    val phase: SignInPhase = SignInPhase.Idle,
    val approvalUrl: String? = null
)

/**
 * Snapshot rendered by [SettingsScreen]. The form is mutable
 * (every keystroke produces a new one); the rest are status
 * fields the screen consumes verbatim.
 *
 * @property form in-flight edits the user has typed; the source
 *   of truth for `Save` and `Test connection`.
 * @property asrEngine `"npu"` or `"cpu"` — kept separate from
 *   [SettingsForm] because the segmented button writes
 *   immediately on click (no "Save" round-trip).
 * @property asrLanguage `"en"` or `"fr"` — same pattern as
 *   [asrEngine]: written immediately through
 *   [SettingsViewModel.setLanguage] so the user does not have to
 *   tap Save before the FAB picks up the new language.
 * @property testing `true` while [SettingsViewModel.testConnection]
 *   is in flight; the screen greys out the button and shows a
 *   spinner / "Testing…" line.
 * @property testResult last connection-test outcome (see
 *   [ConnectionTestResult]); `null` before the first test.
 * @property availableModels model ids returned by the most recent
 *   successful `listModels` call; the screen renders them as
 *   `SuggestionChip`s that fill the Model field on tap.
 * @property saved `true` for one snapshot after [SettingsViewModel.save]
 *   completes; the screen reads it once (via `LaunchedEffect`) to
 *   pop the toast/snackbar and reset it.
 * @property frenchModelInstalled `true` when the French bundle is
 *   fully on disk; the "Delete French model" text button is gated
 *   on this when English is the active language.
 * @property selectedLanguageModelInstalled `true` when the ASR
 *   bundle for the currently-selected language and engine is
 *   installed. Drives the "Model installed" / "Model not
 *   downloaded" caption under the language selector.
 * @property selectedLanguageModelMissingBytes total on-disk size
 *   (in bytes) of the ASR bundle that would need to be
 *   downloaded to make `selectedLanguageModelInstalled` true.
 *   Zero when the bundle is already installed.
 */
data class SettingsUiState(
    val form: SettingsForm = SettingsForm(),
    val asrEngine: String = "npu",
    val asrLanguage: String = "en",
    val testing: Boolean = false,
    val testResult: ConnectionTestResult? = null,
    val availableModels: List<String> = emptyList(),
    val saved: Boolean = false,
    val frenchModelInstalled: Boolean = false,
    val selectedLanguageModelInstalled: Boolean = true,
    val selectedLanguageModelMissingBytes: Long = 0L,
    /** Participants new conversations start with (saved by "Set as default"); `null` is anyone. */
    val defaultParticipants: List<String>? = null,
    /** [com.convoscribe.settings.DisplayMode.key]; written immediately, like the engine. */
    val displayMode: String = DisplayMode.AUTO.key,
    val dynamicColor: Boolean = false,
    /** The floating recording control over other apps (issue #7); written immediately. */
    val floatingControl: Boolean = true,
    /** [com.convoscribe.settings.FloatingShape.key], or `null` for the device default (issue #21); written immediately. */
    val floatingShape: String? = null,
    /** Check GitHub for a newer release on start (issue #15); written immediately. */
    val updateCheckAuto: Boolean = true,
    /** Offer pre-releases too (issue #15); written immediately. */
    val updateIncludePrereleases: Boolean = false,
    /** [com.convoscribe.settings.SpeakerIdMode.key] (issue #11); written immediately. */
    val speakerIdMode: String = SpeakerIdMode.AUTO.key,
    /** Identify speakers while a recording is open (issue #123); written immediately. */
    val speakerIdWhileRecording: Boolean = true,
    /** [com.convoscribe.settings.SemanticIndexMode.key] (issue #65); written immediately. */
    val semanticIndexMode: String = SemanticIndexMode.CHARGING.key,
    /** Voice model key ([ModelCatalog.diarizationEmbeddings]); written immediately. */
    val diarizationEmbedding: String = DEFAULT_DIARIZATION_EMBEDDING,
    /** Whether [diarizationEmbedding]'s model is downloaded. */
    val diarizationEmbeddingInstalled: Boolean = true,
    /** Segmentation step in seconds; written immediately. */
    val diarizationStepSeconds: Float = DEFAULT_DIARIZATION_STEP_SECONDS,
    /** Summary template new conversations start with (issue #27); written immediately. */
    val defaultSummaryTemplate: String = SummaryTemplates.MEETING_KEY,
    /** Built-in and user templates, for the default template picker. */
    val summaryTemplates: List<SummaryTemplate> = SummaryTemplates.BUILT_IN,
    /** The noise cleanup model is downloaded (issue #37). */
    val cleanupInstalled: Boolean = false,

    /**
     * Where on-device Whisper runs, NPU, GPU or CPU, and why (issues
     * #158, #159, #184); `engine == null` while nothing usable is
     * downloaded.
     */
    val whisperStatus: WhisperStatus = WhisperStatus(null, null, false, false, null, false),

    /** *Transcribe again with Whisper* (issue #158). */
    val whisperAuto: Boolean = false,
    /** *Transcribe while recording* with Whisper, experimental (issue #160). */
    val whisperLive: Boolean = false,
    /** Live Whisper's longest segment, in seconds (issue #160). */
    val whisperLiveMaxSeconds: Int = SettingsRepository.DEFAULT_WHISPER_LIVE_MAX_SECONDS,
    /** The processor chosen for Whisper (issues #183, #184), `null` for the default. */
    val whisperProcessor: WhisperProcessor? = null,
    /** The semantic search model is downloaded (issue #61). */
    val semanticInstalled: Boolean = false,
    /** Sessions indexed for semantic search, and all sessions (issue #61). */
    val semanticProgress: IndexProgress = IndexProgress(0, 0),
    /** New conversations clean their audio live (issue #37); written immediately. */
    val cleanAudioDefault: Boolean = false,
    /** Notes of marks are written once speakers are identified (issue #48); written immediately. */
    val autoMarkNotes: Boolean = true,
    val autoSummary: Boolean = false,
    /** Conversations are named from their summary (issue #32); written immediately. */
    val autoTitle: Boolean = true,
    /** Live assist is on when a recording starts (issue #50); written immediately. */
    val liveAssistDefault: Boolean = false,
    /** Live assist matches past sessions by meaning too (issue #50); written immediately. */
    val liveAssistSemantic: Boolean = false,
    /** A transcription server URL is saved. */
    val serverConfigured: Boolean = false,
    /** Improve recordings and imports on the server (issue #58); written immediately. */
    val serverAuto: Boolean = false,
    /** `true` while [SettingsViewModel.testServer] is in flight. */
    val serverTesting: Boolean = false,
    /** Last server test outcome; `null` before the first. */
    val serverTestResult: ConnectionTestResult? = null,
    /** Model ids the server listed in the last successful test. */
    val serverModels: List<String> = emptyList(),
    /** *Sync sessions* is on (issue #68); written immediately. */
    val syncEnabled: Boolean = false,
    /** Download recordings from other devices on mobile data too (issue #69). */
    val syncAudioOnMobileData: Boolean = false,
    /** Last synced, sessions waiting and the last error (issue #68). */
    val syncStatus: SyncStatus = SyncStatus(),
    /** *Use this server's services* is on (issue #94); apart from [syncEnabled]. */
    val serverServicesEnabled: Boolean = false,
    /** What the sync server last said it provides. */
    val serverOffer: ServerOffer? = null,
    /** Whether the language model in use is the server's or the user's own. */
    val llmSource: ServiceSource = ServiceSource.OWN,
    /** Whether the transcription server in use is the server's or the user's own. */
    val asrSource: ServiceSource = ServiceSource.OWN,
    /** Whether the decision service in use is the server's or the user's own (issue #101). */
    val decisionSource: ServiceSource = ServiceSource.OWN,
    /** A decision service is set up, the user's own or the server's. */
    val decisionConfigured: Boolean = false,
    /** *Check talking points with the decision model*, experimental and off by default (issue #136); written immediately. */
    val decisionForTalkingPoints: Boolean = false,
    /** `true` while [SettingsViewModel.testDecision] is in flight. */
    val decisionTesting: Boolean = false,
    /** Last decision service test: [ConnectionTestResult.Connected] names the laya model that answered. */
    val decisionTestResult: ConnectionTestResult? = null,
    /** Turning the server's services on, while it is under way. */
    val servicesCheck: ServicesCheck? = null,
    /** Signing this device in through the browser (issue #95). */
    val signIn: SignInUi = SignInUi()
)

/**
 * ViewModel for the Settings screen. Owns the in-flight form so a
 * configuration change does not lose what the user typed.
 *
 *  - [update] replaces the form wholesale — the screen does that
 *    on every text field;
 *  - [save] writes the form through [SettingsRepository.update]
 *    (the validator in the repo clamps numbers, trims the URL and
 *    rejects unknown ASR engine / language values), persists the
 *    API key via [SettingsRepository.setApiKey], and sets
 *    [SettingsUiState.saved] so the screen can toast;
 *  - [testConnection] saves first so the user is sure the values
 *    they see are what is tested, then calls
 *    [ChatClient.listModels] and stores either `"Connected – N
 *    models: a, b, c"` (first 5 ids) or `"Failed: <message>"`.
 *
 * [setEngine] and [setLanguage] update immediately: the segmented
 * buttons have their own save-on-click semantics, so the user does
 * not have to remember to tap Save before running Engine check or
 * before tapping the home FAB. Both methods synchronously refresh
 * the model-status fields so a test (or a recomposition) that
 * reads `state.value` immediately after the click sees the
 * post-update model status without waiting for the settings-flow
 * collector to fire.
 *
 * [deleteFrenchModel] removes the French bundle from disk via
 * [ModelStore.delete]; the screen calls it from the "Delete
 * French model" text button.
 *
 * @param repo persisted settings; written by `save`, read on
 *   construction to seed the form.
 * @param chatClient LLM client whose `listModels` powers the
 *   connection test. Injected so tests can pass a fake.
 * @param listServerModels the transcription server's model ids, for
 *   [testServer] (issue #58).
 * @param pingDecision one small decision from the decision service in
 *   use, returning the laya model that answered, for [testDecision]
 *   (issue #101).
 * @param modelStore on-disk model store, used to check
 *   installation and to free space when the user deletes the
 *   French bundle.
 * @param fetchServerOffer asks the sync server what it provides, for
 *   [requestServerServices] (issue #94).
 * @param refreshServerOffer refreshes the stored offer, after a new
 *   sync key is saved.
 * @param signInApi the server's sign-in and authz-proxy's key requests
 *   (issue #95); `null` offers no sign-in.
 * @param deviceName names the key, as "ConvoScribe on <deviceName>".
 */
class SettingsViewModel(
    private val repo: SettingsRepository,
    private val chatClient: ChatClient,
    private val modelStore: ModelStore,
    templates: SummaryTemplateStore,
    private val listServerModels: suspend () -> List<String> = { emptyList() },
    private val semanticIndex: SemanticIndexRunner? = null,
    private val onSemanticModelChanged: () -> Unit = {},
    syncStatus: StateFlow<SyncStatus>? = null,
    private val fetchServerOffer: suspend (url: String, key: String) -> ServerConfigResult =
        { _, _ -> ServerConfigResult.Failed("not available") },
    private val refreshServerOffer: suspend () -> Unit = {},
    private val pingDecision: suspend () -> String = { "" },
    private val signInApi: DeviceSignInApi? = null,
    private val deviceName: String = "Android",
    private val now: () -> Long = System::currentTimeMillis,
    private val newSignInState: () -> String = ::randomSignInState,
    /** Where Whisper runs (issue #159); without an NPU engine, the CPU model's state. */
    private val whisperStatus: () -> WhisperStatus = { cpuOnlyWhisperStatus(modelStore) },
    /** Run the Whisper NPU check in the probe process (issue #159). */
    private val checkWhisperNpu: suspend () -> Unit = {},
    /** Whisper was deleted: forget what the NPU probe and the GPU recorded (issues #159, #184). */
    private val onWhisperDeleted: () -> Unit = {},
    /** The GPU was chosen for Whisper: forget its last failure, so it is tried again (issue #184). */
    private val onWhisperGpuChosen: () -> Unit = {}
) : ViewModel() {

    private var signInOfferJob: Job? = null
    private var signInPollJob: Job? = null

    private val _state: MutableStateFlow<SettingsUiState>
    val state: StateFlow<SettingsUiState>

    init {
        val current = repo.settings.value
        val form = formOf(current)
        val initial = computeModelState(
            current = current,
            base = SettingsUiState(
                form = form,
                asrEngine = current.asrEngine,
                asrLanguage = current.asrLanguage
            )
        )
        _state = MutableStateFlow(initial)
        state = _state.asStateFlow()
        // Mirror settings changes through the state so a Save
        // (or any other writer) re-evaluates the model-status
        // fields without the screen needing to re-read. The
        // `setLanguage` / `setEngine` callers also update the
        // state synchronously so the recomposition that follows
        // the click already sees the fresh values; the collector
        // here is the safety net for Save (which writes the
        // entire settings blob at once).
        viewModelScope.launch {
            repo.settings.collect { settings ->
                _state.value = computeModelState(settings, _state.value)
            }
        }
        if (syncStatus != null) {
            viewModelScope.launch {
                syncStatus.collect { status -> _state.update { it.copy(syncStatus = status) } }
            }
        }
        viewModelScope.launch {
            templates.observeAll().collect { list -> _state.value = _state.value.copy(summaryTemplates = list) }
        }
    }

    /**
     * Replace the in-memory form with [form]. The next save
     * applies this snapshot; keystrokes call this every time.
     */
    fun update(form: SettingsForm) {
        _state.value = _state.value.copy(form = form)
    }

    /**
     * Save the chosen ASR engine and language to the repo
     * immediately (the segmented buttons are autonomous) and
     * persist the current form via [SettingsRepository.update] +
     * the encrypted `setApiKey`. The numeric `maxChars` is parsed
     * with `toIntOrNull() ?: <current persisted value>` so an
     * empty or non-numeric field does not blank it out.
     *
     * Sets `saved = true` on the resulting state so the screen
     * can show a "Saved" toast/snackbar once (the screen is
     * responsible for resetting it).
     */
    fun save() {
        val form = _state.value.form
        val current = repo.settings.value
        val parsedChars = form.maxChars.toIntOrNull() ?: current.maxTranscriptChars
        val parsedPointSeconds = form.talkingPointSeconds.trim().toIntOrNull() ?: current.talkingPointCheckSeconds

        val keyChanged = form.syncKey != repo.syncKey()
        // Before the address, whose change schedules a sync run that reads the key.
        repo.setSyncKey(form.syncKey)
        repo.update { previous ->
            previous.copy(
                llmBaseUrl = form.baseUrl,
                llmModel = form.model,
                maxTranscriptChars = parsedChars,
                talkingPointCheckSeconds = parsedPointSeconds,
                // Invalid JSON keeps the saved fields; the field shows why.
                talkingPointLowReasoning = form.talkingPointLowReasoning,
                talkingPointExtraFields = form.talkingPointExtraFields,
                numThreads = form.numThreads,
                numSpeakers = form.numSpeakers,
                clusterThreshold = form.clusterThreshold,
                speakerMatchThreshold = form.speakerMatchThreshold,
                asrLanguage = _state.value.asrLanguage,
                asrServerUrl = form.serverUrl,
                asrServerModel = form.serverModel,
                syncServerUrl = form.syncUrl,
                decisionBaseUrl = form.decisionUrl,
                decisionModel = form.decisionModel
            )
        }
        if (_state.value.asrEngine != current.asrEngine) {
            repo.update { previous ->
                previous.copy(asrEngine = _state.value.asrEngine, asrEngineChosen = true)
            }
        }
        repo.setApiKey(form.apiKey)
        repo.setAsrServerKey(form.serverKey)
        repo.setDecisionKey(form.decisionKey)
        if (keyChanged && repo.settings.value.serverServicesEnabled) {
            viewModelScope.launch { refreshServerOffer() }
        }

        // Re-seed the form from the freshly persisted settings so
        // the screen shows canonical values (e.g. trailing-slash
        // stripped, out-of-range maxChars clamped). The model-status
        // fields are re-evaluated from the on-disk check below so
        // a manual delete between two saves reflects immediately.
        val refreshed = repo.settings.value
        _state.value = computeModelState(
            current = refreshed,
            base = _state.value.copy(
                form = formOf(refreshed),
                saved = true
            )
        )
    }

    /**
     * Re-read the form from the saved settings, dropping unsaved edits:
     * a restore (issue #25) replaced them, and [save] would otherwise
     * write the old values back.
     */
    fun reloadForm() {
        val current = repo.settings.value
        _state.value = computeModelState(
            current = current,
            base = _state.value.copy(
                form = formOf(current),
                asrEngine = current.asrEngine,
                asrLanguage = current.asrLanguage
            )
        )
    }

    /**
     * Mark the engine as `"npu"` or `"cpu"` and persist it
     * immediately so the user can hit Engine check without
     * touching Save. The update is delegated to
     * [SettingsRepository.update] which only accepts the two
     * documented values. The model's on-disk state is refreshed
     * synchronously so the next recomposition already shows the
     * correct "Model installed / not downloaded" caption.
     */
    fun setEngine(engine: String) {
        if (engine != "npu" && engine != "cpu") return
        if (_state.value.asrEngine == engine) return
        _state.value = computeModelState(
            current = repo.settings.value.copy(asrEngine = engine),
            base = _state.value.copy(asrEngine = engine)
        )
        repo.update { previous -> previous.copy(asrEngine = engine, asrEngineChosen = true) }
    }

    /**
     * Mark the language as `"en"` or `"fr"` and persist it
     * immediately. The screen wires the segmented button to this
     * method so the home FAB picks up the new language without
     * requiring the user to tap Save first.
     *
     * `ModelCatalog.requiredFor` then re-derives the right ASR
     * bundle on the next read; for French the engine has no NPU
     * bundle so `effectiveEngine` snaps back to CPU and the
     * engine selector is unchanged (the user can leave it on
     * NPU; it just won't apply to a French session). The model
     * status is refreshed synchronously.
     */
    fun setLanguage(language: String) {
        if (language != "en" && language != "fr") return
        if (_state.value.asrLanguage == language) return
        _state.value = computeModelState(
            current = repo.settings.value.copy(asrLanguage = language),
            base = _state.value.copy(asrLanguage = language)
        )
        repo.update { previous -> previous.copy(asrLanguage = language) }
    }

    /** Back to "anyone" for new conversations' expected participants. */
    fun resetDefaultParticipants() {
        repo.update { it.copy(defaultParticipants = null) }
        _state.value = _state.value.copy(defaultParticipants = null)
    }

    /**
     * Remove the French ASR bundle from disk. Called from the
     * "Delete French model" text button in Settings when the
     * user wants to free up the ≈71 MB that the French bundle
     * occupies. No-op when the bundle isn't installed.
     *
     * The disk removal is small (`deleteRecursively` on a single
     * bundle directory under `filesDir/models/`) so we run it
     * directly on `viewModelScope` without a dispatcher switch —
     * the deletion itself is fast and bypassing `Dispatchers.IO`
     * keeps unit tests deterministic (a real `Dispatchers.IO`
     * thread escapes `StandardTestDispatcher`'s `advanceUntilIdle`).
     * The post-check then updates `frenchModelInstalled` so the
     * button disappears from the UI without waiting for the
     * settings flow collector to fire (it would only fire on a
     * settings write, which a pure delete never triggers).
     */
    fun deleteFrenchModel() {
        viewModelScope.launch {
            modelStore.delete(ModelCatalog.ASR_FR)
            _state.value = _state.value.copy(
                frenchModelInstalled = modelStore.isInstalled(ModelCatalog.ASR_FR),
                selectedLanguageModelInstalled = modelStore.isInstalled(
                    ModelCatalog.asrFor(_state.value.asrLanguage, _state.value.asrEngine)
                ),
                selectedLanguageModelMissingBytes = computeMissingBytes(
                    _state.value.asrLanguage, _state.value.asrEngine
                )
            )
        }
    }

    /**
     * Persist the display mode ([DisplayMode.key]) immediately; the
     * activity re-themes as soon as the setting changes. An unknown
     * key is ignored.
     */
    fun setDisplayMode(key: String) {
        if (DisplayMode.fromKey(key) == null) return
        repo.update { it.copy(displayMode = key) }
    }

    /** Persist the "Use device colours" switch immediately. */
    fun setDynamicColor(enabled: Boolean) {
        repo.update { it.copy(dynamicColor = enabled) }
    }

    /**
     * Persist the floating control switch immediately. Turning it on
     * here is where the user meets the permission explanation, so the
     * Record screen does not ask again.
     */
    fun setFloatingControl(enabled: Boolean) {
        repo.update { it.copy(floatingControl = enabled, overlayPromptShown = it.overlayPromptShown || enabled) }
    }

    /** Persist the floating control's shape immediately (issue #21). */
    fun setFloatingShape(shape: String) {
        repo.update { it.copy(floatingShape = shape) }
    }

    /**
     * Persist *Identify speakers* immediately (issue #11). Switching
     * starts no work at once: pending sessions wait for the next
     * charge, or for the user.
     */
    fun setSpeakerIdMode(mode: String) {
        repo.update { it.copy(speakerIdMode = mode) }
    }

    /**
     * Persist *Identify speakers while recording* immediately (issue
     * #123). It applies from the next recording: one already open keeps
     * what it started with until the next speaker identification.
     */
    fun setSpeakerIdWhileRecording(enabled: Boolean) {
        repo.update { it.copy(speakerIdWhileRecording = enabled) }
    }

    /** Persist when sessions are indexed for semantic search (issue #65); the job is rescheduled to match. */
    fun setSemanticIndexMode(mode: String) {
        repo.update { it.copy(semanticIndexMode = mode) }
    }

    /**
     * Persist the speaker identification voice model immediately; it
     * applies from the next identification. A model not downloaded yet
     * is downloaded from the screen.
     */
    fun setDiarizationEmbedding(key: String) {
        repo.update { it.copy(diarizationEmbedding = key) }
    }

    /** Persist the speaker identification step immediately; it applies from the next identification. */
    fun setDiarizationStep(seconds: Float) {
        repo.update { it.copy(diarizationStepSeconds = seconds) }
    }

    /** Persist *Clean new recordings* immediately (issue #37). */
    fun setCleanAudioDefault(enabled: Boolean) {
        repo.update { it.copy(cleanAudioDefault = enabled) }
    }

    /**
     * Re-read which models are on disk, after a download finished
     * outside this screen's writes (the cleanup model, issue #37).
     */
    fun refreshModels() {
        val before = _state.value.semanticInstalled
        _state.value = computeModelState(repo.settings.value, _state.value)
        if (_state.value.semanticInstalled != before) onSemanticModelChanged()
        refreshSemanticProgress()
    }

    /** Re-count the sessions indexed for semantic search (issue #61). */
    fun refreshSemanticProgress() {
        val index = semanticIndex ?: return
        viewModelScope.launch {
            val progress = index.progress()
            _state.update { it.copy(semanticProgress = progress) }
        }
    }

    /** Remove the semantic search model and its index (issue #61); Ask across sessions then matches words only. */
    fun deleteSemanticModel() {
        viewModelScope.launch {
            modelStore.delete(ModelCatalog.TEXT_EMBEDDING_GEMMA)
            semanticIndex?.clear()
            refreshModels()
        }
    }

    /** Remove the noise cleanup model (issue #37); cleaned sessions keep their cleaned audio. */
    fun deleteCleanupModel() {
        viewModelScope.launch {
            modelStore.delete(ModelCatalog.CLEANUP)
            refreshModels()
        }
    }

    /** Persist *Write notes for marks automatically* immediately (issue #48). */
    fun setAutoMarkNotes(enabled: Boolean) {
        repo.update { it.copy(autoMarkNotes = enabled) }
    }

    /** Summarise finished conversations automatically (issue #29); saved immediately. */
    fun setAutoSummary(enabled: Boolean) {
        repo.update { it.copy(autoSummary = enabled) }
    }

    /** Persist *Name conversations automatically* immediately (issue #32). */
    fun setAutoTitle(enabled: Boolean) {
        repo.update { it.copy(autoTitle = enabled) }
    }

    /** Persist *Live assist on by default* immediately (issue #50). */
    fun setLiveAssistDefault(enabled: Boolean) {
        repo.update { it.copy(liveAssistDefault = enabled) }
    }

    /** Persist live assist's *Match past sessions by meaning* immediately (issue #50). */
    fun setLiveAssistSemantic(enabled: Boolean) {
        repo.update { it.copy(liveAssistSemantic = enabled) }
    }

    /** Persist *Transcribe again with Whisper* immediately (issue #158). */
    fun setWhisperAuto(enabled: Boolean) {
        repo.update { it.copy(whisperAuto = enabled) }
    }

    /**
     * Persist the processor Whisper runs on (issues #183, #184)
     * immediately; the next Whisper run uses it. Choosing the GPU forgets
     * its last failure, so it is tried again. The settings collector
     * recomputes where Whisper runs.
     */
    fun setWhisperProcessor(processor: WhisperProcessor) {
        if (processor == WhisperProcessor.GPU) onWhisperGpuChosen()
        repo.update { it.copy(whisperProcessor = processor) }
    }

    /** Persist live Whisper (experimental, issue #160) immediately; used from the next recording. */
    fun setWhisperLive(enabled: Boolean) {
        repo.update { it.copy(whisperLive = enabled) }
    }

    /** Persist live Whisper's longest segment (issue #160) immediately; clamped by the repository. */
    fun setWhisperLiveMaxSeconds(seconds: Int) {
        repo.update { it.copy(whisperLiveMaxSeconds = seconds) }
    }

    /**
     * Remove every Whisper model, CPU, NPU and GPU, and the VAD (issues
     * #158, #159, #184); sessions keep their transcripts.
     */
    fun deleteWhisperModel() {
        viewModelScope.launch {
            ModelCatalog.allWhisperBundles.forEach(modelStore::delete)
            onWhisperDeleted()
            refreshModels()
        }
    }

    /**
     * Check Whisper on the NPU again (issue #159), e.g. after a failure;
     * the probe runs in its own process, then the status is re-read.
     */
    fun checkWhisperNpu() {
        viewModelScope.launch {
            checkWhisperNpu.invoke()
            refreshModels()
        }
    }

    /** Persist *Improve recordings on the server* immediately (issue #58). */
    fun setServerAuto(enabled: Boolean) {
        repo.update { it.copy(asrServerAuto = enabled) }
    }

    /**
     * Switch *Sync sessions* (issue #68), written immediately. Turning it
     * on saves the address and key typed so far first, so it starts with
     * what the user sees.
     */
    fun setSyncEnabled(enabled: Boolean) {
        if (enabled) {
            val form = _state.value.form
            repo.setSyncKey(form.syncKey)
            repo.update { it.copy(syncServerUrl = form.syncUrl, syncEnabled = true) }
        } else {
            repo.update { it.copy(syncEnabled = false) }
        }
        // Now, not when the settings collector next runs, so the switch follows the tap.
        _state.update { it.copy(syncEnabled = enabled) }
    }

    /**
     * Turn on *Use this server's services* (issue #94): save the address
     * and key typed so far, as *Sync sessions* does, ask the server what
     * it provides, and ask the user to accept it
     * ([ServicesCheck.Confirm]). Nothing is used until
     * [acceptServerServices].
     */
    fun requestServerServices() {
        val form = _state.value.form
        repo.setSyncKey(form.syncKey)
        repo.update { it.copy(syncServerUrl = form.syncUrl) }
        val url = repo.settings.value.syncServerUrl
        if (url.isBlank()) return
        _state.update { it.copy(servicesCheck = ServicesCheck.Checking) }
        viewModelScope.launch {
            val check = when (val result = fetchServerOffer(url, repo.syncKey())) {
                is ServerConfigResult.Offered -> ServicesCheck.Confirm(result.offer)
                is ServerConfigResult.Refused -> ServicesCheck.Refused
                is ServerConfigResult.Failed -> ServicesCheck.Failed(result.message)
            }
            // Dropped if the user dismissed the check meanwhile.
            _state.update { if (it.servicesCheck == ServicesCheck.Checking) it.copy(servicesCheck = check) else it }
        }
    }

    /**
     * The user accepted the confirmation: use the server's services,
     * unless it provides none. Each service whose source was never chosen uses the server's
     * unless the user has their own address for it. *Improve recordings
     * on the server* is left as it is.
     */
    fun acceptServerServices() {
        val check = _state.value.servicesCheck as? ServicesCheck.Confirm ?: return
        _state.update { it.copy(servicesCheck = null) }
        // A server that provides nothing has nothing to accept; what it adds later is asked about then.
        if (check.offer.llm == null && check.offer.transcription == null) return
        repo.update { it.copy(serverOffer = check.offer).withServerServicesOn() }
    }

    /** Close the check or its confirmation without changing anything. */
    fun dismissServerServices() {
        _state.update { it.copy(servicesCheck = null) }
    }

    /**
     * Ask the server typed in the form whether a device can sign in
     * through the browser (issue #95). The screen calls it when the
     * Server page opens and after the address changes.
     */
    fun checkSignIn() {
        val api = signInApi
        val url = _state.value.form.syncUrl.trim()
        signInOfferJob?.cancel()
        if (api == null || url.isBlank()) {
            _state.update { it.copy(signIn = it.signIn.copy(offer = null, checkedUrl = url)) }
            return
        }
        signInOfferJob = viewModelScope.launch {
            val offer = api.fetchOffer(url)
            // Dropped if the address changed meanwhile.
            _state.update {
                if (it.form.syncUrl.trim() != url) return@update it
                it.copy(signIn = it.signIn.copy(offer = offer, checkedUrl = url))
            }
        }
    }

    /**
     * Sign this device in (issue #95): save what is typed (the address
     * must be stored before the app leaves for the browser), start a key
     * request, remember it in the encrypted store in case Android ends
     * the app meanwhile, and hand the screen the approval page to open.
     */
    fun startSignIn() {
        val api = signInApi ?: return
        val offer = _state.value.signIn.offer ?: return
        val phase = _state.value.signIn.phase
        if (phase == SignInPhase.Starting || phase == SignInPhase.Waiting) return
        save()
        val requestState = newSignInState()
        setSignInPhase(SignInPhase.Starting)
        viewModelScope.launch {
            val result = api.start(
                offer = offer,
                purpose = "ConvoScribe on $deviceName",
                description = SIGN_IN_DESCRIPTION,
                returnUrl = SIGN_IN_RETURN_URL,
                state = requestState
            )
            when (result) {
                is StartResult.Started -> {
                    repo.setPendingSignIn(
                        PendingSignIn(
                            proxyUrl = offer.proxyUrl,
                            clientId = offer.clientId,
                            requestSecret = result.request.requestSecret,
                            state = requestState,
                            startedAt = now(),
                            intervalSeconds = result.request.intervalSeconds
                        )
                    )
                    _state.update {
                        it.copy(
                            signIn = it.signIn.copy(
                                phase = SignInPhase.Waiting,
                                approvalUrl = result.request.approvalUrl
                            )
                        )
                    }
                    pollSignIn()
                }
                is StartResult.Failed -> setSignInPhase(SignInPhase.Failed(result.message))
            }
        }
    }

    /** The screen opened [SignInUi.approvalUrl]. */
    fun signInBrowserOpened() {
        _state.update { it.copy(signIn = it.signIn.copy(approvalUrl = null)) }
    }

    /**
     * Back from the browser, or the Server page resumed: if a sign-in is
     * waiting, check it now and keep checking while the user has not
     * answered. Also picks up a sign-in started before Android ended the app.
     */
    fun resumeSignIn() {
        if (repo.pendingSignIn() == null) return
        pollSignIn()
    }

    /** Give up on the waiting sign-in; an approval after this is never collected. */
    fun cancelSignIn() {
        signInPollJob?.cancel()
        repo.setPendingSignIn(null)
        _state.update { it.copy(signIn = it.signIn.copy(phase = SignInPhase.Idle, approvalUrl = null)) }
    }

    /**
     * Forget this device's key (issue #95). The key itself stays valid
     * until the user revokes it in the proxy's key list.
     */
    fun signOut() {
        repo.setSyncKey("")
        _state.update { it.copy(form = it.form.copy(syncKey = ""), signIn = it.signIn.copy(phase = SignInPhase.Idle)) }
    }

    private fun pollSignIn() {
        val api = signInApi ?: return
        if (signInPollJob?.isActive == true) return
        signInPollJob = viewModelScope.launch {
            var wait = 0L
            while (true) {
                if (wait > 0) delay(wait)
                val pending = repo.pendingSignIn() ?: return@launch
                if (pending.expired(now())) return@launch endSignIn(SignInPhase.Expired)
                setSignInPhase(SignInPhase.Waiting)
                val interval = pending.intervalSeconds.coerceAtLeast(1) * 1000L
                wait = interval
                val status = api.status(pending.proxyUrl, pending.clientId, pending.requestSecret)
                val answer = if (status == KeyRequestResult.Approved) {
                    api.finalize(pending.proxyUrl, pending.clientId, pending.requestSecret)
                } else {
                    status
                }
                when (answer) {
                    is KeyRequestResult.Issued -> return@launch signedIn(answer.apiKey)
                    KeyRequestResult.Declined -> return@launch endSignIn(SignInPhase.Declined)
                    KeyRequestResult.Expired, KeyRequestResult.Gone -> return@launch endSignIn(SignInPhase.Expired)
                    KeyRequestResult.SlowDown -> wait = interval * 2
                    // Still waiting, or not reached: an approved request can be collected again.
                    KeyRequestResult.Pending, KeyRequestResult.Approved, is KeyRequestResult.Failed -> {}
                }
            }
        }
    }

    private fun signedIn(apiKey: String) {
        // The key is given once: stored before anything else.
        repo.setSyncKey(apiKey)
        repo.setPendingSignIn(null)
        _state.update {
            it.copy(form = it.form.copy(syncKey = apiKey), signIn = it.signIn.copy(phase = SignInPhase.SignedIn))
        }
        if (repo.settings.value.serverServicesEnabled) viewModelScope.launch { refreshServerOffer() }
    }

    private fun endSignIn(phase: SignInPhase) {
        repo.setPendingSignIn(null)
        setSignInPhase(phase)
    }

    private fun setSignInPhase(phase: SignInPhase) {
        _state.update { if (it.signIn.phase == phase) it else it.copy(signIn = it.signIn.copy(phase = phase)) }
    }

    /** Turn *Use this server's services* off; the user's own values are untouched. */
    fun turnOffServerServices() {
        repo.update { it.copy(serverServicesEnabled = false) }
    }

    /** Use the server's language model or the user's own (issue #94), written immediately. */
    fun setLlmSource(source: ServiceSource) {
        repo.update { it.copy(llmSource = source) }
    }

    /** Use the server's transcription or the user's own (issue #94), written immediately. */
    fun setAsrSource(source: ServiceSource) {
        repo.update { it.copy(asrSource = source) }
    }

    /** Use the server's decision service or the user's own (issue #101), written immediately. */
    fun setDecisionSource(source: ServiceSource) {
        repo.update { it.copy(decisionSource = source) }
    }

    /** *Check talking points with the decision model* (issue #101), written immediately. */
    fun setDecisionForTalkingPoints(enabled: Boolean) {
        repo.update { it.copy(decisionForTalkingPoints = enabled) }
    }

    /** Persist *Download recordings on mobile data* immediately (issue #69). */
    fun setSyncAudioOnMobileData(enabled: Boolean) {
        repo.update { it.copy(syncAudioOnMobileData = enabled) }
        _state.update { it.copy(syncAudioOnMobileData = enabled) }
    }

    /** Persist the default summary template immediately (issue #27). */
    fun setDefaultSummaryTemplate(key: String) {
        repo.update { it.copy(defaultSummaryTemplate = key) }
    }

    /** Persist *Check for updates automatically* immediately (issue #15). */
    fun setUpdateCheckAuto(enabled: Boolean) {
        repo.update { it.copy(updateCheckAuto = enabled) }
    }

    /** Persist *Include pre-releases* immediately (issue #15). */
    fun setUpdateIncludePrereleases(enabled: Boolean) {
        repo.update { it.copy(updateIncludePrereleases = enabled) }
    }

    /**
     * Persist the current form, then call [ChatClient.listModels].
     * Records the outcome as [ConnectionTestResult.Connected] (with
     * the first five ids) or [ConnectionTestResult.Failed] (see
     * [com.convoscribe.llm.toUserMessage]) on [SettingsUiState.testResult].
     * `availableModels` is populated only on success.
     *
     * The `saved` flag is not affected — connection-test is a
     * read.
     */
    fun testConnection() {
        if (_state.value.testing) return
        save()
        _state.value = _state.value.copy(testing = true, testResult = null)
        viewModelScope.launch {
            val result = runCatching { chatClient.listModels() }
            _state.value = _state.value.copy(
                testing = false,
                testResult = result.fold(
                    onSuccess = { models ->
                        ConnectionTestResult.Connected(count = models.size, models = models.take(5))
                    },
                    onFailure = { failure ->
                        Log.w(TAG, "settings: LLM connection test failed", failure)
                        ConnectionTestResult.Failed(failure.toUserMessage())
                    }
                ),
                availableModels = result.getOrDefault(emptyList())
            )
        }
    }

    /**
     * Like [testConnection], for the transcription server (issue #58):
     * save, then list its models.
     */
    fun testServer() {
        if (_state.value.serverTesting) return
        save()
        _state.value = _state.value.copy(serverTesting = true, serverTestResult = null)
        viewModelScope.launch {
            val result = runCatching { listServerModels() }
            _state.value = _state.value.copy(
                serverTesting = false,
                serverTestResult = result.fold(
                    onSuccess = { models ->
                        ConnectionTestResult.Connected(count = models.size, models = models.take(5))
                    },
                    onFailure = { failure ->
                        Log.w(TAG, "settings: transcription server test failed", failure)
                        ConnectionTestResult.Failed(
                            (failure as? ServerAsrException)?.message ?: failure.toUserMessage()
                        )
                    }
                ),
                serverModels = result.getOrDefault(emptyList())
            )
        }
    }

    /**
     * Like [testConnection], for the decision service (issue #101):
     * save, then ask it one small decision. [ConnectionTestResult.Connected]
     * carries the laya model that answered.
     */
    fun testDecision() {
        if (_state.value.decisionTesting) return
        save()
        _state.update { it.copy(decisionTesting = true, decisionTestResult = null) }
        viewModelScope.launch {
            val result = runCatching { pingDecision() }
            _state.update {
                it.copy(
                    decisionTesting = false,
                    decisionTestResult = result.fold(
                        onSuccess = { model -> ConnectionTestResult.Connected(count = 1, models = listOf(model)) },
                        onFailure = { failure ->
                            Log.w(TAG, "settings: decision service test failed", failure)
                            ConnectionTestResult.Failed(failure.toUserMessage())
                        }
                    )
                )
            }
        }
    }

    /**
     * Reset `saved` after the screen has shown its confirmation.
     * Called from the screen's `LaunchedEffect(true)` once.
     */
    fun acknowledgeSaved() {
        if (_state.value.saved) {
            _state.value = _state.value.copy(saved = false)
        }
    }

    /**
     * Compute the model-status fields from the supplied settings
     * and the on-disk check. Used both by the settings-flow
     * collector (which receives a real [AppSettings]) and by
     * `setLanguage` / `setEngine` (which synthesise the next
     * settings snapshot from the already-known state). The
     * `base` snapshot is updated in-place so the rest of the UI
     * state — `form`, `saved`, `testing`, … — is preserved
     * across a refresh.
     */
    private fun computeModelState(current: AppSettings, base: SettingsUiState): SettingsUiState {
        val bundle = ModelCatalog.asrFor(current.asrLanguage, current.asrEngine)
        val installed = modelStore.isInstalled(bundle)
        return base.copy(
            asrEngine = current.asrEngine,
            asrLanguage = current.asrLanguage,
            defaultParticipants = current.defaultParticipants,
            displayMode = current.displayMode,
            dynamicColor = current.dynamicColor,
            floatingControl = current.floatingControl,
            floatingShape = current.floatingShape,
            updateCheckAuto = current.updateCheckAuto,
            updateIncludePrereleases = current.updateIncludePrereleases,
            speakerIdMode = current.speakerIdMode,
            speakerIdWhileRecording = current.speakerIdWhileRecording,
            semanticIndexMode = current.semanticIndexMode,
            diarizationEmbedding = current.diarizationEmbedding,
            diarizationEmbeddingInstalled = modelStore.isInstalled(
                ModelCatalog.embeddingFor(current.diarizationEmbedding)
            ),
            diarizationStepSeconds = current.diarizationStepSeconds,
            defaultSummaryTemplate = current.defaultSummaryTemplate,
            frenchModelInstalled = modelStore.isInstalled(ModelCatalog.ASR_FR),
            cleanupInstalled = modelStore.isInstalled(ModelCatalog.CLEANUP),
            whisperStatus = whisperStatus(),
            whisperAuto = current.whisperAuto,
            whisperLive = current.whisperLive,
            whisperLiveMaxSeconds = current.whisperLiveMaxSeconds,
            whisperProcessor = current.whisperProcessor,
            semanticInstalled = modelStore.isInstalled(ModelCatalog.TEXT_EMBEDDING_GEMMA),
            cleanAudioDefault = current.cleanAudioDefault,
            autoMarkNotes = current.autoMarkNotes,
            autoSummary = current.autoSummary,
            autoTitle = current.autoTitle,
            liveAssistDefault = current.liveAssistDefault,
            liveAssistSemantic = current.liveAssistSemantic,
            serverConfigured = current.asrServerConfigured,
            serverAuto = current.asrServerAuto,
            syncEnabled = current.syncEnabled,
            syncAudioOnMobileData = current.syncAudioOnMobileData,
            serverServicesEnabled = current.serverServicesEnabled,
            serverOffer = current.serverOffer,
            llmSource = current.llmSource ?: ServiceSource.OWN,
            asrSource = current.asrSource ?: ServiceSource.OWN,
            decisionSource = current.decisionSource ?: ServiceSource.OWN,
            decisionConfigured = current.decisionConfigured,
            decisionForTalkingPoints = current.decisionForTalkingPoints,
            selectedLanguageModelInstalled = installed,
            selectedLanguageModelMissingBytes = if (installed) 0L else bundle.totalBytes
        )
    }

    /** The form for [settings], with the keys from the encrypted store. */
    private fun formOf(settings: AppSettings): SettingsForm =
        SettingsForm.from(settings, repo.apiKey(), repo.asrServerKey(), repo.syncKey(), repo.decisionKey())

    /**
     * Compute the bytes that need to be downloaded to make the
     * current language's ASR bundle install-ready. Used after
     * deletes (which do not write through `repo.update`) so the
     * displayed "Model not downloaded (N MB)" string reflects
     * the most recent on-disk value.
     */
    private fun computeMissingBytes(language: String, engine: String): Long {
        val bundle = ModelCatalog.asrFor(language, engine)
        return if (modelStore.isInstalled(bundle)) 0L else bundle.totalBytes
    }
}

/** Where the approval page sends the browser back (issue #95); registered on the proxy's client. */
internal const val SIGN_IN_RETURN_URL = "convoscribe://api-key"

/** Shown on the approval page and stored on the key. */
private const val SIGN_IN_DESCRIPTION = "Syncs sessions and uses this server's services from this device."

/** A random value the browser must hand back unchanged, so a return the app did not start is ignored. */
private fun randomSignInState(): String {
    val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
    return bytes.joinToString("") { "%02x".format(it) }
}

/** Whisper's status when only the CPU model is known (tests, issue #158). */
internal fun cpuOnlyWhisperStatus(store: ModelStore): WhisperStatus {
    val cpu = ModelCatalog.whisperBundles.all(store::isInstalled)
    return WhisperStatus(
        engine = if (cpu) "cpu" else null,
        npuChip = null,
        npuInstalled = false,
        npuVerified = false,
        npuBlockedReason = null,
        cpuInstalled = cpu
    )
}
