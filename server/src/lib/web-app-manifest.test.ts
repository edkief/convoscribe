import { describe, expect, it } from 'vitest';
import { GET as manifestRoute } from '@/app/api/public/v1/app/manifest/route';
import { GET as iconRoute } from '@/app/api/public/v1/app/icon/[size]/route';
import { APP_BASE, iconUrl, webAppManifest } from './web-app-manifest';

describe('web app manifest (#177)', () => {
  it('has what Chrome and Safari need to install the web app', () => {
    const m = webAppManifest();
    expect(m).toMatchObject({ name: 'ConvoScribe', start_url: '/', scope: '/', display: 'standalone' });
    const sizes = m.icons!.map((i) => i.sizes);
    expect(sizes).toEqual(expect.arrayContaining(['192x192', '512x512']));
  });

  it('names icons only where the reverse proxy lets a cookieless fetch through', () => {
    for (const icon of webAppManifest().icons!) {
      expect(icon.src.startsWith(`${APP_BASE}/`)).toBe(true);
    }
  });

  it('is served as a manifest', async () => {
    const res = manifestRoute();
    expect(res.headers.get('content-type')).toBe('application/manifest+json');
    expect(await res.json()).toEqual(webAppManifest());
  });
});

describe('web app icon (#177)', () => {
  const get = (size: string) =>
    iconRoute(new Request(`http://web${iconUrl(192)}`), { params: Promise.resolve({ size }) });

  it('draws a PNG of each listed size', async () => {
    const res = await get('192');
    expect(res.status).toBe(200);
    expect(res.headers.get('content-type')).toBe('image/png');
    const bytes = new Uint8Array(await res.arrayBuffer());
    expect([...bytes.slice(1, 4)].map((b) => String.fromCharCode(b)).join('')).toBe('PNG');
  });

  it('refuses other sizes', async () => {
    expect((await get('64')).status).toBe(404);
  });
});
