import '@fontsource-variable/inter';
import type { Metadata, Viewport } from 'next';
import type { ReactNode } from 'react';
import { iconUrl, MANIFEST_URL } from '@/lib/web-app-manifest';
import { pageLocale } from '@/lib/web-identity';
import { ServiceWorker } from './_components/ServiceWorker';
import { TimeZoneCookie } from './_components/TimeZoneCookie';
import './web.css';

export const metadata: Metadata = {
  title: { default: 'ConvoScribe', template: '%s · ConvoScribe' },
  robots: { index: false },
  // Installable (#177): the manifest and icons are public, see MANIFEST_URL.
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

/** The web app's document (#80); the signed-in pages add the app frame in `(app)/layout.tsx`. */
export default async function RootLayout({ children }: { children: ReactNode }) {
  const { zone, zoneKnown } = await pageLocale();
  return (
    <html lang="en">
      <body>
        <ServiceWorker />
        <TimeZoneCookie current={zoneKnown ? zone : undefined} />
        {children}
      </body>
    </html>
  );
}
