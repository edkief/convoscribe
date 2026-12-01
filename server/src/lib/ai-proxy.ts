import { Agent, fetch as undiciFetch, type BodyInit as UndiciBody, type Response as UndiciResponse } from 'undici';
import { env } from './env';
import { HttpError } from './http';

/**
 * The upstreams the server offers its users (#93): a language model and a
 * transcription server, each an OpenAI-compatible API, a laya decision
 * service (#101) and an embeddings service (#180), all set in the environment. Callers reach them only
 * through the fixed routes under /api/ai/v1; nothing a caller sends picks
 * the upstream or its path.
 */
export type Service = 'llm' | 'asr' | 'decision' | 'embedding';

/** The paths a caller may reach on each upstream. */
export type UpstreamPath = {
  llm: '/models' | '/chat/completions';
  asr: '/models' | '/audio/transcriptions';
  decision: '/v1/systemone' | '/v1/systemone/batch' | '/health';
  embedding: '/models' | '/embeddings';
};

export type Upstream = { url: string; key?: string; model?: string };

/** The configured upstream for `service`, or null when the server offers none. */
export function upstreamOf(service: Service): Upstream | null {
  const config = env();
  const [url, key, model] = {
    llm: [config.LLM_UPSTREAM_URL, config.LLM_UPSTREAM_KEY, config.LLM_MODEL],
    asr: [config.ASR_UPSTREAM_URL, config.ASR_UPSTREAM_KEY, config.ASR_MODEL],
    decision: [config.DECISION_UPSTREAM_URL, config.DECISION_UPSTREAM_KEY, config.DECISION_MODEL],
    embedding: [config.EMBEDDING_UPSTREAM_URL, config.EMBEDDING_UPSTREAM_KEY, config.EMBEDDING_MODEL],
  }[service];
  return url ? { url, key, model } : null;
}

/** The app waits up to 15 minutes for an answer; undici's default is 5. */
const DEFAULT_TIMEOUT_MS = 15 * 60 * 1000;

let dispatcher: Agent | undefined;
let timeoutMs = DEFAULT_TIMEOUT_MS;

/** The connection pool every upstream call shares, with the app's timeouts. */
export function agent(): Agent {
  dispatcher ??= new Agent({ headersTimeout: timeoutMs, bodyTimeout: timeoutMs });
  return dispatcher;
}

/** Request headers passed upstream; everything else, the caller's key included, stays here. */
const FORWARDED_REQUEST_HEADERS = ['content-type', 'content-length', 'accept'];

/**
 * The header a device sends with a chat completion that wants little
 * reasoning (#136), value `low`: a talking-point check. The server, not the
 * device, knows how its model is asked for that (`LLM_LOW_REASONING`); the
 * header itself is never passed upstream.
 */
export const LOW_REASONING_HEADER = 'x-convoscribe-reasoning';

/** Whether `req` asks for little reasoning and the server says how to ask its model for it (#136). */
export function wantsLowReasoning(req: Request): boolean {
  return req.headers.get(LOW_REASONING_HEADER)?.trim().toLowerCase() === 'low' && !!env().LLM_LOW_REASONING;
}

/**
 * `body`, a chat completion request, with `LLM_LOW_REASONING`'s fields added
 * on top (#136): theirs win, so the server decides how its model is asked.
 * Unchanged when the server sets none.
 */
export function withLowReasoning<T extends Record<string, unknown>>(body: T): T {
  const fields = env().LLM_LOW_REASONING;
  return fields ? { ...body, ...fields } : body;
}

/** Upstream answers passed back as they are: the caller's request was at fault. */
const PASSED_THROUGH_ERRORS = new Set([400, 404, 413, 422, 429]);

/**
 * Send `req` to `path` on the upstream for `service` and stream its answer
 * back. The caller's `Authorization` is replaced by the upstream key (or
 * dropped when there is none), both bodies stream without buffering, and
 * the caller going away cancels the upstream call. Failures the caller
 * can't fix answer `502` with a code and no upstream detail; the detail
 * goes to the server log. `body`, when given, is sent instead of `req`'s
 * (a request the server rewrote).
 */
export async function proxyToUpstream<S extends Service>(
  req: Request,
  service: S,
  path: UpstreamPath[S],
  body?: string,
): Promise<Response> {
  const upstream = upstreamOf(service);
  if (!upstream) throw new HttpError(404, 'not_offered');

  const headers: Record<string, string> = {};
  for (const name of FORWARDED_REQUEST_HEADERS) {
    // A body rewritten here has a length of its own.
    if (body !== undefined && name === 'content-length') continue;
    const value = req.headers.get(name);
    if (value !== null) headers[name] = value;
  }
  if (upstream.key) headers.authorization = `Bearer ${upstream.key}`;
  // Ask for the answer uncompressed, so it streams through as it arrives.
  headers['accept-encoding'] = 'identity';

  const label = `${service}${path}`;
  const hasBody = body !== undefined || (req.method !== 'GET' && req.method !== 'HEAD' && req.body !== null);
  const answered = forward(req, label, service, () =>
    undiciFetch(`${upstream.url}${path}`, {
      method: req.method,
      headers,
      // The web stream undici's types name is the same class Node gives route handlers.
      body: body ?? (hasBody ? (req.body as unknown as UndiciBody) : undefined),
      duplex: 'half',
      signal: req.signal,
      redirect: 'manual',
      dispatcher: agent(),
    }),
  );
  if (!streamsEvents(req, service, path)) return answered;

  // A model may read a long prompt for minutes before it answers (#179):
  // give it a moment to answer as usual, then commit to a stream of events
  // and keep it alive until it does.
  let timer: NodeJS.Timeout | undefined;
  const early = await Promise.race([
    answered,
    new Promise<null>((resolve) => (timer = setTimeout(() => resolve(null), headerGraceMs))),
  ]);
  clearTimeout(timer);
  if (early) return early.ok && early.body ? withKeepalive(early, req.signal) : early;
  return lateEvents(answered, req.signal);
}

/**
 * The upstream's answer to `call` as the caller gets it: the stream itself,
 * an error the caller caused passed through, or a 502 with a code (detail
 * in the log only).
 */
async function forward(req: Request, label: string, service: Service, call: () => Promise<UndiciResponse>): Promise<Response> {
  let res;
  try {
    res = await call();
  } catch (err) {
    if (req.signal.aborted) return new Response(null, { status: 499 });
    console.warn(`ai proxy: ${label}: upstream unreachable: ${describe(err)}`);
    return upstreamFailure('upstream_unreachable');
  }

  if (res.status === 401 || res.status === 403) {
    await res.body?.cancel();
    console.warn(`ai proxy: ${label}: upstream rejected the request (${res.status}); check ${service.toUpperCase()}_UPSTREAM_KEY`);
    return upstreamFailure('upstream_rejected');
  }
  if (!res.ok && !PASSED_THROUGH_ERRORS.has(res.status)) {
    const detail = await res.text().catch(() => '');
    console.warn(`ai proxy: ${label}: upstream answered ${res.status}: ${detail.slice(0, 500)}`);
    return upstreamFailure('upstream_error');
  }

  const out = new Headers(STREAM_HEADERS);
  const type = res.headers.get('content-type');
  if (type) out.set('content-type', type);
  return new Response(res.body as ReadableStream<Uint8Array> | null, { status: res.status, headers: out });
}

/** Headers that keep an answer streaming through: Next's gzip would buffer a stream of server-sent events. */
const STREAM_HEADERS = { 'cache-control': 'no-store, no-transform', 'x-accel-buffering': 'no' };

/** A chat completion whose answer comes as server-sent events: the caller asked for them. */
function streamsEvents(req: Request, service: Service, path: string): boolean {
  return service === 'llm' && path === '/chat/completions' && (req.headers.get('accept') ?? '').includes('text/event-stream');
}

const encoder = new TextEncoder();

/** An SSE comment: every client ignores it, and every hop sees bytes move. */
const KEEPALIVE = encoder.encode(': keepalive\n\n');

/** How long a stream may stay silent before a keepalive is sent (#179). */
const DEFAULT_KEEPALIVE_MS = 15_000;
/** How long the upstream gets to answer before the caller is answered `200` with keepalives (#179). */
const DEFAULT_HEADER_GRACE_MS = 10_000;

let keepaliveMs = DEFAULT_KEEPALIVE_MS;
let headerGraceMs = DEFAULT_HEADER_GRACE_MS;

/** How long any streamed answer may stay silent before something is sent to keep it alive (#179). */
export function keepaliveInterval(): number {
  return keepaliveMs;
}

/**
 * A stream that sends what `source` sends, after a keepalive, plus another
 * whenever it has been silent for `keepaliveMs` between two lines. `source` is a promise
 * when the upstream hasn't answered yet; keepalives are sent meanwhile.
 * Cancelling the stream, or `signal`, cancels `source`.
 */
function keptAlive(source: Promise<ReadableStream<Uint8Array> | Uint8Array>, signal: AbortSignal): ReadableStream<Uint8Array> {
  let timer: NodeJS.Timeout | undefined;
  let reader: ReadableStreamDefaultReader<Uint8Array> | undefined;
  let closed = false;
  return new ReadableStream<Uint8Array>({
    start(controller) {
      let lastSent = Date.now();
      let atLineEnd = true;
      const send = (chunk: Uint8Array) => {
        if (closed) return;
        controller.enqueue(chunk);
        lastSent = Date.now();
        if (chunk.length) atLineEnd = chunk[chunk.length - 1] === 0x0a;
      };
      const finish = (err?: unknown) => {
        if (closed) return;
        closed = true;
        clearInterval(timer);
        if (err) controller.error(err);
        else controller.close();
      };
      // Next sends no headers before the first bytes: send some now, so
      // every hop sees the answer begin however long the model takes.
      send(KEEPALIVE);
      timer = setInterval(
        () => {
          if (atLineEnd && Date.now() - lastSent >= keepaliveMs) send(KEEPALIVE);
        },
        Math.max(1, Math.min(1000, keepaliveMs / 4)),
      );
      signal.addEventListener('abort', () => {
        void reader?.cancel().catch(() => {});
        finish();
      });
      void (async () => {
        try {
          const ready = await source;
          if (ready instanceof Uint8Array) {
            send(ready);
            return finish();
          }
          reader = ready.getReader();
          for (;;) {
            const { done, value } = await reader.read();
            if (done) return finish();
            if (value) send(value);
          }
        } catch (err) {
          finish(signal.aborted ? undefined : err);
        }
      })();
    },
    cancel() {
      closed = true;
      clearInterval(timer);
      return reader?.cancel();
    },
  });
}

/** `res`, an answered stream of events, with keepalives in its silences. */
function withKeepalive(res: Response, signal: AbortSignal): Response {
  return new Response(keptAlive(Promise.resolve(res.body!), signal), { status: res.status, headers: res.headers });
}

/**
 * The caller's answer when the upstream is slow to answer at all: `200` and
 * keepalives now, then the upstream's events, or its failure as an
 * OpenAI-style error event, as the app reads one (`SseParser`).
 */
function lateEvents(answered: Promise<Response>, signal: AbortSignal): Response {
  const source = answered.then(async (res) => {
    if (res.ok && res.body) return res.body as ReadableStream<Uint8Array>;
    const detail = (await res.json().catch(() => null)) as { error?: unknown } | null;
    const code = typeof detail?.error === 'string' ? detail.error : `http_${res.status}`;
    const message = typeof detail?.error === 'object' && detail.error !== null ? detail.error : { code, message: `The language model failed (${code})` };
    return encoder.encode(`data: ${JSON.stringify({ error: message })}\n\n`);
  });
  return new Response(keptAlive(source, signal), {
    status: 200,
    headers: { ...STREAM_HEADERS, 'content-type': 'text/event-stream' },
  });
}

/** A 502 a device can't mistake for its own key being refused. */
function upstreamFailure(code: 'upstream_unreachable' | 'upstream_rejected' | 'upstream_error'): Response {
  return Response.json({ error: code }, { status: 502, headers: { 'cache-control': 'no-store' } });
}

function describe(err: unknown): string {
  if (!(err instanceof Error)) return String(err);
  const cause = err.cause instanceof Error ? `: ${err.cause.message}` : '';
  return `${err.message}${cause}`;
}

/** Drop the shared connection pool, with optional shorter timeouts (tests only). */
export async function resetAiProxy(options: { timeoutMs?: number; keepaliveMs?: number; headerGraceMs?: number } = {}) {
  const old = dispatcher;
  dispatcher = undefined;
  timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
  keepaliveMs = options.keepaliveMs ?? DEFAULT_KEEPALIVE_MS;
  headerGraceMs = options.headerGraceMs ?? DEFAULT_HEADER_GRACE_MS;
  await old?.close();
}
