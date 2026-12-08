import Link from 'next/link';
import type { ReactNode } from 'react';
import { formatBytes, formatDateTime, formatLength } from '@/lib/format';
import { marksByLine, spoken, timestamp, type Message, type SessionView } from '@/lib/transcript-export';
import { pageLocale } from '@/lib/web-identity';
import { ActionList } from './ActionList';
import { DownloadMenu, type Download } from './DownloadMenu';
import { IconAlert, IconCalendar, IconChevronLeft, IconClock, IconGlobe } from './Icons';
import { MarkList } from './MarkList';
import { Markdown } from './Markdown';
import { PlayerBar, PlayerProvider } from './Player';
import { QaPanel } from './QaPanel';
import { EditableSpeakers, EditableTags, EditableTitle, SessionEditor } from './SessionEditor';
import { SummaryPanel } from './SummaryPanel';
import { TalkingPointList } from './TalkingPointList';
import { Tabs, type Tab } from './Tabs';
import { Transcript } from './Transcript';

/** What the language model may do on the page; null each where it may not. */
export type ModelActions = {
  summarise: { syncId: string; templates: { key: string; name: string }[]; selected: string } | null;
  /** The smaller actions (#119): name the session, write the marks' notes. */
  assist: { syncId: string } | null;
  pointCheck: { syncId: string } | null;
  ask: boolean;
  suggestTitle: boolean;
};

/** A viewer's own Q&A on a shared session (#196). */
export type SharedQa = { token: string; ask: boolean; mine: Message[] };

/** No model actions at all: a read-only page. */
export const NO_MODEL: ModelActions = { summarise: null, assist: null, pointCheck: null, ask: false, suggestTitle: false };

type Props = {
  syncId: string;
  revision: number;
  view: SessionView;
  /** False for a session from a newer app (`newer`) and for a shared one (#195). */
  editable: boolean;
  /** From a newer app than this server knows. */
  newer: boolean;
  back: { href: string; label: string };
  /** Where the recording and transcript downloads are served. */
  base: string;
  /** Whether the recording may be played and downloaded. */
  audio: boolean;
  /** Buttons beside the download menu. */
  actions?: ReactNode;
  /** A line under the header, such as who shared the session. */
  banner?: ReactNode;
  model: ModelActions;
  /** On a shared session (#196): the viewer's own questions, and whether they may ask more. */
  sharedQa?: SharedQa | null;
  search: { line?: string | string[]; tab?: string | string[]; earlier?: string | string[] };
};

/**
 * One session (#80): the transcript beside its summaries, action items,
 * marks and questions, with the recording in a player the transcript
 * follows. The owner's page edits it; a shared one (#195) only shows it.
 */
export async function SessionDetail({ syncId, revision, view, editable, newer, back, base, audio, actions, banner, model, sharedQa, search }: Props) {
  const { zone, locale } = await pageLocale();
  const when = (ms: number | null) => (ms !== null ? formatDateTime(ms, zone, locale) : null);

  const tones = Object.fromEntries(view.speakers.map((s, i) => [s.index, i]));
  const marks = Object.fromEntries(
    [...marksByLine(view)].map(([index, list]) => [index, list.map((m) => ({ ...m, stamp: timestamp(m.atMs) }))]),
  );
  const lines = spoken(view).map((line) => ({ ...line, stamp: timestamp(line.startMs) }));
  const { line, tab, earlier } = search;
  const target = typeof line === 'string' && /^\d{1,7}$/.test(line) && Number(line) < lines.length ? Number(line) : undefined;
  const playable = audio && !!view.audio;
  const downloads: Download[] = [
    ...(audio && view.audio ? [{ href: `${base}/audio?download=1`, label: 'Recording', detail: `WAV · ${formatBytes(view.audio.size)}` }] : []),
    ...(audio && view.cleanAudio
      ? [{ href: `${base}/audio?clean=1&download=1`, label: 'Cleaned recording', detail: `WAV · ${formatBytes(view.cleanAudio.size)}` }]
      : []),
    { href: `${base}/transcript/md`, label: 'Transcript', detail: 'Markdown' },
    { href: `${base}/transcript/srt`, label: 'Subtitles', detail: 'SRT' },
    { href: `${base}/transcript/vtt`, label: 'Subtitles', detail: 'WebVTT' },
  ];
  const tabs = panels(view, when, tones, earlier === '1', editable, model.summarise, { syncId, ask: model.ask }, model.assist, model.pointCheck, sharedQa ?? null);

  return (
    <SessionEditor syncId={syncId} revision={revision} editable={editable}>
      <PlayerProvider src={playable ? `${base}/audio` : null}>
        <div className={playable ? 'page session with-player' : 'page session'}>
          <header className="session-head">
            <Link href={back.href} className="back">
              <IconChevronLeft size={16} /> {back.label}
            </Link>
            <div className="title-row">
              <EditableTitle
                title={view.title}
                syncId={syncId}
                suggest={model.suggestTitle}
                previousTitle={editable && view.titleSource === 'auto' ? view.previousTitle : null}
              />
              <div className="title-actions">
                <DownloadMenu items={downloads} />
                {actions}
              </div>
            </div>
            <div className="session-meta">
              {view.createdAt !== null && (
                <span className="meta-item">
                  <IconCalendar size={15} />
                  {when(view.createdAt)}
                </span>
              )}
              {view.durationMs ? (
                <span className="meta-item">
                  <IconClock size={15} />
                  {formatLength(view.durationMs)}
                </span>
              ) : null}
              {view.language && (
                <span className="meta-item">
                  <IconGlobe size={15} />
                  {languageName(view.language, locale)}
                </span>
              )}
              <EditableTags tags={view.tags} />
            </div>
            {view.speakers.length > 0 && <EditableSpeakers speakers={view.speakers} />}
            {banner}
            {newer && (
              <p className="notice">
                <IconAlert size={16} /> This session comes from a newer version of the app; parts of it may not show here, and it can’t be edited here.
              </p>
            )}
          </header>

          <div className={tabs.length ? 'session-grid' : 'session-grid single'}>
            <section className="card transcript-card" aria-labelledby="transcript-heading">
              <div className="card-head">
                <h2 id="transcript-heading">Transcript</h2>
                <span className="muted">
                  {lines.length} {lines.length === 1 ? 'line' : 'lines'}
                  {playable && ' · tap a sentence to play from there'}
                </span>
              </div>
              <Transcript lines={lines} marks={marks} tones={tones} target={target} />
            </section>
            {tabs.length > 0 && (
              <aside className="card side-panel" aria-label="Notes">
                <Tabs tabs={tabs} label="Session notes" initial={typeof tab === 'string' ? tab : undefined} />
              </aside>
            )}
          </div>
        </div>
        <PlayerBar durationMs={view.durationMs} marks={view.marks.map((m) => ({ atMs: m.atMs, label: `${timestamp(m.atMs)} · ${m.note || 'Mark'}` }))} />
      </PlayerProvider>
    </SessionEditor>
  );
}

/** The language's name for a code like `en`, or the code. */
function languageName(code: string, locale: string): string {
  try {
    const name = new Intl.DisplayNames([locale], { type: 'language' }).of(code);
    return name ? name[0].toUpperCase() + name.slice(1) : code;
  } catch {
    return code;
  }
}

function panels(
  view: SessionView,
  when: (ms: number | null) => string | null,
  tones: Record<number, number>,
  openEarlier: boolean,
  editable: boolean,
  summarise: { syncId: string; templates: { key: string; name: string }[]; selected: string } | null,
  qa: { syncId: string; ask: boolean },
  assist: { syncId: string } | null,
  pointCheck: { syncId: string } | null,
  sharedQa: SharedQa | null,
): Tab[] {
  const tabs: Tab[] = [];
  const summaries = [...view.summaries].reverse();
  const saved = summaries.length > 0 && (
    <>
      <SummaryMeta message={summaries[0]} when={when} />
      <Markdown text={summaries[0].content} />
      {summaries.length > 1 && (
        <details className="earlier" open={openEarlier}>
          <summary>Earlier summaries ({summaries.length - 1})</summary>
          {summaries.slice(1).map((m, i) => (
            <div key={i} className="earlier-item">
              <SummaryMeta message={m} when={when} />
              <Markdown text={m.content} />
            </div>
          ))}
        </details>
      )}
    </>
  );
  if (summaries.length || summarise) {
    tabs.push({
      id: 'summary',
      label: 'Summary',
      content: summarise ? (
        <SummaryPanel {...summarise} hasSummary={summaries.length > 0}>
          {saved}
        </SummaryPanel>
      ) : (
        saved
      ),
    });
  }
  if (view.actionItems.length) {
    const toneOf = Object.fromEntries(view.speakers.map((s) => [s.label.toLowerCase(), tones[s.index] ?? 0]));
    const open = view.actionItems.filter((a) => !a.done).length;
    tabs.push({
      id: 'actions',
      label: 'Actions',
      count: open,
      content: <ActionList items={view.actionItems} tones={toneOf} />,
    });
  }
  if (view.marks.length) {
    tabs.push({
      id: 'marks',
      label: 'Marks',
      count: view.marks.length,
      content: <MarkList marks={view.marks} write={assist} />,
    });
  }
  if (sharedQa && (sharedQa.ask || sharedQa.mine.length || view.questions.length)) {
    // A viewer's own questions first; the owner's stay readable below them (#196).
    tabs.push({
      id: 'questions',
      label: 'Q&A',
      count: sharedQa.mine.filter((m) => m.role === 'USER').length || undefined,
      content: (
        <>
          <QaPanel syncId={qa.syncId} questions={sharedQa.mine} ask={sharedQa.ask} shared={{ token: sharedQa.token }} />
          {view.questions.length > 0 && (
            <details className="earlier">
              <summary>The owner’s questions ({view.questions.filter((m) => m.role === 'USER').length})</summary>
              <QaPanel syncId={qa.syncId} questions={view.questions} ask={false} />
            </details>
          )}
        </>
      ),
    });
  } else if (view.questions.length || qa.ask) {
    tabs.push({
      id: 'questions',
      label: 'Q&A',
      count: view.questions.filter((m) => m.role === 'USER').length || undefined,
      content: <QaPanel {...qa} questions={view.questions} />,
    });
  }
  // Next to the summary. Without points too where they can be added, unless
  // it would be the only tab, which would take the transcript's full width.
  if (view.talkingPoints.length || (editable && tabs.length)) {
    tabs.splice(tabs[0]?.id === 'summary' ? 1 : 0, 0, {
      id: 'points',
      label: 'Talking points',
      count: view.talkingPoints.length ? view.talkingPoints.filter((p) => !p.covered).length : undefined,
      content: <TalkingPointList points={view.talkingPoints} check={pointCheck} />,
    });
  }
  return tabs;
}

function SummaryMeta({ message, when }: { message: Message; when: (ms: number | null) => string | null }) {
  const text = [message.templateName, when(message.createdAt)].filter(Boolean).join(' · ');
  return text ? <p className="panel-meta">{text}</p> : null;
}
