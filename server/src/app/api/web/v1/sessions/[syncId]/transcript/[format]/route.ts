import { syncIdParam, webAuthed } from '@/lib/http';
import { transcriptResponse } from '@/lib/session-files';

type Ctx = RouteContext<'/api/web/v1/sessions/[syncId]/transcript/[format]'>;

/** A session's transcript as a download (#80): `md`, `srt` or `vtt`. */
export async function GET(req: Request, ctx: Ctx) {
  return webAuthed(req, 'sync', async ({ owner }) => {
    const { syncId, format } = await ctx.params;
    return transcriptResponse(owner, syncIdParam(syncId), format);
  });
}
