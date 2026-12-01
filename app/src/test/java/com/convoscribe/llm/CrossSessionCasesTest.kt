package com.convoscribe.llm

import com.convoscribe.data.SearchText
import com.convoscribe.data.TranscriptLine
import com.convoscribe.llm.embedding.ScoredPassage
import com.convoscribe.llm.embedding.SemanticMatches
import com.convoscribe.llm.embedding.SemanticPassage
import com.convoscribe.llm.embedding.SemanticPassages
import com.convoscribe.llm.embedding.SemanticRanking
import java.io.File
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cases the sync server's port of ask across sessions is tested with
 * (#180, `server/src/lib/cross-session.ts`), so a question asked in the web
 * app picks the excerpts, sends the prompt and reads the citations a device
 * would. Sessions are named by string ids there; here each gets a number.
 */
class CrossSessionCasesTest {

    private val cases: JsonObject =
        Json.parseToJsonElement(File("../server/src/lib/cross-session.cases.json").readText()).jsonObject

    private fun JsonObject.str(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.strOrNull(name: String) = this[name]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content

    private fun group(name: String): List<JsonObject> = cases.getValue(name).jsonArray.map { it.jsonObject }

    private val sessionIds: List<String> = cases.getValue("sessions").jsonObject.keys.toList()
    private fun idOf(name: String): Long = sessionIds.indexOf(name) + 1L
    private fun nameOf(id: Long): String = sessionIds[(id - 1).toInt()]

    private fun source(name: String): SessionSource {
        val session = cases.getValue("sessions").jsonObject.getValue(name).jsonObject
        return SessionSource(
            id = idOf(name),
            title = session.str("title"),
            createdAt = session.getValue("createdAt").jsonPrimitive.long,
            language = session.str("language"),
            lines = session.getValue("lines").jsonArray.mapIndexed { i, element ->
                val line = element.jsonObject
                TranscriptLine(
                    startMs = line.getValue("startMs").jsonPrimitive.long,
                    speaker = line.strOrNull("speaker"),
                    text = line.str("text"),
                    id = i.toLong(),
                    endMs = line.getValue("endMs").jsonPrimitive.long
                )
            },
            summary = session.strOrNull("summary")
        )
    }

    @Test
    fun theFixtureHasCases() {
        assertTrue(
            group("select").size >= 5 && group("fusedScores").isNotEmpty() && group("questionTerms").isNotEmpty()
        )
    }

    @Test
    fun select() {
        for (case in group("select")) {
            val name = case.str("name")
            val semantic = case["semantic"]?.jsonObject?.let { byName ->
                SemanticMatches(
                    byName.entries.associate { (session, passages) ->
                        idOf(session) to passages.jsonArray.map {
                            val p = it.jsonObject
                            ScoredPassage(
                                p.getValue("firstLine").jsonPrimitive.int,
                                p.getValue("lastLine").jsonPrimitive.int,
                                p.getValue("cosine").jsonPrimitive.double
                            )
                        }
                    }
                )
            }
            val excerpts = CrossSessionRetriever.select(
                sources = case.getValue("sessions").jsonArray.map { source(it.jsonPrimitive.content) },
                question = case.str("question"),
                maxChars = case.getValue("maxChars").jsonPrimitive.int,
                previous = case.strOrNull("previous"),
                speaker = case.strOrNull("speaker"),
                zone = ZoneOffset.UTC,
                semantic = semantic
            )
            val expected = case.getValue("expected").jsonObject
            val expectedSessions = expected.getValue("sessions").jsonArray.map { it.jsonObject }
            assertEquals(name, expectedSessions.map { it.str("id") }, excerpts.sessions.map { nameOf(it.sessionId) })
            expectedSessions.zip(excerpts.sessions).forEach { (want, got) ->
                assertEquals(
                    name,
                    want.getValue("chunks").jsonArray.map {
                        val c = it.jsonObject
                        Triple(
                            c.getValue("firstLine").jsonPrimitive.int,
                            c.getValue("lastLine").jsonPrimitive.int,
                            c.str("text")
                        )
                    },
                    got.chunks.map { Triple(it.firstLine, it.lastLine, it.text) }
                )
            }
            assertEquals(name, expected.getValue("excerptCount").jsonPrimitive.int, excerpts.excerptCount)
            assertEquals(name, expected.getValue("sessionCount").jsonPrimitive.int, excerpts.sessionCount)
            val semanticSessions = expected.getValue("semanticSessions")
            if (semanticSessions !is JsonNull) {
                assertEquals(
                    name,
                    semanticSessions.jsonArray.map { it.jsonPrimitive.content },
                    semantic!!.sessions.map(::nameOf)
                )
            }

            val history = case["history"]?.jsonArray?.map {
                LlmMessage(it.jsonObject.str("role"), it.jsonObject.str("content"))
            }.orEmpty()
            val messages = PromptBuilder.questionAcrossSessions(excerpts, history, case.str("question"))
            assertEquals(
                name,
                expected.getValue(
                    "messages"
                ).jsonArray.map { LlmMessage(it.jsonObject.str("role"), it.jsonObject.str("content")) },
                messages
            )

            assertEquals(
                name,
                expected.getValue("citable").jsonArray.map { element ->
                    val s = element.jsonObject
                    CitableSession(
                        sessionId = idOf(s.str("syncId")),
                        title = s.str("title"),
                        date = s.str("date"),
                        lines = s.getValue("lines").jsonArray.map {
                            CitableLine(
                                it.jsonObject.getValue("line").jsonPrimitive.long,
                                it.jsonObject.getValue("startMs").jsonPrimitive.long
                            )
                        }
                    )
                },
                CitationParser.citable(excerpts)
            )
        }
    }

    @Test
    fun fusedScores() {
        for (case in group("fusedScores")) {
            val bm25 = case.getValue("bm25").jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()
            val cosine: Array<Double?> = case.getValue("cosine").jsonArray
                .map<_, Double?> { if (it is JsonNull) null else it.jsonPrimitive.double }
                .toTypedArray()
            val expected = case.getValue("expected").jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()
            assertArrayEquals(case.str("name"), expected, SemanticRanking.fusedScores(bm25, cosine), 1e-12)
        }
    }

    @Test
    fun citations() {
        val group = cases.getValue("citations").jsonObject
        val sessions = group.getValue("sessions").jsonArray.map { element ->
            val s = element.jsonObject
            CitableSession(
                sessionId = idOf(s.str("syncId")),
                title = s.str("title"),
                date = s.str("date"),
                lines = s.getValue("lines").jsonArray.map {
                    CitableLine(
                        it.jsonObject.getValue("line").jsonPrimitive.long,
                        it.jsonObject.getValue("startMs").jsonPrimitive.long
                    )
                }
            )
        }
        for (case in group.getValue("cases").jsonArray.map { it.jsonObject }) {
            val expected = case.getValue("expected").jsonArray.map { element ->
                val c = element.jsonObject
                Citation(
                    sessionId = idOf(c.str("syncId")),
                    title = c.str("title"),
                    date = c.str("date"),
                    segmentId = c["line"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.long,
                    atMs = c["atMs"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.long
                )
            }
            assertEquals(case.str("name"), expected, CitationParser.parse(case.str("answer"), sessions))
        }
    }

    @Test
    fun strip() {
        for (case in group("strip")) {
            assertEquals(case.str("answer"), case.str("expected"), CitationParser.strip(case.str("answer")))
        }
    }

    @Test
    fun questionTerms() {
        for (case in group("questionTerms")) {
            assertEquals(
                case.str("question"),
                case.getValue("expected").jsonArray.map { it.jsonPrimitive.content },
                SearchText.questionTerms(case.str("question"))
            )
        }
    }

    @Test
    fun passages() {
        for (case in group("passages")) {
            val lines = case.getValue("lines").jsonArray.mapIndexed { i, element ->
                val line = element.jsonObject
                TranscriptLine(
                    startMs = line.getValue("startMs").jsonPrimitive.long,
                    speaker = line.strOrNull("speaker"),
                    text = line.str("text"),
                    id = i.toLong(),
                    endMs = line.getValue("endMs").jsonPrimitive.long
                )
            }
            val passages = SemanticPassages.of(lines, case.strOrNull("summary"))
            val expected = case.getValue("expected").jsonObject
            assertEquals(
                case.str("name"),
                expected.getValue("passages").jsonArray.map {
                    val p = it.jsonObject
                    SemanticPassage(
                        p.getValue("firstLine").jsonPrimitive.int,
                        p.getValue("lastLine").jsonPrimitive.int,
                        p.str("text")
                    )
                },
                passages
            )
            assertEquals(case.str("name"), expected.str("hash"), SemanticPassages.hash(passages))
        }
    }
}
