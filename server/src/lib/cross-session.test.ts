import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import {
  citable,
  fusedScores,
  parseCitations,
  questionAcrossMessages,
  questionTerms,
  selectAcross,
  semanticMatches,
  stripCitations,
  fuse,
  type CitableSession,
  type ScoredPassage,
  type SessionSource,
} from './cross-session';
import type { LlmMessage } from './llm-client';
import { passagesHash, passagesOf, type Passage } from './semantic/passages';
import type { PromptLine } from './summary-prompt';

/** Shared with the app's `CrossSessionCasesTest`: both ports must give these. */
const cases = JSON.parse(readFileSync(new URL('./cross-session.cases.json', import.meta.url), 'utf8')) as {
  sessions: Record<string, SessionSource>;
  select: {
    name: string;
    sessions: string[];
    question: string;
    previous?: string;
    speaker?: string;
    maxChars: number;
    history?: LlmMessage[];
    semantic?: Record<string, ScoredPassage[]>;
    expected: {
      sessions: { id: string; chunks: { firstLine: number; lastLine: number; text: string }[] }[];
      excerptCount: number;
      sessionCount: number;
      semanticSessions: string[] | null;
      messages: LlmMessage[];
      citable: CitableSession[];
    };
  }[];
  fusedScores: { name: string; bm25: number[]; cosine: (number | null)[]; expected: number[] }[];
  citations: { sessions: CitableSession[]; cases: { name: string; answer: string; expected: unknown }[] };
  strip: { answer: string; expected: string }[];
  questionTerms: { question: string; expected: string[] }[];
  passages: { name: string; lines: PromptLine[]; summary: string | null; expected: { passages: Passage[]; hash: string } }[];
};

describe('cross-session retrieval, as the app does it (#180)', () => {
  it.each(cases.select.map((c) => [c.name, c] as const))('selects: %s', (_name, c) => {
    const semantic = c.semantic ? semanticMatches(new Map(Object.entries(c.semantic))) : null;
    const excerpts = selectAcross(
      c.sessions.map((id) => cases.sessions[id]),
      c.question,
      c.maxChars,
      { previous: c.previous, speaker: c.speaker, semantic },
    );
    expect(excerpts.sessions.map((s) => ({ id: s.id, chunks: s.chunks.map(({ firstLine, lastLine, text }) => ({ firstLine, lastLine, text })) }))).toEqual(c.expected.sessions);
    expect(excerpts.excerptCount).toBe(c.expected.excerptCount);
    expect(excerpts.sessionCount).toBe(c.expected.sessionCount);
    expect(semantic?.sessions ?? null).toEqual(c.expected.semanticSessions);
    expect(questionAcrossMessages(excerpts, c.history ?? [], c.question)).toEqual(c.expected.messages);
    expect(citable(excerpts)).toEqual(c.expected.citable);
  });

  it.each(cases.fusedScores.map((c) => [c.name, c] as const))('fuses scores: %s', (_name, c) => {
    expect(fusedScores(c.bm25, c.cosine)).toEqual(c.expected);
  });

  it.each(cases.citations.cases.map((c) => [c.name, c] as const))('reads citations: %s', (_name, c) => {
    expect(parseCitations(c.answer, cases.citations.sessions)).toEqual(c.expected);
  });

  it.each(cases.strip.map((c) => [c.answer, c] as const))('strips citations: %s', (_answer, c) => {
    expect(stripCitations(c.answer)).toBe(c.expected);
  });

  it.each(cases.questionTerms.map((c) => [c.question, c] as const))('looks up the words of: %s', (_question, c) => {
    expect(questionTerms(c.question)).toEqual(c.expected);
  });

  it.each(cases.passages.map((c) => [c.name, c] as const))('cuts passages to embed: %s', (_name, c) => {
    const passages = passagesOf(c.lines, c.summary);
    expect(passages).toEqual(c.expected.passages);
    expect(passagesHash(passages)).toBe(c.expected.hash);
  });

  it('never lets one session take more than its share of the budget', () => {
    const long = (id: string): SessionSource => ({
      id,
      title: id,
      date: '2025-12-01',
      language: 'en',
      lines: Array.from({ length: 40 }, (_, i) => ({ startMs: i * 1000, endMs: (i + 1) * 1000, speaker: null, text: `budget line ${i} of ${id}` })),
    });
    const excerpts = selectAcross([long('a'), long('b'), long('c')], 'budget', 3000);
    for (const session of excerpts.sessions) {
      expect(session.chunks.reduce((sum, c) => sum + c.text.length + 5, 0)).toBeLessThanOrEqual(1200);
    }
    expect(excerpts.sessionCount).toBe(3);
  });

  it('merges rankings by reciprocal rank', () => {
    expect(fuse(['a', 'b', 'c'], ['c', 'd'])).toEqual(['c', 'a', 'b', 'd']);
  });
});
