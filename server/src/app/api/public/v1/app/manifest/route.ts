import { webAppManifest } from '@/lib/web-app-manifest';

/** The web app manifest (#177); public, see `MANIFEST_URL`. */
export function GET() {
  return new Response(JSON.stringify(webAppManifest()), {
    headers: { 'content-type': 'application/manifest+json', 'cache-control': 'public, max-age=3600' },
  });
}
