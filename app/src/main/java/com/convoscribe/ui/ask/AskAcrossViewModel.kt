package com.convoscribe.ui.ask

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.convoscribe.TAG
import com.convoscribe.data.GlobalChatCodec
import com.convoscribe.data.GlobalChatMessageEntity
import com.convoscribe.data.MessageRole
import com.convoscribe.data.SearchFilters
import com.convoscribe.data.SearchOptions
import com.convoscribe.data.SessionRepository
import com.convoscribe.data.SessionSearch
import com.convoscribe.data.TranscriptFormatter
import com.convoscribe.llm.ChatClient
import com.convoscribe.llm.Citation
import com.convoscribe.llm.CitationParser
import com.convoscribe.llm.CrossSessionRetriever
import com.convoscribe.llm.LlmMessage
import com.convoscribe.llm.PromptBuilder
import com.convoscribe.llm.SessionSource
import com.convoscribe.llm.embedding.SemanticSearch
import com.convoscribe.llm.toUserMessage
import com.convoscribe.settings.SettingsRepository
import com.convoscribe.ui.search.DateRange
import com.convoscribe.ui.search.FilterState
import com.convoscribe.ui.session.StreamPacer
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * A question or answer in *Ask across sessions*, as the screen shows
 * it: an answer's [citations], how many excerpts from how many
 * sessions it was based on, and whether they were matched by meaning
 * as well as by words ([semantic], issue #61).
 */
data class AskAcrossMessage(
    val id: Long,
    val role: MessageRole,
    val content: String,
    val citations: List<Citation> = emptyList(),
    val excerptCount: Int? = null,
    val sessionCount: Int? = null,
    val semantic: Boolean = false
)

/**
 * UI snapshot for *Ask across sessions* (issue #49). As the Ask tab's
 * [com.convoscribe.ui.session.AskUiState], plus the filter chips'
 * [filters] and [options], and the ids of the sessions that still
 * exist ([sessionIds], `null` until known), so a citation of a deleted
 * session shows as such. [unindexed] is how many sessions within the
 * filters semantic search has not indexed yet (issue #61); 0 without
 * the model.
 */
data class AskAcrossUiState(
    val messages: List<AskAcrossMessage> = emptyList(),
    val streaming: String = "",
    val running: Boolean = false,
    val error: String? = null,
    val configured: Boolean = true,
    val filters: FilterState = FilterState(),
    val options: SearchOptions = SearchOptions(),
    val sessionIds: Set<Long>? = null,
    val unindexed: Int = 0
)

/**
 * ViewModel for *Ask across sessions* (issue #49): a chat with the
 * LLM about every past conversation, narrowed by the Search screen's
 * filters. Each question goes through [SessionSearch.candidates] (the
 * sessions whose lines share the most words with it),
 * [CrossSessionRetriever] (the excerpts of those that fit the budget)
 * and [PromptBuilder.questionAcrossSessions]; the answer's citations are
 * matched against the excerpts sent with [CitationParser] and saved
 * with it. With the semantic search model ([semantic], issue #61) the
 * question is also embedded, candidates and excerpts are ranked by
 * meaning as well, and words alone are the fallback whenever that fails.
 *
 * The rest follows [com.convoscribe.ui.session.AskViewModel]: the
 * question is saved first (with the filters it was asked with), a
 * failure keeps it and shows the error, [retryLast] resends it with
 * its filters, [cancel] stops the answer, and [clearHistory] drops the
 * whole history.
 *
 * With the sync server's model and its jobs ([jobs], issue #179), the
 * answer is written by the server and followed by [AskAcrossJobs] for
 * the whole app: leaving the screen doesn't stop it, and opening the
 * screen picks up an answer still being written.
 */
class AskAcrossViewModel(
    private val repository: SessionRepository,
    private val search: SessionSearch,
    private val chatClient: ChatClient,
    private val settings: SettingsRepository,
    private val semantic: SemanticSearch? = null,
    private val jobs: AskAcrossJobs? = null,
    private val streamIntervalMs: Long = 0L,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault()
) : ViewModel() {

    private val _state = MutableStateFlow(AskAcrossUiState(configured = configured()))
    val state: StateFlow<AskAcrossUiState> = _state.asStateFlow()

    /** Raw history rows, for the prompt's history and [retryLast]'s filters. */
    private var rows: List<GlobalChatMessageEntity> = emptyList()

    private var job: Job? = null

    init {
        viewModelScope.launch {
            var first = true
            repository.observeGlobalMessages().collect { list ->
                rows = list
                _state.update { it.copy(messages = list.map { row -> row.toMessage() }) }
                if (first) jobs?.resume(list)
                first = false
            }
        }
        jobs?.let { runner ->
            viewModelScope.launch {
                // An answer the sync server writes (issue #179) shows as one streamed here.
                runner.state.collect { job ->
                    _state.update {
                        it.copy(running = job.questionId != null, streaming = job.streaming, error = job.error)
                    }
                }
            }
        }
        viewModelScope.launch {
            repository.observeAllSessions().collect { sessions ->
                _state.update { it.copy(sessionIds = sessions.mapTo(HashSet()) { s -> s.id }) }
            }
        }
        viewModelScope.launch {
            settings.settings.collect { _state.update { it.copy(configured = configured()) } }
        }
        viewModelScope.launch {
            val options = search.options()
            _state.update { it.copy(options = options) }
        }
        viewModelScope.launch {
            // Re-counted when the filters or the sessions change.
            _state.map { it.filters to it.sessionIds }.distinctUntilChanged().collect { (filters, _) ->
                val count = semantic?.unindexed(search.sessionIds(filters.toSearchFilters())) ?: 0
                _state.update { it.copy(unindexed = count) }
            }
        }
    }

    override fun onCleared() {
        semantic?.close()
    }

    private fun configured(): Boolean {
        return settings.settings.value.llmConfigured
    }

    fun setLanguage(language: String?) = _state.update { it.copy(filters = it.filters.copy(language = language)) }

    fun setDateRange(range: DateRange) = _state.update { it.copy(filters = it.filters.copy(dateRange = range)) }

    fun setSpeaker(speaker: String?) = _state.update { it.copy(filters = it.filters.copy(speaker = speaker)) }

    fun setTag(tagId: Long?) = _state.update { it.copy(filters = it.filters.copy(tagId = tagId)) }

    /**
     * Ask [question] with the current filters. No-op when it is blank or
     * an answer is still streaming.
     */
    fun ask(question: String) {
        val trimmed = question.trim()
        if (trimmed.isBlank() || _state.value.running) return
        val filters = _state.value.filters.toSearchFilters()
        job = viewModelScope.launch {
            val history = history()
            val id = repository.addGlobalMessage(role = MessageRole.USER, content = trimmed, filters = filters)
            answer(id, trimmed, history, filters)
        }
    }

    /** Resend the last question, with the filters it was asked with, without saving it again. */
    fun retryLast() {
        if (_state.value.running) return
        val lastUser = rows.lastOrNull { it.role == MessageRole.USER } ?: return
        val filters = GlobalChatCodec.decodeFilters(lastUser.filters) ?: _state.value.filters.toSearchFilters()
        _state.update { it.copy(error = null) }
        job = viewModelScope.launch { answer(lastUser.id, lastUser.content, history(), filters) }
    }

    /** Stop the answer being streamed; the question stays so it can be retried. */
    fun cancel() {
        job?.cancel()
        job = null
        jobs?.cancel()
    }

    fun clearHistory() {
        jobs?.takeIf { it.busy }?.cancel()
        viewModelScope.launch { repository.clearGlobalMessages() }
    }

    private fun history(): List<LlmMessage> = rows.map { row ->
        when (row.role) {
            MessageRole.USER -> LlmMessage(LlmMessage.ROLE_USER, row.content)
            MessageRole.ASSISTANT -> LlmMessage(LlmMessage.ROLE_ASSISTANT, row.content)
        }
    }

    /**
     * Pick the excerpts for [question] (and the question before it, for
     * follow-ups) within [filters], stream the answer and save it with
     * its citations. [questionId] is the question's row, which an answer
     * the sync server writes (issue #179) is marked on.
     */
    private suspend fun answer(questionId: Long, question: String, history: List<LlmMessage>, filters: SearchFilters) {
        _state.update { it.copy(streaming = "", running = true, error = null) }
        val accumulated = StringBuilder()
        val pacer = StreamPacer(streamIntervalMs)
        try {
            val previous = history.lastOrNull { it.role == LlmMessage.ROLE_USER && it.content != question }?.content
            val lookup = listOfNotNull(question, previous).joinToString(" ")
            val matches = semantic?.match(lookup)
            val sources = search.candidates(lookup, filters, semantic = matches?.sessions.orEmpty()).map { candidate ->
                val session = candidate.session
                SessionSource(
                    id = session.id,
                    title = session.title,
                    createdAt = session.createdAt,
                    language = session.language,
                    lines = TranscriptFormatter.lines(repository.getSegments(session.id), candidate.speakers),
                    summary = candidate.summary
                )
            }
            val excerpts = CrossSessionRetriever.select(
                sources = sources,
                question = question,
                maxChars = settings.settings.value.maxTranscriptChars,
                previous = previous,
                speaker = filters.speaker,
                zone = zone,
                semantic = matches
            )
            val messages = PromptBuilder.questionAcrossSessions(excerpts, history, question)
            if (jobs != null && settings.settings.value.llmJobsInUse) {
                jobs.ask(questionId, messages, excerpts, semantic = matches != null)
                return
            }
            var failed = false
            chatClient.stream(messages)
                .onEach { token ->
                    accumulated.append(token)
                    if (pacer.due()) _state.update { it.copy(streaming = accumulated.toString()) }
                }
                .catch { failure ->
                    // Cancellation ("Stop") is not an error; anything
                    // else is shown, never rethrown, so the app survives.
                    if (failure is CancellationException) throw failure
                    Log.w(TAG, "askAcross: LLM request failed", failure)
                    failed = true
                    _state.update { it.copy(running = false, streaming = "", error = failure.toUserMessage()) }
                }
                .collect()

            val full = accumulated.toString()
            if (!failed && full.isNotEmpty()) {
                repository.addGlobalMessage(
                    role = MessageRole.ASSISTANT,
                    content = full,
                    citations = CitationParser.parse(full, excerpts),
                    excerptCount = excerpts.excerptCount,
                    sessionCount = excerpts.sessionCount,
                    semantic = matches != null
                )
            }
            _state.update { it.copy(running = false, streaming = "") }
        } catch (_: CancellationException) {
            _state.update { it.copy(running = false, streaming = "") }
        }
    }

    private fun FilterState.toSearchFilters() = SearchFilters(
        language = language,
        since = dateRange.since(clock(), zone),
        speaker = speaker,
        tagIds = setOfNotNull(tagId)
    )

    private fun GlobalChatMessageEntity.toMessage() = AskAcrossMessage(
        id = id,
        role = role,
        content = content,
        citations = GlobalChatCodec.decodeCitations(citations),
        excerptCount = excerptCount,
        sessionCount = sessionCount,
        semantic = this.semantic == true
    )
}
