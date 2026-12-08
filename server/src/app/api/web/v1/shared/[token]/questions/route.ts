import { assertService } from '@/lib/access';
import { upstreamOf } from '@/lib/ai-proxy';
import { answerQuestion, QUESTION_MAX, questionSource } from '@/lib/ask';
import { getDocumentMeta, readManifest } from '@/lib/documents';
import { env } from '@/lib/env';
import { HttpError, jsonBody, webAuthed } from '@/lib/http';
import { chatStream } from '@/lib/llm-client';
import { ndjsonResponse, throttled } from '@/lib/ndjson';
import { sharedFor } from '@/lib/share-routes';
import { saveViewerQa, viewerHistory, viewerQa } from '@/lib/share-questions';

type Ctx = RouteContext<'/api/web/v1/shared/[token]/questions'>;

/** How often the answer written so far is sent while it streams in. */
const TEXT_EVERY_MS = 100;

/** One line of the answer's stream. */
type Event = { text: string } | { done: true } | { error: string };

/**
 * A viewer asks the server's language model about a shared session (#196),
 * when the link allows it. It is answered as the owner's questions are
 * (#118), with the viewer's own earlier rounds as the conversation, and saved
 * for that viewer alone, never into the session. The JSON body is
 * `{ "question": "…" }`; the answer is NDJSON: `text` with the answer so far,
 * then `done` once saved, or `error`. Closing the request saves nothing. The
 * owner asks on their own page, so is answered `404`.
 */
export async function POST(req: Request, ctx: Ctx) {
  return webAuthed(req, null, async ({ owner: viewer }) => {
    const share = await sharedFor((await ctx.params).token);
    if (share.owner === viewer) throw new HttpError(404, 'not_found');
    if (!share.allowQuestions) throw new HttpError(403, 'questions_not_allowed');
    const body = await jsonBody(req, 32 * 1024);
    const question = typeof body.question === 'string' ? body.question.trim().slice(0, QUESTION_MAX).trim() : '';
    if (!question) throw new HttpError(400, 'invalid_body');
    if (!upstreamOf('llm')) throw new HttpError(404, 'not_offered');
    await assertService(viewer, 'llm');

    const meta = await getDocumentMeta(share.owner, 'session', share.syncId);
    if (!meta || meta.deleted || !meta.manifestHash) throw new HttpError(404, 'not_found');
    let manifest: Record<string, unknown> = {};
    try {
      const parsed: unknown = JSON.parse(Buffer.from(await readManifest(share.owner, 'session', share.syncId, meta.manifestHash)).toString('utf8'));
      if (parsed && typeof parsed === 'object') manifest = parsed as Record<string, unknown>;
    } catch {
      // A stored manifest was valid JSON when pushed; an unreadable one has no transcript to ask about.
    }
    const { lines } = questionSource(manifest);
    if (lines.length === 0) throw new HttpError(422, 'empty_transcript');
    const history = viewerHistory(await viewerQa(share.id, viewer));
    const askedAt = new Date();

    return ndjsonResponse<Event>(req, 'shared question', async (send, signal) => {
      const text = throttled((answer) => send({ text: answer }), TEXT_EVERY_MS);
      const { answer, excerpts } = await answerQuestion({
        lines,
        history,
        question,
        maxChars: env().LLM_MAX_TRANSCRIPT_CHARS,
        chat: chatStream,
        signal,
        onText: text.text,
      });
      if (signal.aborted) return;
      text.flush();
      if (!answer.trim()) {
        send({ error: 'empty_reply' });
        return;
      }
      await saveViewerQa(share.id, viewer, { question, answer, askedAt, excerpts });
      send({ done: true });
    });
  });
}
