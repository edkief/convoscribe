import { describe, expect, it, vi } from 'vitest';
import type { AsrBundle } from './asr-catalog';
import type { RecorderEvents, Recording } from './recorder';
import { RecordingSession, type SessionDeps } from './session';

const bundle = { id: 'kroko-en', language: 'en' } as AsrBundle;
const line = { startMs: 0, endMs: 900, text: 'hello', tokens: [] };

/** A session over fakes, the recorder's events captured for the test to fire. */
function setup(options: { startFails?: Error; stopFails?: Error; lines?: Recording['lines'] } = {}) {
  let events: RecorderEvents | null = null;
  const recorder = {
    stop: vi.fn(async (): Promise<Recording> => {
      if (options.stopFails) throw options.stopFails;
      return { sha256: 'a'.repeat(64), size: 4400, durationMs: 1200, lines: options.lines === undefined ? [line] : options.lines };
    }),
    abort: vi.fn(),
  };
  const release = vi.fn();
  const unload = { addEventListener: vi.fn(), removeEventListener: vi.fn() };
  const deps = {
    startRecorder: vi.fn(async (_syncId: string, _bundle: AsrBundle | null, e: RecorderEvents) => {
      if (options.startFails) throw options.startFails;
      events = e;
      return recorder;
    }),
    holdLock: vi.fn(async () => release),
    putDraft: vi.fn(async () => {}),
    appendDraftLine: vi.fn(async () => {}),
    markDraftDropped: vi.fn(async () => {}),
    discardRecording: vi.fn(async () => {}),
    enqueue: vi.fn(async () => {}),
    persist: vi.fn(),
    now: () => 1000,
    uuid: () => 'sync-1',
    zone: () => 'Europe/Paris',
    unload,
  } satisfies SessionDeps;
  const session = new RecordingSession(deps);
  return { session, deps, recorder, release, unload, events: () => events! };
}

describe('RecordingSession (#175)', () => {
  it('starts with a draft and the recording lock held, and warns before unloading', async () => {
    const { session, deps, release, unload } = setup();
    const seen: string[] = [];
    session.subscribe(() => seen.push(session.getSnapshot().phase.kind));
    await session.start({ bundle, language: 'en' });
    expect(session.getSnapshot().phase).toEqual({ kind: 'recording', since: 1000 });
    expect(seen).toEqual(['starting', 'recording']);
    expect(deps.holdLock).toHaveBeenCalledWith('convoscribe-recording:sync-1');
    expect(deps.putDraft).toHaveBeenCalledWith({
      syncId: 'sync-1',
      createdAt: 1000,
      language: 'en',
      zone: 'Europe/Paris',
      asrModel: 'kroko-en',
      transcriptDropped: false,
    });
    expect(deps.startRecorder).toHaveBeenCalledWith('sync-1', bundle, expect.anything());
    expect(release).not.toHaveBeenCalled();
    expect(unload.addEventListener).toHaveBeenCalledWith('beforeunload', expect.any(Function));
  });

  it('shows the live transcript and saves its lines to the draft', async () => {
    const { session, deps, events } = setup();
    await session.start({ bundle, language: 'en' });
    events().level(0.2);
    events().partial('hel');
    events().line(line);
    events().transcription({ kind: 'dropped', reason: 'Too slow.' });
    const snap = session.getSnapshot();
    expect(snap.level).toBe(0.2);
    expect(snap.partial).toBe('hel');
    expect(snap.lines).toEqual([line]);
    expect(snap.transcription).toEqual({ kind: 'dropped', reason: 'Too slow.' });
    expect(deps.appendDraftLine).toHaveBeenCalledWith('sync-1', line);
    expect(deps.markDraftDropped).toHaveBeenCalledWith('sync-1');
  });

  it('queues the recording on stop and releases the lock', async () => {
    const { session, deps, release, unload } = setup();
    await session.start({ bundle, language: 'en' });
    await session.stop();
    expect(deps.enqueue).toHaveBeenCalledWith(
      expect.objectContaining({ syncId: 'sync-1', size: 4400, durationMs: 1200, asrModel: 'kroko-en', lines: [line], zone: 'Europe/Paris' }),
    );
    expect(session.getSnapshot().phase).toEqual({ kind: 'saved', transcript: true });
    expect(release).toHaveBeenCalledOnce();
    expect(unload.removeEventListener).toHaveBeenCalledWith('beforeunload', expect.any(Function));
  });

  it('queues a recording whose transcript was dropped without a model', async () => {
    const { session, deps } = setup({ lines: null });
    await session.start({ bundle, language: 'en' });
    await session.stop();
    expect(deps.enqueue).toHaveBeenCalledWith(expect.objectContaining({ asrModel: null, lines: [] }));
    expect(session.getSnapshot().phase).toEqual({ kind: 'saved', transcript: false });
  });

  it('discards a recording that could not be saved', async () => {
    const { session, deps, recorder, release } = setup({ stopFails: new Error('disk full') });
    await session.start({ bundle, language: 'en' });
    await session.stop();
    expect(recorder.abort).toHaveBeenCalled();
    expect(deps.discardRecording).toHaveBeenCalledWith('sync-1');
    expect(deps.enqueue).not.toHaveBeenCalled();
    expect(session.getSnapshot().phase).toEqual({ kind: 'error', message: 'The recording could not be saved: disk full' });
    expect(release).toHaveBeenCalledOnce();
  });

  it('discards the recording when the recorder fails', async () => {
    const { session, deps, recorder, release, events } = setup();
    await session.start({ bundle, language: 'en' });
    events().error('the microphone went away');
    await vi.waitFor(() => expect(release).toHaveBeenCalledOnce());
    expect(recorder.abort).toHaveBeenCalled();
    expect(deps.discardRecording).toHaveBeenCalledWith('sync-1');
    expect(session.getSnapshot().phase).toEqual({ kind: 'error', message: 'Recording stopped: the microphone went away' });
    await session.stop();
    expect(deps.enqueue).not.toHaveBeenCalled();
  });

  it('says why it could not start, and keeps nothing', async () => {
    const { session, deps, release, unload } = setup({ startFails: new DOMException('denied', 'NotAllowedError') });
    await session.start({ bundle: null, language: 'fr' });
    expect(session.getSnapshot().phase).toMatchObject({ kind: 'error', message: expect.stringContaining('Microphone access was refused') });
    expect(deps.discardRecording).toHaveBeenCalledWith('sync-1');
    expect(release).toHaveBeenCalledOnce();
    expect(unload.removeEventListener).toHaveBeenCalled();
  });

  it('ignores a second start while recording', async () => {
    const { session, deps } = setup();
    await session.start({ bundle, language: 'en' });
    await session.start({ bundle, language: 'en' });
    expect(deps.startRecorder).toHaveBeenCalledOnce();
  });

  it('clears the last transcript when a new recording starts', async () => {
    const { session, events } = setup();
    await session.start({ bundle, language: 'en' });
    events().line(line);
    await session.stop();
    await session.start({ bundle, language: 'en' });
    expect(session.getSnapshot().lines).toEqual([]);
  });
});
