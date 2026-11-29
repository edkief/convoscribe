'use client';

import { useEffect } from 'react';

/**
 * Registers the service worker (#177, `public/sw.js`) that lets the web app
 * open offline on the Record screen. Production only: in development the
 * scripts change on every edit and would be served stale.
 */
export function ServiceWorker() {
  useEffect(() => {
    if (process.env.NODE_ENV !== 'production' || !('serviceWorker' in navigator)) return;
    navigator.serviceWorker.register('/sw.js', { scope: '/' }).catch((err) => console.warn(`service worker: ${err}`));
  }, []);
  return null;
}
