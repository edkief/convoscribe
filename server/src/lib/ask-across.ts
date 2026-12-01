import { and, asc, desc, eq, gte, inArray, sql } from 'drizzle-orm';
import { askAcrossMessages, documents, llmJobs, sessionIndex, sessionText } from '@/db/schema';
import {
  citable,
  parseCitations,
  questionAcrossMessages,
  questionTerms,
  selectAcross,
  fuse,
  type Citation,
  type CrossExcerpts,
  type SemanticScorer,
  type SessionSource,
} from './cross-session';
import { db } from './db';
import { getDocumentMeta, readManifest } from './documents';
import { env } from './env';
import { dayStart, isoDate } from './format';
import { HttpError } from './http';
import type { LlmMessage } from './llm-client';
import { cancelJob, isRunning, JobError, startJob } from './llm-jobs';
import { spokenToAll } from './semantic/passages';
import { matchMeaning } from './semantic/search';
import { fold } from './search-text';
import { sessionView, spoken } from './transcript-export';

/*
 * Ask across sessions from the web app (#180): pick the sessions and the
 * excerpts a question is answered from as the app's `AskAcrossViewModel`
 * does, and answer it in a language-model job (#179) that saves the answer
 * with its citations to the user's history when it is done.
 */

/** The longest question taken, so a pasted page can't fill the prompt. */
export const QUESTION_MAX = 4000;

/** Most sessions a question is answered from (the app's `SessionSearch.MAX_CANDIDATES`). */
export const MAX_CANDIDATES = 20;

/** Sessions used when no line shares a word with the question (`FALLBACK_SESSIONS`). */
export const FALLBACK_SESSIONS = 5;

/** Matching sessions read before the speaker filter (`MAX_SCANNED`). */
const MAX_SCANNED = 500;

/** Manifests read at once while gathering the sessions. */
const READ_AT_ONCE = 5;

export const DATE_RANGES = ['any', 'week', 'month', 'year'] as const;
export type DateRange = (typeof DATE_RANGES)[number];

/** The filters a question is asked with; null or absent means any. */
export type AskFilters = { language: string | null; range: DateRange; speaker: string | null; tag: string | null };

export const NO_FILTERS: AskFilters = { language: null, range: 'any', speaker: null, tag: null };

const DAY_MS = 24 * 60 * 60 * 1000;

/** Filters as a request or a stored row has them, each part checked; anything odd means any. */
export function filtersOf(value: unknown): AskFilters {
  const v = (value && typeof value === 'object' ? value : {}) as Record<string, unknown>;
  const text = (x: unknown, max: number) => (typeof x === 'string' && x.trim() ? x.trim().slice(0, max) : null);
  return {
    language: text(v.language, 32),
    range: DATE_RANGES.includes(v.range as DateRange) ? (v.range as DateRange) : 'any',
    speaker: text(v.speaker, 200),
    tag: text(v.tag, 200),
  };
}

/** The earliest `createdAt` `range` lets through, at `now` in `zone` (the app's `DateRange.since`). */
export function since(range: DateRange, now: number, zone: string): number {
  switch (range) {
    case 'any':
      return 0;
    case 'week':
      return now - 7 * DAY_MS;
    case 'month':
      return now - 30 * DAY_MS;
    case 'year':
      return dayStart(`${isoDate(now, zone).slice(0, 4)}-01-01`, zone) ?? 0;
  }
}

type IndexedSession = { syncId: string; title: string | null; createdAt: number; language: string | null; speakers: string[]; manifestHash: string };

const live = and(
  eq(documents.owner, sessionIndex.owner),
  eq(documents.kind, 'session'),
  eq(documents.syncId, sessionIndex.syncId),
  eq(documents.deleted, false),
);

/** `owner`'s live sessions passing `filters`, newest first. */
export async function filteredSessions(owner: string, filters: AskFilters, now: number, zone: string): Promise<IndexedSession[]> {
  const rows = await db()
    .select({
      syncId: sessionIndex.syncId,
      title: sessionIndex.title,
      createdAt: sessionIndex.createdAt,
      language: sessionIndex.language,
      speakers: sessionIndex.speakers,
      manifestHash: sessionIndex.manifestHash,
    })
    .from(sessionIndex)
    .innerJoin(documents, live)
    .where(
      and(
        eq(sessionIndex.owner, owner),
        filters.language ? eq(sessionIndex.language, filters.language) : undefined,
        filters.range !== 'any' ? gte(sessionIndex.createdAt, since(filters.range, now, zone)) : undefined,
        filters.tag ? sql`${sessionIndex.tags} @> array[${filters.tag}]::text[]` : undefined,
      ),
    )
    .orderBy(desc(sessionIndex.createdAt), desc(sessionIndex.syncId));
  if (!filters.speaker) return rows;
  const wanted = fold(filters.speaker.trim());
  return rows.filter((r) => r.speakers.some((s) => fold(s.trim()) === wanted));
}

/**
 * The sessions to answer `lookup` from (the app's `SessionSearch.candidates`):
 * those with the most transcript lines matching any of its words, best first,
 * at most [MAX_CANDIDATES], within `sessions`. With `close` (sessions close in
 * meaning, closest first) the two rankings are fused. When nothing matches,
 * the newest [FALLBACK_SESSIONS].
 */
export async function candidates(owner: string, lookup: string, sessions: IndexedSession[], close: string[] = []): Promise<IndexedSession[]> {
  if (sessions.length === 0) return [];
  const byId = new Map(sessions.map((s) => [s.syncId, s]));
  const terms = questionTerms(lookup);
  let hits: string[] = [];
  if (terms.length > 0) {
    const query = terms.map((t) => `'${t}':*`).join(' | ');
    const count = sql<number>`count(*)::int`;
    const rows = await db()
      .select({ syncId: sessionText.syncId, hits: count, createdAt: sessionIndex.createdAt })
      .from(sessionText)
      .innerJoin(sessionIndex, and(eq(sessionIndex.owner, sessionText.owner), eq(sessionIndex.syncId, sessionText.syncId)))
      .where(and(eq(sessionText.owner, owner), eq(sessionText.source, 'line'), sql`${sessionText.words} @@ ${query}::tsquery`))
      .groupBy(sessionText.syncId, sessionIndex.createdAt)
      .orderBy(desc(count), desc(sessionIndex.createdAt), desc(sessionText.syncId))
      .limit(MAX_SCANNED);
    hits = rows.map((r) => r.syncId).filter((id) => byId.has(id)).slice(0, MAX_CANDIDATES);
  }
  const near = close.filter((id) => byId.has(id));
  const chosen = near.length > 0 ? fuse(hits, near).slice(0, MAX_CANDIDATES) : hits.length > 0 ? hits : sessions.slice(0, FALLBACK_SESSIONS).map((s) => s.syncId);
  return chosen.map((id) => byId.get(id)!);
}

/**
 * A session to answer from, and for each of its lines the index among every
 * line of the session, which passage vectors count in.
 */
export type Source = SessionSource & { toAll: number[] };

/** What `session` is answered from: its spoken lines, latest summary and day in `zone`. Null when it can't be read. */
async function sourceOf(owner: string, session: IndexedSession, zone: string): Promise<Source | null> {
  const meta = await getDocumentMeta(owner, 'session', session.syncId);
  if (!meta || meta.deleted || !meta.manifestHash) return null;
  let manifest: unknown;
  try {
    manifest = JSON.parse(Buffer.from(await readManifest(owner, 'session', session.syncId, meta.manifestHash)).toString('utf8'));
  } catch (err) {
    console.warn(`ask across: couldn't read ${session.syncId} of ${owner}`, err);
    return null;
  }
  const view = sessionView(manifest);
  return {
    id: session.syncId,
    title: view.title,
    date: isoDate(session.createdAt, zone),
    language: session.language ?? view.language ?? '',
    lines: spoken(view).map(({ startMs, endMs, speaker, text }) => ({ startMs, endMs, speaker, text })),
    summary: view.summaries.at(-1)?.content ?? null,
    toAll: spokenToAll(manifest),
  };
}

/** The sources of `sessions`, in their order, a few manifests at a time. */
export async function sourcesOf(owner: string, sessions: IndexedSession[], zone: string): Promise<Source[]> {
  const out: (Source | null)[] = [];
  for (let i = 0; i < sessions.length; i += READ_AT_ONCE) {
    out.push(...(await Promise.all(sessions.slice(i, i + READ_AT_ONCE).map((s) => sourceOf(owner, s, zone)))));
  }
  return out.filter((s): s is Source => s !== null);
}

/**
 * How meaning takes part in one question (#180): the sessions close to it,
 * closest first, the best cosine over a session's lines (counted among every
 * line), and which sessions have vectors. Null when it can't: no embeddings
 * service, or embedding the question failed. Words alone, then.
 */
export type Meaning = SemanticScorer & { sessions: string[]; isIndexed: (session: string) => boolean };
export type MeaningFinder = (owner: string, lookup: string, signal: AbortSignal) => Promise<Meaning | null>;

let findMeaning: MeaningFinder = matchMeaning;

/** Replace how questions are matched by meaning (tests only); none restores the embeddings service. */
export function setMeaningFinder(finder?: MeaningFinder) {
  findMeaning = finder ?? matchMeaning;
}

/** `meaning`'s scorer for chunks of `sources`, whose lines are the session page's. */
function chunkScorer(meaning: Meaning, sources: Source[]): SemanticScorer {
  const toAll = new Map(sources.map((s) => [s.id, s.toAll]));
  return {
    score(session, firstLine, lastLine) {
      const map = toAll.get(session);
      if (!map || firstLine < 0) return meaning.score(session, firstLine, lastLine);
      return meaning.score(session, map[firstLine], map[lastLine]);
    },
  };
}

export type Picked = { excerpts: CrossExcerpts; messages: LlmMessage[]; semantic: boolean; unindexed: number };

/**
 * The excerpts and messages for `question` with `filters`, as the app's
 * `AskAcrossViewModel.answer` picks them: the question and the one before it
 * are looked up together, so a follow-up finds what it follows.
 */
export async function pick(
  owner: string,
  { question, history, filters, zone, maxChars, now = Date.now(), signal = new AbortController().signal }: {
    question: string;
    history: LlmMessage[];
    filters: AskFilters;
    zone: string;
    maxChars: number;
    now?: number;
    signal?: AbortSignal;
  },
): Promise<Picked> {
  const previous = history.findLast((m) => m.role === 'user' && m.content !== question)?.content ?? null;
  const lookup = [question, previous].filter(Boolean).join(' ');
  const sessions = await filteredSessions(owner, filters, now, zone);
  if (sessions.length === 0) throw new JobError('no_sessions');
  let meaning: Meaning | null = null;
  try {
    meaning = await findMeaning(owner, lookup, signal);
  } catch (err) {
    console.warn('ask across: matching by meaning failed; using words only', err);
  }
  const chosen = await candidates(owner, lookup, sessions, meaning?.sessions ?? []);
  const sources = await sourcesOf(owner, chosen, zone);
  const excerpts = selectAcross(sources, question, maxChars, {
    previous,
    speaker: filters.speaker,
    semantic: meaning && chunkScorer(meaning, sources),
  });
  return {
    excerpts,
    messages: questionAcrossMessages(excerpts, history, question),
    semantic: meaning !== null,
    unindexed: meaning ? sessions.filter((s) => !meaning.isIndexed(s.syncId)).length : 0,
  };
}

// --- History and the job ---

export type AskMessage = {
  id: number;
  role: 'user' | 'assistant';
  content: string;
  filters: AskFilters | null;
  /** `deleted` when the cited session is no longer in the library. */
  citations: (Citation & { deleted?: true })[];
  excerptCount: number | null;
  sessionCount: number | null;
  semantic: boolean;
  /** Sessions passing the filters with no vectors yet, matched by words only. */
  unindexed: number | null;
  createdAt: number;
};

/** A question still waiting for its answer: the job answering it. */
export type Pending = { questionId: number; jobId: string };

const toMessage = (row: typeof askAcrossMessages.$inferSelect): AskMessage => ({
  id: row.id,
  role: row.role === 'assistant' ? 'assistant' : 'user',
  content: row.content,
  filters: row.role === 'user' ? filtersOf(row.filters) : null,
  citations: Array.isArray(row.citations) ? (row.citations as Citation[]) : [],
  excerptCount: row.excerptCount,
  sessionCount: row.sessionCount,
  semantic: row.semantic,
  unindexed: row.unindexed,
  createdAt: row.createdAt.getTime(),
});

/**
 * `owner`'s questions and answers, oldest first, and the job answering the
 * last question when it has no answer yet and its job is still known, so a
 * page can follow it again (it may have failed: following says so).
 */
export async function history(owner: string): Promise<{ messages: AskMessage[]; pending: Pending | null }> {
  const rows = await db().select().from(askAcrossMessages).where(eq(askAcrossMessages.owner, owner)).orderBy(asc(askAcrossMessages.id));
  const last = rows.at(-1);
  let pending: Pending | null = null;
  if (last?.role === 'user' && last.jobId) {
    const [job] = await db()
      .select({ id: llmJobs.id })
      .from(llmJobs)
      .where(and(eq(llmJobs.id, last.jobId), eq(llmJobs.owner, owner)));
    if (job) pending = { questionId: last.id, jobId: last.jobId };
  }
  const messages = rows.map(toMessage);
  const cited = [...new Set(messages.flatMap((m) => m.citations.map((c) => c.syncId)))];
  if (cited.length > 0) {
    const live = new Set(
      (
        await db()
          .select({ syncId: documents.syncId })
          .from(documents)
          .where(and(eq(documents.owner, owner), eq(documents.kind, 'session'), eq(documents.deleted, false), inArray(documents.syncId, cited)))
      ).map((r) => r.syncId),
    );
    for (const m of messages) m.citations = m.citations.map((c) => (live.has(c.syncId) ? c : { ...c, deleted: true }));
  }
  return { messages, pending };
}

/** The turns before message `beforeId`, as chat history. */
async function turnsBefore(owner: string, beforeId: number): Promise<LlmMessage[]> {
  const rows = await db()
    .select({ role: askAcrossMessages.role, content: askAcrossMessages.content })
    .from(askAcrossMessages)
    .where(and(eq(askAcrossMessages.owner, owner), sql`${askAcrossMessages.id} < ${beforeId}`))
    .orderBy(asc(askAcrossMessages.id));
  return rows.map((r) => ({ role: r.role === 'assistant' ? 'assistant' : 'user', content: r.content }));
}

/**
 * Ask `question` across `owner`'s sessions with `filters`, or, with `retry`,
 * ask the last question again with its own filters. Saves the question, then
 * starts the job that picks the excerpts, asks the model and saves the answer
 * with its citations. A 409 `busy` while an earlier question is being answered.
 */
export async function ask(
  owner: string,
  request: { question: string; filters: AskFilters; zone: string } | { retry: true; zone: string },
): Promise<{ questionId: number; jobId: string }> {
  const { messages, pending } = await history(owner);
  if (pending && isRunning(owner, pending.jobId)) throw new HttpError(409, 'busy');
  let questionId: number;
  let question: string;
  let filters: AskFilters;
  if ('retry' in request) {
    const last = messages.at(-1);
    if (last?.role !== 'user') throw new HttpError(409, 'nothing_to_retry');
    ({ id: questionId, content: question } = last);
    filters = last.filters ?? NO_FILTERS;
  } else {
    question = request.question;
    filters = request.filters;
    const [row] = await db().insert(askAcrossMessages).values({ owner, role: 'user', content: question, filters }).returning({ id: askAcrossMessages.id });
    questionId = row.id;
  }
  const turns = await turnsBefore(owner, questionId);
  const maxChars = env().LLM_MAX_TRANSCRIPT_CHARS;
  let picked: Picked | null = null;
  // The answer row names its job too; the job only gets that far once this has returned.
  let jobId = '';
  jobId = await startJob(
    owner,
    async (signal) => {
      picked = await pick(owner, { question, history: turns, filters, zone: request.zone, maxChars, signal });
      return picked.messages;
    },
    {
      onDone: async (answer) => {
        const { excerpts, semantic, unindexed } = picked!;
        await db()
          .insert(askAcrossMessages)
          .values({
            owner,
            role: 'assistant',
            content: answer,
            citations: parseCitations(answer, citable(excerpts)),
            excerptCount: excerpts.excerptCount,
            sessionCount: excerpts.sessionCount,
            semantic,
            unindexed: semantic ? unindexed : null,
            jobId,
          });
      },
    },
  );
  await db().update(askAcrossMessages).set({ jobId }).where(eq(askAcrossMessages.id, questionId));
  return { questionId, jobId };
}

/** Forget `owner`'s questions and answers, cancelling one being answered. */
export async function clearHistory(owner: string): Promise<void> {
  const { pending } = await history(owner);
  if (pending && isRunning(owner, pending.jobId)) await cancelJob(owner, pending.jobId).catch(() => {});
  await db().delete(askAcrossMessages).where(eq(askAcrossMessages.owner, owner));
}

/** The choices the filters offer: languages, speaker names and tags of `owner`'s live sessions. */
export async function filterOptions(owner: string): Promise<{ languages: string[]; speakers: string[]; tags: string[] }> {
  const rows = await db()
    .select({ language: sessionIndex.language, speakers: sessionIndex.speakers, tags: sessionIndex.tags })
    .from(sessionIndex)
    .innerJoin(documents, live)
    .where(eq(sessionIndex.owner, owner))
    .orderBy(desc(sessionIndex.createdAt));
  const languages = [...new Set(rows.map((r) => r.language).filter((l): l is string => !!l?.trim()))];
  const speakers = new Map<string, string>();
  for (const name of rows.flatMap((r) => r.speakers)) {
    const trimmed = name.trim();
    // The default "Speaker N" labels name nobody.
    if (trimmed && !/^Speaker \d+$/.test(trimmed) && !speakers.has(fold(trimmed))) speakers.set(fold(trimmed), trimmed);
  }
  const byName = (a: string, b: string) => a.localeCompare(b, undefined, { sensitivity: 'base' });
  return { languages, speakers: [...speakers.values()].sort(byName), tags: [...new Set(rows.flatMap((r) => r.tags))].sort(byName) };
}
