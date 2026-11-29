import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import type { RecordingSnapshot } from './record/session';

const state = vi.hoisted(() => ({ snapshot: null as RecordingSnapshot | null, path: '/' }));

vi.mock('next/navigation', () => ({ usePathname: () => state.path }));
vi.mock('./record/session', async (original) => {
  const actual = await original<typeof import('./record/session')>();
  return { ...actual, useRecording: () => state.snapshot ?? actual.IDLE };
});

const { RecordingIndicator } = await import('./RecordingIndicator');
const { IDLE } = await import('./record/session');

describe('RecordingIndicator (#175)', () => {
  it('shows nothing when no recording is in progress', () => {
    state.snapshot = null;
    expect(renderToStaticMarkup(<RecordingIndicator />)).toBe('');
  });

  it('links back to Record and offers Stop while recording elsewhere in the app', () => {
    state.snapshot = { ...IDLE, phase: { kind: 'recording', since: Date.now() } };
    state.path = '/sessions/abc';
    const html = renderToStaticMarkup(<RecordingIndicator />);
    expect(html).toContain('href="/record"');
    expect(html).toContain('Recording');
    expect(html).toContain('aria-label="Stop recording"');
  });

  it('does not link to the page you are on', () => {
    state.snapshot = { ...IDLE, phase: { kind: 'recording', since: Date.now() } };
    state.path = '/record';
    expect(renderToStaticMarkup(<RecordingIndicator />)).not.toContain('href="/record"');
  });

  it('says it is saving after Stop', () => {
    state.snapshot = { ...IDLE, phase: { kind: 'saving' } };
    const html = renderToStaticMarkup(<RecordingIndicator />);
    expect(html).toContain('Saving…');
    expect(html).not.toContain('Stop recording');
  });
});
