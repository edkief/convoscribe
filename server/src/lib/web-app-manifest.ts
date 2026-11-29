import type { MetadataRoute } from 'next';

/**
 * Where the manifest and its icons are served (#177). Browsers fetch a
 * manifest, and the icons it names, without cookies, so under authz-proxy
 * anything outside /api/public/ (which the reverse proxy lets through
 * unauthenticated) would be redirected to sign in and the web app could
 * not be installed. Nothing here is secret.
 */
export const APP_BASE = '/api/public/v1/app';
export const MANIFEST_URL = `${APP_BASE}/manifest`;

/** The PNG sizes the icon route draws: 180 for Safari's Dock, 192 and 512 for Chrome. */
export const ICON_SIZES = [180, 192, 512] as const;
export type IconSize = (typeof ICON_SIZES)[number];
export const iconUrl = (size: IconSize) => `${APP_BASE}/icon/${size}`;

/** The installable web app (#177): opened offline, `/` falls back to the Record screen. */
export function webAppManifest(): MetadataRoute.Manifest {
  return {
    id: '/',
    name: 'ConvoScribe',
    short_name: 'ConvoScribe',
    description: 'Your conversations, transcripts and summaries; records with a live transcript, even offline.',
    start_url: '/',
    scope: '/',
    display: 'standalone',
    background_color: '#f6f7f9',
    theme_color: '#2f5fb3',
    icons: [
      { src: iconUrl(192), sizes: '192x192', type: 'image/png', purpose: 'any' },
      { src: iconUrl(512), sizes: '512x512', type: 'image/png', purpose: 'any' },
    ],
    shortcuts: [{ name: 'Record', url: '/record' }],
  };
}
