package com.convoscribe.llm

import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Language-model calls the sync server runs as jobs (issue #179): an
 * answer that takes minutes is asked once and survives the connection
 * dropping, the app going to the background, and the screen that asked
 * being left. [start] asks, [follow] streams the answer and picks it up
 * again after a dropped connection, [cancel] stops a running job or
 * forgets a finished one.
 */
interface LlmJobs {
    /** Start answering [messages]; the job's id. */
    suspend fun start(messages: List<LlmMessage>): String

    /** The answer of job [id] in pieces, as [ChatClient.stream] gives them; fails with [LlmException]. */
    fun follow(id: String): Flow<String>

    /** Stop job [id] if it runs, else forget it. Never fails: the server forgets it a day later anyway. */
    suspend fun cancel(id: String)
}

/**
 * [LlmJobs] at the sync server's `/api/ai/v1/jobs` (issue #179), read
 * from [config] ([com.convoscribe.settings.SettingsRepository.llmJobsConfig])
 * on every call. [follow] reconnects after a failure, waiting 1, 2, 4…
 * up to [MAX_BACKOFF_MS] between tries, from the text already received;
 * it gives up once nothing has been heard for [GIVE_UP_MS].
 */
class LlmJobClient(
    private val http: OkHttpClient,
    private val config: () -> LlmConfig,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) }
) : LlmJobs {

    override suspend fun start(messages: List<LlmMessage>): String = withContext(Dispatchers.IO) {
        val cfg = config()
        val url = cfg.baseUrl.trimEnd('/') + "/chat/completions"
        val body = buildJsonObject {
            put("model", cfg.model)
            put(
                "messages",
                buildJsonArray {
                    messages.forEach { msg ->
                        add(
                            buildJsonObject {
                                put("role", msg.role)
                                put("content", msg.content)
                            }
                        )
                    }
                }
            )
        }.toString()
        val request = request(cfg, url).post(body.toRequestBody(JSON_MEDIA_TYPE)).build()
        try {
            http.newCall(request).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw LlmException(startFailure(resp.code, text, url), httpCode = resp.code)
                parseObject(text)?.get("id")?.jsonPrimitive?.contentOrNull
                    ?: throw LlmException("Unexpected answer from $url: ${text.take(200)}", httpCode = resp.code)
            }
        } catch (e: IOException) {
            throw LlmException("Network error calling $url: ${describeFailure(e)}", cause = e)
        }
    }

    override fun follow(id: String): Flow<String> = channelFlow {
        var received = 0
        var heardAt = clock()
        var backoff = FIRST_BACKOFF_MS
        while (true) {
            val outcome = read(id, received) { line ->
                heardAt = clock()
                if (line.isEmpty()) return@read null
                val event = parseObject(line) ?: return@read null
                event["text"]?.jsonPrimitive?.contentOrNull?.let { text ->
                    val from = event["from"]?.jsonPrimitive?.intOrNull ?: received
                    // Only the part not received yet, whatever the server resent.
                    val skip = received - from
                    if (skip in 0 until text.length) {
                        val piece = text.substring(skip)
                        received += piece.length
                        backoff = FIRST_BACKOFF_MS
                        trySendBlocking(piece)
                    }
                    return@read null
                }
                if (event["done"]?.jsonPrimitive?.contentOrNull == "true") return@read Outcome.Done
                event["error"]?.jsonPrimitive?.contentOrNull?.let { return@read Outcome.Failed(failure(it)) }
                null
            }
            when (outcome) {
                Outcome.Done -> return@channelFlow
                is Outcome.Failed -> throw outcome.error
                Outcome.Retry -> {
                    if (clock() - heardAt >= GIVE_UP_MS) {
                        throw LlmException("Lost the connection to the sync server while it was answering")
                    }
                    pause(backoff)
                    backoff = minOf(backoff * 2, MAX_BACKOFF_MS)
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun cancel(id: String) {
        withContext(Dispatchers.IO) {
            val cfg = config()
            val request = request(cfg, cfg.baseUrl.trimEnd('/') + "/" + id).delete().build()
            try {
                http.newCall(request).execute().close()
            } catch (_: IOException) {
                // Forgotten by the server a day after it ends.
            }
        }
    }

    private sealed interface Outcome {
        data object Done : Outcome
        data object Retry : Outcome
        data class Failed(val error: LlmException) : Outcome
    }

    /**
     * Read job [id] from offset [from], handing each line to [onLine]
     * until it returns an outcome. A connection that fails or ends
     * early is [Outcome.Retry]; a job the server doesn't know, or a
     * refusal, is [Outcome.Failed]. Cancelling the caller cancels the
     * call.
     */
    private suspend fun read(id: String, from: Int, onLine: (String) -> Outcome?): Outcome {
        val cfg = config()
        val url = cfg.baseUrl.trimEnd('/') + "/" + id + "?from=" + from
        val call = http.newCall(request(cfg, url).header("Accept", "application/x-ndjson").get().build())
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resume(Outcome.Retry)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        val outcome = response.use { resp -> lines(resp, url, onLine) }
                        if (cont.isActive) cont.resume(outcome)
                    }
                }
            )
        }
    }

    private fun lines(resp: Response, url: String, onLine: (String) -> Outcome?): Outcome {
        when {
            resp.code == 404 -> return Outcome.Failed(
                LlmException("The sync server no longer has this answer", httpCode = 404)
            )
            resp.code in 400..499 && resp.code != 408 && resp.code != 429 -> return Outcome.Failed(
                LlmException(
                    "HTTP ${resp.code} from $url: ${resp.body?.string().orEmpty().take(300)}",
                    httpCode = resp.code
                )
            )
            !resp.isSuccessful -> return Outcome.Retry
        }
        val source = resp.body?.source() ?: return Outcome.Retry
        try {
            while (true) {
                val line = source.readUtf8Line() ?: return Outcome.Retry
                // A blank line is a keepalive: the server is still there.
                onLine(line.trim())?.let { return it }
            }
        } catch (_: IOException) {
            return Outcome.Retry
        }
    }

    private fun request(cfg: LlmConfig, url: String): Request.Builder = Request.Builder()
        .url(url)
        .apply {
            if (cfg.apiKey.isNotBlank()) header("Authorization", "Bearer ${cfg.apiKey}")
            cfg.headers.forEach { (name, value) -> header(name, value) }
        }

    private fun parseObject(text: String): JsonObject? = try {
        Json.parseToJsonElement(text).jsonObject
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun startFailure(code: Int, text: String, url: String): String =
        when (parseObject(text)?.get("error")?.jsonPrimitive?.contentOrNull) {
            "too_many_jobs" -> "The sync server is already answering other questions of yours; try again shortly"
            else -> "HTTP $code from $url: ${text.take(300)}"
        }

    /** The message for a job that ended with error [code]. */
    private fun failure(code: String): LlmException = LlmException(
        when (code) {
            "cancelled" -> "The answer was stopped"
            "interrupted" -> "The sync server restarted before the answer was done"
            "empty_reply" -> "The language model gave no answer"
            "upstream_unreachable" -> "The sync server couldn't reach its language model"
            "upstream_rejected" -> "The sync server's language model refused the request"
            else -> "The sync server's language model failed ($code)"
        }
    )

    companion object {
        const val FIRST_BACKOFF_MS: Long = 1_000L
        const val MAX_BACKOFF_MS: Long = 30_000L
        const val GIVE_UP_MS: Long = 10 * 60 * 1_000L

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
