import type { ServerResponse } from 'node:http';
import { describe, expect, it } from 'vitest';
import { askAcrossMessages } from '@/db/schema';
import { QA_ACROSS_PREFIX } from '@/lib/cross-session';
import { db } from '@/lib/db';
import { settleJobs } from '@/lib/llm-jobs';
import { stubServerEnv } from '@/test/env';
import { ctx, request, setupSyncServer } from '@/test/http';
import { answer, events, fakeLlm, type Reply } from '@/test/llm-upstream';
import { pushManifest, sessionManifest } from '@/test/sessions';
import { DELETE as cancelJob, GET as followJob } from './jobs/[id]/route';
import { DELETE as clear, GET as list, POST as ask } from './route';

setupSyncServer();
const ANSWER = 'The lease starts in June (Office move, 2025-10-09, 00:04).';
const llm = fakeLlm(answer(ANSWER));

const ORIGIN = { origin: 'http://server', 'content-type': 'application/json' };
const DAY = 24 * 60 * 60 * 1000;

type History = {
  messages: { id: number; role: string; content: string; citations: unknown[]; excerptCount: number | null; sessionCount: number | null; filters: unknown }[];
  pending: { questionId: number; jobId: string } | null;
};

async function seed(now = Date.now()) {
  await pushManifest(
    'default',
    sessionManifest('move', {
      title: 'Office move',
      lines: [
        { startMs: 0, endMs: 4000, text: 'Where are we with the office move?', speakerIndex: 0, tokens: [] },
        { startMs: 4000, endMs: 9000, text: 'The new lease starts in June.', speakerIndex: 1, tokens: [] },
      ],
      tags: ['ops'],
    }),
  );
  await pushManifest(
    'default',
    sessionManifest('reunion', {
      title: 'Réunion',
      language: 'fr',
      createdAt: now - 2 * DAY,
      lines: [{ startMs: 0, endMs: 5000, text: 'Le bail commence en juin, le déménagement est prévu.', speakerIndex: 0, tokens: [] }],
      speakers: [{ index: 0, label: 'Claire' }],
    }),
  );
  await pushManifest(
    'default',
    sessionManifest('standup', {
      title: 'Standup',
      createdAt: now - DAY,
      lines: [{ startMs: 0, endMs: 3000, text: 'The release is blocked by a crash.', speakerIndex: 0, tokens: [] }],
    }),
  );
}

const post = (body: unknown) => ask(request('/api/web/v1/ask', { method: 'POST', headers: ORIGIN, body: JSON.stringify(body) }));
const follow = (jobId: string) => followJob(request(`/api/web/v1/ask/jobs/${jobId}`), ctx({ id: jobId }));
const historyOf = async () => (await (await list(request('/api/web/v1/ask'))).json()) as History;

async function asked(body: unknown) {
  const res = await post(body);
  expect(res.status).toBe(202);
  return (await res.json()) as { questionId: number; jobId: string };
}

/** The headings of the sessions a prompt was built from. */
const headings = (system: string) => [...system.matchAll(/^## (.+) — /gm)].map((m) => m[1]);

describe('ask across sessions from the web app (#180)', () => {
  it('answers from the matching sessions in a job and saves the answer with its citations', async () => {
    await seed();
    const { jobId } = await asked({ question: 'When does the lease start?', zone: 'UTC' });
    const followed = await events(await follow(jobId));
    expect(followed.filter((e) => 'text' in e).map((e) => e.text).join('')).toBe(ANSWER);
    expect(followed.at(-1)).toEqual({ done: true });

    const [system, question] = llm.calls[0];
    expect(system.content.startsWith(QA_ACROSS_PREFIX)).toBe(true);
    expect(headings(system.content)).toEqual(['Office move']);
    expect(system.content).toContain('## Office move — 2025-10-09 (en)\n[00:00] Alice: Where are we with the office move?');
    expect(question).toEqual({ role: 'user', content: 'When does the lease start?' });

    const history = await historyOf();
    expect(history.pending).toBeNull();
    expect(history.messages).toMatchObject([
      { role: 'user', content: 'When does the lease start?', filters: { language: null, range: 'any', speaker: null, tag: null } },
      {
        role: 'assistant',
        content: ANSWER,
        excerptCount: 1,
        sessionCount: 1,
        citations: [{ syncId: 'move', title: 'Office move', date: '2025-10-09', line: 1, atMs: 4000 }],
      },
    ]);
  });

  it('keeps the citations of a session deleted since', async () => {
    await seed();
    const { jobId } = await asked({ question: 'lease', zone: 'UTC' });
    await events(await follow(jobId));
    const { deleteDocument, getDocumentMeta } = await import('@/lib/documents');
    await deleteDocument('default', 'session', 'move', (await getDocumentMeta('default', 'session', 'move'))!.revision, 0);
    expect((await historyOf()).messages[1].citations).toEqual([{ syncId: 'move', title: 'Office move', date: '2025-10-09', line: 1, atMs: 4000, deleted: true }]);
  });

  it('applies the language, date, speaker and tag filters', async () => {
    const now = Date.now();
    await seed(now);
    const promptFor = async (filters: Record<string, string>) => {
      llm.calls = [];
      const { jobId } = await asked({ question: 'lease juin release office', filters, zone: 'UTC' });
      await events(await follow(jobId));
      return headings(llm.calls[0][0].content).sort();
    };
    expect(await promptFor({})).toEqual(['Office move', 'Réunion', 'Standup']);
    expect(await promptFor({ language: 'fr' })).toEqual(['Réunion']);
    expect(await promptFor({ range: 'week' })).toEqual(['Réunion', 'Standup']);
    expect(await promptFor({ speaker: 'claire' })).toEqual(['Réunion']);
    expect(await promptFor({ tag: 'ops' })).toEqual(['Office move']);
  });

  it('answers from the newest sessions when no line shares a word with the question', async () => {
    await seed();
    const { jobId } = await asked({ question: 'xyzzy?', zone: 'UTC' });
    await events(await follow(jobId));
    expect(headings(llm.calls[0][0].content)).toEqual(['Standup', 'Réunion', 'Office move']);
  });

  it('sends the earlier questions and answers with a follow-up, and looks up the question before it too', async () => {
    await seed();
    await events(await follow((await asked({ question: 'When does the lease start?', zone: 'UTC' })).jobId));
    llm.calls = [];
    await events(await follow((await asked({ question: 'and who said it?', zone: 'UTC' })).jobId));
    const messages = llm.calls[0];
    expect(messages.slice(1)).toEqual([
      { role: 'user', content: 'When does the lease start?' },
      { role: 'assistant', content: ANSWER },
      { role: 'user', content: 'and who said it?' },
    ]);
    expect(headings(messages[0].content)).toContain('Office move');
  });

  it('fails a question no session passes the filters for, and says so', async () => {
    await seed();
    const { jobId } = await asked({ question: 'lease', filters: { language: 'de' }, zone: 'UTC' });
    expect(await events(await follow(jobId))).toEqual([{ error: 'no_sessions' }]);
    expect(llm.calls).toEqual([]);
    const history = await historyOf();
    expect(history.messages.map((m) => m.role)).toEqual(['user']);
    expect(history.pending).toMatchObject({ jobId });
  });

  it('is answered whether or not the page follows, and is busy until then; a cancelled question can be asked again', async () => {
    await seed();
    let release!: () => void;
    const held: Reply = (_messages, res: ServerResponse) => {
      res.writeHead(200, { 'content-type': 'text/event-stream' });
      res.write(`data: ${JSON.stringify({ choices: [{ delta: { content: 'Partly' } }] })}\n\n`);
      release = () => res.end('data: [DONE]\n\n');
    };
    llm.reply = held;
    const { jobId, questionId } = await asked({ question: 'lease', zone: 'UTC' });
    while (!release) await new Promise((resolve) => setTimeout(resolve, 5));
    expect((await historyOf()).pending).toEqual({ questionId, jobId });
    expect((await post({ question: 'again?', zone: 'UTC' })).status).toBe(409);

    const cancelled = await cancelJob(request(`/api/web/v1/ask/jobs/${jobId}`, { method: 'DELETE', headers: ORIGIN }), ctx({ id: jobId }));
    expect(cancelled.status).toBe(204);
    await settleJobs();
    expect((await events(await follow(jobId))).at(-1)).toEqual({ error: 'cancelled' });

    llm.reply = answer(ANSWER);
    const retried = await asked({ retry: true, zone: 'UTC' });
    expect(retried.questionId).toBe(questionId);
    await events(await follow(retried.jobId));
    expect((await historyOf()).messages.map((m) => [m.role, m.content])).toEqual([
      ['user', 'lease'],
      ['assistant', ANSWER],
    ]);
  });

  it('keeps each user their own history, and clears it', async () => {
    await seed();
    await db().insert(askAcrossMessages).values({ owner: 'someone-else', role: 'user', content: 'Not yours' });
    await events(await follow((await asked({ question: 'lease', zone: 'UTC' })).jobId));
    expect((await historyOf()).messages).toHaveLength(2);
    expect((await clear(request('/api/web/v1/ask', { method: 'DELETE', headers: ORIGIN }))).status).toBe(204);
    expect((await historyOf()).messages).toEqual([]);
    expect(await db().select().from(askAcrossMessages)).toHaveLength(1);
  });

  it('refuses an empty question, and is not offered without a language model', async () => {
    expect((await post({ question: '  ', zone: 'UTC' })).status).toBe(400);
    expect((await post({ retry: true, zone: 'UTC' })).status).toBe(409);
    stubServerEnv();
    expect((await post({ question: 'lease', zone: 'UTC' })).status).toBe(404);
  });
});
