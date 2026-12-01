import { randomUUID } from 'node:crypto';
import { and, eq, lt } from 'drizzle-orm';
import { llmJobs } from '@/db/schema';
import { db } from './db';
import { env } from './env';
import { HttpError } from './http';
import { chatStream, LlmError, type LlmMessage } from './llm-client';

/**
 * Chat completions the server runs on its own (#179). A device starts one,
 * follows its text as it comes, and, when the connection drops or the app
 * goes to the background, follows it again from where it got to: the model
 * is asked once, whatever happens to the requests. The answer streams from
 * memory while the job runs, and from `llm_jobs` once it is over.
 */

export type JobStatus = 'running' | 'done' | 'failed' | 'cancelled';

/** One line of a followed job: text from offset `from`, then how it ended. */
export type JobEvent = { text: string; from: number } | { done: true } | { error: string };

type Running = {
  owner: string;
  text: string;
  abort: AbortController;
  wake: Set<() => void>;
  ended?: { status: Exclude<JobStatus, 'running'>; error: string | null };
};

/** The jobs this process is running, by id. */
const running = new Map<string, Running>();

/** How often the text so far is saved while a job runs. */
const SAVE_EVERY_MS = 1000;

/** How long a finished job is kept for a device to fetch its answer. */
export const JOB_KEPT_MS = 24 * 60 * 60 * 1000;

/** How often finished jobs past [JOB_KEPT_MS] are deleted. */
const EXPIRE_EVERY_MS = 60 * 60 * 1000;

/** A job id: a UUID. */
const JOB_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

/** `value` as a job id, or a 404: an id that can't be one names no job. */
export function jobIdParam(value: string): string {
  if (!JOB_ID.test(value)) throw new HttpError(404, 'not_found');
  return value;
}

/**
 * The chat messages of a job request: an OpenAI-style body's `messages`,
 * each a system, user or assistant turn with text content. Anything else in
 * the body is the server's to decide (model, temperature), as for the web
 * app's own calls.
 */
export function jobMessages(body: Record<string, unknown>): LlmMessage[] {
  const { messages } = body;
  if (!Array.isArray(messages) || messages.length === 0) throw new HttpError(400, 'invalid_body');
  return messages.map((m) => {
    const { role, content } = (m ?? {}) as Record<string, unknown>;
    if ((role !== 'system' && role !== 'user' && role !== 'assistant') || typeof content !== 'string') {
      throw new HttpError(400, 'invalid_body');
    }
    return { role, content };
  });
}

/** A job's own failure, ending it as `failed` with this code (#180). */
export class JobError extends Error {
  constructor(readonly code: string) {
    super(code);
  }
}

export type JobOptions = {
  lowReasoning?: boolean;
  /**
   * Run once the answer is complete and before the job is marked done, as
   * when an answer is saved where it belongs (#180). Throwing a [JobError]
   * (or anything) ends the job as `failed` instead.
   */
  onDone?: (text: string) => Promise<void>;
};

/**
 * Start a job answering `messages` for `owner`, and return its id. It runs
 * until the model is done, it fails, or [cancelJob]: never because a request
 * went away. An owner with `LLM_JOBS_PER_OWNER` jobs running gets a 429.
 *
 * `messages` may be a function that works them out inside the job (#180),
 * as when picking excerpts takes a while: it gets the job's signal, and a
 * [JobError] it throws ends the job as `failed` with its code.
 */
export async function startJob(
  owner: string,
  messages: LlmMessage[] | ((signal: AbortSignal) => Promise<LlmMessage[]>),
  options: JobOptions = {},
): Promise<string> {
  let mine = 0;
  for (const job of running.values()) if (job.owner === owner) mine++;
  if (mine >= env().LLM_JOBS_PER_OWNER) throw new HttpError(429, 'too_many_jobs');

  const id = randomUUID();
  const job: Running = { owner, text: '', abort: new AbortController(), wake: new Set() };
  running.set(id, job);
  try {
    await db().insert(llmJobs).values({ id, owner, status: 'running' });
  } catch (err) {
    running.delete(id);
    throw err;
  }
  void run(id, job, messages, options);
  return id;
}

/** Whether job `id` of `owner`'s is running in this process. */
export const isRunning = (owner: string, id: string) => running.get(id)?.owner === owner;

async function run(id: string, job: Running, messages: LlmMessage[] | ((signal: AbortSignal) => Promise<LlmMessage[]>), options: JobOptions) {
  let ended: NonNullable<Running['ended']> = { status: 'done', error: null };
  let savedAt = Date.now();
  let saving: Promise<unknown> = Promise.resolve();
  try {
    const prompt = typeof messages === 'function' ? await messages(job.abort.signal) : messages;
    for await (const piece of chatStream(prompt, job.abort.signal, { lowReasoning: options.lowReasoning ?? false })) {
      job.text += piece;
      wake(job);
      if (Date.now() - savedAt >= SAVE_EVERY_MS) {
        savedAt = Date.now();
        const text = job.text;
        saving = saving
          .then(() => db().update(llmJobs).set({ text, updatedAt: new Date() }).where(eq(llmJobs.id, id)))
          .catch((err) => console.warn(`llm job ${id}: couldn't save its text so far`, err));
      }
    }
    if (!job.text.trim()) ended = { status: 'failed', error: 'empty_reply' };
    else if (options.onDone) {
      if (job.abort.signal.aborted) throw new Error('aborted');
      await options.onDone(job.text);
    }
  } catch (err) {
    if (job.abort.signal.aborted) {
      ended = { status: 'cancelled', error: null };
    } else if (err instanceof LlmError || err instanceof JobError) {
      ended = { status: 'failed', error: err.code };
    } else {
      console.error(`llm job ${id} failed`, err);
      ended = { status: 'failed', error: 'internal' };
    }
  }
  await saving;
  const now = new Date();
  try {
    await db()
      .update(llmJobs)
      .set({ status: ended.status, text: job.text, error: ended.error, updatedAt: now, finishedAt: now })
      .where(eq(llmJobs.id, id));
  } catch (err) {
    console.error(`llm job ${id}: couldn't save how it ended`, err);
  }
  job.ended = ended;
  running.delete(id);
  wake(job);
}

function wake(job: Running) {
  const waiting = [...job.wake];
  job.wake.clear();
  for (const resolve of waiting) resolve();
}

/** A 404 unless `id` is a job of `owner`'s, running or kept. */
export async function assertJob(owner: string, id: string): Promise<void> {
  const job = running.get(id);
  if (job) {
    if (job.owner !== owner) throw new HttpError(404, 'not_found');
    return;
  }
  const [row] = await db()
    .select({ id: llmJobs.id })
    .from(llmJobs)
    .where(and(eq(llmJobs.id, id), eq(llmJobs.owner, owner)))
    .limit(1);
  if (!row) throw new HttpError(404, 'not_found');
}

/**
 * The text of job `id` from offset `from`, as it comes, then how it ended:
 * `done`, or an `error` (`cancelled` for a cancelled job). Stops early,
 * without touching the job, when `signal` is aborted. Call [assertJob] first.
 */
export async function* followJob(owner: string, id: string, from: number, signal: AbortSignal): AsyncGenerator<JobEvent> {
  let sent = Math.max(0, Math.floor(from));
  const job = running.get(id);
  if (job && job.owner === owner) {
    for (;;) {
      if (job.text.length > sent) {
        // More may come while the reader takes this: send exactly this much.
        const text = job.text.slice(sent);
        const at = sent;
        sent += text.length;
        yield { text, from: at };
      }
      if (job.ended) {
        yield ending(job.ended.status, job.ended.error);
        return;
      }
      await new Promise<void>((resolve) => {
        job.wake.add(resolve);
        signal.addEventListener('abort', () => resolve(), { once: true });
      });
      if (signal.aborted) return;
    }
  }
  // Over, or never ours: the table has the whole answer.
  const [row] = await db()
    .select()
    .from(llmJobs)
    .where(and(eq(llmJobs.id, id), eq(llmJobs.owner, owner)))
    .limit(1);
  if (!row) {
    yield { error: 'not_found' };
    return;
  }
  if (row.text.length > sent) yield { text: row.text.slice(sent), from: sent };
  // Running in the table but not here: this process restarted under it.
  yield row.status === 'running' ? { error: 'interrupted' } : ending(row.status as JobStatus, row.error);
}

function ending(status: JobStatus, error: string | null): JobEvent {
  if (status === 'done') return { done: true };
  if (status === 'cancelled') return { error: 'cancelled' };
  return { error: error ?? 'internal' };
}

/**
 * Cancel job `id` when it is running (it ends as `cancelled`, kept like any
 * other), else forget it: a device that has saved an answer deletes its job.
 */
export async function cancelJob(owner: string, id: string): Promise<void> {
  const job = running.get(id);
  if (job) {
    if (job.owner !== owner) throw new HttpError(404, 'not_found');
    job.abort.abort();
    return;
  }
  const deleted = await db()
    .delete(llmJobs)
    .where(and(eq(llmJobs.id, id), eq(llmJobs.owner, owner)))
    .returning({ id: llmJobs.id });
  if (deleted.length === 0) throw new HttpError(404, 'not_found');
}

/** At start-up: jobs the last process was running end as `failed` (`interrupted`). */
export async function recoverJobs(now = new Date()): Promise<number> {
  const rows = await db()
    .update(llmJobs)
    .set({ status: 'failed', error: 'interrupted', updatedAt: now, finishedAt: now })
    .where(eq(llmJobs.status, 'running'))
    .returning({ id: llmJobs.id });
  return rows.length;
}

/** Delete jobs that finished more than [JOB_KEPT_MS] before `now`. */
export async function expireJobs(now = new Date()): Promise<number> {
  const rows = await db()
    .delete(llmJobs)
    .where(lt(llmJobs.finishedAt, new Date(now.getTime() - JOB_KEPT_MS)))
    .returning({ id: llmJobs.id });
  return rows.length;
}

/** Delete expired jobs every hour, for as long as the server runs. */
export function scheduleJobExpiry() {
  const timer = setInterval(() => {
    expireJobs().then(
      (n) => {
        if (n) console.log(`llm jobs: deleted ${n} expired job(s)`);
      },
      (err) => console.error('llm job expiry failed', err),
    );
  }, EXPIRE_EVERY_MS);
  timer.unref();
}

/** Wait until every running job has ended (tests only). */
export async function settleJobs(): Promise<void> {
  while (running.size > 0) {
    await Promise.all(
      [...running.values()].map(
        (job) =>
          new Promise<void>((resolve) => {
            if (job.ended) resolve();
            else job.wake.add(resolve);
          }),
      ),
    );
    await new Promise((resolve) => setImmediate(resolve));
  }
}
