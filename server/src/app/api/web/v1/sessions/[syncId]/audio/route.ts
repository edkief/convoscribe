import { syncIdParam, webAuthed } from '@/lib/http';
import { recordingResponse } from '@/lib/session-files';

type Ctx = RouteContext<'/api/web/v1/sessions/[syncId]/audio'>;

/**
 * A session's recording for the web player (#80); `Range` gives `206` so the
 * player seeks. `?clean=1` is the cleaned recording, `?download=1` makes it
 * a download.
 */
export async function GET(req: Request, ctx: Ctx) {
  return webAuthed(req, 'sync', async ({ owner }) => recordingResponse(req, owner, syncIdParam((await ctx.params).syncId)));
}
