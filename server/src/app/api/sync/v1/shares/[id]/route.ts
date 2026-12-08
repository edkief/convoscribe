import { authed } from '@/lib/http';
import { assertSharing, revokeShare, shareIdParam } from '@/lib/shares';

type Ctx = RouteContext<'/api/sync/v1/shares/[id]'>;

/** Revoke a share link from a device (#195, #197); `204`, or 404 for one the user doesn't have. */
export async function DELETE(req: Request, ctx: Ctx) {
  return authed(req, 'sync', async (owner) => {
    assertSharing();
    await revokeShare(owner, shareIdParam((await ctx.params).id));
    return new Response(null, { status: 204 });
  });
}
