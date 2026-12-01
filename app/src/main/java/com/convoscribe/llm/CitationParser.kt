package com.convoscribe.llm

import com.convoscribe.data.SearchText
import kotlinx.serialization.Serializable

/**
 * A place an answer across sessions cites (issue #49): the session,
 * the transcript line to open it at ([segmentId] and [atMs], `null`
 * when the cited time is not in the lines that were sent), and the
 * session's [title] and [date] as they were when the answer was
 * written, for a session deleted since.
 */
@Serializable
data class Citation(
    val sessionId: Long,
    val title: String,
    val date: String,
    val segmentId: Long? = null,
    val atMs: Long? = null
)

/**
 * A session sent with a cross-session question, as far as citing it
 * goes (issue #179): its [lines] are the transcript lines sent, in time
 * order. Saved with a question whose answer the sync server is still
 * writing, so the answer's citations can be read whenever it arrives.
 */
@Serializable
data class CitableSession(
    val sessionId: Long,
    val title: String,
    val date: String,
    val lines: List<CitableLine>
)

/** A transcript line sent with a cross-session question: its segment id and start. */
@Serializable
data class CitableLine(val id: Long, val startMs: Long)

/**
 * Reads the `(<title>, <date>, mm:ss)` citations [PromptBuilder.questionAcrossSessions]
 * asks for back out of an answer (issue #49), and matches each against
 * the excerpts that were actually sent. A citation of a session that
 * was not sent, or that cannot be told apart, is left out: the answer
 * keeps it as plain text.
 */
object CitationParser {

    /**
     * `(title, yyyy-MM-dd, [h:]mm:ss)` as the prompt asks, and the
     * heading's own form, which models copy (issue #180):
     * `(title — yyyy-MM-dd (lang), mm:ss)`. The title may hold commas;
     * the date may be followed by the language in brackets; and there
     * may be several times, each in square brackets or not, as the
     * excerpt lines write them. The sync server's port reads the same
     * (`server/src/lib/cross-session.ts`).
     */
    private val CITATION = Regex(
        "\\(([^()]+?)\\s*(?:,|[—–]|\\s-)\\s*(\\d{4}-\\d{2}-\\d{2})(?:\\s*\\([^()]{1,20}\\))?\\s*,\\s*" +
            "((?:\\[?(?:\\d{1,2}:)?\\d{1,2}:\\d{2}]?\\s*,\\s*)*\\[?(?:\\d{1,2}:)?\\d{1,2}:\\d{2}]?)\\s*\\)"
    )

    /** One time in a citation's list of times. */
    private val CITED_TIME = Regex("(?:\\d{1,2}:)?\\d{1,2}:\\d{2}")

    /** The citations in [answer], one per cited time, in the order first cited, without repeats. */
    fun parse(answer: String, excerpts: CrossExcerpts): List<Citation> = parse(answer, citable(excerpts))

    /**
     * As [parse] with the excerpts reduced to what citations need
     * ([citable]): what an answer that arrives later is matched against
     * (issue #179).
     */
    fun parse(answer: String, sessions: List<CitableSession>): List<Citation> =
        CITATION.findAll(answer).flatMap { match ->
            val (title, date, times) = match.destructured
            val session = session(sessions, title, date) ?: return@flatMap emptySequence()
            CITED_TIME.findAll(times).map { time ->
                val line = line(session, seconds(time.value))
                Citation(
                    sessionId = session.sessionId,
                    title = session.title,
                    date = session.date,
                    segmentId = line?.id,
                    atMs = line?.startMs
                )
            }
        }.distinct().toList()

    /** What [parse] needs of [excerpts]: each session, and the transcript lines sent of it in time order. */
    fun citable(excerpts: CrossExcerpts): List<CitableSession> = excerpts.sessions.map { session ->
        CitableSession(
            sessionId = session.sessionId,
            title = session.title,
            date = session.date,
            lines = session.chunks
                .filter { it.firstLine != CrossSessionRetriever.SUMMARY_LINE }
                .flatMap { session.lines.subList(it.firstLine, it.lastLine + 1) }
                .sortedBy { it.startMs }
                .map { CitableLine(it.id, it.startMs) }
        )
    }

    /** [answer] without its citations, for showing it on its own (issue #50). */
    fun strip(answer: String): String = CITATION.replace(answer, "")
        .replace(Regex("[ \\t]+([.,;:!?])"), "$1")
        .replace(Regex("[ \\t]{2,}"), " ")
        .trim()

    /**
     * The session cited as [title] on [date]: the one with that title
     * (ignoring case and accents), or the only one sent for that day.
     */
    private fun session(sessions: List<CitableSession>, title: String, date: String): CitableSession? {
        val sameDay = sessions.filter { it.date == date }
        val wanted = SearchText.fold(title.trim())
        return sameDay.firstOrNull { SearchText.fold(it.title.trim()) == wanted } ?: sameDay.singleOrNull()
    }

    /**
     * The transcript line sent for [session] that was being spoken at
     * [seconds]: the last one starting at or before it, else the first
     * one sent; `null` when only the summary was sent.
     */
    private fun line(session: CitableSession, seconds: Long): CitableLine? = session.lines
        .let { sent -> sent.lastOrNull { it.startMs / 1_000L <= seconds } ?: sent.firstOrNull() }

    /** `mm:ss` or `h:mm:ss` in seconds. */
    private fun seconds(time: String): Long = time.split(':').fold(0L) { total, part -> total * 60 + part.toLong() }
}
