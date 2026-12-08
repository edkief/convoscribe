import { HttpError, webAuthed } from '@/lib/http';
import { sharedFor } from '@/lib/share-routes';
import { recordingResponse } from '@/lib/session-files';

type Ctx = RouteContext<'/api/web/v1/shared/[token]/audio'>;

/**
 * A shared session's recording (#195), as the owner's player gets it, for
 * any signed-in user holding the link; 404 when the share leaves the
 * recording out.
 */
export async function GET(req: Request, ctx: Ctx) {
  return webAuthed(req, null, async () => {
    const share = await sharedFor((await ctx.params).token);
    if (!share.includeAudio) throw new HttpError(404, 'not_found');
    return recordingResponse(req, share.owner, share.syncId);
  });
}
