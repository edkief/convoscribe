import { renderToStaticMarkup } from 'react-dom/server';
import { beforeEach, describe, expect, it, vi } from 'vitest';

let path = '/';
vi.mock('next/navigation', () => ({ usePathname: () => path }));

const { NarrowNav } = await import('./NarrowNav');

/** Each link's label, `*` marking the current one. */
const links = (isAdmin: boolean, sharing = false) =>
  [...renderToStaticMarkup(<NarrowNav isAdmin={isAdmin} sharing={sharing} />).matchAll(/<a [^>]*>/g)].map(([tag]) => {
    const label = /aria-label="([^"]+)"/.exec(tag)?.[1];
    return tag.includes('aria-current="page"') ? `${label}*` : label;
  });

describe('NarrowNav (#110)', () => {
  beforeEach(() => {
    path = '/';
  });

  it('links to asking across sessions (#180), talking points, search and the trash, and admin pages only for admins', () => {
    expect(links(false)).toEqual(['Record', 'Ask across sessions', 'Talking points', 'Search', 'Trash']);
    expect(links(true)).toEqual(['Record', 'Ask across sessions', 'Talking points', 'Search', 'Admin', 'Trash']);
  });

  it('marks the current page', () => {
    path = '/talking-points';
    expect(links(true)).toEqual(['Record', 'Ask across sessions', 'Talking points*', 'Search', 'Admin', 'Trash']);
    path = '/admin/users';
    expect(links(true)).toEqual(['Record', 'Ask across sessions', 'Talking points', 'Search', 'Admin*', 'Trash']);
    path = '/ask';
    expect(links(false)).toEqual(['Record', 'Ask across sessions*', 'Talking points', 'Search', 'Trash']);
    path = '/record';
    expect(links(false)).toEqual(['Record*', 'Ask across sessions', 'Talking points', 'Search', 'Trash']);
  });

  it('links to sharing (#195) only where the server offers it', () => {
    expect(links(false, true)).toEqual(['Record', 'Ask across sessions', 'Talking points', 'Search', 'Shared', 'Trash']);
    path = '/shared';
    expect(links(false, true)).toEqual(['Record', 'Ask across sessions', 'Talking points', 'Search', 'Shared*', 'Trash']);
  });
});
