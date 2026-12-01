package com.convoscribe.llm

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** [LlmJobClient] (issue #179) against a `MockWebServer` playing the sync server's job routes. */
class LlmJobClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: LlmJobClient
    private val pauses = mutableListOf<Long>()
    private var now = 0L

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = LlmJobClient(
            http = OkHttpClient(),
            config = { config("sync-key") },
            clock = { now },
            pause = { pauses += it }
        )
    }

    private fun config(key: String) =
        LlmConfig(baseUrl = server.url("/api/ai/v1/jobs").toString(), apiKey = key, model = "m")

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun ndjson(vararg lines: String, policy: SocketPolicy? = null) = MockResponse()
        .setHeader("Content-Type", "application/x-ndjson")
        .setBody(lines.joinToString("") { "$it\n" })
        .apply { policy?.let { socketPolicy = it } }

    @Test
    fun start_postsTheMessagesWithTheSyncKey_andReturnsTheJobsId() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202).setBody("""{"id":"job-1"}"""))

        val id = client.start(listOf(LlmMessage("system", "s"), LlmMessage("user", "q")))

        assertEquals("job-1", id)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/ai/v1/jobs/chat/completions", request.path)
        assertEquals("Bearer sync-key", request.getHeader("Authorization"))
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("m", body["model"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("system", "user"),
            body["messages"]!!.jsonArray.map {
                it.jsonObject["role"]!!.jsonPrimitive.content
            }
        )
    }

    @Test
    fun start_tooManyJobs_saysSoPlainly() {
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":"too_many_jobs"}"""))

        val e = assertThrows(LlmException::class.java) { runBlocking { client.start(listOf(LlmMessage("user", "q"))) } }

        assertEquals(429, e.httpCode)
        assertTrue(e.message!!.contains("already answering"))
    }

    @Test
    fun follow_emitsTheTextAsItComes_skippingKeepalives() = runBlocking {
        server.enqueue(
            ndjson("""{"text":"Hel","from":0}""", "", """{"text":"lo","from":3}""", """{"done":true}""")
        )

        assertEquals(listOf("Hel", "lo"), client.follow("job-1").toList())
        assertEquals("/api/ai/v1/jobs/job-1?from=0", server.takeRequest().path)
    }

    @Test
    fun follow_afterTheConnectionDrops_picksUpFromTheTextReceived() = runBlocking {
        // The first connection ends without saying how the job ended.
        server.enqueue(ndjson("""{"text":"Hello ","from":0}"""))
        server.enqueue(MockResponse().setResponseCode(502))
        // The server resends a little more than asked: only the new part counts.
        server.enqueue(ndjson("""{"text":"o world","from":4}""", """{"done":true}"""))

        assertEquals("Hello world", client.follow("job-1").toList().joinToString(""))
        assertEquals("/api/ai/v1/jobs/job-1?from=0", server.takeRequest().path)
        assertEquals("/api/ai/v1/jobs/job-1?from=6", server.takeRequest().path)
        assertEquals("/api/ai/v1/jobs/job-1?from=6", server.takeRequest().path)
        assertEquals(listOf(1_000L, 2_000L), pauses)
    }

    @Test
    fun follow_givesUp_afterHearingNothingForTooLong() {
        repeat(3) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)) }
        client = LlmJobClient(
            http = OkHttpClient(),
            config = { config("") },
            clock = { now },
            pause = { now += LlmJobClient.GIVE_UP_MS }
        )

        val e = assertThrows(LlmException::class.java) { runBlocking { client.follow("job-1").toList() } }

        assertTrue(e.message!!.contains("Lost the connection"))
    }

    @Test
    fun follow_aJobThatFailed_failsWithItsReason() {
        server.enqueue(ndjson("""{"text":"par","from":0}""", """{"error":"interrupted"}"""))

        val e = assertThrows(LlmException::class.java) { runBlocking { client.follow("job-1").toList() } }

        assertTrue(e.message!!.contains("restarted"))
    }

    @Test
    fun follow_aJobTheServerNoLongerHas_fails() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"not_found"}"""))

        val e = assertThrows(LlmException::class.java) { runBlocking { client.follow("job-1").toList() } }

        assertEquals(404, e.httpCode)
    }

    @Test
    fun cancel_deletesTheJob_andNeverFails() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))

        client.cancel("job-1")
        client.cancel("job-2")

        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/ai/v1/jobs/job-1", request.path)
    }
}
