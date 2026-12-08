import type { Metadata } from 'next';
import { notFound } from 'next/navigation';
import { upstreamOf } from '@/lib/ai-proxy';
import { talkingPointsByDecision } from '@/lib/decision-client';
import { sharingOffered } from '@/lib/shares';
import { listTemplates, resolveTemplate } from '@/lib/summary-templates';
import { KNOWN_SCHEMA, spoken } from '@/lib/transcript-export';
import { requireIdentity, requireService } from '@/lib/web-identity';
import { readSession } from '@/lib/web-session';
import { SessionDetail } from '../../../_components/SessionDetail';
import { ShareButton } from '../../../_components/ShareButton';
import { DeleteSession } from '../../../_components/TrashActions';

const SYNC_ID = /^[0-9A-Za-z-]{1,64}$/;

export async function generateMetadata({ params }: PageProps<'/sessions/[syncId]'>): Promise<Metadata> {
  const { syncId } = await params;
  const identity = SYNC_ID.test(syncId) ? await requireIdentity() : null;
  const session = identity ? await readSession(identity.owner, syncId) : null;
  return { title: session?.view.title ?? 'Session' };
}

/**
 * One of the user's sessions (#80), shown by [SessionDetail]. *Delete* moves
 * it to the trash (#81). Its title, tags, speakers, lines and action items
 * (#84) and talking points (#104) can be edited, unless it comes from a newer
 * app than this server knows. *Share* gives other users a read-only link
 * (#195). A search result (#83) opens it on a line (`?line=`) or the
 * summaries (`?tab=summary`, with `&earlier=1` for an older one). When the
 * server offers a language model, the Summary tab can write the summary
 * (#117) and the Q&A tab can ask about the session (#118); the model can also
 * name the session, tick its talking points and write its marks' full notes
 * (#119), for a user given the language model (#145).
 */
export default async function SessionPage({ params, searchParams }: PageProps<'/sessions/[syncId]'>) {
  const { owner, services } = await requireService('sync');
  const { syncId } = await params;
  if (!SYNC_ID.test(syncId)) notFound();
  const session = await readSession(owner, syncId);
  if (!session) notFound();
  const { meta, view } = session;
  const hasLines = spoken(view).length > 0;
  const newer = (view.schema ?? 0) > KNOWN_SCHEMA;
  // Summarising is a web edit, so only for a session this server can edit, and
  // only for a user given the language model (#145).
  const llm = !newer && !!upstreamOf('llm') && services.has('llm');
  const templates = llm ? await listTemplates(owner) : null;
  const summarise = templates && {
    syncId,
    templates: templates.map(({ key, name }) => ({ key, name })),
    selected: resolveTemplate(view.summaryTemplate, templates).key,
  };
  // Talking points can also be checked by a decision service alone, when switched on (#101, #136).
  const pointCheck =
    !newer && (llm || (talkingPointsByDecision() && services.has('decision'))) && hasLines ? { syncId } : null;

  return (
    <SessionDetail
      syncId={syncId}
      revision={meta.revision}
      view={view}
      editable={!newer}
      newer={newer}
      back={{ href: '/', label: 'All sessions' }}
      base={`/api/web/v1/sessions/${syncId}`}
      audio
      actions={
        <>
          {sharingOffered() && <ShareButton syncId={syncId} hasAudio={!!view.audio} questions={!!upstreamOf('llm')} />}
          <DeleteSession syncId={syncId} revision={meta.revision} title={view.title} />
        </>
      }
      model={{
        summarise,
        assist: llm && hasLines ? { syncId } : null,
        pointCheck,
        ask: llm,
        suggestTitle: llm && (hasLines || view.summaries.length > 0),
      }}
      search={await searchParams}
    />
  );
}
