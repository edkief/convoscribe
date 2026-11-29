import { currentOfflineShell } from '@/lib/offline-shell';

/**
 * What the service worker keeps for recording offline (#177): this build's
 * id and the URLs of its offline page and static files. Public, like the
 * files it lists, so the worker can install whatever the sign-in.
 */
export async function GET() {
  try {
    return Response.json(await currentOfflineShell(), { headers: { 'cache-control': 'no-store' } });
  } catch (err) {
    console.warn(`offline shell: ${err instanceof Error ? err.message : String(err)}`);
    return Response.json({ error: 'unavailable' }, { status: 503, headers: { 'cache-control': 'no-store' } });
  }
}
