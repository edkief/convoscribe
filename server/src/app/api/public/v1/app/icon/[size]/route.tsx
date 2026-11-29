import { ImageResponse } from 'next/og';
import { ICON_SIZES, type IconSize } from '@/lib/web-app-manifest';

/**
 * The web app's icon as a PNG (#177), for installing it: Chrome wants 192
 * and 512 px, Safari's Dock 180 px. Drawn from the same mark as `icon.svg`,
 * full-bleed, since the platforms round the corners themselves.
 */
export async function GET(_req: Request, ctx: RouteContext<'/api/public/v1/app/icon/[size]'>) {
  const size = Number((await ctx.params).size) as IconSize;
  if (!ICON_SIZES.includes(size)) return new Response('Not found', { status: 404 });
  return new ImageResponse(
    (
      <div style={{ width: '100%', height: '100%', display: 'flex', background: '#2f5fb3' }}>
        <svg width={size} height={size} viewBox="0 0 32 32">
          <path d="M8 11h16M8 16h12M8 21h9" stroke="#fff" strokeWidth="2.5" strokeLinecap="round" />
        </svg>
      </div>
    ),
    { width: size, height: size, headers: { 'cache-control': 'public, max-age=86400' } },
  );
}
