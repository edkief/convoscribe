package com.convoscribe.llm

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** [JobChatClient] and [JobRoutingChatClient] (issue #179). */
class JobChatClientTest {

    private class FakeJobs(private val pieces: List<String>) : LlmJobs {
        val started = mutableListOf<List<LlmMessage>>()
        val cancelled = mutableListOf<String>()

        override suspend fun start(messages: List<LlmMessage>): String {
            started += messages
            return "job-${started.size}"
        }

        override fun follow(id: String): Flow<String> = flow { pieces.forEach { emit(it) } }

        override suspend fun cancel(id: String) {
            cancelled += id
        }
    }

    private object Direct : ChatClient {
        override fun stream(messages: List<LlmMessage>): Flow<String> = flowOf("direct")
        override suspend fun listModels(): List<String> = listOf("m")
    }

    private val question = listOf(LlmMessage("user", "q"))

    @Test
    fun streamsTheJobsAnswer_thenForgetsTheJob() = runTest {
        val jobs = FakeJobs(listOf("a", "b"))
        val client = JobChatClient(jobs, Direct, backgroundScope)

        assertEquals(listOf("a", "b"), client.stream(question).toList())
        testScheduler.runCurrent()

        assertEquals(listOf(question), jobs.started)
        assertEquals(listOf("job-1"), jobs.cancelled)
    }

    @Test
    fun aCollectorThatStopsEarly_cancelsTheJob() = runTest {
        val jobs = FakeJobs(listOf("a", "b", "c"))
        val client = JobChatClient(jobs, Direct, backgroundScope)

        assertEquals("a", client.stream(question).first())
        testScheduler.runCurrent()

        assertEquals(listOf("job-1"), jobs.cancelled)
    }

    @Test
    fun routing_usesJobsOnlyWhileTheServerRunsThem() = runTest {
        val jobs = FakeJobs(listOf("job"))
        var useJobs = false
        val client = JobRoutingChatClient(Direct, JobChatClient(jobs, Direct, backgroundScope)) { useJobs }

        assertEquals(listOf("direct"), client.stream(question).toList())
        useJobs = true
        assertEquals(listOf("job"), client.stream(question).toList())
        assertEquals(listOf("m"), client.listModels())
    }
}
