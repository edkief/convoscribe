import { keepaliveInterval } from './ai-proxy';
import { HttpError } from './http';
import { LlmError } from './llm-client';

/** Sends one event of the answer's stream; ignored once the request is closed. */
export type Send<E> = (event: E) => void;

/**
 * A streamed answer for the web app's language-model routes (#117, #118):
 * newline-delimited JSON events, written by `run` with `send`. Closing the
 * request aborts `signal`, so the model is cancelled and nothing more is
 * sent. A failure in `run` ends the stream with `{ error: code }`: the code of
 * an [LlmError] or [HttpError] (`conflict` when the session changed), else
 * `internal`, logged under `label`. While `run` sends nothing, an empty line
 * goes out every [keepaliveInterval], which readers skip, so no hop on the
 * way closes a stream whose model is still thinking (#179).
 */
export function ndjsonResponse<E extends object>(req: Request, label: string, run: (send: Send<E | { error: string }>, signal: AbortSignal) => Promise<void>): Response {
  const abort = new AbortController();
  req.signal.addEventListener('abort', () => abort.abort(), { once: true });
  const encoder = new TextEncoder();
  let timer: NodeJS.Timeout | undefined;
  const stream = new ReadableStream<Uint8Array>({
    async start(controller) {
      let sentAt = Date.now();
      const write = (line: string) => {
        if (abort.signal.aborted) return;
        controller.enqueue(encoder.encode(line + '\n'));
        sentAt = Date.now();
      };
      const send = (event: E | { error: string }) => write(JSON.stringify(event));
      // Next sends no headers before the first bytes: an empty line now
      // lets the page see the answer begin.
      write('');
      const every = keepaliveInterval();
      timer = setInterval(
        () => {
          if (Date.now() - sentAt >= every) write('');
        },
        Math.max(1, Math.min(1000, every / 4)),
      );
      try {
        await run(send, abort.signal);
      } catch (err) {
        if (!abort.signal.aborted) {
          if (err instanceof LlmError || err instanceof HttpError) {
            send({ error: err.code });
          } else {
            console.error(`${label} failed`, err);
            send({ error: 'internal' });
          }
        }
      } finally {
        clearInterval(timer);
        try {
          controller.close();
        } catch {
          // Already cancelled by the page.
        }
      }
    },
    cancel() {
      clearInterval(timer);
      abort.abort();
    },
  });
  return new Response(stream, {
    headers: {
      'content-type': 'application/x-ndjson; charset=utf-8',
      // Next's gzip would hold the events back.
      'cache-control': 'no-store, no-transform',
      'x-accel-buffering': 'no',
    },
  });
}

/** A `send` for text that sends at most once per `everyMs`; `flush` sends what was held back. */
export function throttled(send: (text: string) => void, everyMs: number) {
  let latest = '';
  let sentAt = 0;
  return {
    text(text: string) {
      latest = text;
      if (Date.now() - sentAt < everyMs) return;
      sentAt = Date.now();
      send(text);
    },
    flush() {
      send(latest);
    },
  };
}
