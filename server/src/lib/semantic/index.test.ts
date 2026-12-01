import { and, asc, eq } from 'drizzle-orm';
import { describe, expect, it, vi } from 'vitest';
import { passageIndexState, passageVectors } from '@/db/schema';
import { db } from '@/lib/db';
import { deleteDocument, getDocumentMeta, restoreSession } from '@/lib/documents';
import { setupSyncServer } from '@/test/http';
import { fakeEmbeddings, fakeVector } from '@/test/embedding-upstream';
import { pushManifest, sessionManifest } from '@/test/sessions';
import { DIMENSIONS, toBytes, toFloats, truncateAndNormalise } from './embedder';
import { countPending, indexPass, indexVersion } from './index';
import { passagesHash, sessionPassages } from './passages';

setupSyncServer();
const embeddings = fakeEmbeddings();

const APP_MODEL = 'text-embeddinggemma-300m-q4/256';

const vectorsOf = (syncId: string) =>
  db().select().from(passageVectors).where(eq(passageVectors.syncId, syncId)).orderBy(asc(passageVectors.position));
const stateOf = async (syncId: string) => (await db().select().from(passageIndexState).where(eq(passageIndexState.syncId, syncId)))[0];

const withSummary = (syncId: string, over: Record<string, unknown> = {}) =>
  sessionManifest(syncId, { messages: [{ kind: 'SUMMARY', role: 'ASSISTANT', content: 'We talked about the office move.', createdAt: 1 }], ...over });

/** A device's `vectors` document for `manifest`, made by `modelId`. */
function deviceVectors(manifest: unknown, modelId: string, syncId: string) {
  const passages = sessionPassages(manifest);
  return {
    schema: 1,
    syncId,
    modelId,
    textHash: passagesHash(passages),
    passages: passages.map((p) => ({ firstLine: p.firstLine, lastLine: p.lastLine, vector: toBytes(truncateAndNormalise([7, ...new Array(300).fill(1)])).toString('base64') })),
  };
}

describe('the passage-vector index (#180)', () => {
  it('embeds every live session, its summary first, with the passage prompt', async () => {
    await pushManifest('default', withSummary('s1'));
    await pushManifest('default', sessionManifest('s2'));
    expect(await countPending('server:embeddinggemma/256')).toBe(2);
    const before = indexVersion('default');
    const pass = await indexPass();
    expect(pass).toEqual({ indexed: { unchanged: 0, adopted: 0, embedded: 2 }, failed: null, more: false });
    expect(indexVersion('default')).toBeGreaterThan(before);

    const rows = await vectorsOf('s1');
    expect(rows.map((r) => [r.position, r.firstLine, r.lastLine, r.modelId])).toEqual([
      [0, -1, -1, 'server:embeddinggemma/256'],
      [1, 0, 1, 'server:embeddinggemma/256'],
    ]);
    expect(toFloats(rows[0].vector)).toEqual(truncateAndNormalise(fakeVector('title: none | text: We talked about the office move.')));
    expect(toFloats(rows[1].vector)).toHaveLength(DIMENSIONS);
    expect(await stateOf('s1')).toMatchObject({ source: 'server', modelId: 'server:embeddinggemma/256' });
    expect(embeddings.calls.flat()).toContain('title: none | text: Alice: Hello there.\nBob: Hi, how are you?');
    expect(await countPending('server:embeddinggemma/256')).toBe(0);
  });

  it('does not embed again when a new revision has the same text, and does when the text changes', async () => {
    const first = await pushManifest('default', withSummary('s1'));
    await indexPass();
    embeddings.calls = [];
    const second = await pushManifest('default', withSummary('s1', { tags: ['ops'] }), first.revision);
    expect(await indexPass()).toMatchObject({ indexed: { unchanged: 1, adopted: 0, embedded: 0 } });
    expect(embeddings.calls).toEqual([]);
    expect((await stateOf('s1')).manifestHash).toBe((await getDocumentMeta('default', 'session', 's1'))!.manifestHash);

    await pushManifest('default', withSummary('s1', { title: 'Renamed', lines: [{ startMs: 0, endMs: 1000, text: 'Something else.', speakerIndex: 0, tokens: [] }] }), second.revision);
    expect(await indexPass()).toMatchObject({ indexed: { embedded: 1 } });
    expect((await vectorsOf('s1')).map((r) => [r.firstLine, r.lastLine])).toEqual([
      [-1, -1],
      [0, 0],
    ]);
  });

  it('adopts the vectors a device pushed when the same model made them from the same text', async () => {
    vi.stubEnv('EMBEDDING_MODEL_ID', APP_MODEL);
    (await import('@/lib/env')).resetEnv();
    const manifest = withSummary('s1');
    await pushManifest('default', manifest);
    await pushManifest('default', deviceVectors(manifest, APP_MODEL, 's1'), 0, 'vectors', 's1');
    expect(await indexPass()).toMatchObject({ indexed: { adopted: 1, embedded: 0 } });
    expect(embeddings.calls).toEqual([]);
    expect(await stateOf('s1')).toMatchObject({ source: 'device', modelId: APP_MODEL });
    expect(toFloats((await vectorsOf('s1'))[0].vector)[0]).toBeCloseTo(truncateAndNormalise([7, ...new Array(300).fill(1)])[0], 6);
  });

  it('embeds itself when a device’s vectors are from another model or other text', async () => {
    const manifest = withSummary('s1');
    await pushManifest('default', manifest);
    // The server's own id by default: device vectors are never mixed in.
    await pushManifest('default', deviceVectors(manifest, APP_MODEL, 's1'), 0, 'vectors', 's1');
    await pushManifest('default', withSummary('s2'));
    await pushManifest('default', { ...deviceVectors(manifest, 'server:embeddinggemma/256', 's2'), textHash: 'other' }, 0, 'vectors', 's2');
    expect(await indexPass()).toMatchObject({ indexed: { adopted: 0, embedded: 2 } });
    expect(await stateOf('s1')).toMatchObject({ source: 'server' });
  });

  it('leaves sessions still recording, and forgets a session sent to the trash until it is restored', async () => {
    await pushManifest('default', sessionManifest('rec', { status: 'RECORDING' }));
    const meta = await pushManifest('default', sessionManifest('s1'));
    await indexPass();
    expect(await stateOf('rec')).toBeUndefined();
    expect(await vectorsOf('s1')).toHaveLength(1);

    await deleteDocument('default', 'session', 's1', meta.revision);
    expect(await vectorsOf('s1')).toEqual([]);
    expect(await stateOf('s1')).toBeUndefined();
    expect(await countPending('server:embeddinggemma/256')).toBe(0);

    await restoreSession('default', 's1');
    expect(await countPending('server:embeddinggemma/256')).toBe(1);
  });

  it('stops at the first failure of the service, writing nothing, and carries on once it is back', async () => {
    await pushManifest('default', sessionManifest('s1'));
    await pushManifest('default', sessionManifest('s2', { createdAt: 1_770_000_000_000 }));
    embeddings.reply = (_input, res) => {
      res.writeHead(503);
      res.end();
    };
    const failed = await indexPass();
    expect(failed.failed?.code).toBe('upstream_error');
    expect(embeddings.calls).toHaveLength(1);
    expect(await db().select().from(passageIndexState)).toEqual([]);

    embeddings.reply = (await import('@/test/embedding-upstream')).embedAll;
    expect(await indexPass()).toMatchObject({ indexed: { embedded: 2 }, failed: null });
  });

  it('embeds everything again for another model', async () => {
    await pushManifest('default', sessionManifest('s1'));
    await indexPass();
    vi.stubEnv('EMBEDDING_MODEL', 'other-model');
    (await import('@/lib/env')).resetEnv();
    expect(await countPending('server:other-model/256')).toBe(1);
    await indexPass();
    const rows = await db().select().from(passageVectors).where(and(eq(passageVectors.syncId, 's1')));
    expect(rows.map((r) => r.modelId)).toEqual(['server:other-model/256']);
  });

  it('does nothing without an embeddings service', async () => {
    vi.stubEnv('EMBEDDING_UPSTREAM_URL', '');
    vi.stubEnv('EMBEDDING_MODEL', '');
    (await import('@/lib/env')).resetEnv();
    await pushManifest('default', sessionManifest('s1'));
    expect(await indexPass()).toEqual({ indexed: { unchanged: 0, adopted: 0, embedded: 0 }, failed: null, more: false });
  });
});
