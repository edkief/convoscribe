import { describe, expect, it } from 'vitest';
import { shares, shareViews } from '@/db/schema';
import { stubServerEnv } from '@/test/env';
import { setupSyncServer } from '@/test/http';
import { pushManifest, sessionManifest } from '@/test/sessions';
import { db } from './db';
import { deleteDocument, getDocumentMeta, purgeTrash, restoreSession } from './documents';
import { HttpError } from './http';
import {
  createShare,
  findShare,
  isToken,
  listShares,
  newToken,
  openShare,
  originOf,
  revokeShare,
  sharedWithMe,
  sharingOffered,
} from './shares';

setupSyncServer();

const OPTIONS = { includeAudio: true, allowQuestions: false };

const status = async (promise: Promise<unknown>) => {
  try {
    await promise;
    return 200;
  } catch (err) {
    if (err instanceof HttpError) return err.status;
    throw err;
  }
};

describe('share tokens (#195)', () => {
  it('are 256 random bits in base64url, never twice the same', () => {
    const tokens = new Set(Array.from({ length: 200 }, newToken));
    expect(tokens.size).toBe(200);
    for (const token of tokens) {
      expect(token).toMatch(/^[A-Za-z0-9_-]{43}$/);
      expect(Buffer.from(token, 'base64url')).toHaveLength(32);
    }
  });

  it('are recognised by shape only', () => {
    expect(isToken(newToken())).toBe(true);
    expect(isToken('short')).toBe(false);
    expect(isToken(`${newToken()}x`)).toBe(false);
    expect(isToken('a'.repeat(42) + '/')).toBe(false);
  });
});

describe('sharing is offered (#195)', () => {
  it('behind authz-proxy only', () => {
    expect(sharingOffered()).toBe(false);
    stubServerEnv({ AUTH_MODE: 'authz-proxy', AUTHZ_PROXY_URL: 'http://proxy', SYNC_API_KEY: '' });
    expect(sharingOffered()).toBe(true);
  });
});

describe('shares (#195)', () => {
  it('open for other users, put the share on their list, and not on the owner’s', async () => {
    await pushManifest('alice', sessionManifest('s1', { title: 'Stand-up' }));
    const share = await createShare('alice', 's1', OPTIONS);
    expect(share).toMatchObject({ syncId: 's1', title: 'Stand-up', includeAudio: true, allowQuestions: false, viewers: 0, available: true });

    expect(await openShare(share.token, 'alice')).toMatchObject({ own: true, owner: 'alice', syncId: 's1' });
    expect(await sharedWithMe('alice')).toEqual([]);

    expect(await openShare(share.token, 'bob')).toMatchObject({ own: false, owner: 'alice', syncId: 's1', includeAudio: true });
    await openShare(share.token, 'bob');
    expect(await sharedWithMe('bob')).toEqual([
      expect.objectContaining({ token: share.token, owner: 'alice', title: 'Stand-up', sharedAt: share.createdAt }),
    ]);
    expect((await listShares('alice'))[0].viewers).toBe(1);
  });

  it('are made only for the owner’s live sessions', async () => {
    await pushManifest('alice', sessionManifest('s1'));
    expect(await status(createShare('bob', 's1', OPTIONS))).toBe(404);
    expect(await status(createShare('alice', 'nope', OPTIONS))).toBe(404);
    const pushed = await pushManifest('alice', sessionManifest('gone'));
    await deleteDocument('alice', 'session', 'gone', pushed.revision);
    expect(await status(createShare('alice', 'gone', OPTIONS))).toBe(404);
  });

  it('can be several for one session, each listed and revoked on its own', async () => {
    await pushManifest('alice', sessionManifest('s1'));
    await pushManifest('alice', sessionManifest('s2'));
    const a = await createShare('alice', 's1', OPTIONS);
    const b = await createShare('alice', 's1', { includeAudio: false, allowQuestions: true });
    const c = await createShare('alice', 's2', OPTIONS);
    expect(a.token).not.toBe(b.token);
    expect((await listShares('alice', 's1')).map((s) => s.id).sort()).toEqual([a.id, b.id].sort());
    expect(await listShares('alice')).toHaveLength(3);
    expect(await listShares('bob')).toEqual([]);

    expect(await status(revokeShare('bob', a.id))).toBe(404);
    await revokeShare('alice', a.id);
    expect(await status(revokeShare('alice', a.id))).toBe(404);
    expect((await listShares('alice')).map((s) => s.id).sort()).toEqual([b.id, c.id].sort());
  });

  it('stop opening, and leave every viewer’s list, once revoked', async () => {
    await pushManifest('alice', sessionManifest('s1'));
    const share = await createShare('alice', 's1', OPTIONS);
    await openShare(share.token, 'bob');
    await revokeShare('alice', share.id);
    expect(await findShare(share.token)).toBeNull();
    expect(await status(openShare(share.token, 'bob'))).toBe(404);
    expect(await sharedWithMe('bob')).toEqual([]);
    expect(await db().select().from(shareViews)).toEqual([]);
  });

  it('don’t open while the session is in the trash, open again once restored, and go when it is purged', async () => {
    const pushed = await pushManifest('alice', sessionManifest('s1'));
    const share = await createShare('alice', 's1', OPTIONS);
    await openShare(share.token, 'bob');

    await deleteDocument('alice', 'session', 's1', pushed.revision);
    expect(await findShare(share.token)).toBeNull();
    expect(await sharedWithMe('bob')).toEqual([]);
    expect(await listShares('alice')).toEqual([expect.objectContaining({ id: share.id, available: false })]);

    await restoreSession('alice', 's1');
    expect(await findShare(share.token)).not.toBeNull();
    expect(await sharedWithMe('bob')).toHaveLength(1);

    await deleteDocument('alice', 'session', 's1', (await getDocumentMeta('alice', 'session', 's1'))!.revision);
    await purgeTrash({ owner: 'alice' });
    expect(await db().select().from(shares)).toEqual([]);
    expect(await db().select().from(shareViews)).toEqual([]);
  });

  it('never open for a token that is unknown or of the wrong shape', async () => {
    await pushManifest('alice', sessionManifest('s1'));
    await createShare('alice', 's1', OPTIONS);
    expect(await findShare(newToken())).toBeNull();
    expect(await findShare("' or 1=1 --")).toBeNull();
  });
});

describe('shared with me (#195)', () => {
  it('lists a session reached through several links once, through the one opened last', async () => {
    await pushManifest('alice', sessionManifest('s1', { title: 'Stand-up' }));
    await pushManifest('carol', sessionManifest('s1', { title: 'Carol’s' }));
    const a = await createShare('alice', 's1', OPTIONS);
    const b = await createShare('alice', 's1', { includeAudio: false, allowQuestions: false });
    const c = await createShare('carol', 's1', OPTIONS);
    await openShare(a.token, 'bob', new Date(1_000));
    await openShare(c.token, 'bob', new Date(2_000));
    await openShare(b.token, 'bob', new Date(3_000));
    expect((await sharedWithMe('bob')).map((s) => [s.owner, s.token])).toEqual([
      ['alice', b.token],
      ['carol', c.token],
    ]);
  });
});

describe('originOf (#195)', () => {
  it('prefers what the reverse proxy forwarded', () => {
    expect(originOf(new Headers({ host: 'internal:3000' }), 'http://internal:3000/x')).toBe('http://internal:3000');
    expect(
      originOf(new Headers({ host: 'internal:3000', 'x-forwarded-host': 'sync.example.com', 'x-forwarded-proto': 'https' }), 'http://internal:3000/x'),
    ).toBe('https://sync.example.com');
  });
});

