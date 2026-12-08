import { webAuthed } from '@/lib/http';
import { assertSharing, revokeShare, shareIdParam } from '@/lib/shares';

type Ctx = RouteContext<'/api/web/v1/shares/[id]'>;

/** Revoke one of the user's share links (#195): its link and every viewer's entry stop working. */
export async function DELETE(req: Request, ctx: Ctx) {
  return webAuthed(req, 'sync', async ({ owner }) => {
    assertSharing();
    await revokeShare(owner, shareIdParam((await ctx.params).id));
    return new Response(null, { status: 204 });
  });
}
