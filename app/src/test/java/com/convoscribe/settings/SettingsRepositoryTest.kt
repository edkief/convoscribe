package com.convoscribe.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.convoscribe.asr.WhisperProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Unit tests for [SettingsRepository]. Robolectric only because we need
 * a working [android.content.SharedPreferences]; the API key path uses
 * [InMemorySecretStore] so we never touch the Android Keystore (which
 * Robolectric cannot provide).
 */
@RunWith(RobolectricTestRunner::class)
class SettingsRepositoryTest {

    private lateinit var context: Context
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var secrets: InMemorySecretStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        // A unique prefs file per test so values don't bleed across tests.
        prefs = context.getSharedPreferences(
            "settings-test-${System.nanoTime()}",
            Context.MODE_PRIVATE
        )
        secrets = InMemorySecretStore()
    }

    private fun newRepository(): SettingsRepository = SettingsRepository(prefs, secrets)

    @Test
    fun floatingControlSettings_defaultOnAndNotAsked_andPersist() {
        val repo = newRepository()
        assertEquals(true, repo.settings.value.floatingControl)
        assertEquals(false, repo.settings.value.overlayPromptShown)
        repo.update { it.copy(floatingControl = false, overlayPromptShown = true) }
        val reloaded = newRepository().settings.value
        assertEquals(false, reloaded.floatingControl)
        assertEquals(true, reloaded.overlayPromptShown)
    }

    @Test
    fun speakerIdWhileRecording_defaultOn_andPersists() {
        val repo = newRepository()
        assertEquals(true, repo.settings.value.speakerIdWhileRecording)
        repo.update { it.copy(speakerIdWhileRecording = false) }
        assertEquals(false, newRepository().settings.value.speakerIdWhileRecording)
    }

    @Test
    fun whisperAuto_defaultOff_andPersists() {
        // Issue #158: on-device Whisper after Stop is opt-in.
        val repo = newRepository()
        assertEquals(false, repo.settings.value.whisperAuto)
        repo.update { it.copy(whisperAuto = true) }
        assertEquals(true, newRepository().settings.value.whisperAuto)
    }

    @Test
    fun whisperProcessor_defaultNone_andPersists() {
        // Issues #183, #184: the NPU stays the default where it works.
        val repo = newRepository()
        assertEquals(null, repo.settings.value.whisperProcessor)
        repo.update { it.copy(whisperProcessor = WhisperProcessor.GPU) }
        assertEquals(WhisperProcessor.GPU, newRepository().settings.value.whisperProcessor)
    }

    @Test
    fun whisperOnCpu_fromIssue183_readsAsTheCpu_andIsReplacedOnSave() {
        prefs.edit().putBoolean(SettingsRepository.KEY_WHISPER_ON_CPU, true).commit()
        val repo = newRepository()
        assertEquals(WhisperProcessor.CPU, repo.settings.value.whisperProcessor)

        repo.update { it.copy(whisperProcessor = null) }

        assertEquals(null, newRepository().settings.value.whisperProcessor)
        assertFalse(prefs.contains(SettingsRepository.KEY_WHISPER_ON_CPU))
    }

    @Test
    fun whisperLive_defaultOffWithTenSecondSegments_persists_andIsClamped() {
        // Issue #160: experimental live Whisper is opt-in.
        val repo = newRepository()
        assertEquals(false, repo.settings.value.whisperLive)
        assertEquals(10, repo.settings.value.whisperLiveMaxSeconds)
        repo.update { it.copy(whisperLive = true, whisperLiveMaxSeconds = 6) }
        val reloaded = newRepository().settings.value
        assertEquals(true, reloaded.whisperLive)
        assertEquals(6, reloaded.whisperLiveMaxSeconds)
        repo.update { it.copy(whisperLiveMaxSeconds = 1) }
        assertEquals(5, repo.settings.value.whisperLiveMaxSeconds)
        repo.update { it.copy(whisperLiveMaxSeconds = 60) }
        assertEquals(28, repo.settings.value.whisperLiveMaxSeconds)
    }

    @Test
    fun updateSettings_autoCheckOnAndPreReleasesOff_andPersist() {
        val repo = newRepository()
        assertEquals(true, repo.settings.value.updateCheckAuto)
        assertEquals(false, repo.settings.value.updateIncludePrereleases)
        repo.update { it.copy(updateCheckAuto = false, updateIncludePrereleases = true) }
        val reloaded = newRepository().settings.value
        assertEquals(false, reloaded.updateCheckAuto)
        assertEquals(true, reloaded.updateIncludePrereleases)
    }

    @Test
    fun defaults_areReturnedOnEmptyPrefs() {
        val repo = newRepository()
        val s = repo.settings.value
        assertEquals("", s.llmBaseUrl)
        assertEquals("", s.llmModel)
        assertEquals(24000, s.maxTranscriptChars)
        assertEquals(15, s.talkingPointCheckSeconds)
        assertEquals(false, s.talkingPointsOpenFirst)
        assertEquals(false, s.liveAssistDefault)
        assertEquals(false, s.liveAssistSemantic)
        assertEquals("en", s.asrLanguage)
        // CPU until the engine check has verified the NPU on the device.
        assertEquals("cpu", s.asrEngine)
        assertFalse(s.asrEngineChosen)
        assertEquals(4, s.numThreads)
        assertEquals(-1, s.numSpeakers)
        assertEquals(SettingsRepository.DEFAULT_CLUSTER_THRESHOLD, s.clusterThreshold, 0.0001f)
        assertEquals(0.5f, s.speakerMatchThreshold, 0.0001f)
    }

    @Test
    fun update_valuesArePersistedAndReadByANewRepository() {
        val repo = newRepository()
        repo.update {
            it.copy(
                llmBaseUrl = "https://api.example.com/v1",
                llmModel = "gpt-4o-mini",
                maxTranscriptChars = 12345,
                asrLanguage = "fr",
                asrEngine = "cpu",
                numThreads = 6,
                numSpeakers = 3,
                clusterThreshold = 0.7f,
                speakerMatchThreshold = 0.8f
            )
        }

        val fresh = newRepository()
        val s = fresh.settings.value
        assertEquals("https://api.example.com/v1", s.llmBaseUrl)
        assertEquals("gpt-4o-mini", s.llmModel)
        assertEquals(12345, s.maxTranscriptChars)
        assertEquals("fr", s.asrLanguage)
        assertEquals("cpu", s.asrEngine)
        assertEquals(6, s.numThreads)
        assertEquals(3, s.numSpeakers)
        assertEquals(0.7f, s.clusterThreshold, 0.0001f)
        assertEquals(0.8f, s.speakerMatchThreshold, 0.0001f)
    }

    @Test
    fun update_coercesNumericFields() {
        val repo = newRepository()
        repo.update {
            it.copy(
                maxTranscriptChars = 10,
                numThreads = 20,
                numSpeakers = 0,
                clusterThreshold = 1.5f,
                speakerMatchThreshold = 0.001f
            )
        }
        val s = repo.settings.value
        assertEquals(2000, s.maxTranscriptChars)
        assertEquals(8, s.numThreads)
        assertEquals(-1, s.numSpeakers)
        assertEquals(0.95f, s.clusterThreshold, 0.0001f)
        assertEquals(0.05f, s.speakerMatchThreshold, 0.0001f)
    }

    @Test
    fun talkingPointCheckSeconds_isOffOrClampedAndPersists() {
        val repo = newRepository()
        repo.update { it.copy(talkingPointCheckSeconds = 1) }
        assertEquals(5, repo.settings.value.talkingPointCheckSeconds)
        repo.update { it.copy(talkingPointCheckSeconds = 1_000) }
        assertEquals(300, repo.settings.value.talkingPointCheckSeconds)
        repo.update { it.copy(talkingPointCheckSeconds = -3) }
        assertEquals(0, repo.settings.value.talkingPointCheckSeconds)
        repo.update { it.copy(talkingPointCheckSeconds = 0) }
        assertEquals(0, newRepository().settings.value.talkingPointCheckSeconds)
        repo.update { it.copy(talkingPointCheckSeconds = 10) }
        assertEquals(10, newRepository().settings.value.talkingPointCheckSeconds)
        repo.update { it.copy(talkingPointsOpenFirst = true) }
        assertEquals(true, newRepository().settings.value.talkingPointsOpenFirst)
        repo.update { it.copy(liveAssistDefault = true, liveAssistSemantic = true) }
        assertEquals(true, newRepository().settings.value.liveAssistDefault)
        assertEquals(true, newRepository().settings.value.liveAssistSemantic)
    }

    @Test
    fun update_trimsBaseUrlAndStripsTrailingSlash() {
        val repo = newRepository()
        repo.update { it.copy(llmBaseUrl = " http://x:8000/v1/ ") }
        assertEquals("http://x:8000/v1", repo.settings.value.llmBaseUrl)
    }

    @Test
    fun update_unsupportedLanguageKeepsPreviousValue() {
        val repo = newRepository()
        // First, switch to French so we have a known previous value.
        repo.update { it.copy(asrLanguage = "fr") }
        assertEquals("fr", repo.settings.value.asrLanguage)

        // Now try to set German — must keep "fr".
        repo.update { it.copy(asrLanguage = "de") }
        assertEquals("fr", repo.settings.value.asrLanguage)
    }

    @Test
    fun update_unsupportedAsrEngineKeepsPreviousValue() {
        val repo = newRepository()
        // Default is "cpu". Try to set an unsupported engine.
        repo.update { it.copy(asrEngine = "gpu") }
        assertEquals("cpu", repo.settings.value.asrEngine)

        // Switch to "npu" so we have a different known previous value.
        repo.update { it.copy(asrEngine = "npu") }
        assertEquals("npu", repo.settings.value.asrEngine)

        // Now try to set "gpu" again — must keep "npu".
        repo.update { it.copy(asrEngine = "gpu") }
        assertEquals("npu", repo.settings.value.asrEngine)
    }

    @Test
    fun update_asrEngineRoundTripsSupportedValues() {
        val repo = newRepository()
        repo.update { it.copy(asrEngine = "cpu") }
        assertEquals("cpu", repo.settings.value.asrEngine)

        val fresh = newRepository()
        assertEquals("cpu", fresh.settings.value.asrEngine)

        repo.update { it.copy(asrEngine = "npu") }
        assertEquals("npu", repo.settings.value.asrEngine)

        val freshAgain = newRepository()
        assertEquals("npu", freshAgain.settings.value.asrEngine)
    }

    @Test
    fun update_stripsMultipleTrailingSlashesFromBaseUrl() {
        val repo = newRepository()
        repo.update { it.copy(llmBaseUrl = "https://example.com/v1///") }
        // trimEnd removes every trailing '/' in turn.
        assertEquals("https://example.com/v1", repo.settings.value.llmBaseUrl)
    }

    @Test
    fun apiKey_goesThroughSecretStoreAndNotPlainPrefs() {
        val repo = newRepository()
        repo.setApiKey("sk-test-12345")

        // The in-memory store has it.
        assertEquals("sk-test-12345", secrets.getApiKey())
        assertEquals("sk-test-12345", repo.apiKey())

        // The plain prefs file (used by the rest of the settings)
        // must not contain the key in any form.
        val all = prefs.all
        assertFalse("api key leaked into plain prefs: $all", all.keys.any { it.contains("api", ignoreCase = true) })
        assertFalse(
            "api key value leaked into plain prefs: $all",
            all.values.any { it?.toString()?.contains("sk-test-12345") == true }
        )

        // A fresh repository built on the same prefs but with a
        // brand new SecretStore must NOT see the API key — proving
        // the key is stored exclusively in the SecretStore.
        val freshSecrets = InMemorySecretStore()
        val fresh = SettingsRepository(prefs, freshSecrets)
        assertEquals("", fresh.apiKey())
    }

    @Test
    fun asrServer_defaultsOffAndPersists() {
        val repo = newRepository()
        assertEquals("", repo.settings.value.asrServerUrl)
        assertFalse(repo.settings.value.asrServerConfigured)
        assertFalse(repo.settings.value.asrServerAutoActive)

        repo.update {
            it.copy(
                asrServerUrl = "  https://asr.example.com/v1/ ",
                asrServerModel = " p ",
                asrServerAuto = true
            )
        }

        val reloaded = newRepository().settings.value
        assertEquals("https://asr.example.com/v1", reloaded.asrServerUrl)
        assertEquals("p", reloaded.asrServerModel)
        assertTrue(reloaded.asrServerAuto)
        assertTrue(reloaded.asrServerAutoActive)
    }

    @Test
    fun sync_defaultsOffNeedsAUrlAndKeepsItsKeySecret() {
        val repo = newRepository()
        assertFalse(repo.settings.value.syncActive)

        repo.update { it.copy(syncEnabled = true) }
        assertFalse(repo.settings.value.syncActive)
        repo.update { it.copy(syncServerUrl = " https://sync.example.com/ ") }
        repo.setSyncKey("sync-secret")

        val reloaded = newRepository()
        assertEquals("https://sync.example.com", reloaded.settings.value.syncServerUrl)
        assertTrue(reloaded.settings.value.syncActive)
        assertEquals("sync-secret", reloaded.syncKey())
        assertFalse(prefs.all.values.any { it == "sync-secret" })
    }

    @Test
    fun asrServer_acceptsPlainHttpLikeTheLlmEndpoint() {
        val repo = newRepository()

        repo.update { it.copy(asrServerUrl = "http://parakeet-asr.asr:8000/v1/") }

        assertEquals("http://parakeet-asr.asr:8000/v1", newRepository().settings.value.asrServerUrl)
        assertTrue(isUnencryptedUrl(repo.settings.value.asrServerUrl))
        assertFalse(isUnencryptedUrl("https://asr.example.com/v1"))
        repo.update { it.copy(asrServerUrl = "") }
        assertFalse(repo.settings.value.asrServerConfigured)
    }

    @Test
    fun asrServer_autoNeedsAUrl() {
        val repo = newRepository()
        repo.update { it.copy(asrServerAuto = true) }

        assertTrue(repo.settings.value.asrServerAuto)
        assertFalse(repo.settings.value.asrServerAutoActive)
    }

    @Test
    fun asrServerKey_isSeparateAndOnlyInTheSecretStore() {
        val repo = newRepository()
        repo.setApiKey("sk-llm")
        repo.setAsrServerKey("sk-asr")

        assertEquals("sk-asr", repo.asrServerKey())
        assertEquals("sk-llm", repo.apiKey())
        assertFalse(prefs.all.values.any { it?.toString()?.contains("sk-asr") == true })
    }

    @Test
    fun apiKey_defaultIsEmptyString() {
        val repo = newRepository()
        assertEquals("", repo.apiKey())
    }

    @Test
    fun update_clampsLowerBoundsForThresholds() {
        val repo = newRepository()
        repo.update {
            it.copy(
                clusterThreshold = 0.0f,
                speakerMatchThreshold = -1.0f
            )
        }
        val s = repo.settings.value
        assertEquals(0.05f, s.clusterThreshold, 0.0001f)
        assertEquals(0.05f, s.speakerMatchThreshold, 0.0001f)
    }

    @Test
    fun update_numSpeakersNegativeLessThanMinusOneBecomesMinusOne() {
        val repo = newRepository()
        repo.update { it.copy(numSpeakers = -42) }
        assertEquals(-1, repo.settings.value.numSpeakers)
    }

    @Test
    fun update_numSpeakersAboveTenClampsToTen() {
        val repo = newRepository()
        repo.update { it.copy(numSpeakers = 999) }
        assertEquals(10, repo.settings.value.numSpeakers)
    }

    @Test
    fun settingsFlow_emitsNewValueOnUpdate() {
        val repo = newRepository()
        // StateFlow.value reads the latest cached emission without a
        // collector; no Turbine needed here.
        repo.update { it.copy(numThreads = 7) }
        assertEquals(7, repo.settings.value.numThreads)
    }

    @Test
    fun engine_followsDeviceDefaultUntilChosen_evenAcrossOtherSaves() {
        var npuVerified = false
        val repo = SettingsRepository(prefs, secrets) { if (npuVerified) "npu" else "cpu" }
        repo.update { it.copy(llmModel = "m") } // an unrelated save
        assertEquals("cpu", repo.settings.value.asrEngine)
        assertFalse(prefs.contains(SettingsRepository.KEY_ASR_ENGINE))

        // The engine check verifies the NPU: a user who never chose follows it.
        npuVerified = true
        repo.refreshDefaults()
        assertEquals("npu", repo.settings.value.asrEngine)
        assertEquals("npu", SettingsRepository(prefs, secrets) { "npu" }.settings.value.asrEngine)
    }

    @Test
    fun engine_explicitChoiceIsKeptOverDeviceDefault() {
        val repo = SettingsRepository(prefs, secrets) { "npu" }
        repo.update { it.copy(asrEngine = "cpu") }
        assertTrue(repo.settings.value.asrEngineChosen)

        repo.refreshDefaults()
        assertEquals("cpu", repo.settings.value.asrEngine)
        assertEquals("cpu", SettingsRepository(prefs, secrets) { "npu" }.settings.value.asrEngine)
    }

    @Test
    fun engine_legacyStoredEngineWithoutChosenFlagCountsAsChosen() {
        // Written by builds from before the chosen flag existed.
        prefs.edit().putString(SettingsRepository.KEY_ASR_ENGINE, "npu").commit()
        val repo = SettingsRepository(prefs, secrets) { "cpu" }
        assertEquals("npu", repo.settings.value.asrEngine)
        assertTrue(repo.settings.value.asrEngineChosen)
    }

    @Test
    fun clusterThreshold_legacyStoredDefaultMovesToTheTunedDefault() {
        // Saved by a build from before the threshold was tuned.
        prefs.edit().putFloat(SettingsRepository.KEY_CLUSTER_THRESHOLD, 0.5f).commit()
        assertEquals(
            SettingsRepository.DEFAULT_CLUSTER_THRESHOLD,
            newRepository().settings.value.clusterThreshold,
            0.0001f
        )
    }

    @Test
    fun clusterThreshold_legacyStoredCustomValueIsKept() {
        prefs.edit().putFloat(SettingsRepository.KEY_CLUSTER_THRESHOLD, 0.6f).commit()
        assertEquals(0.6f, newRepository().settings.value.clusterThreshold, 0.0001f)
    }

    @Test
    fun clusterThreshold_halfChosenAfterTheChangeIsKept() {
        newRepository().update { it.copy(clusterThreshold = 0.5f) }
        assertEquals(0.5f, newRepository().settings.value.clusterThreshold, 0.0001f)
    }

    @Test
    fun defaultParticipants_persistAndEmptyMeansAnyone() {
        assertNull(newRepository().settings.value.defaultParticipants)
        newRepository().update { it.copy(defaultParticipants = listOf(" Alice ", "Bob", "Alice")) }
        assertEquals(listOf("Alice", "Bob"), newRepository().settings.value.defaultParticipants)
        newRepository().update { it.copy(defaultParticipants = emptyList()) }
        assertNull(newRepository().settings.value.defaultParticipants)
    }

    @Test
    fun defaultSummaryTemplate_isMeetingThenPersistsAndBlankMeansMeeting() {
        assertEquals("meeting", newRepository().settings.value.defaultSummaryTemplate)
        newRepository().update { it.copy(defaultSummaryTemplate = " user:3 ") }
        assertEquals("user:3", newRepository().settings.value.defaultSummaryTemplate)
        newRepository().update { it.copy(defaultSummaryTemplate = "  ") }
        assertEquals("meeting", newRepository().settings.value.defaultSummaryTemplate)
    }

    @Test
    fun autoTitle_isOnThenPersists() {
        assertTrue(newRepository().settings.value.autoTitle)
        newRepository().update { it.copy(autoTitle = false) }
        assertFalse(newRepository().settings.value.autoTitle)
    }

    @Test
    fun autoMarkNotes_isOnThenPersists() {
        assertTrue(newRepository().settings.value.autoMarkNotes)
        newRepository().update { it.copy(autoMarkNotes = false) }
        assertFalse(newRepository().settings.value.autoMarkNotes)
    }

    @Test
    fun exportChoices_haveDefaultsThenPersist() {
        val fresh = newRepository().settings.value
        assertEquals("", fresh.exportFolderUri)
        assertEquals("md", fresh.exportFormat)
        assertEquals("transcript,summary,questions", fresh.exportSections)
        assertFalse(fresh.exportToFolder)
        newRepository().update {
            it.copy(
                exportFolderUri = "content://tree/notes",
                exportFolderName = "Notes",
                exportFormat = "pdf",
                exportSections = "summary",
                exportToFolder = true
            )
        }
        val saved = newRepository().settings.value
        assertEquals("content://tree/notes" to "Notes", saved.exportFolderUri to saved.exportFolderName)
        assertEquals("pdf" to "summary", saved.exportFormat to saved.exportSections)
        assertTrue(saved.exportToFolder)
    }

    @Test
    fun autoSummary_isOffThenPersists() {
        assertFalse(newRepository().settings.value.autoSummary)
        newRepository().update { it.copy(autoSummary = true) }
        assertTrue(newRepository().settings.value.autoSummary)
    }

    @Test
    fun cleanAudioDefault_isOffThenPersists() {
        assertFalse(newRepository().settings.value.cleanAudioDefault)
        newRepository().update { it.copy(cleanAudioDefault = true) }
        assertTrue(newRepository().settings.value.cleanAudioDefault)
    }

    @Test
    fun displayMode_defaultsToAutoWithBrandColours() {
        val s = newRepository().settings.value
        assertEquals("auto", s.displayMode)
        assertFalse(s.dynamicColor)
    }

    @Test
    fun displayMode_andDynamicColourPersist() {
        newRepository().update { it.copy(displayMode = "eink", dynamicColor = true) }
        val s = newRepository().settings.value
        assertEquals("eink", s.displayMode)
        assertTrue(s.dynamicColor)
    }

    @Test
    fun displayMode_unknownValueKeepsPrevious() {
        val repo = newRepository()
        repo.update { it.copy(displayMode = "standard") }
        repo.update { it.copy(displayMode = "sepia") }
        assertEquals("standard", repo.settings.value.displayMode)
    }

    @Test
    fun displayMode_unknownStoredValueLoadsAsAuto() {
        prefs.edit().putString(SettingsRepository.KEY_DISPLAY_MODE, "sepia").apply()
        assertEquals("auto", newRepository().settings.value.displayMode)
    }

    @Test
    fun speakerIdMode_defaultsToAutoAndPersists() {
        val repo = newRepository()
        assertEquals("auto", repo.settings.value.speakerIdMode)
        repo.update { it.copy(speakerIdMode = "charging") }
        assertEquals("charging", newRepository().settings.value.speakerIdMode)
        repo.update { it.copy(speakerIdMode = "manual") }
        assertEquals("manual", newRepository().settings.value.speakerIdMode)
    }

    @Test
    fun speakerIdMode_unknownValueKeepsPrevious() {
        val repo = newRepository()
        repo.update { it.copy(speakerIdMode = "manual") }
        repo.update { it.copy(speakerIdMode = "sometimes") }
        assertEquals("manual", repo.settings.value.speakerIdMode)
    }

    @Test
    fun speakerIdMode_unknownStoredValueLoadsAsAuto() {
        prefs.edit().putString(SettingsRepository.KEY_SPEAKER_ID_MODE, "sometimes").apply()
        assertEquals("auto", newRepository().settings.value.speakerIdMode)
    }

    @Test
    fun semanticIndexMode_defaultsToChargingAndPersists() {
        val repo = newRepository()
        assertEquals("charging", repo.settings.value.semanticIndexMode)
        repo.update { it.copy(semanticIndexMode = "anytime") }
        assertEquals("anytime", newRepository().settings.value.semanticIndexMode)
    }

    @Test
    fun semanticIndexMode_unknownValueKeepsPrevious_andUnknownStoredLoadsAsCharging() {
        val repo = newRepository()
        repo.update { it.copy(semanticIndexMode = "anytime") }
        repo.update { it.copy(semanticIndexMode = "sometimes") }
        assertEquals("anytime", repo.settings.value.semanticIndexMode)

        prefs.edit().putString(SettingsRepository.KEY_SEMANTIC_INDEX_MODE, "sometimes").apply()
        assertEquals("charging", newRepository().settings.value.semanticIndexMode)
    }

    @Test
    fun floatingShape_isUnsetUntilChosenThenPersists() {
        val repo = newRepository()
        assertNull(repo.settings.value.floatingShape)
        assertFalse(prefs.contains(SettingsRepository.KEY_FLOATING_SHAPE))
        repo.update { it.copy(floatingShape = "minimal") }
        assertEquals("minimal", newRepository().settings.value.floatingShape)
        repo.update { it.copy(floatingShape = "expanded") }
        assertEquals("expanded", newRepository().settings.value.floatingShape)
    }

    @Test
    fun floatingShape_nullRemovesTheKey() {
        val repo = newRepository()
        repo.update { it.copy(floatingShape = "standard") }
        repo.update { it.copy(floatingShape = null) }
        assertFalse(prefs.contains(SettingsRepository.KEY_FLOATING_SHAPE))
        assertNull(newRepository().settings.value.floatingShape)
    }

    @Test
    fun floatingShape_unknownValueKeepsPrevious() {
        val repo = newRepository()
        repo.update { it.copy(floatingShape = "expanded") }
        repo.update { it.copy(floatingShape = "huge") }
        assertEquals("expanded", repo.settings.value.floatingShape)
    }

    @Test
    fun floatingShape_unknownStoredValueLoadsAsUnset() {
        prefs.edit().putString(SettingsRepository.KEY_FLOATING_SHAPE, "huge").apply()
        assertNull(newRepository().settings.value.floatingShape)
    }

    @Test
    fun diarizationSettings_defaultToResNet34AndOneSecond_andPersist() {
        val repo = newRepository()
        assertEquals("resnet34", repo.settings.value.diarizationEmbedding)
        assertEquals(1f, repo.settings.value.diarizationStepSeconds, 0.0001f)
        repo.update { it.copy(diarizationEmbedding = "campplus", diarizationStepSeconds = 3f) }
        val reloaded = newRepository().settings.value
        assertEquals("campplus", reloaded.diarizationEmbedding)
        assertEquals(3f, reloaded.diarizationStepSeconds, 0.0001f)
    }

    @Test
    fun update_unknownVoiceModelKeepsPreviousValue() {
        val repo = newRepository()
        repo.update { it.copy(diarizationEmbedding = "campplus") }
        repo.update { it.copy(diarizationEmbedding = "titanet") }
        assertEquals("campplus", repo.settings.value.diarizationEmbedding)
    }

    @Test
    fun update_clampsDiarizationStepToTheWindow() {
        val repo = newRepository()
        repo.update { it.copy(diarizationStepSeconds = 0f) }
        assertEquals(0.5f, repo.settings.value.diarizationStepSeconds, 0.0001f)
        repo.update { it.copy(diarizationStepSeconds = 30f) }
        assertEquals(10f, repo.settings.value.diarizationStepSeconds, 0.0001f)
        repo.update { it.copy(diarizationStepSeconds = Float.NaN) }
        assertEquals(1f, repo.settings.value.diarizationStepSeconds, 0.0001f)
    }

    @Test
    fun load_unknownStoredVoiceModelFallsBackToDefault() {
        prefs.edit().putString(SettingsRepository.KEY_DIARIZATION_EMBEDDING, "gone").apply()
        assertEquals("resnet34", newRepository().settings.value.diarizationEmbedding)
    }
}
