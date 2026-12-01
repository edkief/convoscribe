import { authed } from '@/lib/http';
import { assertJob, cancelJob, followJob, jobIdParam, type JobEvent } from '@/lib/llm-jobs';
import { ndjsonResponse } from '@/lib/ndjson';

type Ctx = RouteContext<'/api/ai/v1/jobs/[id]'>;

/**
 * Follow a language-model job (#179) as NDJSON: `{"text", "from"}` with the
 * text from offset `from` (the `from` query, 0 by default) as it comes, then
 * `{"done": true}` or `{"error": code}`, where `cancelled` and `interrupted`
 * (the server restarted under it) are codes too. Going away stops the
 * stream, never the job: follow it again from the text already read.
 */
export async function GET(req: Request, ctx: Ctx) {
  return authed(req, 'llm', async (owner) => {
    const id = jobIdParam((await ctx.params).id);
    await assertJob(owner, id);
    const from = Number(new URL(req.url).searchParams.get('from') ?? 0);
    return ndjsonResponse<JobEvent>(req, 'llm job', async (send, signal) => {
      for await (const event of followJob(owner, id, Number.isFinite(from) ? from : 0, signal)) send(event);
    });
  });
}

/** Cancel a running job, or forget a finished one once its answer is saved. */
export async function DELETE(req: Request, ctx: Ctx) {
  return authed(req, 'llm', async (owner) => {
    await cancelJob(owner, jobIdParam((await ctx.params).id));
    return new Response(null, { status: 204 });
  });
}
