import { and, desc, eq, isNull, ne, notInArray, or, sql } from 'drizzle-orm';
import { documents, passageIndexState, passageVectors, sessionIndex } from '@/db/schema';
import { db, type Db } from '../db';
import { getDocumentMeta, readManifest } from '../documents';
import { DIMENSIONS, EmbeddingError, embeddingModelId, embedPassages, toBytes } from './embedder';
import { passagesHash, sessionPassages, type Passage } from './passages';

/*
 * The server's passage-vector index (#180): every live session's passages
 * embedded by the configured embeddings service, kept as `session_text` is,
 * derived from the session and rebuilt as it changes. A session needs work
 * when it has no state row, or its row names another model or another
 * manifest; a new manifest with the same text only moves the row on. Before
 * embedding, the vectors a device pushed for the session are taken when the
 * same model made them from the same text. One loop in this process does
 * the work, in the background, newest sessions first, and backs off while
 * the service is away.
 */

/** Sessions still being written on a device: their text will change. */
const UNSETTLED = ['RECORDING', 'DIARIZING'];

/** Sessions taken per pass. */
const PASS_SIZE = 20;

/** How often the loop looks for work when nothing wakes it. */
const IDLE_MS = 5 * 60 * 1000;

/** Waits after the service failed: doubling from the first, up to the last. */
const BACKOFF_FIRST_MS = 15_000;
const BACKOFF_MAX_MS = 10 * 60 * 1000;

/** How long a session that can't be indexed (an unreadable manifest, an odd answer) is left alone. */
const SKIP_MS = 60 * 60 * 1000;

const key = (owner: string, syncId: string) => `${owner}\u0000${syncId}`;

/**
 * This process's indexer state. Next bundles this module once for start-up
 * (`instrumentation.ts`, which runs the loop) and again for the routes (which
 * nudge it and read versions), so the state lives on `globalThis`, where
 * every copy finds the same one.
 */
type Shared = {
  /** Each owner's index changes, counted, so searches can keep vectors until they change. */
  versions: Map<string, number>;
  /** Sessions left alone until a time, by owner and sync id. */
  skipped: Map<string, number>;
  /** Wakes the idle loop. */
  wake: (() => void) | null;
  running: boolean;
};
const shared: Shared = ((globalThis as { __convoscribeSemanticIndex?: Shared }).__convoscribeSemanticIndex ??= {
  versions: new Map(),
  skipped: new Map(),
  wake: null,
  running: false,
});
const { versions, skipped } = shared;

/** How many times `owner`'s index has changed in this process. */
export const indexVersion = (owner: string) => versions.get(owner) ?? 0;

const bump = (owner: string) => versions.set(owner, indexVersion(owner) + 1);

/** Live, settled sessions whose vectors are missing or out of date for `modelId`, newest first. */
export async function pendingSessions(modelId: string, limit: number, now = Date.now()) {
  const rows = await db()
    .select({ owner: sessionIndex.owner, syncId: sessionIndex.syncId, manifestHash: sessionIndex.manifestHash })
    .from(sessionIndex)
    .innerJoin(
      documents,
      and(eq(documents.owner, sessionIndex.owner), eq(documents.kind, 'session'), eq(documents.syncId, sessionIndex.syncId), eq(documents.deleted, false)),
    )
    .leftJoin(passageIndexState, and(eq(passageIndexState.owner, sessionIndex.owner), eq(passageIndexState.syncId, sessionIndex.syncId)))
    .where(
      and(
        or(isNull(sessionIndex.status), notInArray(sessionIndex.status, UNSETTLED)),
        or(isNull(passageIndexState.syncId), ne(passageIndexState.modelId, modelId), ne(passageIndexState.manifestHash, sessionIndex.manifestHash)),
      ),
    )
    .orderBy(desc(sessionIndex.createdAt), desc(sessionIndex.syncId))
    .limit(limit + skipped.size);
  return rows.filter((r) => (skipped.get(key(r.owner, r.syncId)) ?? 0) <= now).slice(0, limit);
}

/** How many live sessions have no vectors from `modelId` for their current manifest. */
export async function countPending(modelId: string): Promise<number> {
  const [row] = await db()
    .select({ count: sql<number>`count(*)::int` })
    .from(sessionIndex)
    .innerJoin(
      documents,
      and(eq(documents.owner, sessionIndex.owner), eq(documents.kind, 'session'), eq(documents.syncId, sessionIndex.syncId), eq(documents.deleted, false)),
    )
    .leftJoin(passageIndexState, and(eq(passageIndexState.owner, sessionIndex.owner), eq(passageIndexState.syncId, sessionIndex.syncId)))
    .where(
      and(
        or(isNull(sessionIndex.status), notInArray(sessionIndex.status, UNSETTLED)),
        or(isNull(passageIndexState.syncId), ne(passageIndexState.modelId, modelId), ne(passageIndexState.manifestHash, sessionIndex.manifestHash)),
      ),
    );
  return row?.count ?? 0;
}

/** Replace a session's vectors and state. */
async function save(
  owner: string,
  syncId: string,
  state: { modelId: string; manifestHash: string; textHash: string; source: 'device' | 'server' },
  passages: Passage[],
  vectors: Buffer[],
) {
  await db().transaction(async (tx) => {
    await tx.delete(passageVectors).where(and(eq(passageVectors.owner, owner), eq(passageVectors.syncId, syncId)));
    if (passages.length > 0) {
      await tx.insert(passageVectors).values(
        passages.map((p, position) => ({ owner, syncId, position, firstLine: p.firstLine, lastLine: p.lastLine, modelId: state.modelId, vector: vectors[position] })),
      );
    }
    const values = { ...state, indexedAt: new Date() };
    await tx
      .insert(passageIndexState)
      .values({ owner, syncId, ...values })
      .onConflictDoUpdate({ target: [passageIndexState.owner, passageIndexState.syncId], set: values });
  });
  bump(owner);
}

/** The vectors of `owner`'s pushed `vectors` document for `syncId`, as bytes, when it was made by `modelId` from these `passages`. */
async function deviceVectors(owner: string, syncId: string, modelId: string, textHash: string, passages: Passage[]): Promise<Buffer[] | null> {
  const meta = await getDocumentMeta(owner, 'vectors', syncId);
  if (!meta || meta.deleted || !meta.manifestHash) return null;
  let manifest: { modelId?: unknown; textHash?: unknown; passages?: unknown };
  try {
    manifest = JSON.parse(Buffer.from(await readManifest(owner, 'vectors', syncId, meta.manifestHash)).toString('utf8'));
  } catch {
    return null;
  }
  if (manifest.modelId !== modelId || manifest.textHash !== textHash || !Array.isArray(manifest.passages)) return null;
  const pushed = manifest.passages as { firstLine?: unknown; lastLine?: unknown; vector?: unknown }[];
  if (pushed.length !== passages.length) return null;
  const out: Buffer[] = [];
  for (const [i, p] of pushed.entries()) {
    if (p.firstLine !== passages[i].firstLine || p.lastLine !== passages[i].lastLine || typeof p.vector !== 'string') return null;
    const bytes = Buffer.from(p.vector, 'base64');
    if (bytes.length !== DIMENSIONS * 4) return null;
    out.push(bytes);
  }
  return out;
}

export type IndexOutcome = 'unchanged' | 'adopted' | 'embedded';

/**
 * Bring one session's vectors up to date for `modelId`: unchanged text only
 * moves its state on, a matching device `vectors` document is adopted, and
 * anything else is embedded. Throws an [EmbeddingError] when the service fails.
 */
export async function indexSession(owner: string, syncId: string, manifestHash: string, modelId: string, signal?: AbortSignal): Promise<IndexOutcome> {
  const manifest: unknown = JSON.parse(Buffer.from(await readManifest(owner, 'session', syncId, manifestHash)).toString('utf8'));
  const passages = sessionPassages(manifest);
  const textHash = passagesHash(passages);
  const [state] = await db()
    .select()
    .from(passageIndexState)
    .where(and(eq(passageIndexState.owner, owner), eq(passageIndexState.syncId, syncId)));
  if (state && state.modelId === modelId && state.textHash === textHash) {
    await db()
      .update(passageIndexState)
      .set({ manifestHash, indexedAt: new Date() })
      .where(and(eq(passageIndexState.owner, owner), eq(passageIndexState.syncId, syncId)));
    return 'unchanged';
  }
  const pushed = await deviceVectors(owner, syncId, modelId, textHash, passages);
  if (pushed) {
    await save(owner, syncId, { modelId, manifestHash, textHash, source: 'device' }, passages, pushed);
    return 'adopted';
  }
  const vectors = passages.length ? await embedPassages(passages.map((p) => p.text), signal) : [];
  await save(owner, syncId, { modelId, manifestHash, textHash, source: 'server' }, passages, vectors.map(toBytes));
  return 'embedded';
}

/** Forget a session's vectors, as when it goes to the trash; a restore indexes it again. */
export async function deleteSessionVectors(tx: Pick<Db, 'delete'>, owner: string, syncId: string) {
  await tx.delete(passageVectors).where(and(eq(passageVectors.owner, owner), eq(passageVectors.syncId, syncId)));
  await tx.delete(passageIndexState).where(and(eq(passageIndexState.owner, owner), eq(passageIndexState.syncId, syncId)));
  bump(owner);
}

export type PassResult = { indexed: Record<IndexOutcome, number>; failed: EmbeddingError | null; more: boolean };

/**
 * One pass over up to `limit` sessions needing work, stopping at the first
 * failure of the embeddings service (returned, for the caller to back off).
 * A session that fails on its own is left alone for a while.
 */
export async function indexPass(limit = PASS_SIZE, signal?: AbortSignal): Promise<PassResult> {
  const indexed: Record<IndexOutcome, number> = { unchanged: 0, adopted: 0, embedded: 0 };
  const modelId = embeddingModelId();
  if (!modelId) return { indexed, failed: null, more: false };
  const work = await pendingSessions(modelId, limit);
  for (const { owner, syncId, manifestHash } of work) {
    if (signal?.aborted) break;
    try {
      indexed[await indexSession(owner, syncId, manifestHash, modelId, signal)]++;
    } catch (err) {
      if (err instanceof EmbeddingError && err.code !== 'bad_reply') return { indexed, failed: err, more: true };
      console.warn(`semantic index: couldn't index ${syncId} of ${owner}, leaving it for an hour`, err);
      skipped.set(key(owner, syncId), Date.now() + SKIP_MS);
    }
  }
  return { indexed, failed: null, more: work.length === limit };
}

/** Tell the loop there may be work: a session was pushed, or vectors came. */
export function nudgeIndexer() {
  shared.wake?.();
}

/**
 * Index every session in the background for as long as the server runs,
 * when an embeddings service is set up: a start-up backfill, then whatever
 * pushes bring. Never throws.
 */
export function startIndexer() {
  const modelId = embeddingModelId();
  if (!modelId || shared.running) return;
  shared.running = true;
  void (async () => {
    let backoff = 0;
    let done = 0;
    try {
      const pending = await countPending(modelId);
      if (pending) console.log(`semantic index: ${pending} session(s) to index with ${modelId}`);
    } catch (err) {
      console.warn('semantic index: could not count the sessions to index', err);
    }
    for (;;) {
      let pass: PassResult | null = null;
      try {
        pass = await indexPass();
      } catch (err) {
        console.warn('semantic index: a pass failed', err);
      }
      if (pass) {
        const n = pass.indexed.adopted + pass.indexed.embedded;
        if (n) {
          done += n;
          console.log(`semantic index: ${done} session(s) indexed (${pass.indexed.embedded} embedded, ${pass.indexed.adopted} from devices in the last pass)`);
        }
      }
      let delay: number;
      if (pass?.failed) {
        backoff = backoff ? Math.min(backoff * 2, BACKOFF_MAX_MS) : BACKOFF_FIRST_MS;
        console.warn(`semantic index: the embeddings service failed (${pass.failed.code}); trying again in ${Math.round(backoff / 1000)} s`);
        delay = backoff;
      } else {
        backoff = 0;
        delay = pass?.more ? 0 : IDLE_MS;
      }
      if (delay > 0) {
        await new Promise<void>((resolve) => {
          const timer = setTimeout(resolve, delay);
          timer.unref();
          // A push wakes an idle loop, never one backing off.
          if (!pass?.failed)
            shared.wake = () => {
              clearTimeout(timer);
              resolve();
            };
        });
        shared.wake = null;
      }
    }
  })();
}
