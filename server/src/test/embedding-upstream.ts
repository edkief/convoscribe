import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterAll, beforeAll, beforeEach, vi } from 'vitest';
import { resetAiProxy } from '@/lib/ai-proxy';
import { resetEnv } from '@/lib/env';
import { PASSAGE_PROMPT, QUERY_PROMPT } from '@/lib/semantic/embedder';
import { fold } from '@/lib/search-text';

/** Words that mean the same to the fake model, each to one meaning. */
const MEANINGS: Record<string, string> = {
  relocation: 'move',
  moving: 'move',
  move: 'move',
  demenagement: 'move',
  premises: 'office',
  bureau: 'office',
  office: 'office',
  bail: 'lease',
  lease: 'lease',
  crash: 'bug',
  bug: 'bug',
};

const STOP = new Set(['the', 'a', 'of', 'and', 'le', 'la', 'du', 'de', 'en', 'is', 'in', 'what', 'about', 'when', 'did', 'we']);

/**
 * A deterministic stand-in for EmbeddingGemma: a text's vector counts its
 * meanings (a word, or the meaning [MEANINGS] gives it, weighted) in 256
 * buckets of 768 values, so texts sharing a meaning are close even in other
 * words.
 */
export function fakeVector(text: string): number[] {
  const out = new Array<number>(768).fill(0);
  const body = text.startsWith(QUERY_PROMPT) ? text.slice(QUERY_PROMPT.length) : text.startsWith(PASSAGE_PROMPT) ? text.slice(PASSAGE_PROMPT.length) : text;
  for (const [word] of fold(body).matchAll(/[\p{L}\p{N}]+/gu)) {
    if (word.length < 2 || STOP.has(word)) continue;
    const meaning = MEANINGS[word] ?? word;
    let h = 0;
    for (const c of meaning) h = (h * 31 + c.charCodeAt(0)) % 256;
    // Words with a listed meaning carry more of it, as a real model's topic words would.
    out[h] += MEANINGS[word] ? 3 : 1;
  }
  return out;
}

export type EmbedReply = (input: string[], res: ServerResponse) => void;

export const embedAll: EmbedReply = (input, res) => {
  res.writeHead(200, { 'content-type': 'application/json' });
  res.end(JSON.stringify({ data: input.map((t, index) => ({ index, embedding: fakeVector(t) })) }));
};

/**
 * A fake embeddings service set up as the server's before each test, on top
 * of whatever else the test set up: `calls` collects each call's inputs, and
 * `reply` (reset to [embedAll]) answers it.
 */
export function fakeEmbeddings(env: Record<string, string> = {}) {
  let server: Server;
  let base = '';
  const fake = { calls: [] as string[][], reply: embedAll, url: () => `${base}/v1` };

  beforeAll(async () => {
    server = createServer((req: IncomingMessage, res) => {
      let body = '';
      req.on('data', (chunk: Buffer) => (body += chunk.toString()));
      req.on('end', () => {
        const { input } = JSON.parse(body) as { input: string[] };
        fake.calls.push(input);
        fake.reply(input, res);
      });
    });
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  });

  afterAll(async () => {
    await resetAiProxy();
    server.closeAllConnections();
    await new Promise((resolve) => server.close(resolve));
  });

  beforeEach(() => {
    fake.calls = [];
    fake.reply = embedAll;
    vi.stubEnv('EMBEDDING_UPSTREAM_URL', `${base}/v1`);
    vi.stubEnv('EMBEDDING_MODEL', 'embeddinggemma');
    for (const [name, value] of Object.entries(env)) vi.stubEnv(name, value);
    resetEnv();
  });

  return fake;
}
