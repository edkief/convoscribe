import { and, desc, eq, sql } from 'drizzle-orm';
import { randomBytes, randomUUID } from 'node:crypto';
import { documents, sessionIndex, shares, shareViews } from '@/db/schema';
import { db } from './db';
import { env } from './env';
import { HttpError } from './http';

/**
 * Whether this server offers sharing (#195): only with several users, behind
 * authz-proxy. With `AUTH_MODE=api-key` there is one user and no one to share with.
 */
export const sharingOffered = () => env().AUTH_MODE === 'authz-proxy';

/** Refuse, with `404 not_offered`, a share request where sharing is not offered. */
export function assertSharing(): void {
  if (!sharingOffered()) throw new HttpError(404, 'not_offered');
}

/** A share token: 32 random bytes, base64url, 43 characters. */
export const newToken = () => randomBytes(32).toString('base64url');

const TOKEN = /^[A-Za-z0-9_-]{43}$/;

/** Whether `value` has a token's shape; anything else is never looked up. */
export const isToken = (value: string) => TOKEN.test(value);

const SHARE_ID = /^[0-9a-f-]{36}$/;

/** A share id, or a 404: an id that can't exist names no share. */
export function shareIdParam(value: string): string {
  if (!SHARE_ID.test(value)) throw new HttpError(404, 'not_found');
  return value;
}

/** What a share lets viewers see and do. */
export type ShareOptions = { includeAudio: boolean; allowQuestions: boolean };

/** The options in a request body, both required booleans, or a 400. */
export function shareOptionsOf(body: Record<string, unknown>): ShareOptions {
  const { includeAudio, allowQuestions } = body;
  if (typeof includeAudio !== 'boolean' || typeof allowQuestions !== 'boolean') throw new HttpError(400, 'invalid_body');
  return { includeAudio, allowQuestions };
}

/** A share as its owner sees it. */
export type OwnShare = ShareOptions & {
  id: string;
  token: string;
  syncId: string;
  title: string | null;
  createdAt: number;
  /** How many other users have opened it. */
  viewers: number;
  /** False while the session is in the trash: the link does not open. */
  available: boolean;
};

/** The session is a live session of `owner`. */
const liveSession = (owner: string, syncId: string) =>
  and(eq(documents.owner, owner), eq(documents.kind, 'session'), eq(documents.syncId, syncId), eq(documents.deleted, false));

/** A share's session is live: for a query joining `shares`. */
const shareLive = and(
  eq(documents.owner, shares.owner),
  eq(documents.kind, 'session'),
  eq(documents.syncId, shares.syncId),
  eq(documents.deleted, false),
);

/** Share one of `owner`'s live sessions; 404 for a session they don't have, or deleted. */
export async function createShare(owner: string, syncId: string, options: ShareOptions): Promise<OwnShare> {
  const [live] = await db().select({ syncId: documents.syncId }).from(documents).where(liveSession(owner, syncId));
  if (!live) throw new HttpError(404, 'not_found');
  const [row] = await db()
    .insert(shares)
    .values({ id: randomUUID(), token: newToken(), owner, syncId, ...options })
    .returning();
  const [index] = await db()
    .select({ title: sessionIndex.title })
    .from(sessionIndex)
    .where(and(eq(sessionIndex.owner, owner), eq(sessionIndex.syncId, syncId)));
  return {
    id: row.id,
    token: row.token,
    syncId,
    title: index?.title ?? null,
    includeAudio: row.includeAudio,
    allowQuestions: row.allowQuestions,
    createdAt: row.createdAt.getTime(),
    viewers: 0,
    available: true,
  };
}

/** `owner`'s shares, of one session when `syncId` is given, the newest first. */
export async function listShares(owner: string, syncId?: string): Promise<OwnShare[]> {
  const rows = await db()
    .select({
      id: shares.id,
      token: shares.token,
      syncId: shares.syncId,
      title: sessionIndex.title,
      includeAudio: shares.includeAudio,
      allowQuestions: shares.allowQuestions,
      createdAt: shares.createdAt,
      viewers: sql<number>`(select count(*)::int from ${shareViews} where ${shareViews.shareId} = ${shares.id})`,
      available: sql<boolean>`${documents.syncId} is not null`,
    })
    .from(shares)
    .leftJoin(documents, shareLive)
    .leftJoin(sessionIndex, and(eq(sessionIndex.owner, shares.owner), eq(sessionIndex.syncId, shares.syncId)))
    .where(and(eq(shares.owner, owner), syncId !== undefined ? eq(shares.syncId, syncId) : undefined))
    .orderBy(desc(shares.createdAt), desc(shares.id));
  return rows.map((row) => ({ ...row, createdAt: row.createdAt.getTime(), available: Boolean(row.available) }));
}

/** Revoke one of `owner`'s shares: its link and every viewer's entry stop working. 404 for anyone else's. */
export async function revokeShare(owner: string, id: string): Promise<void> {
  const [row] = await db()
    .delete(shares)
    .where(and(eq(shares.id, id), eq(shares.owner, owner)))
    .returning({ id: shares.id });
  if (!row) throw new HttpError(404, 'not_found');
}

/** An open share, as its viewer reaches it. */
export type OpenShare = ShareOptions & { id: string; owner: string; syncId: string; createdAt: number };

/**
 * The share `token` names, while its session is live; null for an unknown,
 * revoked or malformed token, or a session in the trash.
 */
export async function findShare(token: string): Promise<OpenShare | null> {
  if (!isToken(token)) return null;
  const [row] = await db()
    .select({
      id: shares.id,
      owner: shares.owner,
      syncId: shares.syncId,
      includeAudio: shares.includeAudio,
      allowQuestions: shares.allowQuestions,
      createdAt: shares.createdAt,
    })
    .from(shares)
    .innerJoin(documents, shareLive)
    .where(eq(shares.token, token));
  return row ? { ...row, createdAt: row.createdAt.getTime() } : null;
}

/**
 * The share `token` names, for `viewer` to read. Their opening it is noted,
 * which puts it on their *Shared with me* list; the owner's own visits are
 * not. 404 when it does not open.
 */
export async function openShare(token: string, viewer: string, now = new Date()): Promise<OpenShare & { own: boolean }> {
  const share = await findShare(token);
  if (!share) throw new HttpError(404, 'not_found');
  const own = share.owner === viewer;
  if (!own) {
    await db()
      .insert(shareViews)
      .values({ shareId: share.id, viewer, firstOpenedAt: now, lastOpenedAt: now })
      .onConflictDoUpdate({ target: [shareViews.shareId, shareViews.viewer], set: { lastOpenedAt: now } });
  }
  return { ...share, own };
}

/** A share on a viewer's *Shared with me* list. */
export type SharedWithMe = {
  token: string;
  owner: string;
  title: string | null;
  /** When the session was recorded. */
  recordedAt: number | null;
  durationMs: number | null;
  sharedAt: number;
  lastOpenedAt: number;
};

/**
 * The sessions shared with `viewer` through links they opened that still
 * open, the most recently opened first. A session reached through several
 * links is listed once, through the one opened last.
 */
export async function sharedWithMe(viewer: string): Promise<SharedWithMe[]> {
  const rows = await db()
    .select({
      token: shares.token,
      owner: shares.owner,
      syncId: shares.syncId,
      title: sessionIndex.title,
      recordedAt: sessionIndex.createdAt,
      durationMs: sessionIndex.durationMs,
      sharedAt: shares.createdAt,
      lastOpenedAt: shareViews.lastOpenedAt,
    })
    .from(shareViews)
    .innerJoin(shares, eq(shares.id, shareViews.shareId))
    .innerJoin(documents, shareLive)
    .leftJoin(sessionIndex, and(eq(sessionIndex.owner, shares.owner), eq(sessionIndex.syncId, shares.syncId)))
    .where(and(eq(shareViews.viewer, viewer), sql`${shares.owner} <> ${viewer}`))
    .orderBy(desc(shareViews.lastOpenedAt), desc(shares.id));
  const seen = new Set<string>();
  return rows
    .filter(({ owner, syncId }) => {
      const key = JSON.stringify([owner, syncId]);
      if (seen.has(key)) return false;
      seen.add(key);
      return true;
    })
    .map(({ syncId: _syncId, ...row }) => ({
      ...row,
      sharedAt: row.sharedAt.getTime(),
      lastOpenedAt: row.lastOpenedAt.getTime(),
    }));
}

/** The path a share opens at. */
export const sharePath = (token: string) => `/s/${token}`;

/**
 * The address a request was sent to, as the browser or device sees it: the
 * reverse proxy's `X-Forwarded-Host` and `-Proto` when it sets them.
 */
export function originOf(headers: Headers, url: string): string {
  const fallback = new URL(url);
  const host = headers.get('x-forwarded-host')?.split(',')[0].trim() || headers.get('host') || fallback.host;
  const proto = headers.get('x-forwarded-proto')?.split(',')[0].trim() || fallback.protocol.slice(0, -1);
  return `${proto}://${host}`;
}

/** A share as the APIs send it to its owner, with its full link. */
export const shareJson = (share: OwnShare, origin: string) => ({
  id: share.id,
  syncId: share.syncId,
  title: share.title,
  url: `${origin}${sharePath(share.token)}`,
  includeAudio: share.includeAudio,
  allowQuestions: share.allowQuestions,
  createdAt: share.createdAt,
  viewers: share.viewers,
  available: share.available,
});
