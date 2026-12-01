import { upstreamOf, wantsLowReasoning } from '@/lib/ai-proxy';
import { authed, HttpError, jsonBody } from '@/lib/http';
import { jobMessages, startJob } from '@/lib/llm-jobs';

/** The largest job request taken: far more than a prompt the app builds. */
const BODY_LIMIT = 2 * 1024 * 1024;

/**
 * Start a chat completion as a job (#179), for an answer that may take
 * longer than a connection lasts. The body is an OpenAI-style chat request,
 * of which only `messages` counts; the server's model answers it as it
 * answers the web app. A request marked for little reasoning (#136) gets
 * it. Answers `202 {"id": "…"}`; follow it at `/api/ai/v1/jobs/{id}`.
 */
export async function POST(req: Request) {
  return authed(req, 'llm', async (owner) => {
    if (!upstreamOf('llm')) throw new HttpError(404, 'not_offered');
    const messages = jobMessages(await jsonBody(req, BODY_LIMIT));
    const id = await startJob(owner, messages, { lowReasoning: wantsLowReasoning(req) });
    return Response.json({ id }, { status: 202, headers: { 'cache-control': 'no-store' } });
  });
}
