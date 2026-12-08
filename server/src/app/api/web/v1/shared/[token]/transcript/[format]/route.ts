import { webAuthed } from '@/lib/http';
import { sharedFor } from '@/lib/share-routes';
import { transcriptResponse } from '@/lib/session-files';

type Ctx = RouteContext<'/api/web/v1/shared/[token]/transcript/[format]'>;

/** A shared session's transcript as a download (#195): `md`, `srt` or `vtt`. */
export async function GET(req: Request, ctx: Ctx) {
  return webAuthed(req, null, async () => {
    const { token, format } = await ctx.params;
    const share = await sharedFor(token);
    return transcriptResponse(share.owner, share.syncId, format);
  });
}
