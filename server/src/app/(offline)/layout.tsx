import '@fontsource-variable/inter';
import type { Metadata, Viewport } from 'next';
import type { ReactNode } from 'react';
import { iconUrl, MANIFEST_URL } from '@/lib/web-app-manifest';
import { ServiceWorker } from '../(web)/_components/ServiceWorker';
import '../(web)/web.css';

export const metadata: Metadata = {
  title: 'Record · ConvoScribe',
  robots: { index: false },
  manifest: MANIFEST_URL,
  icons: { apple: iconUrl(180) },
  appleWebApp: { capable: true, title: 'ConvoScribe', statusBarStyle: 'default' },
};

export const viewport: Viewport = {
  themeColor: [
    { media: '(prefers-color-scheme: light)', color: '#f6f7f9' },
    { media: '(prefers-color-scheme: dark)', color: '#0f1115' },
  ],
};

/**
 * The document of the offline Record screen (#177), apart from the web
 * app's own: that one reads the request (time zone, locale), which would
 * make this page dynamic, and this one must be a static file the service
 * worker can keep and show with no server.
 */
export default function OfflineLayout({ children }: { children: ReactNode }) {
  return (
    <html lang="en">
      <body>
        <ServiceWorker />
        {children}
      </body>
    </html>
  );
}
