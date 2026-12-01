package com.convoscribe.settings

import android.content.SharedPreferences
import com.convoscribe.asr.WhisperProcessor
import com.convoscribe.asr.server.ServerAsrConfig
import com.convoscribe.data.ParticipantsCodec
import com.convoscribe.decision.DecisionConfig
import com.convoscribe.llm.LlmConfig
import com.convoscribe.llm.SummaryTemplates
import com.convoscribe.llm.TalkingPointReasoning
import com.convoscribe.models.ModelCatalog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Read/write façade for [AppSettings]. The plain preferences hold
 * every field except the API key; that lives in [SecretStore] (an
 * encrypted file in production).
 *
 * All writes go through [update] which clamps values to the ranges
 * the engines and the LLM client can actually use, then mirrors the
 * result into [settings] so observers re-render.
 *
 * The ASR engine is persisted only once the user has chosen one
 * ([AppSettings.asrEngineChosen]); until then it comes from
 * [defaultEngine], so a device whose NPU has not been verified starts
 * on the CPU and a later passing NPU check can still switch it.
 *
 * @param defaultEngine engine to use while the user has not chosen
 *   one. Production passes "npu if the engine check verified it on
 *   this device, else cpu".
 */
class SettingsRepository(
    private val prefs: SharedPreferences,
    private val secrets: SecretStore,
    private val defaultEngine: () -> String = { "cpu" }
) {
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    /**
     * Apply [transform] to the current settings, validate every
     * field and persist the result. The returned value is the new
     * state. The validation rules are:
     *  - `maxTranscriptChars` clamped to 2000..400000
     *  - `talkingPointCheckSeconds` 0 (off) or clamped to 5..300
     *  - `numThreads` clamped to 1..8
     *  - `whisperLiveMaxSeconds` clamped to 5..28
     *  - `numSpeakers` must be -1 or in 1..10; 0 or anything < -1
     *    becomes -1
     *  - thresholds clamped to 0.05..0.95
     *  - `llmBaseUrl` trimmed and trailing `/` removed
     *  - `decisionBaseUrl` trimmed and trailing `/` removed;
     *    `decisionModel` trimmed
     *  - `asrServerUrl` trimmed and trailing `/` removed;
     *    `asrServerModel` trimmed
     *  - `syncServerUrl` trimmed and trailing `/` removed; a different
     *    address turns *Use this server's services* off and forgets the
     *    offer, since the user accepted them for the old server
     *    (issue #94). *Sync sessions* is left as it is
     *  - `defaultParticipants` trimmed and de-duplicated; empty
     *    becomes `null` (anyone)
     *  - `asrLanguage` must be "en" or "fr"; anything else keeps
     *    the previous value (no exception, no overwrite)
     *  - `asrEngine` must be "npu" or "cpu"; anything else keeps
     *    the previous value (no exception, no overwrite); changing
     *    it marks the engine as chosen, so it is persisted from then on
     *  - `displayMode` must be a [DisplayMode.key]; anything else
     *    keeps the previous value
     *  - `speakerIdMode` must be a [SpeakerIdMode.key]; anything else
     *    keeps the previous value
     *  - `semanticIndexMode` must be a [SemanticIndexMode.key]; anything
     *    else keeps the previous value
     *  - `diarizationEmbedding` must be a key of
     *    [ModelCatalog.diarizationEmbeddings]; anything else keeps the
     *    previous value
     *  - `diarizationStepSeconds` clamped to 0.5..10 (the window is 10 s)
     *  - `floatingShape` must be a [FloatingShape.key] or `null`;
     *    anything else keeps the previous value
     *  - `talkingPointExtraFields` trimmed; anything but blank or a JSON
     *    object keeps the previous value
     *  - `defaultSummaryTemplate` trimmed; blank becomes Meeting. A
     *    deleted user template is not caught here (they live in
     *    Room); it resolves to Meeting when used
     */
    fun update(transform: (AppSettings) -> AppSettings) {
        val current = _settings.value
        val raw = transform(current)
        val next = raw.validatedAgainst(current)
        prefs.edit().apply {
            putString(KEY_LLM_BASE_URL, next.llmBaseUrl)
            putString(KEY_LLM_MODEL, next.llmModel)
            putInt(KEY_MAX_TRANSCRIPT_CHARS, next.maxTranscriptChars)
            putInt(KEY_TALKING_POINT_CHECK_SECONDS, next.talkingPointCheckSeconds)
            putString(KEY_ASR_LANGUAGE, next.asrLanguage)
            putBoolean(KEY_ASR_ENGINE_CHOSEN, next.asrEngineChosen)
            if (next.asrEngineChosen) putString(KEY_ASR_ENGINE, next.asrEngine) else remove(KEY_ASR_ENGINE)
            putInt(KEY_NUM_THREADS, next.numThreads)
            putString(KEY_ASR_SERVER_URL, next.asrServerUrl)
            putString(KEY_ASR_SERVER_MODEL, next.asrServerModel)
            putBoolean(KEY_ASR_SERVER_AUTO, next.asrServerAuto)
            putBoolean(KEY_WHISPER_AUTO, next.whisperAuto)
            putBoolean(KEY_WHISPER_LIVE, next.whisperLive)
            putInt(KEY_WHISPER_LIVE_MAX_SECONDS, next.whisperLiveMaxSeconds)
            putOrRemove(KEY_WHISPER_PROCESSOR, next.whisperProcessor?.name)
            remove(KEY_WHISPER_ON_CPU)
            putString(KEY_SYNC_SERVER_URL, next.syncServerUrl)
            putBoolean(KEY_SYNC_ENABLED, next.syncEnabled)
            putBoolean(KEY_SYNC_AUDIO_ON_MOBILE_DATA, next.syncAudioOnMobileData)
            putBoolean(KEY_SERVER_SERVICES_ENABLED, next.serverServicesEnabled)
            putOrRemove(KEY_LLM_SOURCE, next.llmSource?.key)
            putOrRemove(KEY_ASR_SOURCE, next.asrSource?.key)
            putString(KEY_DECISION_BASE_URL, next.decisionBaseUrl)
            putString(KEY_DECISION_MODEL, next.decisionModel)
            putOrRemove(KEY_DECISION_SOURCE, next.decisionSource?.key)
            putBoolean(KEY_DECISION_FOR_TALKING_POINTS, next.decisionForTalkingPoints)
            putBoolean(KEY_DECISION_FOR_TALKING_POINTS_CHOSEN, true)
            putBoolean(KEY_TALKING_POINT_LOW_REASONING, next.talkingPointLowReasoning)
            putString(KEY_TALKING_POINT_EXTRA_FIELDS, next.talkingPointExtraFields)
            val offer = next.serverOffer
            putBoolean(KEY_SERVER_OFFER, offer != null)
            putOrRemove(KEY_SERVER_OFFER_LLM_MODEL, offer?.llm?.model)
            putBoolean(KEY_SERVER_OFFER_LLM_JOBS, offer?.llm?.jobs == true)
            putOrRemove(KEY_SERVER_OFFER_ASR_MODEL, offer?.transcription?.model)
            putOrRemove(KEY_SERVER_OFFER_DECISION_MODEL, offer?.decision?.model)
            putLong(KEY_SERVER_OFFER_FETCHED_AT, offer?.fetchedAt ?: 0L)
            putInt(KEY_NUM_SPEAKERS, next.numSpeakers)
            putFloat(KEY_CLUSTER_THRESHOLD, next.clusterThreshold)
            putBoolean(KEY_CLUSTER_THRESHOLD_TUNED, true)
            putFloat(KEY_SPEAKER_MATCH_THRESHOLD, next.speakerMatchThreshold)
            putString(KEY_SPEAKER_ID_MODE, next.speakerIdMode)
            putBoolean(KEY_SPEAKER_ID_WHILE_RECORDING, next.speakerIdWhileRecording)
            putString(KEY_SEMANTIC_INDEX_MODE, next.semanticIndexMode)
            putString(KEY_DIARIZATION_EMBEDDING, next.diarizationEmbedding)
            putFloat(KEY_DIARIZATION_STEP_SECONDS, next.diarizationStepSeconds)
            putString(KEY_DISPLAY_MODE, next.displayMode)
            putBoolean(KEY_DYNAMIC_COLOR, next.dynamicColor)
            putBoolean(KEY_FLOATING_CONTROL, next.floatingControl)
            if (next.floatingShape == null) {
                remove(
                    KEY_FLOATING_SHAPE
                )
            } else {
                putString(KEY_FLOATING_SHAPE, next.floatingShape)
            }
            putBoolean(KEY_OVERLAY_PROMPT_SHOWN, next.overlayPromptShown)
            putBoolean(KEY_UPDATE_CHECK_AUTO, next.updateCheckAuto)
            putBoolean(KEY_UPDATE_INCLUDE_PRERELEASES, next.updateIncludePrereleases)
            putString(KEY_DEFAULT_SUMMARY_TEMPLATE, next.defaultSummaryTemplate)
            putBoolean(KEY_CLEAN_AUDIO_DEFAULT, next.cleanAudioDefault)
            putBoolean(KEY_AUTO_MARK_NOTES, next.autoMarkNotes)
            putBoolean(KEY_AUTO_SUMMARY, next.autoSummary)
            putString(KEY_EXPORT_FOLDER_URI, next.exportFolderUri)
            putString(KEY_EXPORT_FOLDER_NAME, next.exportFolderName)
            putString(KEY_EXPORT_FORMAT, next.exportFormat)
            putString(KEY_EXPORT_SECTIONS, next.exportSections)
            putBoolean(KEY_EXPORT_TO_FOLDER, next.exportToFolder)
            putBoolean(KEY_AUTO_TITLE, next.autoTitle)
            putBoolean(KEY_TALKING_POINTS_OPEN_FIRST, next.talkingPointsOpenFirst)
            putBoolean(KEY_LIVE_ASSIST_DEFAULT, next.liveAssistDefault)
            putBoolean(KEY_LIVE_ASSIST_SEMANTIC, next.liveAssistSemantic)
            val participants = ParticipantsCodec.encode(next.defaultParticipants)
            if (participants == null) {
                remove(
                    KEY_DEFAULT_PARTICIPANTS
                )
            } else {
                putString(KEY_DEFAULT_PARTICIPANTS, participants)
            }
        }.apply()
        _settings.value = next
    }

    /**
     * Re-read the device default engine. Called after the engine
     * check verifies the NPU, so a user who never picked an engine
     * moves to it; an explicit choice is left alone.
     */
    fun refreshDefaults() {
        val current = _settings.value
        if (current.asrEngineChosen) return
        val engine = defaultEngine()
        if (engine != current.asrEngine) _settings.value = current.copy(asrEngine = engine)
    }

    fun apiKey(): String = secrets.getApiKey()

    fun setApiKey(value: String) {
        secrets.setApiKey(value)
    }

    /** API key of the transcription server (issue #58), kept apart from the LLM's. */
    fun asrServerKey(): String = secrets.getAsrServerKey()

    fun setAsrServerKey(value: String) {
        secrets.setAsrServerKey(value)
    }

    /** API key of the decision service (issue #101), kept apart from the others. */
    fun decisionKey(): String = secrets.getDecisionKey()

    fun setDecisionKey(value: String) {
        secrets.setDecisionKey(value)
    }

    /** API key of the sync server (issue #68); never part of what is synced. */
    fun syncKey(): String = secrets.getSyncKey()

    fun setSyncKey(value: String) {
        secrets.setSyncKey(value)
    }

    /** The device sign-in waiting for approval (issue #95), or `null`; unreadable counts as none. */
    fun pendingSignIn(): PendingSignIn? = secrets.getPendingSignIn().takeIf { it.isNotBlank() }?.let {
        try {
            pendingJson.decodeFromString<PendingSignIn>(it)
        } catch (e: kotlinx.serialization.SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    fun setPendingSignIn(value: PendingSignIn?) {
        secrets.setPendingSignIn(value?.let { pendingJson.encodeToString(PendingSignIn.serializer(), it) }.orEmpty())
    }

    /**
     * The language model in use (issue #94): the sync server's, with the
     * sync key, or the user's own with theirs. Never mixes the two, so
     * the user's key is not sent to the server, nor the sync key to
     * their endpoint. [forTalkingPoints] is the config of a talking-point
     * check, which asks for little reasoning (issue #136).
     */
    fun llmConfig(forTalkingPoints: Boolean = false): LlmConfig {
        val s = _settings.value
        val config = LlmConfig(
            baseUrl = s.llmBaseUrlInUse,
            apiKey = if (s.llmFromServer) syncKey() else apiKey(),
            model = s.llmModelInUse
        )
        // A talking-point check asks for little reasoning (issue #136):
        // the server's way through it, or as the user set it for their own.
        return when {
            !forTalkingPoints -> config
            s.llmFromServer -> config.copy(headers = mapOf(TalkingPointReasoning.HEADER to TalkingPointReasoning.LOW))
            s.talkingPointLowReasoning ->
                config.copy(extraBody = TalkingPointReasoning.ownEndpointFields(s.talkingPointExtraFields))
            else -> config
        }
    }

    /**
     * Where language-model jobs run (issue #179): the sync server's jobs
     * path with the sync key, and the server's model. Only meaningful
     * while [AppSettings.llmJobsInUse].
     */
    fun llmJobsConfig(): LlmConfig {
        val s = _settings.value
        return LlmConfig(
            baseUrl = s.syncServerUrl + SERVER_JOBS_PATH,
            apiKey = syncKey(),
            model = s.llmModelInUse
        )
    }

    /** The transcription server in use (issue #94), like [llmConfig]. */
    fun asrConfig(): ServerAsrConfig {
        val s = _settings.value
        return ServerAsrConfig(
            baseUrl = s.asrServerUrlInUse,
            apiKey = if (s.asrFromServer) syncKey() else asrServerKey(),
            model = s.asrServerModelInUse
        )
    }

    /** The decision service in use (issue #101), like [llmConfig]. */
    fun decisionConfig(): DecisionConfig {
        val s = _settings.value
        return DecisionConfig(
            baseUrl = s.decisionBaseUrlInUse,
            apiKey = if (s.decisionFromServer) syncKey() else decisionKey(),
            model = s.decisionModelInUse
        )
    }

    private fun SharedPreferences.Editor.putOrRemove(key: String, value: String?) {
        if (value == null) remove(key) else putString(key, value)
    }

    private fun loadOffer(): ServerOffer? {
        if (!prefs.getBoolean(KEY_SERVER_OFFER, false)) return null
        return ServerOffer(
            llm = prefs.getString(KEY_SERVER_OFFER_LLM_MODEL, null)?.let { model ->
                OfferedService(model, jobs = prefs.getBoolean(KEY_SERVER_OFFER_LLM_JOBS, false))
            },
            transcription = prefs.getString(KEY_SERVER_OFFER_ASR_MODEL, null)?.let(::OfferedService),
            decision = prefs.getString(KEY_SERVER_OFFER_DECISION_MODEL, null)?.let(::OfferedService),
            fetchedAt = prefs.getLong(KEY_SERVER_OFFER_FETCHED_AT, 0L)
        )
    }

    private fun load(): AppSettings {
        val rawLang = prefs.getString(KEY_ASR_LANGUAGE, null) ?: "en"
        val raw = AppSettings(
            llmBaseUrl = prefs.getString(KEY_LLM_BASE_URL, "") ?: "",
            llmModel = prefs.getString(KEY_LLM_MODEL, "") ?: "",
            maxTranscriptChars = prefs.getInt(KEY_MAX_TRANSCRIPT_CHARS, 24000),
            talkingPointCheckSeconds = prefs.getInt(
                KEY_TALKING_POINT_CHECK_SECONDS,
                DEFAULT_TALKING_POINT_CHECK_SECONDS
            ),
            asrLanguage = rawLang,
            asrEngine = prefs.getString(KEY_ASR_ENGINE, null) ?: "",
            numThreads = prefs.getInt(KEY_NUM_THREADS, 4),
            asrServerUrl = (prefs.getString(KEY_ASR_SERVER_URL, "") ?: "").trim().trimEnd('/'),
            asrServerModel = prefs.getString(KEY_ASR_SERVER_MODEL, "") ?: "",
            asrServerAuto = prefs.getBoolean(KEY_ASR_SERVER_AUTO, false),
            whisperAuto = prefs.getBoolean(KEY_WHISPER_AUTO, false),
            whisperLive = prefs.getBoolean(KEY_WHISPER_LIVE, false),
            whisperLiveMaxSeconds = prefs.getInt(KEY_WHISPER_LIVE_MAX_SECONDS, DEFAULT_WHISPER_LIVE_MAX_SECONDS),
            whisperProcessor = readWhisperProcessor(),
            syncServerUrl = (prefs.getString(KEY_SYNC_SERVER_URL, "") ?: "").trim().trimEnd('/'),
            syncEnabled = prefs.getBoolean(KEY_SYNC_ENABLED, false),
            syncAudioOnMobileData = prefs.getBoolean(KEY_SYNC_AUDIO_ON_MOBILE_DATA, false),
            serverServicesEnabled = prefs.getBoolean(KEY_SERVER_SERVICES_ENABLED, false),
            serverOffer = loadOffer(),
            llmSource = ServiceSource.fromKey(prefs.getString(KEY_LLM_SOURCE, null)),
            asrSource = ServiceSource.fromKey(prefs.getString(KEY_ASR_SOURCE, null)),
            decisionBaseUrl = (prefs.getString(KEY_DECISION_BASE_URL, "") ?: "").trim().trimEnd('/'),
            decisionModel = prefs.getString(KEY_DECISION_MODEL, "") ?: "",
            decisionSource = ServiceSource.fromKey(prefs.getString(KEY_DECISION_SOURCE, null)),
            decisionForTalkingPoints = loadDecisionForTalkingPoints(),
            talkingPointLowReasoning = prefs.getBoolean(KEY_TALKING_POINT_LOW_REASONING, false),
            talkingPointExtraFields = prefs.getString(KEY_TALKING_POINT_EXTRA_FIELDS, null).orEmpty(),
            numSpeakers = prefs.getInt(KEY_NUM_SPEAKERS, -1),
            clusterThreshold = loadClusterThreshold(),
            speakerMatchThreshold = prefs.getFloat(KEY_SPEAKER_MATCH_THRESHOLD, 0.5f),
            speakerIdMode = prefs.getString(KEY_SPEAKER_ID_MODE, null) ?: SpeakerIdMode.AUTO.key,
            speakerIdWhileRecording = prefs.getBoolean(KEY_SPEAKER_ID_WHILE_RECORDING, true),
            semanticIndexMode = SemanticIndexMode.of(prefs.getString(KEY_SEMANTIC_INDEX_MODE, null) ?: "").key,
            diarizationEmbedding = prefs.getString(KEY_DIARIZATION_EMBEDDING, null)
                ?.takeIf { it in ModelCatalog.diarizationEmbeddings }
                ?: DEFAULT_DIARIZATION_EMBEDDING,
            diarizationStepSeconds = prefs.getFloat(KEY_DIARIZATION_STEP_SECONDS, DEFAULT_DIARIZATION_STEP_SECONDS),
            defaultParticipants = ParticipantsCodec.decode(prefs.getString(KEY_DEFAULT_PARTICIPANTS, null)),
            displayMode = prefs.getString(KEY_DISPLAY_MODE, null) ?: DisplayMode.AUTO.key,
            dynamicColor = prefs.getBoolean(KEY_DYNAMIC_COLOR, false),
            floatingControl = prefs.getBoolean(KEY_FLOATING_CONTROL, true),
            floatingShape = FloatingShape.fromKey(prefs.getString(KEY_FLOATING_SHAPE, null))?.key,
            overlayPromptShown = prefs.getBoolean(KEY_OVERLAY_PROMPT_SHOWN, false),
            updateCheckAuto = prefs.getBoolean(KEY_UPDATE_CHECK_AUTO, true),
            updateIncludePrereleases = prefs.getBoolean(KEY_UPDATE_INCLUDE_PRERELEASES, false),
            defaultSummaryTemplate = summaryTemplateKey(prefs.getString(KEY_DEFAULT_SUMMARY_TEMPLATE, null)),
            cleanAudioDefault = prefs.getBoolean(KEY_CLEAN_AUDIO_DEFAULT, false),
            autoMarkNotes = prefs.getBoolean(KEY_AUTO_MARK_NOTES, true),
            autoSummary = prefs.getBoolean(KEY_AUTO_SUMMARY, false),
            exportFolderUri = prefs.getString(KEY_EXPORT_FOLDER_URI, null).orEmpty(),
            exportFolderName = prefs.getString(KEY_EXPORT_FOLDER_NAME, null).orEmpty(),
            exportFormat = prefs.getString(KEY_EXPORT_FORMAT, null) ?: "md",
            exportSections = prefs.getString(KEY_EXPORT_SECTIONS, null) ?: "transcript,summary,questions",
            exportToFolder = prefs.getBoolean(KEY_EXPORT_TO_FOLDER, false),
            autoTitle = prefs.getBoolean(KEY_AUTO_TITLE, true),
            talkingPointsOpenFirst = prefs.getBoolean(KEY_TALKING_POINTS_OPEN_FIRST, false),
            liveAssistDefault = prefs.getBoolean(KEY_LIVE_ASSIST_DEFAULT, false),
            liveAssistSemantic = prefs.getBoolean(KEY_LIVE_ASSIST_SEMANTIC, false)
        )
        // On load we don't have a "previous" value; if the persisted
        // asrLanguage is not en/fr we fall back to "en". The stored
        // engine counts only if the user chose it; installs from before
        // the chosen flag existed (engine stored, no flag) count as
        // chosen so nothing changes under them. Otherwise, or if the
        // stored value is invalid, the engine is the device default.
        // Every numeric field is normalised in-place via [normaliseNumeric].
        val lang = if (raw.asrLanguage == "en" || raw.asrLanguage == "fr") raw.asrLanguage else "en"
        val displayMode = if (DisplayMode.fromKey(raw.displayMode) != null) raw.displayMode else DisplayMode.AUTO.key
        val speakerIdMode = SpeakerIdMode.of(raw.speakerIdMode).key
        val storedValid = raw.asrEngine == "npu" || raw.asrEngine == "cpu"
        val chosen = storedValid && prefs.getBoolean(KEY_ASR_ENGINE_CHOSEN, prefs.contains(KEY_ASR_ENGINE))
        val engine = if (chosen) raw.asrEngine else defaultEngine()
        return raw.copy(
            asrLanguage = lang,
            asrEngine = engine,
            asrEngineChosen = chosen,
            displayMode = displayMode,
            speakerIdMode = speakerIdMode
        ).normaliseNumeric().copy(
            llmBaseUrl = raw.llmBaseUrl.trim().trimEnd('/')
        )
    }

    /**
     * *Check talking points with the decision model* was on by default,
     * and every save stored it, so a stored `on` from before issue #136
     * says nothing about the user's choice. Treat it as off once; any
     * value saved since (which sets [KEY_DECISION_FOR_TALKING_POINTS_CHOSEN])
     * is the user's.
     */
    /**
     * Where Whisper runs (issue #184); an old *Run Whisper on the CPU*
     * (issue #183) reads as [WhisperProcessor.CPU] until the next save
     * replaces it.
     */
    private fun readWhisperProcessor(): WhisperProcessor? {
        val chosen = prefs.getString(KEY_WHISPER_PROCESSOR, null)
        return WhisperProcessor.entries.firstOrNull { it.name == chosen }
            ?: WhisperProcessor.CPU.takeIf { prefs.getBoolean(KEY_WHISPER_ON_CPU, false) }
    }

    private fun loadDecisionForTalkingPoints(): Boolean =
        prefs.getBoolean(KEY_DECISION_FOR_TALKING_POINTS_CHOSEN, false) &&
            prefs.getBoolean(KEY_DECISION_FOR_TALKING_POINTS, false)

    /**
     * Installs from before the threshold was tuned stored the old
     * default (0.5) on every save, whether or not the user touched
     * the slider. Treat that value as "default" once, so they move to
     * [DEFAULT_CLUSTER_THRESHOLD]; any other stored value, and any
     * value saved since (which sets [KEY_CLUSTER_THRESHOLD_TUNED]),
     * is the user's.
     */
    private fun loadClusterThreshold(): Float {
        val stored = prefs.getFloat(KEY_CLUSTER_THRESHOLD, DEFAULT_CLUSTER_THRESHOLD)
        val legacyDefault = !prefs.getBoolean(KEY_CLUSTER_THRESHOLD_TUNED, false) && stored == LEGACY_CLUSTER_THRESHOLD
        return if (legacyDefault) DEFAULT_CLUSTER_THRESHOLD else stored
    }

    internal companion object {
        private val pendingJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

        /**
         * Default clustering threshold. 0.75 had the best purity/coverage
         * F1 (with 0.70) over 4 AMI meetings and 12 synthetic 2-4 speaker
         * conversations, and half the speaker over-count of 0.70; 0.5
         * found 2-4x too many speakers.
         */
        const val DEFAULT_CLUSTER_THRESHOLD = 0.75f
        private const val LEGACY_CLUSTER_THRESHOLD = 0.5f
        const val KEY_LLM_BASE_URL = "llmBaseUrl"
        const val KEY_LLM_MODEL = "llmModel"
        const val KEY_MAX_TRANSCRIPT_CHARS = "maxTranscriptChars"
        const val KEY_TALKING_POINT_CHECK_SECONDS = "talkingPointCheckSeconds"

        /**
         * How often, in seconds of recording, talking points are checked
         * while recording (issue #103). Each check resends some overlap,
         * so much shorter mostly repeats itself; a point still ticks
         * within half a minute of being said.
         */
        const val DEFAULT_TALKING_POINT_CHECK_SECONDS = 15

        /** Shortest and longest [AppSettings.talkingPointCheckSeconds] other than 0 (off). */
        const val MIN_TALKING_POINT_CHECK_SECONDS = 5
        const val MAX_TALKING_POINT_CHECK_SECONDS = 300
        const val KEY_ASR_LANGUAGE = "asrLanguage"
        const val KEY_ASR_ENGINE = "asrEngine"
        const val KEY_ASR_ENGINE_CHOSEN = "asrEngineChosen"
        const val KEY_NUM_THREADS = "numThreads"
        const val KEY_ASR_SERVER_URL = "asrServerUrl"
        const val KEY_ASR_SERVER_MODEL = "asrServerModel"
        const val KEY_ASR_SERVER_AUTO = "asrServerAuto"
        const val KEY_WHISPER_AUTO = "whisperAuto"
        const val KEY_WHISPER_LIVE = "whisperLive"
        const val KEY_WHISPER_LIVE_MAX_SECONDS = "whisperLiveMaxSeconds"

        /** *Run Whisper on the CPU* (issue #183), read once into [KEY_WHISPER_PROCESSOR]. */
        const val KEY_WHISPER_ON_CPU = "whisperOnCpu"
        const val KEY_WHISPER_PROCESSOR = "whisperProcessor"

        /** Live Whisper's longest segment (issue #160), in seconds. */
        const val DEFAULT_WHISPER_LIVE_MAX_SECONDS = 10
        const val MIN_WHISPER_LIVE_MAX_SECONDS = 5
        const val MAX_WHISPER_LIVE_MAX_SECONDS = 28
        const val KEY_SYNC_SERVER_URL = "syncServerUrl"
        const val KEY_SYNC_ENABLED = "syncEnabled"
        const val KEY_SYNC_AUDIO_ON_MOBILE_DATA = "syncAudioOnMobileData"
        const val KEY_SERVER_SERVICES_ENABLED = "serverServicesEnabled"
        const val KEY_LLM_SOURCE = "llmSource"
        const val KEY_ASR_SOURCE = "asrSource"
        const val KEY_SERVER_OFFER = "serverOffer"
        const val KEY_SERVER_OFFER_LLM_MODEL = "serverOfferLlmModel"
        const val KEY_SERVER_OFFER_LLM_JOBS = "serverOfferLlmJobs"
        const val KEY_SERVER_OFFER_ASR_MODEL = "serverOfferAsrModel"
        const val KEY_SERVER_OFFER_DECISION_MODEL = "serverOfferDecisionModel"
        const val KEY_DECISION_BASE_URL = "decisionBaseUrl"
        const val KEY_DECISION_MODEL = "decisionModel"
        const val KEY_DECISION_SOURCE = "decisionSource"
        const val KEY_DECISION_FOR_TALKING_POINTS = "decisionForTalkingPoints"
        const val KEY_DECISION_FOR_TALKING_POINTS_CHOSEN = "decisionForTalkingPointsChosen"
        const val KEY_TALKING_POINT_LOW_REASONING = "talkingPointLowReasoning"
        const val KEY_TALKING_POINT_EXTRA_FIELDS = "talkingPointExtraFields"
        const val KEY_SERVER_OFFER_FETCHED_AT = "serverOfferFetchedAt"
        const val KEY_NUM_SPEAKERS = "numSpeakers"
        const val KEY_CLUSTER_THRESHOLD = "clusterThreshold"
        const val KEY_CLUSTER_THRESHOLD_TUNED = "clusterThresholdTuned"
        const val KEY_SPEAKER_MATCH_THRESHOLD = "speakerMatchThreshold"
        const val KEY_SPEAKER_ID_MODE = "speakerIdMode"
        const val KEY_SPEAKER_ID_WHILE_RECORDING = "speakerIdWhileRecording"
        const val KEY_SEMANTIC_INDEX_MODE = "semanticIndexMode"
        const val KEY_DIARIZATION_EMBEDDING = "diarizationEmbedding"
        const val KEY_DIARIZATION_STEP_SECONDS = "diarizationStepSeconds"
        const val KEY_DEFAULT_PARTICIPANTS = "defaultParticipants"
        const val KEY_DISPLAY_MODE = "displayMode"
        const val KEY_DYNAMIC_COLOR = "dynamicColor"
        const val KEY_FLOATING_CONTROL = "floatingControl"
        const val KEY_FLOATING_SHAPE = "floatingShape"
        const val KEY_OVERLAY_PROMPT_SHOWN = "overlayPromptShown"
        const val KEY_UPDATE_CHECK_AUTO = "updateCheckAuto"
        const val KEY_UPDATE_INCLUDE_PRERELEASES = "updateIncludePrereleases"
        const val KEY_DEFAULT_SUMMARY_TEMPLATE = "defaultSummaryTemplate"
        const val KEY_CLEAN_AUDIO_DEFAULT = "cleanAudioDefault"
        const val KEY_AUTO_MARK_NOTES = "autoMarkNotes"
        const val KEY_AUTO_SUMMARY = "autoSummary"
        const val KEY_EXPORT_FOLDER_URI = "exportFolderUri"
        const val KEY_EXPORT_FOLDER_NAME = "exportFolderName"
        const val KEY_EXPORT_FORMAT = "exportFormat"
        const val KEY_EXPORT_SECTIONS = "exportSections"
        const val KEY_EXPORT_TO_FOLDER = "exportToFolder"
        const val KEY_AUTO_TITLE = "autoTitle"
        const val KEY_TALKING_POINTS_OPEN_FIRST = "talkingPointsOpenFirst"
        const val KEY_LIVE_ASSIST_DEFAULT = "liveAssistDefault"
        const val KEY_LIVE_ASSIST_SEMANTIC = "liveAssistSemantic"
    }
}

/**
 * Validate [this] against the previous [previous] settings. Numeric
 * fields are clamped; `llmBaseUrl` is trimmed and stripped of its
 * trailing `/`, and so are `asrServerUrl` and `syncServerUrl`; `asrLanguage` keeps the previous value when it is
 * not "en" or "fr"; `asrEngine` keeps the previous value when it is
 * not "npu" or "cpu"; `displayMode` and `speakerIdMode` keep the
 * previous value when they are not a [DisplayMode.key] /
 * [SpeakerIdMode.key]; `diarizationEmbedding` keeps it when it is not a
 * voice model key; `floatingShape` keeps the previous value when
 * it is neither `null` nor a [FloatingShape.key]. A different
 * `syncServerUrl` turns the server's services off and forgets its offer.
 */
private fun AppSettings.validatedAgainst(previous: AppSettings): AppSettings {
    val lang = if (asrLanguage == "en" || asrLanguage == "fr") asrLanguage else previous.asrLanguage
    val engine = if (asrEngine == "npu" || asrEngine == "cpu") asrEngine else previous.asrEngine
    val mode = if (DisplayMode.fromKey(displayMode) != null) displayMode else previous.displayMode
    val idMode = if (SpeakerIdMode.fromKey(speakerIdMode) != null) speakerIdMode else previous.speakerIdMode
    val indexMode = if (SemanticIndexMode.fromKey(semanticIndexMode) != null) {
        semanticIndexMode
    } else {
        previous.semanticIndexMode
    }
    val embedding = diarizationEmbedding.takeIf { it in ModelCatalog.diarizationEmbeddings }
        ?: previous.diarizationEmbedding
    val shapeValid = floatingShape == null || FloatingShape.fromKey(floatingShape) != null
    val shape = if (shapeValid) floatingShape else previous.floatingShape
    val syncUrl = syncServerUrl.trim().trimEnd('/')
    val sameServer = syncUrl == previous.syncServerUrl
    return this.normaliseNumeric().copy(
        asrServerUrl = asrServerUrl.trim().trimEnd('/'),
        asrServerModel = asrServerModel.trim(),
        decisionBaseUrl = decisionBaseUrl.trim().trimEnd('/'),
        decisionModel = decisionModel.trim(),
        talkingPointExtraFields = talkingPointExtraFields.trim()
            .takeIf { TalkingPointReasoning.parseFields(it) != null }
            ?: previous.talkingPointExtraFields,
        syncServerUrl = syncUrl,
        serverServicesEnabled = serverServicesEnabled && sameServer && syncUrl.isNotBlank(),
        serverOffer = serverOffer.takeIf { sameServer },
        displayMode = mode,
        speakerIdMode = idMode,
        semanticIndexMode = indexMode,
        diarizationEmbedding = embedding,
        floatingShape = shape,
        defaultSummaryTemplate = summaryTemplateKey(defaultSummaryTemplate),
        llmBaseUrl = llmBaseUrl.trim().trimEnd('/'),
        defaultParticipants = ParticipantsCodec.normalise(defaultParticipants),
        asrLanguage = lang,
        asrEngine = engine,
        // Changing the engine through update() is a choice; saving
        // other fields leaves the engine on the device default.
        asrEngineChosen = asrEngineChosen || engine != previous.asrEngine
    )
}

/** [key] trimmed, or Meeting's key when it is `null` or blank. */
private fun summaryTemplateKey(key: String?): String =
    key?.trim()?.takeIf { it.isNotEmpty() } ?: SummaryTemplates.MEETING_KEY

/**
 * Apply the numeric coercions shared by load() and update().
 * Public for tests so they can double-check the rules without
 * spinning up a [SharedPreferences].
 */
internal fun AppSettings.normaliseNumeric(): AppSettings {
    val speakers = when {
        numSpeakers == -1 -> -1
        numSpeakers < -1 -> -1
        numSpeakers == 0 -> -1
        else -> numSpeakers.coerceIn(1, 10)
    }
    return copy(
        maxTranscriptChars = maxTranscriptChars.coerceIn(2000, 400_000),
        talkingPointCheckSeconds = if (talkingPointCheckSeconds <= 0) {
            0
        } else {
            talkingPointCheckSeconds.coerceIn(
                SettingsRepository.MIN_TALKING_POINT_CHECK_SECONDS,
                SettingsRepository.MAX_TALKING_POINT_CHECK_SECONDS
            )
        },
        numThreads = numThreads.coerceIn(1, 8),
        whisperLiveMaxSeconds = whisperLiveMaxSeconds.coerceIn(
            SettingsRepository.MIN_WHISPER_LIVE_MAX_SECONDS,
            SettingsRepository.MAX_WHISPER_LIVE_MAX_SECONDS
        ),
        numSpeakers = speakers,
        clusterThreshold = clusterThreshold.coerceIn(0.05f, 0.95f),
        speakerMatchThreshold = speakerMatchThreshold.coerceIn(0.05f, 0.95f),
        diarizationStepSeconds = diarizationStepSeconds.takeUnless { it.isNaN() }
            ?.coerceIn(0.5f, 10f) ?: DEFAULT_DIARIZATION_STEP_SECONDS
    )
}
