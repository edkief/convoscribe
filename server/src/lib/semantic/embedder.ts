import { fetch as undiciFetch } from 'undici';
import { agent, upstreamOf } from '../ai-proxy';
import { env } from '../env';

/*
 * The server's embeddings client (#180): EmbeddingGemma behind an
 * OpenAI-compatible `POST /embeddings`, asked as the app's
 * `OnnxEmbeddingGemma` asks its model, with the model card's retrieval
 * prompts, and its vectors cut to [DIMENSIONS] and made unit length, so
 * they can be compared with the app's when the operator says they agree.
 */

/** Values kept of each vector: the app's `OnnxEmbeddingGemma.DIMENSIONS`. */
export const DIMENSIONS = 256;

/** From the EmbeddingGemma model card, for retrieval, as the app sends them. */
export const QUERY_PROMPT = 'task: search result | query: ';
export const PASSAGE_PROMPT = 'title: none | text: ';

/** Texts sent in one call. */
export const BATCH = 16;

/** The longest question embedded, in characters: the model reads 512 tokens or so. */
export const QUERY_MAX_CHARS = 2000;

/** How long one call may take. */
const TIMEOUT_MS = 60_000;

export type EmbeddingErrorCode = 'not_offered' | 'upstream_rejected' | 'upstream_error' | 'upstream_unreachable' | 'bad_reply';

export class EmbeddingError extends Error {
  constructor(readonly code: EmbeddingErrorCode) {
    super(code);
  }
}

/**
 * The id the server's vectors are stored under, or null when it has no
 * embeddings service: `EMBEDDING_MODEL_ID`, else one no device uses, so
 * device vectors are only taken once the operator names the app's.
 */
export function embeddingModelId(): string | null {
  const config = env();
  if (!config.EMBEDDING_UPSTREAM_URL) return null;
  return config.EMBEDDING_MODEL_ID ?? `server:${config.EMBEDDING_MODEL ?? 'embedding'}/${DIMENSIONS}`;
}

/** `vector` cut to `dimensions` values and made unit length (the app's `Vectors.truncateAndNormalise`). */
export function truncateAndNormalise(vector: ArrayLike<number>, dimensions = DIMENSIONS): Float32Array {
  const out = Float32Array.from(Array.prototype.slice.call(vector, 0, Math.min(dimensions, vector.length)) as number[]);
  let sum = 0;
  for (const v of out) sum += v * v;
  const norm = Math.fround(Math.sqrt(sum));
  if (norm > 0) for (let i = 0; i < out.length; i++) out[i] = out[i] / norm;
  return out;
}

/** Dot product of two unit vectors, their cosine; 0 when their lengths differ. */
export function cosine(a: Float32Array, b: Float32Array): number {
  if (a.length !== b.length) return 0;
  let sum = 0;
  for (let i = 0; i < a.length; i++) sum += a[i] * b[i];
  return sum;
}

/** `vector` as little-endian float32 bytes, as `vectors` documents and the app store them. */
export function toBytes(vector: Float32Array): Buffer {
  const out = Buffer.alloc(vector.length * 4);
  vector.forEach((v, i) => out.writeFloatLE(v, i * 4));
  return out;
}

/** Little-endian float32 `bytes` as a vector. */
export function toFloats(bytes: Uint8Array): Float32Array {
  const view = Buffer.from(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const out = new Float32Array(Math.floor(view.length / 4));
  for (let i = 0; i < out.length; i++) out[i] = view.readFloatLE(i * 4);
  return out;
}

/** The vectors of `texts`, as sent, in order: one call. */
async function call(texts: string[], signal?: AbortSignal): Promise<Float32Array[]> {
  const upstream = upstreamOf('embedding');
  if (!upstream) throw new EmbeddingError('not_offered');
  let res;
  try {
    res = await undiciFetch(`${upstream.url}/embeddings`, {
      method: 'POST',
      headers: { 'content-type': 'application/json', ...(upstream.key ? { authorization: `Bearer ${upstream.key}` } : {}) },
      body: JSON.stringify({ ...(upstream.model ? { model: upstream.model } : {}), input: texts, encoding_format: 'float' }),
      signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(TIMEOUT_MS)]) : AbortSignal.timeout(TIMEOUT_MS),
      dispatcher: agent(),
    });
  } catch (err) {
    if (signal?.aborted) throw err;
    throw new EmbeddingError('upstream_unreachable');
  }
  if (res.status === 401 || res.status === 403) {
    await res.body?.cancel();
    console.warn(`embeddings: the service rejected the request (${res.status}); check EMBEDDING_UPSTREAM_KEY`);
    throw new EmbeddingError('upstream_rejected');
  }
  if (!res.ok) {
    const detail = await res.text().catch(() => '');
    console.warn(`embeddings: the service answered ${res.status}: ${detail.slice(0, 500)}`);
    throw new EmbeddingError('upstream_error');
  }
  const body = (await res.json().catch(() => null)) as { data?: { index?: number; embedding?: unknown }[] } | null;
  const data = Array.isArray(body?.data) ? body.data : [];
  if (data.length !== texts.length) throw new EmbeddingError('bad_reply');
  const ordered = data.map((d, i) => ({ at: typeof d.index === 'number' ? d.index : i, embedding: d.embedding })).sort((a, b) => a.at - b.at);
  return ordered.map(({ embedding }) => {
    if (!Array.isArray(embedding) || embedding.length < DIMENSIONS || embedding.some((v) => typeof v !== 'number')) throw new EmbeddingError('bad_reply');
    return truncateAndNormalise(embedding as number[]);
  });
}

/** The vector of a question, with the query prompt. */
export async function embedQuery(question: string, signal?: AbortSignal): Promise<Float32Array> {
  return (await call([QUERY_PROMPT + question.slice(0, QUERY_MAX_CHARS)], signal))[0];
}

/** The vectors of passages, with the passage prompt, [BATCH] at a time. */
export async function embedPassages(texts: string[], signal?: AbortSignal): Promise<Float32Array[]> {
  const out: Float32Array[] = [];
  for (let i = 0; i < texts.length; i += BATCH) {
    out.push(...(await call(texts.slice(i, i + BATCH).map((t) => PASSAGE_PROMPT + t), signal)));
  }
  return out;
}
