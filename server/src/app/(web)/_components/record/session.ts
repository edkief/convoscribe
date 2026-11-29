'use client';

import { useEffect, useState, useSyncExternalStore } from 'react';
import type { AsrBundle } from './asr-catalog';
import { appendDraftLine, markDraftDropped, putDraft } from './queue-store';
import { Recorder, type RecorderEvents, type Recording, type TranscriptionState } from './recorder';
import { recordingLock, type Draft } from './recovery';
import type { FinalLine } from './segmenter';
import type { QueuedRecording } from './upload-queue';
import { discardRecording, enqueue, holdLock } from './uploads';

export type Phase =
  | { kind: 'idle' }
  | { kind: 'starting' }
  | { kind: 'recording'; since: number }
  | { kind: 'saving' }
  | { kind: 'saved'; transcript: boolean }
  | { kind: 'error'; message: string };

/** What the page and the app frame show of the recording. */
export type RecordingSnapshot = {
  phase: Phase;
  level: number;
  lines: FinalLine[];
  partial: string;
  transcription: TranscriptionState;
};

/** The part of [Recorder] a session drives. */
export type RunningRecorder = { stop(): Promise<Recording>; abort(): void };

type UnloadTarget = Pick<Window, 'addEventListener' | 'removeEventListener'>;

export type SessionDeps = {
  startRecorder(syncId: string, bundle: AsrBundle | null, events: RecorderEvents): Promise<RunningRecorder>;
  holdLock(name: string): Promise<(() => void) | null>;
  putDraft(draft: Draft): Promise<void>;
  appendDraftLine(syncId: string, line: FinalLine): Promise<void>;
  markDraftDropped(syncId: string): Promise<void>;
  discardRecording(syncId: string): Promise<void>;
  enqueue(item: QueuedRecording): Promise<void>;
  persist(): void;
  now(): number;
  uuid(): string;
  zone(): string | null;
  /** Where the warning before unloading is added while recording; none on the server. */
  unload: UnloadTarget | null;
};

export const IDLE: RecordingSnapshot = { phase: { kind: 'idle' }, level: 0, lines: [], partial: '', transcription: { kind: 'off' } };

export const isBusy = (phase: Phase) => phase.kind === 'starting' || phase.kind === 'recording' || phase.kind === 'saving';

function startFailure(err: unknown): string {
  const name = err instanceof DOMException ? err.name : '';
  if (name === 'NotAllowedError') return 'Microphone access was refused. Allow it for this site in the browser’s settings, then try again.';
  if (name === 'NotFoundError') return 'No microphone was found.';
  return `Recording could not start: ${err instanceof Error ? err.message : String(err)}`;
}

const message = (err: unknown) => (err instanceof Error ? err.message : String(err));

/**
 * The recording this tab is making (#175), outside any page: it goes on
 * while you move around the web app, and the Record page and the app
 * frame both show it. Its WAV and draft are written as on the Record page
 * before (#164, #165); Stop queues it for upload. While it runs, leaving
 * the page itself (a reload, closing the tab) warns.
 */
export class RecordingSession {
  private snapshot: RecordingSnapshot = IDLE;
  private readonly listeners = new Set<() => void>();
  private recorder: RunningRecorder | null = null;
  /** What Stop needs, set once the recorder runs; `release` frees its Web Lock. */
  private pending: {
    syncId: string;
    createdAt: number;
    bundle: AsrBundle | null;
    language: string;
    zone: string | null;
    release: () => void;
  } | null = null;

  constructor(private readonly deps: SessionDeps) {}

  getSnapshot = (): RecordingSnapshot => this.snapshot;

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  private readonly warn = (e: BeforeUnloadEvent) => {
    e.preventDefault();
    e.returnValue = '';
  };

  private set(next: Partial<RecordingSnapshot>) {
    const wasBusy = isBusy(this.snapshot.phase);
    this.snapshot = { ...this.snapshot, ...next };
    const busy = isBusy(this.snapshot.phase);
    if (busy && !wasBusy) this.deps.unload?.addEventListener('beforeunload', this.warn);
    if (!busy && wasBusy) this.deps.unload?.removeEventListener('beforeunload', this.warn);
    for (const listener of this.listeners) listener();
  }

  /** Start recording, with a live transcript by `bundle` if given. Does nothing while a recording is in progress. */
  async start({ bundle, language }: { bundle: AsrBundle | null; language: string }): Promise<void> {
    if (isBusy(this.snapshot.phase)) return;
    const deps = this.deps;
    const syncId = deps.uuid();
    this.set({ ...IDLE, phase: { kind: 'starting' } });
    // Held while recording, so no tab offers to recover this recording (#165).
    const release = (await deps.holdLock(recordingLock(syncId))) ?? (() => {});
    const meta = { syncId, createdAt: deps.now(), bundle, language, zone: deps.zone(), release };
    const keep = (what: Promise<void>) => what.catch((err) => console.warn(`recording draft: ${err}`));
    // The draft comes before the file, so a file without one is never a recording in progress.
    await keep(deps.putDraft({ syncId, createdAt: meta.createdAt, language, zone: meta.zone, asrModel: bundle?.id ?? null, transcriptDropped: false }));
    deps.persist();
    try {
      const recorder = await deps.startRecorder(syncId, bundle, {
        level: (level) => this.set({ level }),
        partial: (partial) => this.set({ partial }),
        line: (line) => {
          this.set({ lines: [...this.snapshot.lines, line] });
          keep(deps.appendDraftLine(syncId, line));
        },
        transcription: (transcription) => {
          this.set({ transcription });
          if (transcription.kind === 'dropped') keep(deps.markDraftDropped(syncId));
        },
        error: (reason) => {
          if (this.pending !== meta) return;
          this.recorder?.abort();
          this.recorder = null;
          this.pending = null;
          deps.discardRecording(syncId).catch(() => {}).finally(release);
          this.set({ phase: { kind: 'error', message: `Recording stopped: ${reason}` } });
        },
      });
      this.recorder = recorder;
      this.pending = meta;
      this.set({ phase: { kind: 'recording', since: deps.now() } });
    } catch (err) {
      await deps.discardRecording(syncId).catch(() => {});
      release();
      this.set({ phase: { kind: 'error', message: startFailure(err) } });
    }
  }

  /** Stop the recording and queue it for upload. */
  async stop(): Promise<void> {
    const rec = this.recorder;
    const meta = this.pending;
    if (!rec || !meta) return;
    this.recorder = null;
    this.pending = null;
    this.set({ phase: { kind: 'saving' } });
    try {
      const done = await rec.stop();
      await this.deps.enqueue({
        syncId: meta.syncId,
        audioSha: done.sha256,
        size: done.size,
        durationMs: done.durationMs,
        createdAt: meta.createdAt,
        language: meta.language,
        zone: meta.zone,
        asrModel: done.lines ? meta.bundle?.id ?? null : null,
        lines: done.lines ?? [],
        uploadId: null,
        stored: false,
        failed: null,
        queuedAt: this.deps.now(),
      });
      this.set({ phase: { kind: 'saved', transcript: done.lines !== null } });
    } catch (err) {
      rec.abort();
      await this.deps.discardRecording(meta.syncId).catch(() => {});
      this.set({ phase: { kind: 'error', message: `The recording could not be saved: ${message(err)}` } });
    } finally {
      meta.release();
    }
  }
}

let session: RecordingSession | null = null;

/** This tab's recording session, over the microphone, OPFS and IndexedDB. */
export function recordingSession(): RecordingSession {
  session ??= new RecordingSession({
    startRecorder: (syncId, bundle, events) => Recorder.start(syncId, bundle, events),
    holdLock: (name) => holdLock(name),
    putDraft,
    appendDraftLine,
    markDraftDropped,
    discardRecording,
    enqueue,
    persist: () => void navigator.storage?.persist?.().catch(() => {}),
    now: () => Date.now(),
    uuid: () => crypto.randomUUID(),
    zone: () => Intl.DateTimeFormat().resolvedOptions().timeZone ?? null,
    unload: typeof window === 'undefined' ? null : window,
  });
  return session;
}

const subscribe = (listener: () => void) => recordingSession().subscribe(listener);
const getSnapshot = () => recordingSession().getSnapshot();
const getServerSnapshot = () => IDLE;

/** The recording this tab is making, as it changes; idle while rendering on the server. */
export function useRecording(): RecordingSnapshot {
  return useSyncExternalStore(subscribe, getSnapshot, getServerSnapshot);
}

/** Milliseconds as `m:ss`, or `h:mm:ss` from an hour. */
export const clock = (ms: number) => {
  const s = Math.floor(ms / 1000);
  const hms = [Math.floor(s / 3600), Math.floor(s / 60) % 60, s % 60];
  return (hms[0] ? [hms[0], ...hms.slice(1).map((n) => String(n).padStart(2, '0'))] : [hms[1], String(hms[2]).padStart(2, '0')]).join(':');
};

/** How long the recording has run, ticking twice a second; 0 when not recording. */
export function useElapsed(phase: Phase): number {
  const [now, setNow] = useState(0);
  useEffect(() => {
    if (phase.kind !== 'recording') return;
    const tick = () => setNow(Date.now() - phase.since);
    tick();
    const timer = setInterval(tick, 500);
    return () => clearInterval(timer);
  }, [phase]);
  return phase.kind === 'recording' ? now : 0;
}
