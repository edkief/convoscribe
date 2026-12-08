import { HttpError, jsonBody, syncIdParam } from './http';
import { assertSharing, createShare, findShare, listShares, originOf, shareJson, shareOptionsOf, type OpenShare } from './shares';

/** `GET` of an owner's shares, of one session with `?syncId=` (#195). */
export async function listSharesResponse(req: Request, owner: string): Promise<Response> {
  assertSharing();
  const syncId = new URL(req.url).searchParams.get('syncId');
  const list = await listShares(owner, syncId === null ? undefined : syncIdParam(syncId));
  const origin = originOf(req.headers, req.url);
  return Response.json({ shares: list.map((share) => shareJson(share, origin)) }, { headers: { 'cache-control': 'no-store' } });
}

/** `POST { syncId, includeAudio, allowQuestions }`: share one of the owner's sessions (#195); `201` with the share. */
export async function createShareResponse(req: Request, owner: string): Promise<Response> {
  assertSharing();
  const body = await jsonBody(req, 4 * 1024);
  if (typeof body.syncId !== 'string') throw new HttpError(400, 'invalid_body');
  const share = await createShare(owner, syncIdParam(body.syncId), shareOptionsOf(body));
  return Response.json(shareJson(share, originOf(req.headers, req.url)), { status: 201 });
}

/** The share `token` names, for one of its files; 404 when it doesn't open. */
export async function sharedFor(token: string): Promise<OpenShare> {
  assertSharing();
  const share = await findShare(token);
  if (!share) throw new HttpError(404, 'not_found');
  return share;
}
