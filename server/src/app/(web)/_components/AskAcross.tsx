'use client';

import Link from 'next/link';
import { useCallback, useEffect, useRef, useState, type FormEvent, type KeyboardEvent } from 'react';
import type { AskFilters, AskMessage, DateRange, Pending } from '@/lib/ask-across';
import type { Citation } from '@/lib/cross-session';
import { timestamp } from '@/lib/transcript-export';
import { IconSparkle, IconTrash } from './Icons';
import { Markdown } from './Markdown';
import { readEvents } from './ndjson';
import { ConfirmButton } from './TrashActions';

type History = { messages: AskMessage[]; pending: Pending | null };
type Options = { languages: string[]; speakers: string[]; tags: string[] };
type JobEvent = { text?: string; from?: number; done?: boolean; error?: string };

const RANGES: { value: DateRange; label: string }[] = [
  { value: 'any', label: 'Any date' },
  { value: 'week', label: 'Last 7 days' },
  { value: 'month', label: 'Last 30 days' },
  { value: 'year', label: 'This year' },
];

/** How often a dropped connection to a running answer is tried again. */
const RECONNECT_MS = 2000;

/** What a failed question says, by the server's error code. */
export function failure(code: string): string {
  switch (code) {
    case 'no_sessions':
      return 'No session passes these filters.';
    case 'empty_reply':
      return 'The language model wrote nothing. Try again.';
    case 'cancelled':
      return 'Stopped.';
    case 'interrupted':
      return 'The server restarted while answering. Try again.';
    case 'busy':
      return 'The last question is still being answered.';
    case 'not_offered':
      return 'This server no longer offers a language model.';
    case 'too_many_jobs':
      return 'Too many answers are being written at once. Try again in a moment.';
    case 'upstream_rejected':
    case 'upstream_error':
    case 'upstream_unreachable':
      return 'The language model could not be reached or failed. Try again later.';
    case 'unreachable':
      return 'The server could not be reached. Try again.';
    default:
      return 'That did not work. Try again.';
  }
}

/** The line under an answer, as the app words it. */
export function basedOn(answer: Pick<AskMessage, 'excerptCount' | 'sessionCount' | 'semantic'>): string | null {
  if (answer.excerptCount === null || answer.sessionCount === null) return null;
  if (answer.excerptCount === 0) return 'No session matched the question and filters';
  const sessions = `${answer.sessionCount} ${answer.sessionCount === 1 ? 'session' : 'sessions'}`;
  const text = `Based on ${answer.excerptCount} ${answer.excerptCount === 1 ? 'excerpt' : 'excerpts'} from ${sessions}`;
  return answer.semantic ? `${text} · matched by meaning` : text;
}

/** The note under an answer when some sessions had no vectors yet, as the app words it. */
export function unindexedNote(count: number): string {
  return count === 1
    ? '1 session is not indexed for semantic search yet, so it is matched by words only.'
    : `${count} sessions are not indexed for semantic search yet, so they are matched by words only.`;
}

/** The filters a question was asked with, in words; null when it had none. */
export function filtersLabel(filters: AskFilters | null): string | null {
  if (!filters) return null;
  const parts = [
    filters.language,
    filters.range !== 'any' ? RANGES.find((r) => r.value === filters.range)?.label : null,
    filters.speaker,
    filters.tag && `#${filters.tag}`,
  ].filter(Boolean);
  return parts.length ? parts.join(' · ') : null;
}

function CitationChip({ citation }: { citation: Citation & { deleted?: true } }) {
  const at = citation.atMs !== null ? ` · ${timestamp(citation.atMs)}` : '';
  const label = `${citation.title} · ${citation.date}${at}`;
  if (citation.deleted) return <span className="citation deleted">Session deleted · {citation.title}</span>;
  const query = citation.line !== null ? `?line=${citation.line}` : '';
  return (
    <Link className="citation" href={`/sessions/${encodeURIComponent(citation.syncId)}${query}`}>
      {label}
    </Link>
  );
}

function Select({ label, value, onChange, choices, any }: { label: string; value: string | null; onChange: (v: string | null) => void; choices: string[]; any: string }) {
  if (choices.length === 0) return null;
  return (
    <select className={`filter-select${value ? ' on' : ''}`} aria-label={label} value={value ?? ''} onChange={(e) => onChange(e.target.value || null)}>
      <option value="">{any}</option>
      {choices.map((c) => (
        <option key={c} value={c}>
          {c}
        </option>
      ))}
    </select>
  );
}

/**
 * Ask across sessions (#180): the history of questions and answers, the
 * answer being written (followed again after leaving the page or losing the
 * connection), the filters, and the field to ask.
 */
export function AskAcross({ initial, options, canAsk }: { initial: History; options: Options; canAsk: boolean }) {
  const [messages, setMessages] = useState(initial.messages);
  const [pending, setPending] = useState(initial.pending);
  const [text, setText] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [draft, setDraft] = useState('');
  const [filters, setFilters] = useState<AskFilters>({ language: null, range: 'any', speaker: null, tag: null });
  const following = useRef<string | null>(null);

  const refresh = useCallback(async () => {
    const res = await fetch('/api/web/v1/ask', { cache: 'no-store' });
    if (!res.ok) return null;
    const next = (await res.json()) as History;
    setMessages(next.messages);
    return next;
  }, []);

  /** Follow job `jobId` until it ends, reconnecting from the text already shown when the connection drops. */
  const follow = useCallback(
    async (jobId: string) => {
      if (following.current === jobId) return;
      following.current = jobId;
      setText('');
      setError(null);
      let shown = '';
      let ended: string | null | undefined;
      while (following.current === jobId && ended === undefined) {
        try {
          const res = await fetch(`/api/web/v1/ask/jobs/${jobId}?from=${shown.length}`, { cache: 'no-store' });
          const refused = await readEvents<JobEvent>(res, (event) => {
            if (event.text !== undefined && event.from === shown.length) {
              shown += event.text;
              setText(shown);
            }
            if (event.done) ended = null;
            if (event.error) ended = event.error;
          });
          if (refused) ended = refused;
        } catch {
          // Dropped: try again from where it got to.
        }
        if (ended === undefined) await new Promise((resolve) => setTimeout(resolve, RECONNECT_MS));
      }
      if (following.current !== jobId) return;
      following.current = null;
      const next = await refresh();
      setText('');
      if (ended) {
        setError(failure(ended));
        setPending(next?.pending ?? null);
      } else {
        setPending(null);
      }
    },
    [refresh],
  );

  useEffect(() => {
    // Follow again the job still answering when the page was opened: it runs on the server.
    // eslint-disable-next-line react-hooks/set-state-in-effect -- subscribes to a job running on the server
    if (initial.pending) void follow(initial.pending.jobId);
  }, [initial.pending, follow]);

  const running = pending !== null && !error;

  const start = async (body: Record<string, unknown>) => {
    setError(null);
    let res: Response;
    try {
      res = await fetch('/api/web/v1/ask', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ ...body, zone: Intl.DateTimeFormat().resolvedOptions().timeZone }),
      });
    } catch {
      setError(failure('unreachable'));
      return false;
    }
    if (!res.ok) {
      setError(failure(((await res.json().catch(() => ({}))) as { error?: string }).error ?? 'unknown'));
      return false;
    }
    const started = (await res.json()) as Pending;
    setPending(started);
    await refresh();
    void follow(started.jobId);
    return true;
  };

  const submit = async (event?: FormEvent) => {
    event?.preventDefault();
    const question = draft.trim();
    if (!question || running) return;
    if (await start({ question, filters })) setDraft('');
  };

  const onKeyDown = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
      event.preventDefault();
      void submit();
    }
  };

  const stop = async () => {
    if (pending) await fetch(`/api/web/v1/ask/jobs/${pending.jobId}`, { method: 'DELETE' }).catch(() => {});
  };

  const clear = async () => {
    following.current = null;
    await fetch('/api/web/v1/ask', { method: 'DELETE' });
    setPending(null);
    setText('');
    setError(null);
    await refresh();
    return null;
  };

  const last = messages.at(-1);
  const waiting = last?.role === 'user' ? last : null;
  const set = (part: Partial<AskFilters>) => setFilters((f) => ({ ...f, ...part }));

  return (
    <>
      {messages.length === 0 ? (
        <div className="empty-state">
          <span className="empty-icon">
            <IconSparkle size={26} />
          </span>
          <h2>Ask about all your conversations</h2>
          <p>Ask a question and the answer draws on the most relevant parts of any session, citing each one. Use the filters to narrow it to a person, a language, a period or a tag.</p>
        </div>
      ) : (
        <ul className="qa-list ask-list">
          {messages.map((m) => {
            if (m.role === 'user') {
              const label = filtersLabel(m.filters);
              return (
                <li key={m.id} className={m === waiting && running ? 'qa qa-live' : 'qa'}>
                  <p className="question">{m.content}</p>
                  {label && <p className="panel-meta">{label}</p>}
                  {m === waiting && running && (
                    <div aria-live="polite" aria-busy>
                      {text ? <Markdown text={text} /> : <p className="panel-meta">Writing the answer…</p>}
                    </div>
                  )}
                </li>
              );
            }
            const note = basedOn(m);
            return (
              <li key={m.id} className="qa answer">
                <Markdown text={m.content} />
                {m.citations.length > 0 && (
                  <p className="citations">
                    {m.citations.map((c, i) => (
                      <CitationChip key={i} citation={c} />
                    ))}
                  </p>
                )}
                {note && <p className="panel-meta qa-coverage">{note}</p>}
                {m.semantic && !!m.unindexed && <p className="panel-meta">{unindexedNote(m.unindexed)}</p>}
              </li>
            );
          })}
        </ul>
      )}

      {error && (
        <p className="inline-error qa-error" role="alert">
          {error}{' '}
          {waiting && !running && canAsk && (
            <button type="button" className="button ghost" onClick={() => void start({ retry: true })}>
              Ask again
            </button>
          )}
        </p>
      )}

      {canAsk ? (
        <form className="qa-ask ask-form" onSubmit={submit}>
          <div className="ask-filters" role="group" aria-label="Filters">
            <Select label="Language" value={filters.language} onChange={(language) => set({ language })} choices={options.languages} any="Any language" />
            <select className={`filter-select${filters.range !== 'any' ? ' on' : ''}`} aria-label="Date" value={filters.range} onChange={(e) => set({ range: e.target.value as DateRange })}>
              {RANGES.map((r) => (
                <option key={r.value} value={r.value}>
                  {r.label}
                </option>
              ))}
            </select>
            <Select label="Speaker" value={filters.speaker} onChange={(speaker) => set({ speaker })} choices={options.speakers} any="Anyone" />
            <Select label="Tag" value={filters.tag} onChange={(tag) => set({ tag })} choices={options.tags} any="Any tag" />
          </div>
          <textarea
            className="edit-input"
            rows={2}
            maxLength={4000}
            value={draft}
            placeholder="Ask about your conversations…"
            aria-label="Ask about your conversations"
            onChange={(event) => setDraft(event.target.value)}
            onKeyDown={onKeyDown}
          />
          <div className="qa-buttons">
            {running ? (
              <button type="button" className="button" onClick={() => void stop()}>
                Stop
              </button>
            ) : (
              <button type="submit" className="button primary" disabled={!draft.trim()}>
                <IconSparkle size={16} /> Ask
              </button>
            )}
          </div>
        </form>
      ) : (
        <p className="muted">This server offers no language model to you, so questions can&apos;t be asked here.</p>
      )}

      {messages.length > 0 && !running && (
        <div className="qa-clear">
          <ConfirmButton
            label={
              <>
                <IconTrash size={15} /> Clear history
              </>
            }
            className="button ghost"
            title="Clear the history?"
            confirm="Clear"
            onConfirm={clear}
          >
            <p>This removes every question and answer asked across sessions. Sessions are not affected.</p>
          </ConfirmButton>
        </div>
      )}
    </>
  );
}
