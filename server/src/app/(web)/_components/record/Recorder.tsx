'use client';

import Link from 'next/link';
import { useCallback, useEffect, useRef, useState } from 'react';
import { formatBytes } from '@/lib/format';
import { IconAlert, IconCheckCircle, IconDownload, IconMic, IconSpinner, IconTrash } from '../Icons';
import { BUNDLES, bundleBytes, bundleFor, type AsrBundle } from './asr-catalog';
import { bundleReady, deleteBundle, downloadBundle } from './model-store';
import { recordingSupported } from './opfs';
import type { TranscriptionState } from './recorder';
import { clock, isBusy, recordingSession, useElapsed, useRecording } from './session';

type ModelState =
  | { kind: 'checking' }
  | { kind: 'missing' }
  | { kind: 'downloading'; bytes: number }
  | { kind: 'ready' }
  | { kind: 'error'; message: string };

const LANGUAGE_KEY = 'convoscribe.record.language';
const TRANSCRIBE_KEY = 'convoscribe.record.transcribe';

/**
 * The Record page (#164): record from the microphone with, if its model is
 * downloaded, a live transcript made on this computer. Nothing here needs
 * the network while recording; on Stop the recording joins the upload
 * queue in the app frame and becomes a session once it is uploaded. The
 * recording belongs to the tab, not this page (#175): it goes on while you
 * browse the app, and coming back here shows it.
 */
export function Recorder() {
  const [supported, setSupported] = useState<boolean | null>(null);
  const [language, setLanguage] = useState<AsrBundle['language']>('en');
  const [transcribe, setTranscribe] = useState(true);
  const [model, setModel] = useState<ModelState>({ kind: 'checking' });
  const { phase, level, lines, partial, transcription } = useRecording();
  const now = useElapsed(phase);
  const download = useRef<AbortController | null>(null);
  const transcriptEnd = useRef<HTMLDivElement | null>(null);

  const bundle = bundleFor(language)!;
  const busy = isBusy(phase);

  // Settings from the last visit; what this browser can do.
  useEffect(() => {
    /* eslint-disable react-hooks/set-state-in-effect -- read once from browser-only APIs after hydration */
    setSupported(recordingSupported());
    const saved = localStorage.getItem(LANGUAGE_KEY);
    if (saved && bundleFor(saved)) setLanguage(saved as AsrBundle['language']);
    else if (navigator.language.toLowerCase().startsWith('fr')) setLanguage('fr');
    setTranscribe(localStorage.getItem(TRANSCRIBE_KEY) !== 'off');
    /* eslint-enable react-hooks/set-state-in-effect */
  }, []);

  const checkModel = useCallback(async (b: AsrBundle) => {
    setModel({ kind: 'checking' });
    setModel((await bundleReady(b).catch(() => false)) ? { kind: 'ready' } : { kind: 'missing' });
  }, []);

  useEffect(() => {
    // eslint-disable-next-line react-hooks/set-state-in-effect -- the check resolves asynchronously
    checkModel(bundle);
  }, [bundle, checkModel]);

  useEffect(() => {
    transcriptEnd.current?.scrollIntoView({ block: 'nearest' });
  }, [lines, partial]);

  const start = () =>
    recordingSession().start({ bundle: transcribe && model.kind === 'ready' ? bundle : null, language });

  const startDownload = async () => {
    const controller = new AbortController();
    download.current = controller;
    let bytes = 0;
    setModel({ kind: 'downloading', bytes });
    try {
      await downloadBundle(
        bundle,
        (n) => {
          bytes += n;
          setModel({ kind: 'downloading', bytes });
        },
        controller.signal,
      );
      setModel({ kind: 'ready' });
    } catch (err) {
      setModel(
        controller.signal.aborted
          ? { kind: 'missing' }
          : { kind: 'error', message: err instanceof Error ? err.message : String(err) },
      );
    } finally {
      download.current = null;
    }
  };

  const remove = async () => {
    await deleteBundle(
      bundle,
      BUNDLES.filter((b) => b !== bundle),
    );
    await checkModel(bundle);
  };

  if (supported === false) {
    return (
      <div className="notice warn">
        <IconAlert size={16} />
        This browser can’t record here: it needs private file storage (OPFS) and audio worklets. Use a recent Chrome or Safari.
      </div>
    );
  }

  const size = bundleBytes(bundle);
  const recording = phase.kind === 'recording';

  return (
    <div className="record">
      <section className="card">
        <div className="card-body record-settings">
          <label className="field">
            <span>Language</span>
            <select
              value={language}
              disabled={busy}
              onChange={(e) => {
                const value = e.target.value as AsrBundle['language'];
                setLanguage(value);
                localStorage.setItem(LANGUAGE_KEY, value);
              }}
            >
              {BUNDLES.map((b) => (
                <option key={b.language} value={b.language}>
                  {b.label}
                </option>
              ))}
            </select>
          </label>
          <label className="record-toggle">
            <input
              type="checkbox"
              checked={transcribe}
              disabled={busy}
              onChange={(e) => {
                setTranscribe(e.target.checked);
                localStorage.setItem(TRANSCRIBE_KEY, e.target.checked ? 'on' : 'off');
              }}
            />
            <span>Live transcript</span>
          </label>
          {transcribe && (
            <div className="record-model">
              {model.kind === 'checking' && <span className="muted">Checking the speech model…</span>}
              {model.kind === 'missing' && (
                <>
                  <span className="muted">
                    The {bundle.label} speech model isn’t on this computer yet ({formatBytes(size)}, downloaded once).
                  </span>
                  <button type="button" className="button" disabled={busy} onClick={startDownload}>
                    <IconDownload size={16} />
                    Download
                  </button>
                </>
              )}
              {model.kind === 'downloading' && (
                <>
                  <progress max={size} value={Math.min(model.bytes, size)} aria-label="Speech model download" />
                  <span className="muted">{Math.floor((100 * Math.min(model.bytes, size)) / size)}%</span>
                  <button type="button" className="link-button" onClick={() => download.current?.abort()}>
                    Cancel
                  </button>
                </>
              )}
              {model.kind === 'ready' && (
                <>
                  <span className="muted">
                    <IconCheckCircle size={16} /> {bundle.label} speech model on this computer
                  </span>
                  <button type="button" className="icon-button" title="Delete the model" aria-label="Delete the model" disabled={busy} onClick={remove}>
                    <IconTrash size={16} />
                  </button>
                </>
              )}
              {model.kind === 'error' && (
                <>
                  <span className="danger-text">Download failed: {model.message}</span>
                  <button type="button" className="button" disabled={busy} onClick={startDownload}>
                    Try again
                  </button>
                </>
              )}
            </div>
          )}
        </div>
      </section>

      <section className="card record-main">
        <div className="card-body">
          <div className="record-controls">
            {recording ? (
              <button type="button" className="record-button stop" onClick={() => recordingSession().stop()} aria-label="Stop recording">
                <span className="record-square" />
              </button>
            ) : (
              <button
                type="button"
                className="record-button"
                onClick={start}
                disabled={busy || model.kind === 'downloading'}
                aria-label="Start recording"
              >
                {phase.kind === 'starting' || phase.kind === 'saving' ? <IconSpinner size={28} className="spin" /> : <IconMic size={28} />}
              </button>
            )}
            <div className="record-status">
              <strong className="record-clock">{recording ? clock(now) : phase.kind === 'saving' ? 'Saving…' : 'Ready'}</strong>
              <meter className="record-level" min={0} max={1} value={recording ? Math.min(1, level * 4) : 0} aria-label="Microphone level" />
              <TranscriptionLine state={recording || phase.kind === 'saving' ? transcription : { kind: 'off' }} wanted={transcribe} modelReady={model.kind === 'ready'} />
            </div>
          </div>

          {phase.kind === 'saved' && (
            <p className="notice">
              <IconCheckCircle size={16} />
              <span>
                Saved{phase.transcript ? '' : ' without a transcript'}. It uploads in the background and appears in the{' '}
                <Link href="/">library</Link> once it’s on the server.
              </span>
            </p>
          )}
          {phase.kind === 'error' && (
            <p className="notice warn">
              <IconAlert size={16} />
              <span>{phase.message}</span>
            </p>
          )}

          {(lines.length > 0 || partial) && (
            <div className="live-transcript" aria-live="polite">
              {lines.map((line) => (
                <p key={line.startMs}>
                  <span className="live-time">{clock(line.startMs)}</span>
                  {line.text}
                </p>
              ))}
              {partial && (
                <p className="live-partial">
                  <span className="live-time">…</span>
                  {partial}
                </p>
              )}
              <div ref={transcriptEnd} />
            </div>
          )}
        </div>
      </section>
    </div>
  );
}

function TranscriptionLine({ state, wanted, modelReady }: { state: TranscriptionState; wanted: boolean; modelReady: boolean }) {
  switch (state.kind) {
    case 'loading':
      return <span className="muted">Loading the speech model…</span>;
    case 'live':
      return (
        <span className="muted" title="Time spent transcribing for each second of audio; under 1× keeps up.">
          Live transcript{state.speed !== null && ` · speed ${state.speed.toFixed(2)}× real time`}
        </span>
      );
    case 'dropped':
      return <span className="danger-text">{state.reason} The recording goes on and is saved without a transcript.</span>;
    case 'off':
      if (!wanted) return <span className="muted">No live transcript</span>;
      return <span className="muted">{modelReady ? 'Live transcript on' : 'No live transcript until the speech model is downloaded'}</span>;
  }
}
