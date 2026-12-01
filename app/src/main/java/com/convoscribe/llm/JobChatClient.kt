package com.convoscribe.llm

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/**
 * A [ChatClient] whose answers run as jobs on the sync server (issue
 * #179): the same stream of pieces as [OpenAiChatClient.stream], but a
 * dropped connection or a stretch in the background only pauses it.
 * When the collector stops, or the answer ends, the job is cancelled or
 * forgotten in [scope], so nothing waits on that.
 */
class JobChatClient(
    private val jobs: LlmJobs,
    private val models: ChatClient,
    private val scope: CoroutineScope
) : ChatClient {

    override fun stream(messages: List<LlmMessage>): Flow<String> = flow {
        val id = jobs.start(messages)
        try {
            emitAll(jobs.follow(id))
        } finally {
            scope.launch { jobs.cancel(id) }
        }
    }

    override suspend fun listModels(): List<String> = models.listModels()
}

/**
 * [jobs] while [useJobs] says the sync server runs them (issue #179),
 * else [direct]; asked on every call, so a settings change applies to
 * the next answer.
 */
class JobRoutingChatClient(
    private val direct: ChatClient,
    private val jobs: ChatClient,
    private val useJobs: () -> Boolean
) : ChatClient {
    override fun stream(messages: List<LlmMessage>): Flow<String> =
        if (useJobs()) jobs.stream(messages) else direct.stream(messages)

    override suspend fun listModels(): List<String> = direct.listModels()
}
