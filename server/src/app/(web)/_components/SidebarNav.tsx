'use client';

import Form from 'next/form';
import Link from 'next/link';
import { usePathname, useSearchParams } from 'next/navigation';
import { IconActivity, IconChecklist, IconLibrary, IconMic, IconSearch, IconShare, IconSparkle, IconTag, IconTrash, IconUsers } from './Icons';

type Props = { total: number; tags: { tag: string; count: number }[]; trash: number; isAdmin: boolean; sharing: boolean };

/** The sidebar's links (#80), recording (#164), talking-point lists (#104), asking across sessions (#180), sharing (#195), the trash (#81) and for admins their pages (#82), the current one highlighted. */
export function SidebarNav({ total, tags, trash, isAdmin, sharing }: Props) {
  const path = usePathname();
  const current = useSearchParams().get('tag');
  const onLibrary = path === '/';
  const query = useSearchParams().get('q') ?? '';
  return (
    <nav className="side-nav" aria-label="Library">
      {/* Remounted per query, so its text follows the page's; navigates in the app, so a recording keeps going (#175). */}
      <Form key={query} className="side-search" action="/search" role="search">
        <IconSearch size={16} />
        <input type="search" name="q" defaultValue={path === '/search' ? query : ''} placeholder="Search" aria-label="Search your sessions" maxLength={200} />
      </Form>
      <Link href="/" className="side-link" aria-current={onLibrary && !current ? 'page' : undefined}>
        <IconLibrary />
        <span>All sessions</span>
        <span className="count">{total}</span>
      </Link>
      <Link href="/record" className="side-link" aria-current={path === '/record' ? 'page' : undefined}>
        <IconMic />
        <span>Record</span>
      </Link>
      <Link href="/ask" className="side-link" aria-current={path === '/ask' ? 'page' : undefined}>
        <IconSparkle />
        <span>Ask</span>
      </Link>
      <Link href="/talking-points" className="side-link" aria-current={path === '/talking-points' ? 'page' : undefined}>
        <IconChecklist />
        <span>Talking points</span>
      </Link>
      {sharing && (
        <Link href="/shared" className="side-link" aria-current={path === '/shared' ? 'page' : undefined}>
          <IconShare />
          <span>Shared</span>
        </Link>
      )}
      <Link href="/trash" className="side-link" aria-current={path === '/trash' ? 'page' : undefined}>
        <IconTrash />
        <span>Trash</span>
        {trash > 0 && <span className="count">{trash}</span>}
      </Link>
      {tags.length > 0 && (
        <>
          <p className="side-heading">Tags</p>
          <ul>
            {tags.map(({ tag, count }) => (
              <li key={tag}>
                <Link
                  href={`/?tag=${encodeURIComponent(tag)}`}
                  className="side-link"
                  aria-current={onLibrary && current === tag ? 'page' : undefined}
                >
                  <IconTag />
                  <span className="label">{tag}</span>
                  <span className="count">{count}</span>
                </Link>
              </li>
            ))}
          </ul>
        </>
      )}
      {isAdmin && (
        <>
          <p className="side-heading">Admin</p>
          <Link href="/admin/users" className="side-link" aria-current={path === '/admin/users' ? 'page' : undefined}>
            <IconUsers />
            <span>Users</span>
          </Link>
          <Link href="/admin/status" className="side-link" aria-current={path === '/admin/status' ? 'page' : undefined}>
            <IconActivity />
            <span>Status</span>
          </Link>
        </>
      )}
    </nav>
  );
}
