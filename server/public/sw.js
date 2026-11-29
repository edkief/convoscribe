/*
 * ConvoScribe's service worker (#177): with no server, the web app opens on
 * a Record screen that records, transcribes and queues the upload on this
 * computer.
 *
 * - Pages are always loaded from the server, and never kept. When one can't
 *   be (no network, or a gateway saying the server is down), the offline
 *   Record page is shown instead.
 * - The offline page, the manifest and icons, and every file of the build
 *   under /_next/static are kept at install (one cache per build, listed by
 *   /api/public/v1/offline) and served from there first. They are public
 *   and hold nobody's data.
 * - Nothing else is touched: the API, the speech models (the Record page's
 *   own cache) and other sites.
 *
 * A new build's worker waits until no tab uses the old one, so a tab that is
 * recording keeps its scripts; it then drops the old build's cache.
 */

const SHELL_PREFIX = 'convoscribe-shell-';
const META_CACHE = 'convoscribe-shell-meta';
const META_KEY = '/__convoscribe-shell-build';
const SHELL_LIST = '/api/public/v1/offline';
const OFFLINE = '/offline';
const APP_ASSETS = '/api/public/v1/app/';
/** Gateway answers that mean the server itself can't be reached. */
const UNREACHABLE = [502, 503, 504];

/** How a request is handled: 'page', 'shell', or null to leave it to the browser. */
function route(request, origin) {
  if (request.method !== 'GET') return null;
  const url = new URL(request.url);
  if (url.origin !== origin) return null;
  if (request.mode === 'navigate') return url.pathname.startsWith('/api/') ? null : 'page';
  if (url.pathname.startsWith('/_next/static/') || url.pathname.startsWith(APP_ASSETS)) return 'shell';
  return null;
}

/** Fetch and keep every file of this build's shell; any failure fails the install, to be tried again later. */
async function install() {
  const res = await fetch(SHELL_LIST, { cache: 'no-store' });
  if (!res.ok) throw new Error(`shell list: ${res.status}`);
  const { build, urls } = await res.json();
  const cache = await caches.open(SHELL_PREFIX + build);
  await Promise.all(
    urls.map(async (url) => {
      if (await cache.match(url)) return;
      const file = await fetch(url, { cache: 'no-store', credentials: 'same-origin' });
      // A redirect (to sign in, say) is not the file: keeping it would show a sign-in page offline.
      if (!file.ok || file.redirected || file.type !== 'basic') throw new Error(`shell file ${url}: ${file.status}`);
      await cache.put(url, file);
    }),
  );
  await (await caches.open(META_CACHE)).put(META_KEY, new Response(build));
}

/** Drop the shells of other builds than the last one installed. */
async function activate() {
  const meta = await (await caches.open(META_CACHE)).match(META_KEY);
  if (!meta) return;
  const keep = SHELL_PREFIX + (await meta.text());
  const names = await caches.keys();
  await Promise.all(names.filter((n) => n.startsWith(SHELL_PREFIX) && n !== META_CACHE && n !== keep).map((n) => caches.delete(n)));
}

async function offlinePage() {
  return (await caches.match(OFFLINE)) ?? null;
}

async function page(request) {
  try {
    const res = await fetch(request);
    if (UNREACHABLE.includes(res.status)) return (await offlinePage()) ?? res;
    return res;
  } catch (err) {
    const offline = await offlinePage();
    if (offline) return offline;
    throw err;
  }
}

async function shell(request) {
  // The names are hashed, so a query (a deployment id, say) never changes the file.
  const kept = await caches.match(request, { ignoreSearch: true });
  if (!kept) return fetch(request);
  // A new Response has no URL of its own, so the page or worker keeps the one it asked for. A kept one
  // carries the URL it was stored under, without the fragment the bundler passes a worker its chunks in
  // (#params=...): served as is, a worker could not start.
  return new Response(kept.body, { status: kept.status, statusText: kept.statusText, headers: kept.headers });
}

self.addEventListener('install', (event) => event.waitUntil(install()));
self.addEventListener('activate', (event) => event.waitUntil(activate().then(() => self.clients.claim())));
self.addEventListener('fetch', (event) => {
  const kind = route(event.request, self.location.origin);
  if (kind === 'page') event.respondWith(page(event.request));
  else if (kind === 'shell') event.respondWith(shell(event.request));
});
