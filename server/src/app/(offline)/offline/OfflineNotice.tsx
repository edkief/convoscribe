'use client';

import { useSyncExternalStore } from 'react';
import { IconAlert } from '../../(web)/_components/Icons';

const subscribe = (change: () => void) => {
  window.addEventListener('online', change);
  window.addEventListener('offline', change);
  return () => {
    window.removeEventListener('online', change);
    window.removeEventListener('offline', change);
  };
};

/** Why only Record is here (#177), and the way back once the network is. */
export function OfflineNotice() {
  const online = useSyncExternalStore(subscribe, () => navigator.onLine, () => false);
  return (
    <p className="notice warn" role="status">
      <IconAlert size={16} />
      {online ? (
        <span>
          The server couldn’t be reached.{' '}
          {/* A full load, so the server (or the proxy) checks the sign-in. */}
          {/* eslint-disable-next-line @next/next/no-html-link-for-pages */}
          <a href="/">Try the library again</a>; recordings made here upload once it can.
        </span>
      ) : (
        <span>You’re offline. You can record; the library needs a connection, and recordings upload once you’re back.</span>
      )}
    </p>
  );
}
