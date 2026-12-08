import type { Metadata } from 'next';
import { notFound, redirect } from 'next/navigation';
import { servicesOf } from '@/lib/access';
import { upstreamOf } from '@/lib/ai-proxy';
import { HttpError } from '@/lib/http';
import { viewerQa } from '@/lib/share-questions';
import { findShare, openShare, sharingOffered } from '@/lib/shares';
import { KNOWN_SCHEMA } from '@/lib/transcript-export';
import { requireIdentity } from '@/lib/web-identity';
import { readSession } from '@/lib/web-session';
import { IconUsers } from '../../../_components/Icons';
import { NO_MODEL, SessionDetail } from '../../../_components/SessionDetail';

/**
 * A shared page never sends its address, which holds the token, to a site a
 * link on it leads to, and is never indexed.
 */
const PRIVATE: Metadata = { referrer: 'no-referrer', robots: { index: false, follow: false } };

export async function generateMetadata({ params }: PageProps<'/s/[token]'>): Promise<Metadata> {
  if (!sharingOffered()) return PRIVATE;
  await requireIdentity();
  const share = await findShare((await params).token);
  const session = share ? await readSession(share.owner, share.syncId) : null;
  return { ...PRIVATE, title: session?.view.title ?? 'Shared session' };
}

/**
 * A session another user shared by link (#195), read-only: what the owner
 * sees, without editing, deleting or the language model, and without the
 * recording when the share leaves it out. Opening it puts it on the
 * viewer's *Shared with me*; the owner opening their own link goes to their
 * session. A revoked link, or one to a session in the trash, is not found.
 * When the link allows it, a viewer given the language model asks their own
 * questions about it, which only they see (#196).
 */
export default async function SharedSessionPage({ params, searchParams }: PageProps<'/s/[token]'>) {
  if (!sharingOffered()) notFound();
  const { owner: viewer } = await requireIdentity();
  const { token } = await params;
  let share;
  try {
    share = await openShare(token, viewer);
  } catch (err) {
    if (err instanceof HttpError && err.status === 404) notFound();
    throw err;
  }
  if (share.own) redirect(`/sessions/${encodeURIComponent(share.syncId)}`);
  const session = await readSession(share.owner, share.syncId);
  if (!session) notFound();
  const { meta, view } = session;
  const ask = share.allowQuestions && !!upstreamOf('llm') && (await servicesOf(viewer)).has('llm');
  const mine = share.allowQuestions ? await viewerQa(share.id, viewer) : [];

  return (
    <SessionDetail
      syncId={share.syncId}
      revision={meta.revision}
      view={view}
      editable={false}
      newer={(view.schema ?? 0) > KNOWN_SCHEMA}
      back={{ href: '/shared', label: 'Shared with me' }}
      base={`/api/web/v1/shared/${token}`}
      audio={share.includeAudio}
      banner={
        <p className="notice share-banner">
          <IconUsers size={16} /> Shared by {share.owner}. You can read it but not change it
          {share.includeAudio ? '.' : ', and the recording isn’t shared.'}
        </p>
      }
      model={NO_MODEL}
      sharedQa={share.allowQuestions ? { token, ask, mine } : null}
      search={await searchParams}
    />
  );
}
