package com.convoscribe.ui.ask

import android.util.Log
import com.convoscribe.TAG
import com.convoscribe.data.GlobalChatCodec
import com.convoscribe.data.GlobalChatMessageEntity
import com.convoscribe.data.MessageRole
import com.convoscribe.data.PendingAnswer
import com.convoscribe.data.SessionRepository
import com.convoscribe.llm.CitationParser
import com.convoscribe.llm.CrossExcerpts
import com.convoscribe.llm.LlmJobs
import com.convoscribe.llm.LlmMessage
import com.convoscribe.llm.toUserMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Where an *Ask across sessions* answer stands while the sync server
 * writes it: [questionId] is the question being answered (`null` when
 * none is), [streaming] the answer so far, [error] why the last one
 * failed.
 */
data class AskAcrossJobState(
    val questionId: Long? = null,
    val streaming: String = "",
    val error: String? = null
)

/**
 * Answers *Ask across sessions* questions as jobs on the sync server
 * (issue #179), for the whole app rather than one screen: leaving the
 * screen, the app going to the background or the connection dropping
 * doesn't stop an answer. The question is marked with its job
 * ([PendingAnswer]) as soon as the job starts, so [resume] picks the
 * answer up again even after the app was closed. Once it arrives it is
 * saved with its citations and the job is forgotten; a failure clears
 * the mark and shows in [state], so the question can be retried.
 */
class AskAcrossJobs(
    private val repository: SessionRepository,
    private val jobs: LlmJobs,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(AskAcrossJobState())
    val state: StateFlow<AskAcrossJobState> = _state.asStateFlow()

    private val lock = Any()
    private var running: Job? = null
    private var runningJobId: String? = null

    /** Whether an answer is being written. */
    val busy: Boolean get() = synchronized(lock) { running?.isActive == true }

    /**
     * Ask the sync server to answer question [questionId] with
     * [messages], built from [excerpts]; [semantic] says whether they
     * were matched by meaning too. No-op while another answer runs.
     */
    fun ask(questionId: Long, messages: List<LlmMessage>, excerpts: CrossExcerpts, semantic: Boolean) {
        launch(questionId) {
            val jobId = jobs.start(messages)
            synchronized(lock) { runningJobId = jobId }
            val pending = PendingAnswer(
                jobId = jobId,
                sessions = CitationParser.citable(excerpts),
                excerptCount = excerpts.excerptCount,
                sessionCount = excerpts.sessionCount,
                semantic = semantic
            )
            repository.setGlobalPending(questionId, pending)
            follow(questionId, pending)
        }
    }

    /**
     * Pick up the answer of the latest question in [history] still
     * waiting on the sync server, unless one is already being followed.
     */
    fun resume(history: List<GlobalChatMessageEntity>) {
        if (busy) return
        val row = history.lastOrNull { it.pendingAnswer != null } ?: return
        val pending = GlobalChatCodec.decodePending(row.pendingAnswer)
        if (pending == null) {
            scope.launch { repository.setGlobalPending(row.id, null) }
            return
        }
        launch(row.id) {
            synchronized(lock) { runningJobId = pending.jobId }
            follow(row.id, pending)
        }
    }

    /** Stop the answer being written, if any; its question stays, to be retried. */
    fun cancel() {
        val (job, jobId, questionId) = synchronized(lock) {
            Triple(running, runningJobId, _state.value.questionId).also {
                running = null
                runningJobId = null
            }
        }
        job?.cancel()
        _state.value = AskAcrossJobState()
        scope.launch {
            questionId?.let { repository.setGlobalPending(it, null) }
            jobId?.let { jobs.cancel(it) }
        }
    }

    private fun launch(questionId: Long, block: suspend () -> Unit) {
        synchronized(lock) {
            if (running?.isActive == true) return
            _state.value = AskAcrossJobState(questionId = questionId)
            running = scope.launch {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "askAcross: answer from the sync server failed", e)
                    val jobId = synchronized(lock) { runningJobId }
                    withContext(NonCancellable) {
                        repository.setGlobalPending(questionId, null)
                        jobId?.let { jobs.cancel(it) }
                    }
                    _state.value = AskAcrossJobState(error = e.toUserMessage())
                }
            }
        }
    }

    private suspend fun follow(questionId: Long, pending: PendingAnswer) {
        val answer = StringBuilder()
        jobs.follow(pending.jobId).collect { piece ->
            answer.append(piece)
            _state.value = AskAcrossJobState(questionId = questionId, streaming = answer.toString())
        }
        val full = answer.toString()
        withContext(NonCancellable) {
            if (full.isNotEmpty()) {
                repository.addGlobalMessage(
                    role = MessageRole.ASSISTANT,
                    content = full,
                    citations = CitationParser.parse(full, pending.sessions),
                    excerptCount = pending.excerptCount,
                    sessionCount = pending.sessionCount,
                    semantic = pending.semantic
                )
            }
            repository.setGlobalPending(questionId, null)
            jobs.cancel(pending.jobId)
        }
        _state.value = AskAcrossJobState()
    }
}
