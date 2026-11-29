import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { OFFLINE_PATH } from './offline-paths';
import { offlineShell } from './offline-shell';
import { MANIFEST_URL } from './web-app-manifest';

describe('offlineShell (#177)', () => {
  let dist: string;
  beforeEach(async () => {
    dist = await mkdtemp(path.join(tmpdir(), 'shell-'));
    await writeFile(path.join(dist, 'BUILD_ID'), 'abc123\n');
    for (const f of ['chunks/a1.js', 'chunks/a1.js.map', 'media/recognizer.worker.2p-0w.ts', 'media/inter.woff2', 'abc123/_buildManifest.js']) {
      await mkdir(path.dirname(path.join(dist, 'static', f)), { recursive: true });
      await writeFile(path.join(dist, 'static', f), 'x');
    }
  });
  afterEach(() => rm(dist, { recursive: true, force: true }));

  it('names the build and every static file but source maps', async () => {
    const shell = await offlineShell(dist);
    expect(shell.build).toBe('abc123');
    expect(shell.urls).toEqual(
      expect.arrayContaining([
        '/_next/static/chunks/a1.js',
        '/_next/static/media/recognizer.worker.2p-0w.ts',
        '/_next/static/media/inter.woff2',
        '/_next/static/abc123/_buildManifest.js',
      ]),
    );
    expect(shell.urls.some((u) => u.endsWith('.map'))).toBe(false);
  });

  it('starts with the offline page and the manifest', async () => {
    const { urls } = await offlineShell(dist);
    expect(urls.slice(0, 2)).toEqual([OFFLINE_PATH, MANIFEST_URL]);
  });
});
