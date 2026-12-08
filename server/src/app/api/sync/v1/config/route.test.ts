import { describe, expect, it } from 'vitest';
import { setServices } from '@/lib/access';
import { noteActivity } from '@/lib/owners';
import { stubServerEnv } from '@/test/env';
import { request, setupSyncServer } from '@/test/http';
import { GET } from './route';

setupSyncServer();

const config = (headers: Record<string, string> = {}) => GET(request('/api/sync/v1/config', { headers }));

describe('GET /api/sync/v1/config (#93)', () => {
  it('offers nothing when no upstream is configured', async () => {
    const res = await config();
    expect(res.status).toBe(200);
    expect(await res.json()).toEqual({ llm: null, transcription: null, decision: null, embedding: null, sharing: false });
  });

  it('names each offered service’s model, and never its address or key', async () => {
    stubServerEnv({
      LLM_UPSTREAM_URL: 'http://llm.internal:8080/v1',
      LLM_UPSTREAM_KEY: 'llm-secret',
      LLM_MODEL: 'qwen3-8b',
      ASR_UPSTREAM_URL: 'http://parakeet-asr.asr:8000/v1',
      DECISION_UPSTREAM_URL: 'http://laya.llama:8080',
      DECISION_UPSTREAM_KEY: 'laya-secret',
      EMBEDDING_UPSTREAM_URL: 'http://embed.internal:8080/v1',
      EMBEDDING_UPSTREAM_KEY: 'embed-secret',
      EMBEDDING_MODEL: 'embeddinggemma',
    });
    const res = await config();
    const text = await res.text();
    expect(JSON.parse(text)).toEqual({
      llm: { model: 'qwen3-8b', jobs: true },
      transcription: { model: null },
      decision: { model: null },
      embedding: { model: 'embeddinggemma', modelId: 'server:embeddinggemma/256' },
      sharing: false,
    });
    for (const secret of ['llm.internal', 'llm-secret', 'parakeet-asr', 'laya.llama', 'laya-secret', 'embed.internal', 'embed-secret']) expect(text).not.toContain(secret);
  });

  it('names the vectors as the operator says, to match the app’s (#180)', async () => {
    stubServerEnv({ EMBEDDING_UPSTREAM_URL: 'http://embed.internal:8080/v1', EMBEDDING_MODEL_ID: 'text-embeddinggemma-300m-q4/256' });
    expect((await (await config()).json()).embedding).toEqual({ model: null, modelId: 'text-embeddinggemma-300m-q4/256' });
  });

  it('is 401 without a valid key', async () => {
    for (const authorization of ['', 'Bearer wrong']) {
      const res = await config({ authorization });
      expect(res.status).toBe(401);
    }
  });

  describe('offers only what the user was given (#145)', () => {
    const everything = {
      EMBEDDING_UPSTREAM_URL: 'http://embed.internal:8080/v1',
      LLM_UPSTREAM_URL: 'http://llm.internal:8080/v1',
      LLM_MODEL: 'qwen3-8b',
      ASR_UPSTREAM_URL: 'http://parakeet-asr.asr:8000/v1',
      DECISION_UPSTREAM_URL: 'http://laya.llama:8080',
    };

    it('leaves out a service an admin did not give the user', async () => {
      stubServerEnv(everything);
      await noteActivity('default');
      await setServices('default', ['sync', 'asr']);
      expect(await (await config()).json()).toEqual({ llm: null, transcription: { model: null }, decision: null, embedding: null, sharing: false });
    });

    it('answers a user without sync too, from the default', async () => {
      stubServerEnv({ ...everything, DEFAULT_USER_SERVICES: 'llm' });
      const res = await config();
      expect(res.status).toBe(200);
      expect(await res.json()).toEqual({ llm: { model: 'qwen3-8b', jobs: true }, transcription: null, decision: null, embedding: { model: null, modelId: 'server:embedding/256' }, sharing: false });
    });
  });
});
