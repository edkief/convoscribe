'use client';
import Link from 'next/link';
import { useCallback, useRef, useState } from 'react';
import { IconLink, IconShare, IconTrash } from './Icons';
import { send } from './TrashActions';

/** A share link as `/api/web/v1/shares` lists it (#195). */
export type ShareItem = {
  id: string;
  syncId: string;
  title: string | null;
  url: string;
  includeAudio: boolean;
  allowQuestions: boolean;
  createdAt: number;
  viewers: number;
  available: boolean;
  /** When it was made, formatted on the server, so the page hydrates with the same text. */
  createdLabel?: string;
};

const shortDate = (ms: number) => new Date(ms).toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' });

/** What a share lets viewers do, in a few words. */
export function shareSummary(share: Pick<ShareItem, 'includeAudio' | 'allowQuestions'>): string {
  return [share.includeAudio ? 'Transcript and recording' : 'Transcript, no recording', share.allowQuestions ? 'questions allowed' : null]
    .filter(Boolean)
    .join(' · ');
}

/** Copy `text`, saying whether it worked. */
async function copy(text: string): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch {
    return false;
  }
}

/**
 * One share link, for its owner (#195): what it allows, when it was made,
 * how many have opened it, *Copy link* and *Revoke*, which asks first.
 */
export function ShareRow({ share, showTitle, onRevoked }: { share: ShareItem; showTitle?: boolean; onRevoked: (id: string) => void }) {
  const [copied, setCopied] = useState<boolean | null>(null);
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const revoke = async () => {
    setBusy(true);
    const message = await send(`/api/web/v1/shares/${encodeURIComponent(share.id)}`, 'DELETE', undefined, { 404: 'This link was already revoked.' });
    setBusy(false);
    if (message && !message.startsWith('This link was already')) {
      setError(message);
      return;
    }
    onRevoked(share.id);
  };
  return (
    <li className="share-row">
      <div className="share-info">
        {showTitle && (
          <Link href={`/sessions/${encodeURIComponent(share.syncId)}`} className="share-title">
            {share.title || 'Untitled session'}
          </Link>
        )}
        <span>{shareSummary(share)}</span>
        <span className="muted">
          Made {share.createdLabel ?? shortDate(share.createdAt)} · opened by {share.viewers} {share.viewers === 1 ? 'person' : 'people'}
          {!share.available && ' · session in the trash, link not opening'}
        </span>
        {copied === false && (
          <input className="edit-input" readOnly value={share.url} aria-label="Share link" onFocus={(e) => e.currentTarget.select()} />
        )}
        {error && (
          <span className="inline-error" role="alert">
            {error}
          </span>
        )}
      </div>
      <div className="share-actions">
        {confirming ? (
          <>
            <button type="button" className="button ghost" onClick={() => setConfirming(false)} disabled={busy}>
              Keep
            </button>
            <button type="button" className="button danger" onClick={revoke} disabled={busy}>
              Revoke
            </button>
          </>
        ) : (
          <>
            <button type="button" className="button" onClick={async () => setCopied(await copy(share.url))}>
              <IconLink size={16} /> {copied ? 'Copied' : 'Copy link'}
            </button>
            <button type="button" className="icon-button" title="Revoke link" aria-label="Revoke link" onClick={() => setConfirming(true)}>
              <IconTrash size={16} />
            </button>
          </>
        )}
      </div>
    </li>
  );
}

/**
 * The session page's *Share* (#195): a dialog listing the session's links,
 * each to copy or revoke, and making a new one, with the recording or
 * without, and, where the server offers a language model, letting viewers
 * ask questions (#196). Anyone signed in to this server who has a link can
 * read the session; revoking it cuts them off.
 */
export function ShareButton({ syncId, hasAudio, questions }: { syncId: string; hasAudio: boolean; questions: boolean }) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [shares, setShares] = useState<ShareItem[] | null>(null);
  const [includeAudio, setIncludeAudio] = useState(true);
  const [allowQuestions, setAllowQuestions] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [made, setMade] = useState<{ url: string; copied: boolean } | null>(null);

  const load = useCallback(async () => {
    setError(null);
    try {
      const res = await fetch(`/api/web/v1/shares?syncId=${encodeURIComponent(syncId)}`);
      if (!res.ok) throw new Error(String(res.status));
      setShares(((await res.json()) as { shares: ShareItem[] }).shares);
    } catch {
      setError('The links could not be loaded. Try again.');
    }
  }, [syncId]);

  const open = () => {
    setMade(null);
    dialog.current?.showModal();
    void load();
  };

  const create = async () => {
    setBusy(true);
    setError(null);
    try {
      const res = await fetch('/api/web/v1/shares', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ syncId, includeAudio: hasAudio && includeAudio, allowQuestions: questions && allowQuestions }),
      });
      if (!res.ok) throw new Error(String(res.status));
      const share = (await res.json()) as ShareItem;
      setShares((list) => [share, ...(list ?? [])]);
      setMade({ url: share.url, copied: await copy(share.url) });
    } catch {
      setError('The link could not be made. Try again.');
    }
    setBusy(false);
  };

  return (
    <>
      <button type="button" className="button" onClick={open}>
        <IconShare size={16} /> Share
      </button>
      <dialog ref={dialog} className="dialog share-dialog">
        <h2>Share this session</h2>
        <div className="dialog-body">
          <p>Anyone signed in to this server who has the link can read this session. They can’t change it. Revoke a link to cut them off.</p>
          {hasAudio && (
            <fieldset className="share-options">
              <legend>Viewers get</legend>
              <label>
                <input type="radio" name="share-audio" checked={includeAudio} onChange={() => setIncludeAudio(true)} /> Everything, with the recording
              </label>
              <label>
                <input type="radio" name="share-audio" checked={!includeAudio} onChange={() => setIncludeAudio(false)} /> Everything except the recording
              </label>
            </fieldset>
          )}
          {questions && (
            <label className="share-check">
              <input type="checkbox" checked={allowQuestions} onChange={(e) => setAllowQuestions(e.target.checked)} />
              <span>
                Viewers may ask questions about it
                <span className="muted"> · answered by this server’s language model, seen only by the viewer who asked</span>
              </span>
            </label>
          )}
          <button type="button" className="button primary" onClick={create} disabled={busy}>
            <IconLink size={16} /> {busy ? 'Making link…' : 'Make link'}
          </button>
          {made && (
            <div className="share-made" role="status">
              <span>{made.copied ? 'Link copied.' : 'Copy this link:'}</span>
              <input className="edit-input" readOnly value={made.url} aria-label="New share link" onFocus={(e) => e.currentTarget.select()} />
            </div>
          )}
          {shares && shares.length > 0 && (
            <>
              <h3 className="share-heading">Links to this session</h3>
              <ul className="share-list">
                {shares.map((share) => (
                  <ShareRow key={share.id} share={share} onRevoked={(id) => setShares((list) => list?.filter((s) => s.id !== id) ?? null)} />
                ))}
              </ul>
            </>
          )}
        </div>
        {error && (
          <p className="dialog-error" role="alert">
            {error}
          </p>
        )}
        <div className="dialog-actions">
          <button type="button" className="button ghost" onClick={() => dialog.current?.close()}>
            Done
          </button>
        </div>
      </dialog>
    </>
  );
}

/** *Shared by you* on the *Shared* page (#195): every link the user made, to copy or revoke. */
export function OwnShareList({ initial }: { initial: ShareItem[] }) {
  const [shares, setShares] = useState(initial);
  if (shares.length === 0) return <p className="muted">You haven’t shared any sessions. Use Share on a session to make a link.</p>;
  return (
    <ul className="share-list">
      {shares.map((share) => (
        <ShareRow key={share.id} share={share} showTitle onRevoked={(id) => setShares((list) => list.filter((s) => s.id !== id))} />
      ))}
    </ul>
  );
}
