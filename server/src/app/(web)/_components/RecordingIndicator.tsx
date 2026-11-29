'use client';

import Link from 'next/link';
import { usePathname } from 'next/navigation';
import { IconSpinner } from './Icons';
import { clock, recordingSession, useElapsed, useRecording } from './record/session';

/**
 * The recording this tab is making, on every signed-in page (#175): it
 * goes on while you browse, so the app frame shows how long it has run,
 * links back to Record, and can stop it.
 */
export function RecordingIndicator() {
  const { phase } = useRecording();
  const elapsed = useElapsed(phase);
  const onRecord = usePathname() === '/record';
  if (phase.kind !== 'starting' && phase.kind !== 'recording' && phase.kind !== 'saving') return null;
  const label =
    phase.kind === 'recording' ? (
      <>
        <span className="recording-dot" aria-hidden />
        <span className="recording-word">Recording</span>
        <strong className="recording-clock">{clock(elapsed)}</strong>
      </>
    ) : (
      <>
        <IconSpinner size={14} className="spin" />
        <span>{phase.kind === 'starting' ? 'Starting…' : 'Saving…'}</span>
      </>
    );
  return (
    <div className="recording-indicator" role="status" aria-live="polite">
      {onRecord ? (
        <span className="recording-label">{label}</span>
      ) : (
        <Link href="/record" className="recording-label" title="Back to the recording">
          {label}
        </Link>
      )}
      {phase.kind === 'recording' && (
        <button type="button" className="recording-stop" title="Stop recording" aria-label="Stop recording" onClick={() => recordingSession().stop()}>
          <span className="record-square" />
        </button>
      )}
    </div>
  );
}
