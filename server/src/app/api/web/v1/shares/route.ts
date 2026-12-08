import { webAuthed } from '@/lib/http';
import { createShareResponse, listSharesResponse } from '@/lib/share-routes';

/** The signed-in user's share links (#195), of one session with `?syncId=`. */
export async function GET(req: Request) {
  return webAuthed(req, 'sync', ({ owner }) => listSharesResponse(req, owner));
}

/** Share one of the user's sessions by link (#195): `{ syncId, includeAudio, allowQuestions }`. */
export async function POST(req: Request) {
  return webAuthed(req, 'sync', ({ owner }) => createShareResponse(req, owner));
}
