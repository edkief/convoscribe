import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterAll, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { resetAiProxy } from '../ai-proxy';
import { stubServerEnv } from '@/test/env';
import { BATCH, cosine, DIMENSIONS, EmbeddingError, embeddingModelId, embedPassages, embedQuery, PASSAGE_PROMPT, QUERY_PROMPT, toBytes, toFloats, truncateAndNormalise } from './embedder';

let server: Server;
let base = '';
let calls: { body: { model?: string; input: string[] }; authorization?: string }[] = [];
let reply: (input: string[], res: ServerResponse) => void;

/** A 768-value vector made from `text`, like a model's, in reverse index order to check sorting. */
const vectorOf = (text: string) => Array.from({ length: 768 }, (_, i) => ((text.length + i) % 7) - 3 + (i < 2 ? 10 : 0));

const answerAll = (input: string[], res: ServerResponse) => {
  res.writeHead(200, { 'content-type': 'application/json' });
  res.end(JSON.stringify({ data: input.map((t, index) => ({ index, embedding: vectorOf(t) })).reverse() }));
};

beforeAll(async () => {
  server = createServer((req: IncomingMessage, res) => {
    let body = '';
    req.on('data', (c: Buffer) => (body += c.toString()));
    req.on('end', () => {
      const parsed = JSON.parse(body) as { model?: string; input: string[] };
      calls.push({ body: parsed, authorization: req.headers.authorization });
      reply(parsed.input, res);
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
  calls = [];
  reply = answerAll;
  vi.spyOn(console, 'warn').mockImplementation(() => {});
  stubServerEnv({ EMBEDDING_UPSTREAM_URL: `${base}/v1`, EMBEDDING_UPSTREAM_KEY: 'k', EMBEDDING_MODEL: 'embeddinggemma' });
});

describe('the embeddings client (#180)', () => {
  it('embeds a question with the query prompt, cut to 256 values of unit length', async () => {
    const vector = await embedQuery('When does the lease start?');
    expect(calls).toEqual([{ body: { model: 'embeddinggemma', input: [`${QUERY_PROMPT}When does the lease start?`], encoding_format: 'float' }, authorization: 'Bearer k' }]);
    expect(vector).toHaveLength(DIMENSIONS);
    expect(cosine(vector, vector)).toBeCloseTo(1, 5);
    expect(vector).toEqual(truncateAndNormalise(vectorOf(`${QUERY_PROMPT}When does the lease start?`)));
  });

  it('embeds passages in batches, with the passage prompt, in order', async () => {
    const texts = Array.from({ length: BATCH + 3 }, (_, i) => 'x'.repeat(i + 1));
    const vectors = await embedPassages(texts);
    expect(calls.map((c) => c.body.input.length)).toEqual([BATCH, 3]);
    expect(calls[0].body.input[0]).toBe(`${PASSAGE_PROMPT}x`);
    expect(vectors[5]).toEqual(truncateAndNormalise(vectorOf(`${PASSAGE_PROMPT}xxxxxx`)));
  });

  it('fails with a code when the service fails, answers oddly, or is not set up', async () => {
    reply = (_input, res) => {
      res.writeHead(500);
      res.end('boom');
    };
    await expect(embedQuery('q')).rejects.toEqual(new EmbeddingError('upstream_error'));
    reply = (_input, res) => {
      res.writeHead(401);
      res.end();
    };
    await expect(embedQuery('q')).rejects.toEqual(new EmbeddingError('upstream_rejected'));
    reply = (_input, res) => {
      res.writeHead(200, { 'content-type': 'application/json' });
      res.end(JSON.stringify({ data: [{ index: 0, embedding: [1, 2, 3] }] }));
    };
    await expect(embedQuery('q')).rejects.toEqual(new EmbeddingError('bad_reply'));
    stubServerEnv({ EMBEDDING_UPSTREAM_URL: 'http://127.0.0.1:1/v1' });
    await expect(embedQuery('q')).rejects.toEqual(new EmbeddingError('upstream_unreachable'));
    stubServerEnv();
    await expect(embedQuery('q')).rejects.toEqual(new EmbeddingError('not_offered'));
  });

  it('names its vectors so device vectors are only used when the operator says they match', () => {
    expect(embeddingModelId()).toBe('server:embeddinggemma/256');
    stubServerEnv({ EMBEDDING_UPSTREAM_URL: `${base}/v1`, EMBEDDING_MODEL_ID: 'text-embeddinggemma-300m-q4/256' });
    expect(embeddingModelId()).toBe('text-embeddinggemma-300m-q4/256');
    stubServerEnv();
    expect(embeddingModelId()).toBeNull();
  });

  it('stores vectors as the app does: little-endian float32', () => {
    const v = truncateAndNormalise([3, 4]);
    expect([...v]).toEqual([Math.fround(0.6), Math.fround(0.8)]);
    expect(toBytes(v).toString('hex')).toBe('9a99193fcdcc4c3f');
    expect(toFloats(toBytes(v))).toEqual(v);
  });
});
