import { readdir, readFile } from 'node:fs/promises';
import path from 'node:path';
import { OFFLINE_PATH } from './offline-paths';
import { ICON_SIZES, iconUrl, MANIFEST_URL } from './web-app-manifest';

export type OfflineShell = {
  /** The build these files belong to; the service worker keeps one cache per build. */
  build: string;
  /** Every URL the offline Record screen may need, to be fetched and kept at install. */
  urls: string[];
};

/**
 * What the service worker keeps so the Record screen opens and records
 * with no network (#177): the offline page, the manifest and icons, and
 * every file of this build under `/_next/static`. Those are immutable,
 * public and about a megabyte, and keeping them all covers the scripts
 * loaded only once recording starts (the recording and recognizer
 * workers) without knowing how the bundler named them. Source maps are
 * left out. The speech models are not here: the Record page keeps those
 * in their own cache (`model-store.ts`).
 */
export async function offlineShell(distDir = path.join(process.cwd(), '.next')): Promise<OfflineShell> {
  const build = (await readFile(path.join(distDir, 'BUILD_ID'), 'utf8')).trim();
  const root = path.join(distDir, 'static');
  const entries = await readdir(root, { recursive: true, withFileTypes: true });
  const statics = entries
    .filter((e) => e.isFile() && !e.name.endsWith('.map'))
    .map((e) => `/_next/static/${path.relative(root, path.join(e.parentPath, e.name)).split(path.sep).map(encodeURIComponent).join('/')}`)
    .sort();
  return { build, urls: [OFFLINE_PATH, MANIFEST_URL, ...ICON_SIZES.map(iconUrl), ...statics] };
}

let cached: Promise<OfflineShell> | null = null;

/** `offlineShell()` of the running build, read once. */
export function currentOfflineShell(): Promise<OfflineShell> {
  cached ??= offlineShell().catch((err) => {
    cached = null;
    throw err;
  });
  return cached;
}
