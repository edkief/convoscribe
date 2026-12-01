import type { ServerResponse } from 'node:http';
import { describe, expect, it } from 'vitest';
import { indexPass } from '@/lib/semantic/index';
import { fakeEmbeddings } from '@/test/embedding-upstream';
import { ctx, request, setupSyncServer } from '@/test/http';
import { answer, events, fakeLlm } from '@/test/llm-upstream';
import { pushManifest, sessionManifest } from '@/test/sessions';
import { GET as followJob } from './jobs/[id]/route';
import { GET as list, POST as ask } from './route';

setupSyncServer();
const llm = fakeLlm(answer('In June (Office move, 2025-10-09, 00:04).'));
const embeddings = fakeEmbeddings();

const ORIGIN = { origin: 'http://server', 'content-type': 'application/json' };

/** The office move, then six newer sessions about other things. */
async function seed() {
  await pushManifest(
    'default',
    sessionManifest('move', {
      title: 'Office move',
      lines: [
        { startMs: 0, endMs: 4000, text: 'Where are we with the office move?', speakerIndex: 0, tokens: [] },
        { startMs: 4000, endMs: 9000, text: 'The new lease starts in June.', speakerIndex: 1, tokens: [] },
        { startMs: 9000, endMs: 9500, text: '   ', speakerIndex: 1, tokens: [] },
        { startMs: 9500, endMs: 12000, text: 'Movers are booked.', speakerIndex: 0, tokens: [] },
      ],
    }),
  );
  for (let i = 1; i <= 6; i++) {
    await pushManifest(
      'default',
      sessionManifest(`other${i}`, {
        title: `Other ${i}`,
        createdAt: 1_770_000_000_000 + i,
        lines: [{ startMs: 0, endMs: 3000, text: `Quarterly numbers, part ${i}.`, speakerIndex: 0, tokens: [] }],
      }),
    );
  }
}

async function askAndWait(question: string) {
  const res = await ask(request('/api/web/v1/ask', { method: 'POST', headers: ORIGIN, body: JSON.stringify({ question, zone: 'UTC' }) }));
  expect(res.status).toBe(202);
  const { jobId } = (await res.json()) as { jobId: string };
  return events(await followJob(request(`/api/web/v1/ask/jobs/${jobId}`), ctx({ id: jobId })));
}

const headings = (system: string) => [...system.matchAll(/^## (.+) — /gm)].map((m) => m[1]);
const lastAnswer = async () => ((await (await list(request('/api/web/v1/ask'))).json()) as { messages: Record<string, unknown>[] }).messages.at(-1)!;

describe('asking across sessions by meaning (#180)', () => {
  it('finds a session that says the same thing in other words, which words alone would miss', async () => {
    await seed();
    await indexPass();
    await askAndWait('relocation of the premises');
    const system = llm.calls[0][0].content;
    expect(headings(system)).toContain('Office move');
    // Meaning picks the office move's passage, blank line and all.
    expect(system).toContain('[00:09] Alice: Movers are booked.');
    expect(embeddings.calls.at(-1)).toEqual(['task: search result | query: relocation of the premises']);
    expect(await lastAnswer()).toMatchObject({ semantic: true, unindexed: 0 });
  });

  it('answers from words alone without the service, or when embedding the question fails', async () => {
    await seed();
    await indexPass();
    embeddings.reply = (_input: string[], res: ServerResponse) => {
      res.writeHead(500);
      res.end();
    };
    await askAndWait('relocation of the premises');
    // No line shares a word: the newest sessions, as the app does.
    expect(headings(llm.calls[0][0].content)).not.toContain('Office move');
    expect(await lastAnswer()).toMatchObject({ semantic: false, unindexed: null });
  });

  it('counts the sessions not indexed yet, which take part by words only', async () => {
    await seed();
    await askAndWait('when does the lease start?');
    expect(headings(llm.calls[0][0].content)).toEqual(['Office move']);
    expect(await lastAnswer()).toMatchObject({ semantic: true, unindexed: 7, sessionCount: 1 });
  });
});
