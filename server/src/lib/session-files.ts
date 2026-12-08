import { blobKeys, blobStore } from './blob-store';
import { blobSize } from './blobs';
import { getDocumentMeta } from './documents';
import { HttpError, parseRange } from './http';
import { getSessionIndex } from './session-index';
import { attachment, toMarkdown, toSrt, toVtt, type SessionView } from './transcript-export';
import { readSession } from './web-session';

/** The recording `clean` asks for, and the session's title, from the index while it is current. */
async function recording(owner: string, syncId: string, clean: boolean) {
  const meta = await getDocumentMeta(owner, 'session', syncId);
  if (!meta || meta.deleted) return null;
  const row = await getSessionIndex(owner, syncId);
  if (row && row.manifestHash === meta.manifestHash) {
    return { sha256: clean ? row.cleanAudioSha256 : row.audioSha256, title: row.title ?? 'session' };
  }
  const session = await readSession(owner, syncId);
  if (!session) return null;
  return { sha256: (clean ? session.view.cleanAudio : session.view.audio)?.sha256 ?? null, title: session.view.title };
}

/**
 * A live session's recording for the web player (#80), streamed from the
 * blob store, never held in memory; `Range` gives `206` so the player seeks.
 * `?clean=1` is the cleaned recording, `?download=1` makes it a download.
 * Its owner's, or a viewer's through a share (#195).
 */
export async function recordingResponse(req: Request, owner: string, syncId: string): Promise<Response> {
  const query = new URL(req.url).searchParams;
  const clean = query.get('clean') === '1';
  const found = await recording(owner, syncId, clean);
  if (!found?.sha256) throw new HttpError(404, 'not_found');
  const size = await blobSize(owner, found.sha256);
  if (size === null) throw new HttpError(404, 'not_found');
  const range = parseRange(req.headers.get('range'), size);
  const object = await blobStore().get(blobKeys.blob(owner, found.sha256), range);
  if (!object) throw new HttpError(404, 'not_found');
  const headers: Record<string, string> = {
    'Content-Type': 'audio/wav',
    'Accept-Ranges': 'bytes',
    'Cache-Control': 'private, no-cache',
    ETag: `"${found.sha256}"`,
  };
  if (query.get('download') === '1') {
    headers['Content-Disposition'] = attachment(clean ? `${found.title} (cleaned)` : found.title, 'wav');
  }
  if (range) {
    headers['Content-Range'] = `bytes ${range.start}-${range.end}/${size}`;
    headers['Content-Length'] = String(range.end - range.start + 1);
    return new Response(object.body, { status: 206, headers });
  }
  headers['Content-Length'] = String(size);
  return new Response(object.body, { status: 200, headers });
}

const FORMATS: Record<string, { type: string; render: (view: SessionView) => string }> = {
  md: { type: 'text/markdown; charset=utf-8', render: toMarkdown },
  srt: { type: 'application/x-subrip; charset=utf-8', render: toSrt },
  vtt: { type: 'text/vtt; charset=utf-8', render: toVtt },
};

/** A live session's transcript as a download (#80): `md`, `srt` or `vtt`. */
export async function transcriptResponse(owner: string, syncId: string, format: string): Promise<Response> {
  const kind = Object.hasOwn(FORMATS, format) ? FORMATS[format] : undefined;
  if (!kind) throw new HttpError(404, 'unknown_format');
  const session = await readSession(owner, syncId);
  if (!session) throw new HttpError(404, 'not_found');
  return new Response(kind.render(session.view), {
    headers: { 'Content-Type': kind.type, 'Content-Disposition': attachment(session.view.title, format) },
  });
}
