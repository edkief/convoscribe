import { assertService } from '@/lib/access';
import { webAuthed } from '@/lib/http';
import { assertJob, cancelJob, followJob, jobIdParam, type JobEvent } from '@/lib/llm-jobs';
import { ndjsonResponse } from '@/lib/ndjson';

type Ctx = RouteContext<'/api/web/v1/ask/jobs/[id]'>;

/**
 * Follow the job answering a question across sessions (#180), as devices
 * follow theirs at /api/ai/v1/jobs: NDJSON `{"text", "from"}` from offset
 * `from`, then `{"done": true}` (the answer is in the history by then) or
 * `{"error": code}`. Leaving stops the stream, never the job.
 */
export async function GET(req: Request, ctx: Ctx) {
  return webAuthed(req, 'sync', async ({ owner }) => {
    await assertService(owner, 'llm');
    const id = jobIdParam((await ctx.params).id);
    await assertJob(owner, id);
    const from = Number(new URL(req.url).searchParams.get('from') ?? 0);
    return ndjsonResponse<JobEvent>(req, 'ask across job', async (send, signal) => {
      for await (const event of followJob(owner, id, Number.isFinite(from) ? from : 0, signal)) send(event);
    });
  });
}

/** Stop answering: the question stays, to be asked again. */
export async function DELETE(req: Request, ctx: Ctx) {
  return webAuthed(req, 'sync', async ({ owner }) => {
    await cancelJob(owner, jobIdParam((await ctx.params).id));
    return new Response(null, { status: 204 });
  });
}
