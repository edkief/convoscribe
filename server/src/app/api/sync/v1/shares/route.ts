import { authed } from '@/lib/http';
import { createShareResponse, listSharesResponse } from '@/lib/share-routes';

/**
 * A device's view of its user's share links (#195, #197), of one session
 * with `?syncId=`: `{ shares: [{ id, syncId, title, url, includeAudio,
 * allowQuestions, createdAt, viewers, available }] }`. 404 `not_offered`
 * where the server does not offer sharing (`sharing` in /config).
 */
export async function GET(req: Request) {
  return authed(req, 'sync', (owner) => listSharesResponse(req, owner));
}

/** Share a synced session by link (#195): `{ syncId, includeAudio, allowQuestions }`; `201` with the share. */
export async function POST(req: Request) {
  return authed(req, 'sync', (owner) => createShareResponse(req, owner));
}
