import type { Metadata } from 'next';
import Link from 'next/link';
import { notFound } from 'next/navigation';
import { formatDateTime, formatLength } from '@/lib/format';
import { listShares, originOf, sharedWithMe, sharePath, shareJson, sharingOffered } from '@/lib/shares';
import { pageLocale, requireIdentity } from '@/lib/web-identity';
import { headers } from 'next/headers';
import { IconClock, IconUsers } from '../../_components/Icons';
import { OwnShareList } from '../../_components/ShareButton';

export const metadata: Metadata = { title: 'Shared' };

/**
 * Sharing (#195): *Shared with me*, every session another user shared that
 * this user has opened, while its link still opens; and *Shared by you*,
 * every link this user made, to copy again or revoke.
 */
export default async function SharedPage() {
  if (!sharingOffered()) notFound();
  const { owner } = await requireIdentity();
  const { zone, locale } = await pageLocale();
  const date = (ms: number) => formatDateTime(ms, zone, locale);
  const requestHeaders = new Headers(await headers());
  const origin = originOf(requestHeaders, 'http://web/');
  const [received, made] = await Promise.all([sharedWithMe(owner), listShares(owner)]);

  return (
    <div className="page library">
      <header className="page-head">
        <div>
          <p className="eyebrow">Library</p>
          <h1>Shared</h1>
          <p className="page-intro">Sessions other people shared with you, and the links you made to yours.</p>
        </div>
      </header>

      <section className="share-section" aria-labelledby="shared-with-me">
        <h2 id="shared-with-me">Shared with me</h2>
        {received.length === 0 ? (
          <div className="empty-state">
            <span className="empty-icon">
              <IconUsers size={26} />
            </span>
            <p>When you open a link someone shared with you, the session is listed here.</p>
          </div>
        ) : (
          <ul className="rows">
            {received.map((item) => (
              <li key={item.token} className="row">
                <Link href={sharePath(item.token)} className="row-main">
                  <span className="row-title">{item.title || 'Untitled session'}</span>
                  <span className="row-preview">
                    Shared by {item.owner}
                    {item.recordedAt !== null && ` · recorded ${date(item.recordedAt)}`}
                  </span>
                </Link>
                <span className="meta-item row-length" title="Length">
                  {item.durationMs ? (
                    <>
                      <IconClock size={14} />
                      {formatLength(item.durationMs)}
                    </>
                  ) : null}
                </span>
              </li>
            ))}
          </ul>
        )}
      </section>

      <section className="share-section" aria-labelledby="shared-by-you">
        <h2 id="shared-by-you">Shared by you</h2>
        <OwnShareList initial={made.map((share) => ({ ...shareJson(share, origin), createdLabel: date(share.createdAt) }))} />
      </section>
    </div>
  );
}
