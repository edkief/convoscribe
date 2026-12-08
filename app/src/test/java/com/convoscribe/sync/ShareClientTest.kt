package com.convoscribe.sync

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * [SyncClient]'s share links (issues #195, #197) against a fake server:
 * the requests sent, and what each answer becomes.
 */
class ShareClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: SyncClient

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        client = SyncClient(OkHttpClient(), server.url("/").toString(), "key")
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun json(code: Int, body: String) =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private val link = """
        {"id":"0b5c4f7e-0000-4000-8000-000000000001","syncId":"s1","title":"Stand-up",
         "url":"https://sync.example.com/s/abc","includeAudio":false,"allowQuestions":true,
         "createdAt":1765000000000,"viewers":2,"available":true,"extra":"ignored"}
    """.trimIndent()

    @Test
    fun `sharing is offered when config says so, and not by an older server`() = runBlocking {
        server.enqueue(json(200, """{"llm":null,"sharing":true}"""))
        assertTrue(client.sharingOffered())
        server.enqueue(json(200, """{"llm":null}"""))
        assertFalse(client.sharingOffered())
        server.enqueue(json(404, """{"error":"not_found"}"""))
        assertFalse(client.sharingOffered())
        val request = server.takeRequest()
        assertEquals("/api/sync/v1/config", request.path)
        assertEquals("Bearer key", request.getHeader("Authorization"))
    }

    @Test
    fun `lists a session's links`() = runBlocking {
        server.enqueue(json(200, """{"shares":[$link]}"""))
        val links = client.shares("s1")
        assertEquals("/api/sync/v1/shares?syncId=s1", server.takeRequest().path)
        assertEquals(1, links.size)
        assertEquals("https://sync.example.com/s/abc", links[0].url)
        assertFalse(links[0].includeAudio)
        assertTrue(links[0].allowQuestions)
        assertEquals(2, links[0].viewers)
    }

    @Test
    fun `makes a link with the options chosen`() = runBlocking {
        server.enqueue(json(201, link))
        val made = client.createShare("s1", includeAudio = false, allowQuestions = true)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/sync/v1/shares", request.path)
        assertEquals("""{"syncId":"s1","includeAudio":false,"allowQuestions":true}""", request.body.readUtf8())
        assertEquals("s1", made.syncId)
    }

    @Test
    fun `a session the server doesn't have is a 404`() = runBlocking {
        server.enqueue(json(404, """{"error":"not_found"}"""))
        try {
            client.createShare("s1", includeAudio = true, allowQuestions = false)
            fail("expected a SyncException")
        } catch (e: SyncException) {
            assertEquals(404, e.code)
        }
    }

    @Test
    fun `revokes a link, and one already gone is no error`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        client.revokeShare("abc")
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/sync/v1/shares/abc", request.path)
        server.enqueue(json(404, """{"error":"not_found"}"""))
        client.revokeShare("abc")
        server.enqueue(json(500, """{"error":"boom"}"""))
        val failed = runCatching { client.revokeShare("abc") }.exceptionOrNull() as? SyncException
        assertEquals(500, failed?.code)
        assertNull(failed?.cause)
    }
}
