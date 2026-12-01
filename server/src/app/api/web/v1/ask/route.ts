import { assertService } from '@/lib/access';
import { upstreamOf } from '@/lib/ai-proxy';
import { ask, clearHistory, filtersOf, history, QUESTION_MAX } from '@/lib/ask-across';
import { validZone } from '@/lib/format';
import { HttpError, jsonBody, webAuthed } from '@/lib/http';

const NO_STORE = { 'cache-control': 'no-store' };

/**
 * The signed-in user's questions across sessions and their answers (#180),
 * oldest first, and `pending`: the job still answering the last question,
 * `{ questionId, jobId }`, to follow at `/api/web/v1/ask/jobs/<jobId>`.
 */
export async function GET(req: Request) {
  return webAuthed(req, 'sync', async ({ owner }) => Response.json(await history(owner), { headers: NO_STORE }));
}

/**
 * Ask a question across the user's sessions (#180). The JSON body is
 * `{ "question": "…", "filters": { language, range, speaker, tag }, "zone": "Europe/Paris" }`,
 * or `{ "retry": true, "zone": … }` to ask the last question again. Answers
 * `202 { questionId, jobId }`: the question is saved, and a language-model
 * job (#179) picks the excerpts, answers, and saves the answer with its
 * citations, whether or not anyone follows it. `409 busy` while the last
 * question is still being answered.
 */
export async function POST(req: Request) {
  return webAuthed(req, 'sync', async ({ owner }) => {
    const body = await jsonBody(req, 32 * 1024);
    if (!upstreamOf('llm')) throw new HttpError(404, 'not_offered');
    await assertService(owner, 'llm');
    const zone = validZone(typeof body.zone === 'string' ? body.zone : undefined);
    let started;
    if (body.retry === true) {
      started = await ask(owner, { retry: true, zone });
    } else {
      const question = typeof body.question === 'string' ? body.question.trim().slice(0, QUESTION_MAX).trim() : '';
      if (!question) throw new HttpError(400, 'invalid_body');
      started = await ask(owner, { question, filters: filtersOf(body.filters), zone });
    }
    return Response.json(started, { status: 202, headers: NO_STORE });
  });
}

/** Forget every question and answer, cancelling one being answered. */
export async function DELETE(req: Request) {
  return webAuthed(req, 'sync', async ({ owner }) => {
    await clearHistory(owner);
    return new Response(null, { status: 204 });
  });
}
