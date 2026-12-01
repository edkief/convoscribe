import { describe, expect, it, vi } from 'vitest';
import { stubServerEnv } from '@/test/env';
import { cosine, embedPassages, toFloats } from './embedder';
import { passagesHash, sessionPassages } from './passages';

/*
 * Do an embeddings service's vectors agree with the app's? (#180) Run only
 * when told where to look, against a real sync server holding sessions a
 * phone has indexed, before setting EMBEDDING_MODEL_ID to the app's id:
 *
 *   AGREEMENT_SYNC_URL=https://convoscribe.example \
 *   AGREEMENT_SYNC_KEY=<a sync key> \
 *   AGREEMENT_EMBEDDING_URL=http://embeddinggemma:8080/v1 [AGREEMENT_EMBEDDING_MODEL=…] \
 *   pnpm vitest run src/lib/semantic/agreement.test.ts
 *
 * It reads up to AGREEMENT_SESSIONS (default 10) sessions with app vectors
 * whose text still matches, embeds the same passages with the service, and
 * prints how close each pair is and whether each passage's nearest
 * neighbours are the same both ways. It fails unless they agree closely.
 */

const SYNC_URL = process.env.AGREEMENT_SYNC_URL;
const SYNC_KEY = process.env.AGREEMENT_SYNC_KEY;
const EMBEDDING_URL = process.env.AGREEMENT_EMBEDDING_URL;

/** The app's model id: `ModelCatalog.TEXT_EMBEDDING_GEMMA` cut to 256 values. */
const APP_MODEL = process.env.AGREEMENT_APP_MODEL ?? 'text-embeddinggemma-300m-q4/256';

/** Mean pair cosine and top-5 overlap below which the vectors are not mixed. */
const MIN_MEAN_COSINE = 0.95;
const MIN_TOP_OVERLAP = 0.8;

const TOP = 5;

async function get(path: string): Promise<unknown> {
  const res = await fetch(`${SYNC_URL}${path}`, { headers: { authorization: `Bearer ${SYNC_KEY}` } });
  if (!res.ok) throw new Error(`${path}: ${res.status}`);
  return res.json();
}

/** Indices of the `TOP` vectors closest to `vectors[i]`, other than itself. */
function nearest(vectors: Float32Array[], i: number): number[] {
  return vectors
    .map((v, j) => ({ j, c: j === i ? -Infinity : cosine(vectors[i], v) }))
    .sort((a, b) => b.c - a.c)
    .slice(0, TOP)
    .map((e) => e.j);
}

describe.skipIf(!SYNC_URL || !SYNC_KEY || !EMBEDDING_URL)('embeddings agreement with the app (#180, live)', () => {
  it(
    'gives vectors close to the app’s for the same passages',
    async () => {
      stubServerEnv({
        EMBEDDING_UPSTREAM_URL: EMBEDDING_URL!,
        EMBEDDING_UPSTREAM_KEY: process.env.AGREEMENT_EMBEDDING_KEY ?? '',
        EMBEDDING_MODEL: process.env.AGREEMENT_EMBEDDING_MODEL ?? '',
      });
      const wanted = Number(process.env.AGREEMENT_SESSIONS ?? 10);
      const app: Float32Array[] = [];
      const server: Float32Array[] = [];
      let sessions = 0;
      let since = 0;
      for (;;) {
        const page = (await get(`/api/sync/v1/changes?since=${since}&limit=500`)) as { changes?: { kind: string; syncId: string; deleted: boolean; seq: number }[]; more?: boolean };
        const changes = page.changes ?? [];
        for (const change of changes) {
          if (sessions >= wanted || change.kind !== 'vectors' || change.deleted) continue;
          const vectors = (await get(`/api/sync/v1/documents/vectors/${change.syncId}`)) as { modelId: string; textHash: string; passages: { vector: string }[] };
          if (vectors.modelId !== APP_MODEL) continue;
          const manifest = await get(`/api/sync/v1/documents/session/${change.syncId}`).catch(() => null);
          if (!manifest) continue;
          const passages = sessionPassages(manifest);
          if (passagesHash(passages) !== vectors.textHash || passages.length !== vectors.passages.length) {
            console.log(`${change.syncId}: text changed since the phone indexed it, skipped`);
            continue;
          }
          app.push(...vectors.passages.map((p) => toFloats(Buffer.from(p.vector, 'base64'))));
          server.push(...(await embedPassages(passages.map((p) => p.text))));
          sessions++;
        }
        since = changes.at(-1)?.seq ?? since;
        if (!page.more || sessions >= wanted) break;
      }
      vi.unstubAllEnvs();
      expect(sessions, 'sessions with app vectors whose text still matches').toBeGreaterThan(0);

      const pairs = app.map((v, i) => cosine(v, server[i]));
      const mean = pairs.reduce((a, b) => a + b, 0) / pairs.length;
      const overlaps = app.map((_, i) => {
        const a = new Set(nearest(app, i));
        return nearest(server, i).filter((j) => a.has(j)).length / Math.min(TOP, app.length - 1);
      });
      const overlap = overlaps.reduce((a, b) => a + b, 0) / overlaps.length;
      console.log(
        `embeddings agreement: ${sessions} sessions, ${pairs.length} passages; pair cosine mean ${mean.toFixed(4)}, min ${Math.min(...pairs).toFixed(4)}; ` +
          `top-${TOP} neighbour overlap ${(overlap * 100).toFixed(1)}%`,
      );
      expect(mean).toBeGreaterThanOrEqual(MIN_MEAN_COSINE);
      expect(overlap).toBeGreaterThanOrEqual(MIN_TOP_OVERLAP);
    },
    30 * 60 * 1000,
  );
});
