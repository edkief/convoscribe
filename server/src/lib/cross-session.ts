import type { LlmMessage } from './llm-client';
import { EXCERPT_GAP, qa, scores, selectChunks, type SessionChunk } from './qa-prompt';
import { fold } from './search-text';
import { chunkTranscript, type PromptLine } from './summary-prompt';

/*
 * Questions across sessions (#180), ported from the app's
 * `CrossSessionRetriever`, `SemanticRanking`, `PromptBuilder.questionAcrossSessions`,
 * `CitationParser` and `SearchText.questionTerms`, so the web picks the
 * excerpts, asks the model and reads its citations as a device does. The
 * shared cases in `cross-session.cases.json` hold both to that.
 */

/** Chunks a sixth of the budget long, as in the Ask tab. */
export const CHUNKS_PER_BUDGET = 6;

/** Most of the budget one session may take. */
export const SESSION_SHARE = 0.4;

/** `firstLine` / `lastLine` of a summary chunk: it is no transcript line. */
export const SUMMARY_LINE = -1;

/** Opening of a summary chunk's text. */
export const SUMMARY_PREFIX = 'Summary: ';

/** Reciprocal-rank fusion constant: a result ranked r adds `1 / (RRF_K + r)`. */
export const RRF_K = 60;

/** Cosine below which a passage does not count as matching the question (the app's `SemanticRanking.MIN_COSINE`). */
export const MIN_COSINE = 0.4;

/**
 * A session a question may be answered from: its spoken lines in time order
 * (a line's index is its index on the session page) and its latest summary.
 * `date` is its day as prompts and citations show it, `yyyy-mm-dd`.
 */
export type SessionSource = {
  id: string;
  title: string;
  date: string;
  language: string;
  lines: PromptLine[];
  summary?: string | null;
};

export type CrossChunk = SessionChunk & { session: string };

/** What one session contributes: its chunks in time order, the summary chunk first. */
export type SessionExcerpts = { id: string; title: string; date: string; language: string; chunks: CrossChunk[]; lines: PromptLine[] };

/** The excerpts picked for a question, by session, in the order the sessions were given. */
export type CrossExcerpts = { sessions: SessionExcerpts[]; excerptCount: number; sessionCount: number };

/** How close a session's passages are to the question: `score` is the best cosine over lines, null when unknown. */
export type SemanticScorer = { score: (session: string, firstLine: number, lastLine: number) => number | null };

/** `source`'s summary chunk, if it has a summary, then its transcript chunks. */
function sessionChunks(source: SessionSource, chunkChars: number): CrossChunk[] {
  const summary = source.summary?.trim();
  const out: CrossChunk[] = [];
  if (summary) {
    out.push({
      text: (SUMMARY_PREFIX + summary.replace(/\n/g, ' ')).slice(0, chunkChars),
      startMs: 0,
      endMs: 0,
      firstLine: SUMMARY_LINE,
      lastLine: SUMMARY_LINE,
      session: source.id,
    });
  }
  for (const chunk of chunkTranscript(source.lines, chunkChars, 0)) out.push({ ...chunk, session: source.id });
  return out;
}

/**
 * The excerpts of `sources` for `question` (and `previous`, the question
 * before it, for follow-ups) within `maxChars`. With `speaker` (the person
 * filter), lines naming that speaker rank higher. With `semantic`, meaning
 * counts as well as words, unless no chunk is close enough in meaning, when
 * the ranking is exactly the words-only one.
 */
export function selectAcross(
  sources: SessionSource[],
  question: string,
  maxChars: number,
  options: { previous?: string | null; speaker?: string | null; semantic?: SemanticScorer | null } = {},
): CrossExcerpts {
  const chunkChars = Math.max(1, Math.floor(maxChars / CHUNKS_PER_BUDGET));
  const chunks = sources.flatMap((source) => sessionChunks(source, chunkChars));
  const query = [question, options.previous, options.speaker].filter((part): part is string => part != null).join(' ');
  let rankScores: number[] | undefined;
  if (options.semantic) {
    const cosines = chunks.map((c) => options.semantic!.score(c.session, c.firstLine, c.lastLine));
    if (cosines.some((c) => (c ?? 0) >= MIN_COSINE)) rankScores = fusedScores(scores(chunks, query), cosines);
  }
  const picked = selectChunks(chunks, query, maxChars, Math.trunc(maxChars * SESSION_SHARE), rankScores).chunks;
  const bySession = new Map<string, CrossChunk[]>();
  for (const chunk of picked) bySession.set(chunk.session, [...(bySession.get(chunk.session) ?? []), chunk]);
  const sessions = sources.flatMap((source) => {
    const own = bySession.get(source.id);
    return own ? [{ id: source.id, title: source.title, date: source.date, language: source.language, chunks: own, lines: source.lines }] : [];
  });
  return { sessions, excerptCount: picked.length, sessionCount: sessions.length };
}

/** `rankings` (best first, each without repeats) merged by reciprocal-rank fusion, best first. */
export function fuse<T>(...rankings: T[][]): T[] {
  const totals = new Map<T, number>();
  for (const ranking of rankings) {
    ranking.forEach((item, rank) => totals.set(item, (totals.get(item) ?? 0) + 1 / (RRF_K + rank + 1)));
  }
  // Stable: ties keep the order first seen, as the app's sortedByDescending does.
  return [...totals.entries()].map(([item, score], i) => ({ item, score, i })).sort((a, b) => b.score - a.score || a.i - b.i).map((e) => e.item);
}

/**
 * One score per chunk from its BM25 score (0 = no shared word) and its
 * cosine (null = its session is not indexed): the sum of `1 / (RRF_K + rank)`
 * over the rankings it takes part in. A chunk takes part in the meaning
 * ranking when its cosine reaches [MIN_COSINE].
 */
export function fusedScores(bm25: number[], cosine: (number | null)[]): number[] {
  const out = bm25.map(() => 0);
  const byDesc = (values: number[]) => (a: number, b: number) => values[b] - values[a] || a - b;
  bm25
    .map((_, i) => i)
    .filter((i) => bm25[i] > 0)
    .sort(byDesc(bm25))
    .forEach((i, rank) => (out[i] += 1 / (RRF_K + rank + 1)));
  const cos = cosine.map((c) => c ?? 0);
  cos
    .map((_, i) => i)
    .filter((i) => cos[i] >= MIN_COSINE)
    .sort(byDesc(cos))
    .forEach((i, rank) => (out[i] += 1 / (RRF_K + rank + 1)));
  return out;
}

// --- Prompt ---

/** The app's `PromptBuilder.QA_ACROSS_PREFIX`; the excerpts follow it. */
export const QA_ACROSS_PREFIX =
  "You answer questions about the user's past recorded conversations. Below are excerpts " +
  'from several conversations, each under a heading `## <title> — <date> (<language>)`; ' +
  'lines start with their time in that conversation, like [12:34], and the speaker. ' +
  '[…] marks a gap within a conversation, and a line starting with "Summary:" is ' +
  "that conversation's saved summary. Answer only from these excerpts; if the answer " +
  'is not in them, say that it is not in the conversations you were given. ' +
  'Answer in the language of the question. After each fact, cite where it comes from ' +
  'as (<title>, <date>, mm:ss), with the title and date exactly as in the heading ' +
  'and the time of the line.\n\nExcerpts:\n';

/** The excerpts as the prompt sends them: a heading per session, a gap marked between chunks not adjacent. */
export function acrossText(excerpts: CrossExcerpts): string {
  return excerpts.sessions
    .map((session) => {
      let text = `## ${session.title} — ${session.date} (${session.language})\n`;
      session.chunks.forEach((chunk, index) => {
        if (index > 0) {
          const previous = session.chunks[index - 1];
          // The summary comes first and runs straight into the transcript.
          const joined = previous.firstLine === SUMMARY_LINE || chunk.firstLine <= previous.lastLine + 1;
          text += joined ? '\n' : EXCERPT_GAP;
        }
        text += chunk.text;
      });
      return text;
    })
    .join('\n\n');
}

/** The messages for a question across sessions, with the recent turns of `history`. */
export function questionAcrossMessages(excerpts: CrossExcerpts, history: LlmMessage[], question: string): LlmMessage[] {
  return qa(QA_ACROSS_PREFIX + acrossText(excerpts), history, question);
}

// --- Citations ---

/**
 * A place an answer cites: the session, the line to open it at (`line`, its
 * index on the session page, and `atMs`; null when only the summary was
 * sent), and the session's title and date as they were, for one deleted since.
 */
export type Citation = { syncId: string; title: string; date: string; line: number | null; atMs: number | null };

/** A session sent with a question, as far as citing it goes: the lines sent, in time order. */
export type CitableSession = { syncId: string; title: string; date: string; lines: { line: number; startMs: number }[] };

/**
 * `(title, yyyy-mm-dd, [h:]mm:ss)` as the prompt asks, and the heading's own
 * form, which models copy: `(title — yyyy-mm-dd (lang), mm:ss)`. The title may
 * hold commas; the date may be followed by the language in brackets; and
 * there may be several times, each in square brackets or not.
 */
const CITATION =
  /\(([^()]+?)\s*(?:,|[—–]|\s-)\s*(\d{4}-\d{2}-\d{2})(?:\s*\([^()]{1,20}\))?\s*,\s*((?:\[?(?:\d{1,2}:)?\d{1,2}:\d{2}]?\s*,\s*)*\[?(?:\d{1,2}:)?\d{1,2}:\d{2}]?)\s*\)/g;

/** One time in a citation's list of times. */
const CITED_TIME = /(?:\d{1,2}:)?\d{1,2}:\d{2}/g;

/** What citations need of `excerpts`: each session and the transcript lines sent of it, in time order. */
export function citable(excerpts: CrossExcerpts): CitableSession[] {
  return excerpts.sessions.map((session) => ({
    syncId: session.id,
    title: session.title,
    date: session.date,
    lines: session.chunks
      .filter((c) => c.firstLine !== SUMMARY_LINE)
      .flatMap((c) => Array.from({ length: c.lastLine - c.firstLine + 1 }, (_, k) => c.firstLine + k))
      .map((line) => ({ line, startMs: session.lines[line].startMs }))
      .sort((a, b) => a.startMs - b.startMs),
  }));
}

/** The citations in `answer`, one per cited time, in the order first cited, without repeats; ones that match no session sent are left out. */
export function parseCitations(answer: string, sessions: CitableSession[]): Citation[] {
  const out: Citation[] = [];
  const seen = new Set<string>();
  for (const match of answer.matchAll(CITATION)) {
    const [, title, date, time] = match;
    const session = citedSession(sessions, title, date);
    if (!session) continue;
    for (const [at] of time.matchAll(CITED_TIME)) {
      const seconds = at.split(':').reduce((total, part) => total * 60 + Number(part), 0);
      const line = [...session.lines].reverse().find((l) => Math.floor(l.startMs / 1000) <= seconds) ?? session.lines[0];
      const citation: Citation = { syncId: session.syncId, title: session.title, date: session.date, line: line?.line ?? null, atMs: line?.startMs ?? null };
      const key = JSON.stringify(citation);
      if (!seen.has(key)) {
        seen.add(key);
        out.push(citation);
      }
    }
  }
  return out;
}

/** The session cited as `title` on `date`: the one with that title (ignoring case and accents), or the only one sent that day. */
function citedSession(sessions: CitableSession[], title: string, date: string): CitableSession | undefined {
  const sameDay = sessions.filter((s) => s.date === date);
  const wanted = fold(title.trim());
  return sameDay.find((s) => fold(s.title.trim()) === wanted) ?? (sameDay.length === 1 ? sameDay[0] : undefined);
}

/** `answer` without its citations, for showing it on its own. */
export function stripCitations(answer: string): string {
  return answer
    .replace(CITATION, '')
    .replace(/[ \t]+([.,;:!?])/g, '$1')
    .replace(/[ \t]{2,}/g, ' ')
    .trim();
}

// --- Question terms ---

/** Common English and French words, folded, that say nothing about what a question is about (the app's `SearchText.STOP_WORDS`). */
export const STOP_WORDS = new Set(
  (
    'a about after all an and any are as at be been before but by can could did do does for from had has have he ' +
    'her him his how i if in into is it its me my no not of on or our out she so than that the their them then ' +
    'there these they this those to up us was we were what when where which who whom why will with would you your ' +
    'say said tell told talk talked mention mentioned au aux avec ce ces cette dans de des du elle en est et il ' +
    'ils je la le les leur lui ma mais me mes moi mon ne nous on ou par pas pour qu que qui quoi quand quel quelle ' +
    'sa se ses son sur ta te tu un une vous comment pourquoi dit parle ete fait'
  ).split(' '),
);

/** The folded words of a question worth looking up: without stop-words and single letters, in order, without repeats. */
export function questionTerms(question: string): string[] {
  const all = [...new Set([...fold(question).matchAll(/[\p{L}\p{N}]+/gu)].map((m) => m[0]))];
  return all.filter((term) => term.length >= 2 && !STOP_WORDS.has(term));
}

// --- Meaning ---

/** A stored passage's place and its cosine with the question. */
export type ScoredPassage = { firstLine: number; lastLine: number; cosine: number };

/**
 * How close each indexed session's passages are to one question (the app's
 * `SemanticMatches`). `sessions` are those with a passage reaching
 * [MIN_COSINE], closest first.
 */
export function semanticMatches(passages: Map<string, ScoredPassage[]>): SemanticScorer & { sessions: string[]; isIndexed: (session: string) => boolean } {
  const sessions = [...passages.entries()]
    .map(([id, list], i) => ({ id, best: Math.max(...list.map((p) => p.cosine)), i }))
    .filter((s) => s.best >= MIN_COSINE)
    .sort((a, b) => b.best - a.best || a.i - b.i)
    .map((s) => s.id);
  return {
    sessions,
    isIndexed: (session) => passages.has(session),
    score(session, firstLine, lastLine) {
      const own = passages.get(session);
      if (!own) return null;
      const summary = firstLine === SUMMARY_LINE;
      const overlapping = own.filter((p) => (summary ? p.firstLine === SUMMARY_LINE : p.firstLine >= 0 && p.firstLine <= lastLine && firstLine <= p.lastLine));
      return overlapping.length ? Math.max(...overlapping.map((p) => p.cosine)) : null;
    },
  };
}
