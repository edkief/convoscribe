import type { ServerResponse } from 'node:http';
import { eq } from 'drizzle-orm';
import { describe, expect, it } from 'vitest';
import { POST as start } from '@/app/api/ai/v1/jobs/chat/completions/route';
import { DELETE as remove, GET as follow } from '@/app/api/ai/v1/jobs/[id]/route';
import { llmJobs } from '@/db/schema';
import { db } from '@/lib/db';
import { stubServerEnv } from '@/test/env';
import { ctx, request, setupSyncServer } from '@/test/http';
import { answer, events, fakeLlm, firstEvent, type Reply } from '@/test/llm-upstream';
import { expireJobs, JOB_KEPT_MS, JobError, recoverJobs, settleJobs, startJob as startLibJob } from './llm-jobs';

setupSyncServer();
const llm = fakeLlm(answer('The answer is 42.'), { LLM_JOBS_PER_OWNER: '2' });

const MESSAGES = [{ role: 'user', content: 'What is the answer?' }];

/** A reply that streams `pieces` one at a time, each when `next()` is called; `closed` is set if the server hangs up. */
function gated(pieces: string[]) {
  const state = { closed: false, next: () => {}, started: Promise.resolve() };
  let started!: () => void;
  state.started = new Promise<void>((resolve) => (started = resolve));
  const reply: Reply = (_messages, res: ServerResponse) => {
    res.writeHead(200, { 'content-type': 'text/event-stream' });
    res.on('close', () => (state.closed = true));
    let i = 0;
    state.next = () => {
      if (i < pieces.length) res.write(`data: ${JSON.stringify({ choices: [{ delta: { content: pieces[i++] } }] })}\n\n`);
      else res.end('data: [DONE]\n\n');
    };
    started();
  };
  return { state, reply };
}

async function startJob(body: unknown = { model: 'x', stream: true, messages: MESSAGES }, headers: Record<string, string> = {}) {
  return start(
    request('/api/ai/v1/jobs/chat/completions', {
      method: 'POST',
      headers: { 'content-type': 'application/json', ...headers },
      body: JSON.stringify(body),
    }),
  );
}

async function newJob(): Promise<string> {
  const res = await startJob();
  expect(res.status).toBe(202);
  return ((await res.json()) as { id: string }).id;
}

const get = (id: string, query = '', init: { signal?: AbortSignal; headers?: Record<string, string> } = {}) =>
  follow(request(`/api/ai/v1/jobs/${id}${query}`, init), ctx({ id }));

const del = (id: string) => remove(request(`/api/ai/v1/jobs/${id}`, { method: 'DELETE' }), ctx({ id }));

const rowOf = async (id: string) => (await db().select().from(llmJobs).where(eq(llmJobs.id, id)))[0];

const wait = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

describe('language-model jobs (#179)', () => {
  it('runs a chat completion and streams its text, then saves it', async () => {
    const id = await newJob();
    const followed = await events(await get(id));
    expect(followed.filter((e) => 'text' in e).map((e) => e.text).join('')).toBe('The answer is 42.');
    expect(followed.at(-1)).toEqual({ done: true });
    await settleJobs();
    expect(await rowOf(id)).toMatchObject({ status: 'done', text: 'The answer is 42.', error: null });
    expect(llm.calls).toEqual([MESSAGES]);
    expect(llm.bodies[0]).toMatchObject({ model: 'm', stream: true });
  });

  it('streams text as it comes, and keeps running when the reader goes away', async () => {
    const { state, reply } = gated(['one ', 'two ', 'three']);
    llm.reply = reply;
    const id = await newJob();
    await state.started;

    const abort = new AbortController();
    const reader = (await get(id, '', { signal: abort.signal })).body!.getReader();
    state.next();
    expect(await firstEvent(reader)).toEqual({ text: 'one ', from: 0 });
    abort.abort();
    await reader.cancel();

    state.next();
    state.next();
    state.next();
    await settleJobs();
    expect(state.closed).toBe(true);
    expect(await rowOf(id)).toMatchObject({ status: 'done', text: 'one two three' });
  });

  it('follows from an offset, live and once finished', async () => {
    const { state, reply } = gated(['abc', 'def']);
    llm.reply = reply;
    const id = await newJob();
    await state.started;
    state.next();
    await wait(50);
    const live = get(id, '?from=2');
    state.next();
    state.next();
    const fromLive = await events(await live);
    expect(fromLive.filter((e) => 'text' in e).map((e) => e.text).join('')).toBe('cdef');
    expect(fromLive[0]).toEqual({ text: 'c', from: 2 });

    await settleJobs();
    expect(await events(await get(id, '?from=4'))).toEqual([{ text: 'ef', from: 4 }, { done: true }]);
    expect(await events(await get(id, '?from=99'))).toEqual([{ done: true }]);
  });

  it('cancels a running job, which then reads as cancelled, and forgets a finished one', async () => {
    const { state, reply } = gated(['partial']);
    llm.reply = reply;
    const id = await newJob();
    await state.started;
    state.next();
    await wait(50);

    expect((await del(id)).status).toBe(204);
    await settleJobs();
    await wait(50);
    expect(state.closed).toBe(true);
    expect(await rowOf(id)).toMatchObject({ status: 'cancelled', text: 'partial' });
    expect(await events(await get(id))).toEqual([{ text: 'partial', from: 0 }, { error: 'cancelled' }]);

    expect((await del(id)).status).toBe(204);
    expect(await rowOf(id)).toBeUndefined();
    expect((await get(id)).status).toBe(404);
    expect((await del(id)).status).toBe(404);
  });

  it('records why a job failed', async () => {
    llm.reply = (_messages, res) => {
      res.writeHead(500);
      res.end('boom');
    };
    const id = await newJob();
    expect((await events(await get(id))).at(-1)).toEqual({ error: 'upstream_error' });
    await settleJobs();
    expect(await rowOf(id)).toMatchObject({ status: 'failed', error: 'upstream_error' });
  });

  it('fails a job the model answered with nothing', async () => {
    llm.reply = answer('   ');
    const id = await newJob();
    expect((await events(await get(id))).at(-1)).toEqual({ error: 'empty_reply' });
  });

  it('asks for little reasoning when the request is marked for it (#136)', async () => {
    stubServerEnv({ LLM_UPSTREAM_URL: (process.env.LLM_UPSTREAM_URL as string), LLM_MODEL: 'm', LLM_LOW_REASONING: '{"reasoning_effort":"low"}' });
    const id = await newJob();
    await events(await get(id));
    await startJob(undefined, { 'x-convoscribe-reasoning': 'low' });
    await settleJobs();
    expect(llm.bodies[0]).not.toHaveProperty('reasoning_effort');
    expect(llm.bodies[1]).toMatchObject({ reasoning_effort: 'low' });
  });

  it('refuses a request without chat messages', async () => {
    for (const body of [{}, { messages: [] }, { messages: [{ role: 'tool', content: 'x' }] }, { messages: [{ role: 'user', content: 1 }] }]) {
      const res = await startJob(body);
      expect(res.status).toBe(400);
    }
    expect(llm.calls).toEqual([]);
  });

  it('allows only so many running jobs per user', async () => {
    llm.reply = gated([]).reply;
    const a = await newJob();
    const b = await newJob();
    const third = await startJob();
    expect(third.status).toBe(429);
    expect(await third.json()).toEqual({ error: 'too_many_jobs' });
    await del(a);
    await del(b);
    await settleJobs();
    expect((await rowOf(a)).status).toBe('cancelled');
    expect((await rowOf(b)).status).toBe('cancelled');
    llm.reply = answer('ok');
    expect((await startJob()).status).toBe(202);
    await settleJobs();
  });

  it('is 404 for another user’s job and for an id that is not one', async () => {
    const id = await newJob();
    await settleJobs();
    await db().update(llmJobs).set({ owner: 'someone-else' }).where(eq(llmJobs.id, id));
    expect((await get(id)).status).toBe(404);
    expect((await del(id)).status).toBe(404);
    expect((await get('chat')).status).toBe(404);
  });

  it('is 404 when the server offers no language model', async () => {
    stubServerEnv();
    const res = await startJob();
    expect(res.status).toBe(404);
    expect(await res.json()).toEqual({ error: 'not_offered' });
  });

  it('ends a job the last process left running as interrupted', async () => {
    await db().insert(llmJobs).values({ id: '00000000-0000-4000-8000-000000000001', owner: 'default', status: 'running', text: 'half' });
    expect(await events(await get('00000000-0000-4000-8000-000000000001'))).toEqual([{ text: 'half', from: 0 }, { error: 'interrupted' }]);
    expect(await recoverJobs()).toBe(1);
    expect(await rowOf('00000000-0000-4000-8000-000000000001')).toMatchObject({ status: 'failed', error: 'interrupted' });
  });

  it('deletes finished jobs a day after they finished', async () => {
    const now = new Date('2026-12-02T12:00:00Z');
    const old = new Date(now.getTime() - JOB_KEPT_MS - 1000);
    const recent = new Date(now.getTime() - JOB_KEPT_MS + 60_000);
    await db()
      .insert(llmJobs)
      .values([
        { id: '00000000-0000-4000-8000-000000000001', owner: 'default', status: 'done', finishedAt: old },
        { id: '00000000-0000-4000-8000-000000000002', owner: 'default', status: 'done', finishedAt: recent },
        { id: '00000000-0000-4000-8000-000000000003', owner: 'default', status: 'running' },
      ]);
    expect(await expireJobs(now)).toBe(1);
    expect((await db().select({ id: llmJobs.id }).from(llmJobs)).map((r) => r.id).sort()).toEqual([
      '00000000-0000-4000-8000-000000000002',
      '00000000-0000-4000-8000-000000000003',
    ]);
  });

  describe('worked out and finished inside the job (#180)', () => {
    it('builds its messages in the job and runs onDone with the answer before it is done', async () => {
      const seen: string[] = [];
      const id = await startLibJob('default', async () => [{ role: 'user', content: 'Built later' }], {
        onDone: async (text) => {
          seen.push(text);
          expect((await rowOf(id)).status).toBe('running');
        },
      });
      await settleJobs();
      expect(llm.calls.at(-1)).toEqual([{ role: 'user', content: 'Built later' }]);
      expect(seen).toEqual(['The answer is 42.']);
      expect(await rowOf(id)).toMatchObject({ status: 'done', text: 'The answer is 42.' });
    });

    it('fails with the code of a JobError thrown while preparing, without asking the model', async () => {
      const calls = llm.calls.length;
      const id = await startLibJob('default', async () => {
        throw new JobError('no_sessions');
      });
      await settleJobs();
      expect(llm.calls.length).toBe(calls);
      expect(await rowOf(id)).toMatchObject({ status: 'failed', error: 'no_sessions' });
      expect(await events(await get(id))).toEqual([{ error: 'no_sessions' }]);
    });

    it('fails when onDone fails', async () => {
      const id = await startLibJob('default', MESSAGES as never, {
        onDone: async () => {
          throw new Error('disk full');
        },
      });
      await settleJobs();
      expect(await rowOf(id)).toMatchObject({ status: 'failed', error: 'internal', text: 'The answer is 42.' });
    });
  });
});
