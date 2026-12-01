import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import type { AskMessage } from '@/lib/ask-across';
import { AskAcross, basedOn, filtersLabel } from './AskAcross';

const question = (over: Partial<AskMessage> = {}): AskMessage => ({
  id: 1,
  role: 'user',
  content: 'When does the lease start?',
  filters: { language: 'fr', range: 'week', speaker: 'Claire', tag: 'ops' },
  citations: [],
  excerptCount: null,
  sessionCount: null,
  semantic: false,
  createdAt: 0,
  ...over,
});

const answer: AskMessage = {
  ...question(),
  id: 2,
  role: 'assistant',
  content: 'In June (Office move, 2025-10-09, 00:04).',
  filters: null,
  citations: [
    { syncId: 'move', title: 'Office move', date: '2025-10-09', line: 1, atMs: 4000 },
    { syncId: 'gone', title: 'Old chat', date: '2025-10-01', line: null, atMs: null, deleted: true } as never,
  ],
  excerptCount: 3,
  sessionCount: 2,
};

const OPTIONS = { languages: ['en', 'fr'], speakers: ['Claire'], tags: ['ops'] };

describe('ask across sessions on the web (#180)', () => {
  it('shows each answer with its citations, linked to the moment, and what it was based on', () => {
    const html = renderToStaticMarkup(<AskAcross initial={{ messages: [question(), answer], pending: null }} options={OPTIONS} canAsk />);
    expect(html).toContain('href="/sessions/move?line=1"');
    expect(html).toContain('Office move · 2025-10-09 · 00:04');
    expect(html).toContain('Session deleted · Old chat');
    expect(html).not.toContain('/sessions/gone');
    expect(html).toContain('Based on 3 excerpts from 2 sessions');
    expect(html).toContain('fr · Last 7 days · Claire · #ops');
    expect(html).toContain('aria-label="Speaker"');
  });

  it('says how the answer was matched, as the app does', () => {
    expect(basedOn({ excerptCount: 1, sessionCount: 1, semantic: true })).toBe('Based on 1 excerpt from 1 session · matched by meaning');
    expect(basedOn({ excerptCount: 0, sessionCount: 0, semantic: false })).toBe('No session matched the question and filters');
    expect(filtersLabel({ language: null, range: 'any', speaker: null, tag: null })).toBeNull();
  });

  it('shows an empty state, and no field without a language model', () => {
    const html = renderToStaticMarkup(<AskAcross initial={{ messages: [], pending: null }} options={OPTIONS} canAsk={false} />);
    expect(html).toContain('Ask about all your conversations');
    expect(html).not.toContain('<textarea');
    expect(html).toContain('offers no language model');
  });
});
