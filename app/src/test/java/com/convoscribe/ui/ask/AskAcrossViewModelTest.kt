package com.convoscribe.ui.ask

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.convoscribe.data.AppDatabase
import com.convoscribe.data.GlobalChatCodec
import com.convoscribe.data.MessageRole
import com.convoscribe.data.PendingAnswer
import com.convoscribe.data.SearchFilters
import com.convoscribe.data.SessionEntity
import com.convoscribe.data.SessionRepository
import com.convoscribe.data.SessionSearch
import com.convoscribe.data.SessionStatus
import com.convoscribe.llm.ChatClient
import com.convoscribe.llm.CitableLine
import com.convoscribe.llm.CitableSession
import com.convoscribe.llm.Citation
import com.convoscribe.llm.LlmException
import com.convoscribe.llm.LlmJobs
import com.convoscribe.llm.LlmMessage
import com.convoscribe.llm.embedding.FakeTextEmbedderFactory
import com.convoscribe.llm.embedding.SemanticIndexRunner
import com.convoscribe.llm.embedding.SemanticSearch
import com.convoscribe.settings.InMemorySecretStore
import com.convoscribe.settings.OfferedService
import com.convoscribe.settings.ServerOffer
import com.convoscribe.settings.ServiceSource
import com.convoscribe.settings.SettingsRepository
import java.io.File
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * [AskAcrossViewModel] (issue #49) against an in-memory Room database
 * with synthetic sessions, so the FTS index, the candidate sessions and
 * the excerpts are the real ones; the LLM is a [FakeChatClient].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AskAcrossViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private lateinit var db: AppDatabase
    private lateinit var recordingsDir: File
    private lateinit var repo: SessionRepository
    private lateinit var settings: SettingsRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context: Context = ApplicationProvider.getApplicationContext()
        val syncExecutor = java.util.concurrent.Executor { it.run() }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(syncExecutor)
            .setTransactionExecutor(syncExecutor)
            .build()
        recordingsDir = File(context.filesDir, "ask-across-test-${System.nanoTime()}").apply { mkdirs() }
        repo = SessionRepository(db, recordingsDir)
        val prefs = context.getSharedPreferences("ask-across-test-${System.nanoTime()}", Context.MODE_PRIVATE)
        settings = SettingsRepository(prefs, InMemorySecretStore())
        settings.update { it.copy(llmBaseUrl = "http://example.test/v1", llmModel = "m", maxTranscriptChars = 2_000) }
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
        recordingsDir.deleteRecursively()
    }

    private suspend fun session(title: String, createdAt: Long, lines: List<String>, language: String = "en"): Long {
        val id = db.sessionDao().insert(
            SessionEntity(title = title, createdAt = createdAt, language = language, status = SessionStatus.DIARIZED)
        )
        lines.forEachIndexed { i, text ->
            repo.addSegment(sessionId = id, startMs = i * 10_000L, endMs = (i + 1) * 10_000L, text = text)
        }
        return id
    }

    private fun vm(client: ChatClient, semantic: SemanticSearch? = null, jobs: AskAcrossJobs? = null) =
        AskAcrossViewModel(
            repository = repo,
            search = SessionSearch(db.searchDao()),
            chatClient = client,
            settings = settings,
            semantic = semantic,
            jobs = jobs,
            clock = { NOW },
            zone = ZoneOffset.UTC
        )

    @Test
    fun aFactOnlyInAnOlderSessionIsSentAndCited() = runTest(dispatcher) {
        val filler = List(30) { "we talked about the weather and the traffic again" }
        session("Recent chat", NOW - DAY, filler)
        val older = session("Planning", JAN_1, filler.take(5) + "the Kowalski contract is signed for 40k" + filler)
        val client = FakeChatClient(listOf("Signed for 40k ", "(Planning, 2026-01-01, 00:50)."))
        val vm = vm(client)

        vm.ask("What happened with the Kowalski contract?")
        advanceUntilIdle()

        val system = client.lastMessages!!.first().content
        assertTrue(system.contains("## Planning — 2026-01-01 (en)"))
        assertTrue(system.contains("Kowalski contract is signed"))
        val state = vm.state.first { it.messages.size == 2 && !it.running }
        val answer = state.messages.last()
        assertEquals(MessageRole.ASSISTANT, answer.role)
        val segment = repo.getSegments(older)[5]
        assertEquals(listOf(Citation(older, "Planning", "2026-01-01", segment.id, 50_000L)), answer.citations)
        assertEquals(1, answer.sessionCount)
        assertNotNull(answer.excerptCount)
    }

    @Test
    fun filtersNarrowTheSessionsAndAreSavedWithTheQuestion() = runTest(dispatcher) {
        session("English", NOW - DAY, listOf("budget review"))
        session("Français", NOW - DAY, listOf("budget du trimestre"), language = "fr")
        val client = FakeChatClient(listOf("ok"))
        val vm = vm(client)

        vm.setLanguage("fr")
        vm.ask("budget")
        advanceUntilIdle()

        val system = client.lastMessages!!.first().content
        assertTrue(system.contains("## Français"))
        assertFalse(system.contains("## English"))
        val question = db.globalChatMessageDao().observe().first().first()
        assertEquals(SearchFilters(language = "fr"), GlobalChatCodec.decodeFilters(question.filters))
    }

    @Test
    fun failureKeepsTheQuestion_retryResendsItWithItsFilters_clearEmptiesTheHistory() = runTest(dispatcher) {
        session("Français", NOW - DAY, listOf("budget du trimestre"), language = "fr")
        session("English", NOW - DAY, listOf("budget review"))
        val client = FakeChatClient(listOf("Le budget."), LlmException("HTTP 500: x"))
        val vm = vm(client)

        vm.setLanguage("fr")
        vm.ask("budget")
        advanceUntilIdle()
        assertNotNull(vm.state.value.error)
        assertEquals(listOf(MessageRole.USER), vm.state.value.messages.map { it.role })

        vm.setLanguage(null)
        client.error = null
        vm.retryLast()
        advanceUntilIdle()
        assertEquals(listOf(MessageRole.USER, MessageRole.ASSISTANT), vm.state.value.messages.map { it.role })
        assertFalse(client.lastMessages!!.first().content.contains("## English"))

        vm.clearHistory()
        advanceUntilIdle()
        assertEquals(emptyList<AskAcrossMessage>(), vm.state.value.messages)
    }

    @Test
    fun cancelLeavesTheQuestionAndSavesNoAnswer() = runTest(dispatcher) {
        session("Chat", NOW - DAY, listOf("budget review"))
        val gate = CompletableDeferred<Unit>()
        val client = object : ChatClient {
            override fun stream(messages: List<LlmMessage>): Flow<String> = flow {
                emit("partial")
                gate.await()
            }

            override suspend fun listModels(): List<String> = emptyList()
        }
        val vm = vm(client)

        vm.ask("budget")
        advanceUntilIdle()
        assertEquals("partial", vm.state.value.streaming)
        vm.cancel()
        advanceUntilIdle()

        assertFalse(vm.state.value.running)
        assertEquals(listOf(MessageRole.USER), vm.state.value.messages.map { it.role })
    }

    @Test
    fun aDeletedSessionDropsOutOfTheKnownSessions_butItsCitationStays() = runTest(dispatcher) {
        val id = session("Planning", JAN_1, listOf("Kowalski contract signed"))
        val vm = vm(FakeChatClient(listOf("Yes (Planning, 2026-01-01, 00:00).")))

        vm.ask("Kowalski")
        advanceUntilIdle()
        assertTrue(id in vm.state.value.sessionIds!!)

        repo.deleteSession(id)
        advanceUntilIdle()
        val state = vm.state.value
        assertFalse(id in state.sessionIds!!)
        assertEquals(id, state.messages.last().citations.single().sessionId)
    }

    /** Six newer sessions about nothing, then "Planning" with the budget only in other words than the question's. */
    private suspend fun paraphraseSessions(): Long {
        val filler = List(8) { "we talked about the weather and the traffic again" }
        repeat(6) { session("Chat $it", NOW - (it + 1) * DAY, filler) }
        return session("Planning", JAN_1, filler.take(5) + "the budget is capped at ten thousand euros" + filler)
    }

    private suspend fun index(factory: FakeTextEmbedderFactory) =
        SemanticIndexRunner(db.searchDao(), db.semanticIndexDao(), repo::getSegments, factory).run()

    @Test
    fun aParaphrasedFactInAnOlderSessionIsFoundByMeaningAndCited() = runTest(dispatcher) {
        val older = paraphraseSessions()
        val factory = FakeTextEmbedderFactory()
        index(factory)
        val client = FakeChatClient(listOf("Ten thousand euros ", "(Planning, 2026-01-01, 00:50)."))
        val vm = vm(client, SemanticSearch(db.semanticIndexDao(), factory, dispatcher))

        // No word in common with the transcript: "money", "afford" and "holiday" are only close in meaning.
        vm.ask("How much money can we afford for the holiday?")
        advanceUntilIdle()

        val system = client.lastMessages!!.first().content
        assertTrue(system.contains("## Planning — 2026-01-01 (en)"))
        assertTrue(system.contains("capped at ten thousand euros"))
        val answer = vm.state.first { it.messages.size == 2 && !it.running }.messages.last()
        assertTrue(answer.semantic)
        val segment = repo.getSegments(older)[5]
        assertEquals(listOf(Citation(older, "Planning", "2026-01-01", segment.id, 50_000L)), answer.citations)
        assertEquals(0, vm.state.value.unindexed)
    }

    @Test
    fun withoutMeaningTheSameQuestionMissesTheOlderSession() = runTest(dispatcher) {
        paraphraseSessions()
        val client = FakeChatClient(listOf("I don't know."))
        val vm = vm(client)

        vm.ask("How much money can we afford for the holiday?")
        advanceUntilIdle()

        assertFalse(client.lastMessages!!.first().content.contains("## Planning"))
        assertFalse(vm.state.value.messages.last().semantic)
    }

    @Test
    fun aFailingModelFallsBackToWords_andUnindexedSessionsAreCounted() = runTest(dispatcher) {
        session("Budget", NOW - DAY, listOf("the budget review"))
        val factory = FakeTextEmbedderFactory().apply { embedder.failQueries = true }
        val client = FakeChatClient(listOf("ok"))
        val vm = vm(client, SemanticSearch(db.semanticIndexDao(), factory, dispatcher))
        advanceUntilIdle()
        assertEquals(1, vm.state.value.unindexed)

        vm.ask("budget")
        advanceUntilIdle()

        assertTrue(client.lastMessages!!.first().content.contains("## Budget"))
        assertFalse(vm.state.value.messages.last().semantic)
    }

    /** The sync server's model, running jobs (issue #179). */
    private fun useServerJobs() {
        settings.update { it.copy(syncServerUrl = "http://sync.test") }
        val offer = ServerOffer(llm = OfferedService("m", jobs = true), fetchedAt = 1L)
        settings.update { it.copy(serverOffer = offer).withServerServicesOn().copy(llmSource = ServiceSource.SERVER) }
        assertTrue(settings.settings.value.llmJobsInUse)
    }

    /** The runner, in a scope of the test dispatcher: `advanceUntilIdle` skips `backgroundScope`. */
    private fun runner(jobs: LlmJobs) = AskAcrossJobs(repo, jobs, CoroutineScope(SupervisorJob() + dispatcher))

    private suspend fun planning(): Long {
        val filler = List(30) { "we talked about the weather and the traffic again" }
        session("Recent chat", NOW - DAY, filler)
        return session("Planning", JAN_1, filler.take(5) + "the Kowalski contract is signed for 40k" + filler)
    }

    private val citedAnswer = listOf("Signed for 40k ", "(Planning, 2026-01-01, 00:50).")

    @Test
    fun jobs_theAnswerIsWrittenByTheServer_andOutlivesTheScreen() = runTest(dispatcher) {
        useServerJobs()
        val older = planning()
        val jobs = FakeJobs()
        val runner = runner(jobs)
        val direct = FakeChatClient(listOf("not used"))
        val first = vm(direct, jobs = runner)

        first.ask("What happened with the Kowalski contract?")
        advanceUntilIdle()

        assertEquals(1, jobs.started.size)
        assertTrue(jobs.started.single().first().content.contains("Kowalski contract is signed"))
        assertTrue(first.state.value.running)
        val pending = GlobalChatCodec.decodePending(repo.observeGlobalMessages().first().single().pendingAnswer)
        assertEquals("job-1", pending!!.jobId)

        // The screen is opened again while the server is still writing.
        val again = vm(direct, jobs = runner)
        advanceUntilIdle()
        assertEquals(1, jobs.started.size)
        jobs.answer("job-1", citedAnswer)
        advanceUntilIdle()

        val state = again.state.first { it.messages.size == 2 && !it.running }
        val segment = repo.getSegments(older)[5]
        assertEquals(
            listOf(Citation(older, "Planning", "2026-01-01", segment.id, 50_000L)),
            state.messages.last().citations
        )
        assertEquals(1, state.messages.last().sessionCount)
        assertNull(repo.observeGlobalMessages().first().first().pendingAnswer)
        assertEquals(listOf("job-1"), jobs.cancelled)
        assertEquals(null, direct.lastMessages)
    }

    @Test
    fun jobs_anAnswerStillBeingWritten_isPickedUpWhenTheAppOpensAgain() = runTest(dispatcher) {
        useServerJobs()
        val older = planning()
        val segment = repo.getSegments(older)[5]
        val question = repo.addGlobalMessage(role = MessageRole.USER, content = "What about Kowalski?")
        repo.setGlobalPending(
            question,
            PendingAnswer(
                jobId = "job-9",
                sessions = listOf(
                    CitableSession(older, "Planning", "2026-01-01", listOf(CitableLine(segment.id, 50_000L)))
                ),
                excerptCount = 3,
                sessionCount = 1,
                semantic = false
            )
        )
        val jobs = FakeJobs().apply { answer("job-9", citedAnswer) }

        val vm = vm(FakeChatClient(emptyList()), jobs = runner(jobs))
        advanceUntilIdle()

        val answer = vm.state.first { it.messages.size == 2 && !it.running }.messages.last()
        assertEquals(citedAnswer.joinToString(""), answer.content)
        assertEquals(listOf(Citation(older, "Planning", "2026-01-01", segment.id, 50_000L)), answer.citations)
        assertEquals(3, answer.excerptCount)
        assertNull(repo.observeGlobalMessages().first().first().pendingAnswer)
    }

    @Test
    fun jobs_stop_cancelsTheJob_andKeepsTheQuestion() = runTest(dispatcher) {
        useServerJobs()
        planning()
        val jobs = FakeJobs()
        val vm = vm(FakeChatClient(emptyList()), jobs = runner(jobs))

        vm.ask("What happened with the Kowalski contract?")
        advanceUntilIdle()
        vm.cancel()
        advanceUntilIdle()

        assertEquals(listOf("job-1"), jobs.cancelled)
        val rows = repo.observeGlobalMessages().first()
        assertEquals(MessageRole.USER, rows.single().role)
        assertNull(rows.single().pendingAnswer)
        assertFalse(vm.state.value.running)
    }

    @Test
    fun jobs_aFailedAnswer_showsWhy_andCanBeRetried() = runTest(dispatcher) {
        useServerJobs()
        planning()
        val jobs = FakeJobs().apply { failure = LlmException("The sync server restarted before the answer was done") }
        val vm = vm(FakeChatClient(emptyList()), jobs = runner(jobs))

        vm.ask("What happened with the Kowalski contract?")
        advanceUntilIdle()
        jobs.answer("job-1", emptyList())
        advanceUntilIdle()

        assertEquals("The sync server restarted before the answer was done", vm.state.value.error)
        assertNull(repo.observeGlobalMessages().first().single().pendingAnswer)
        jobs.failure = null
        vm.retryLast()
        advanceUntilIdle()
        jobs.answer("job-2", listOf("ok"))
        advanceUntilIdle()
        assertEquals("ok", vm.state.first { it.messages.size == 2 }.messages.last().content)
    }

    @Test
    fun jobs_notRunByTheServer_theAnswerComesDirectly() = runTest(dispatcher) {
        planning()
        val jobs = FakeJobs()
        val direct = FakeChatClient(listOf("direct answer"))
        val vm = vm(direct, jobs = runner(jobs))

        vm.ask("What happened with the Kowalski contract?")
        advanceUntilIdle()

        assertEquals("direct answer", vm.state.first { it.messages.size == 2 }.messages.last().content)
        assertTrue(jobs.started.isEmpty())
    }

    /** The sync server's jobs: each answers once [answer] is called for it. */
    private class FakeJobs : LlmJobs {
        val started = mutableListOf<List<LlmMessage>>()
        val cancelled = mutableListOf<String>()
        var failure: Throwable? = null
        private val answers = mutableMapOf<String, CompletableDeferred<List<String>>>()

        fun answer(id: String, pieces: List<String>) {
            answers.getOrPut(id) { CompletableDeferred() }.complete(pieces)
        }

        override suspend fun start(messages: List<LlmMessage>): String {
            started += messages
            return "job-${started.size}"
        }

        override fun follow(id: String): Flow<String> = flow {
            val pieces = answers.getOrPut(id) { CompletableDeferred() }.await()
            failure?.let { throw it }
            pieces.forEach { emit(it) }
        }

        override suspend fun cancel(id: String) {
            cancelled += id
        }
    }

    private class FakeChatClient(private val tokens: List<String>, var error: Throwable? = null) : ChatClient {
        @Volatile
        var lastMessages: List<LlmMessage>? = null
            private set

        override fun stream(messages: List<LlmMessage>): Flow<String> {
            lastMessages = messages
            val failure = error
            return flow {
                failure?.let { throw it }
                tokens.forEach { emit(it) }
            }
        }

        override suspend fun listModels(): List<String> = emptyList()
    }

    private companion object {
        const val DAY = 86_400_000L

        /** 1 Jan 2026 00:00 UTC. */
        const val JAN_1 = 1_767_225_600_000L

        /** 15 Mar 2026 00:00 UTC. */
        const val NOW = JAN_1 + 73 * DAY
    }
}
