import { and, eq } from 'drizzle-orm';
import { passageVectors } from '@/db/schema';
import { semanticMatches, type ScoredPassage } from '../cross-session';
import { db } from '../db';
import { cosine, embeddingModelId, embedQuery, toFloats } from './embedder';
import { indexVersion } from './index';

/*
 * How close a question is to each of an owner's sessions in meaning (#180),
 * as the app's `SemanticSearch.match`: the question is embedded, and its
 * cosine taken with every stored passage, in this process. An owner's
 * vectors are read once and again only when their index changes.
 */

type Stored = { syncId: string; firstLine: number; lastLine: number; vector: Float32Array };

/** Owners' vectors, by owner, with the model and index version they were read at. */
const cache = new Map<string, { modelId: string; version: number; rows: Stored[] }>();

/** Owners whose vectors are kept at once. */
const CACHED_OWNERS = 20;

async function vectorsOf(owner: string, modelId: string): Promise<Stored[]> {
  const version = indexVersion(owner);
  const hit = cache.get(owner);
  if (hit && hit.modelId === modelId && hit.version === version) return hit.rows;
  const rows = (
    await db()
      .select({ syncId: passageVectors.syncId, firstLine: passageVectors.firstLine, lastLine: passageVectors.lastLine, vector: passageVectors.vector })
      .from(passageVectors)
      .where(and(eq(passageVectors.owner, owner), eq(passageVectors.modelId, modelId)))
  ).map((r) => ({ ...r, vector: toFloats(r.vector) }));
  cache.delete(owner);
  if (cache.size >= CACHED_OWNERS) cache.delete(cache.keys().next().value!);
  cache.set(owner, { modelId, version, rows });
  return rows;
}

/** Passages scored against a question, by session; lines count among every line of a session. */
export type SessionMeaning = ReturnType<typeof semanticMatches>;

/**
 * How close `lookup` is to each of `owner`'s indexed sessions, or null when
 * the server has no embeddings service. Throws when embedding the question
 * fails; the caller then answers from words alone.
 */
export async function matchMeaning(owner: string, lookup: string, signal?: AbortSignal): Promise<SessionMeaning | null> {
  const modelId = embeddingModelId();
  if (!modelId) return null;
  const query = await embedQuery(lookup, signal);
  const bySession = new Map<string, ScoredPassage[]>();
  for (const row of await vectorsOf(owner, modelId)) {
    const list = bySession.get(row.syncId) ?? [];
    list.push({ firstLine: row.firstLine, lastLine: row.lastLine, cosine: cosine(query, row.vector) });
    bySession.set(row.syncId, list);
  }
  return semanticMatches(bySession);
}
