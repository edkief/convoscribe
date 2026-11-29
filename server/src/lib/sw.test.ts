import { readFileSync } from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { beforeEach, describe, expect, it } from 'vitest';

/**
 * The service worker (#177) as the browser runs it: `public/sw.js` itself,
 * loaded into a context with fake caches and network.
 */
const SOURCE = readFileSync(path.join(import.meta.dirname, '../../public/sw.js'), 'utf8');
const ORIGIN = 'https://sync.example.com';

class FakeCache {
  entries = new Map<string, Response>();
  async match(req: string | Request, opts?: { ignoreSearch?: boolean }) {
    const key = new URL(typeof req === 'string' ? req : req.url, ORIGIN);
    if (opts?.ignoreSearch) key.search = '';
    const hit = this.entries.get(key.pathname + key.search)?.clone();
    // As in a browser: a kept response carries the URL it was stored under, with no fragment.
    if (hit) Object.defineProperty(hit, 'url', { value: new URL(key.pathname, ORIGIN).href });
    return hit;
  }
  async put(req: string, res: Response) {
    this.entries.set(new URL(req, ORIGIN).pathname, res);
  }
}

class FakeCaches {
  stores = new Map<string, FakeCache>();
  async open(name: string) {
    if (!this.stores.has(name)) this.stores.set(name, new FakeCache());
    return this.stores.get(name)!;
  }
  async keys() {
    return [...this.stores.keys()];
  }
  async delete(name: string) {
    return this.stores.delete(name);
  }
  async match(req: string | Request, opts?: { ignoreSearch?: boolean }) {
    for (const store of this.stores.values()) {
      const hit = await store.match(req, opts);
      if (hit) return hit;
    }
    return undefined;
  }
}

type Net = (url: string, init?: RequestInit) => Promise<Response>;
type Listener = (event: Record<string, unknown>) => void;

function load(net: Net) {
  const listeners = new Map<string, Listener>();
  const caches = new FakeCaches();
  const fetched: string[] = [];
  const self = {
    location: { origin: ORIGIN },
    clients: { claim: async () => {} },
    addEventListener: (type: string, fn: Listener) => listeners.set(type, fn),
  };
  const fetch = (input: string | Request, init?: RequestInit) => {
    const url = new URL(typeof input === 'string' ? input : input.url, ORIGIN).href;
    fetched.push(url);
    return net(url, init);
  };
  vm.runInNewContext(SOURCE, { self, caches, fetch, Response, URL, console });

  async function lifecycle(type: 'install' | 'activate') {
    let done: Promise<unknown> = Promise.resolve();
    listeners.get(type)!({ waitUntil: (p: Promise<unknown>) => (done = p) });
    await done;
  }
  /** What the worker answers, or 'browser' when it leaves the request alone. */
  async function request(url: string, init: { mode?: string; method?: string } = {}): Promise<Response | 'browser'> {
    let answer = null as Promise<Response> | null;
    const req = { url: new URL(url, ORIGIN).href, mode: init.mode ?? 'cors', method: init.method ?? 'GET' };
    listeners.get('fetch')!({ request: req, respondWith: (p: Promise<Response>) => (answer = p) });
    return answer ?? 'browser';
  }
  return { caches, fetched, lifecycle, request };
}

const SHELL = ['/offline', '/api/public/v1/app/manifest', '/_next/static/chunks/a.js', '/_next/static/media/recognizer.worker.x.ts'];

/** A server with build `build` and its shell; `down` makes every request fail as with no network. */
function server(build = 'b1') {
  const state = { down: false, pageStatus: 200 };
  const net: Net = async (url) => {
    if (state.down) throw new TypeError('Failed to fetch');
    const { pathname } = new URL(url);
    if (pathname === '/api/public/v1/offline') return Response.json({ build, urls: SHELL });
    if (pathname === '/offline') return basic(new Response(`<html>offline ${build}</html>`));
    if (SHELL.includes(pathname)) return basic(new Response(`file ${pathname}`));
    return basic(new Response(`page ${pathname}`, { status: state.pageStatus }));
  };
  return { state, net };
}

/** A same-origin response, as `fetch` gives one. */
function basic(res: Response, extra: { redirected?: boolean } = {}) {
  Object.defineProperty(res, 'type', { value: 'basic' });
  Object.defineProperty(res, 'redirected', { value: extra.redirected ?? false });
  return res;
}

describe('service worker (#177)', () => {
  let srv: ReturnType<typeof server>;
  let sw: ReturnType<typeof load>;

  beforeEach(async () => {
    srv = server();
    sw = load(srv.net);
    await sw.lifecycle('install');
    await sw.lifecycle('activate');
  });

  it('keeps every file of the build at install', async () => {
    const cache = await sw.caches.open('convoscribe-shell-b1');
    expect([...cache.entries.keys()].sort()).toEqual([...SHELL].sort());
  });

  it('loads pages from the server while it can be reached, and never keeps them', async () => {
    const res = (await sw.request('/sessions/x', { mode: 'navigate' })) as Response;
    expect(await res.text()).toBe('page /sessions/x');
    expect(await sw.caches.match('/sessions/x')).toBeUndefined();
  });

  it('shows the offline Record page when a page cannot be loaded', async () => {
    srv.state.down = true;
    const res = (await sw.request('/', { mode: 'navigate' })) as Response;
    expect(await res.text()).toBe('<html>offline b1</html>');
  });

  it('shows the offline Record page when a gateway says the server is down', async () => {
    srv.state.pageStatus = 502;
    const res = (await sw.request('/record', { mode: 'navigate' })) as Response;
    expect(await res.text()).toBe('<html>offline b1</html>');
  });

  it("passes the server's other answers through, sign-in and errors alike", async () => {
    srv.state.pageStatus = 401;
    const res = (await sw.request('/', { mode: 'navigate' })) as Response;
    expect(res.status).toBe(401);
  });

  it('serves the build files from the cache, query or not, even offline', async () => {
    srv.state.down = true;
    const res = (await sw.request('/_next/static/media/recognizer.worker.x.ts?dpl=1')) as Response;
    expect(await res.text()).toBe('file /_next/static/media/recognizer.worker.x.ts');
  });

  it("answers with a response of no URL of its own, so a worker keeps its #params and can start", async () => {
    const res = (await sw.request('/_next/static/chunks/a.js?params=1')) as Response;
    expect(res.url).toBe('');
    expect(await res.text()).toBe('file /_next/static/chunks/a.js');
  });

  it('fetches build files it does not have', async () => {
    const res = (await sw.request('/_next/static/chunks/new.js')) as Response;
    expect(await res.text()).toBe('page /_next/static/chunks/new.js');
  });

  it('leaves the API, other methods and other sites to the browser', async () => {
    expect(await sw.request('/api/web/v1/sessions', { method: 'POST' })).toBe('browser');
    expect(await sw.request('/api/web/v1/trash')).toBe('browser');
    expect(await sw.request('/api/web/v1/sessions/x/audio', { mode: 'navigate' })).toBe('browser');
    expect(await sw.request('https://huggingface.co/model.onnx')).toBe('browser');
  });

  it("drops the previous build's files once the new worker takes over, and keeps the speech models", async () => {
    await (await sw.caches.open('convoscribe-asr')).put('/sherpa-onnx/1.13.8/x.wasm', new Response('wasm'));
    const next = server('b2');
    const sw2 = load(next.net);
    sw2.caches.stores = sw.caches.stores;
    await sw2.lifecycle('install');
    expect(await sw.caches.keys()).toContain('convoscribe-shell-b1');
    await sw2.lifecycle('activate');
    const names = await sw.caches.keys();
    expect(names).toContain('convoscribe-shell-b2');
    expect(names).toContain('convoscribe-asr');
    expect(names).not.toContain('convoscribe-shell-b1');
  });

  it('fails the install rather than keep a sign-in page as the offline page', async () => {
    const fresh = load(async (url) => {
      const { pathname } = new URL(url);
      if (pathname === '/api/public/v1/offline') return Response.json({ build: 'b3', urls: SHELL });
      return basic(new Response('<html>sign in</html>'), { redirected: pathname === '/offline' });
    });
    await expect(fresh.lifecycle('install')).rejects.toThrow(/\/offline/);
  });
});
