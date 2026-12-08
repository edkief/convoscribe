import { createAuthzDevServer, type AuthzDevServer } from '@authz-proxy/sdk/dev';
import { afterAll, beforeAll, beforeEach, describe, expect, it } from 'vitest';
import { deleteDocument, getDocumentMeta, restoreSession } from '@/lib/documents';
import { stubServerEnv } from '@/test/env';
import { ctx, request, setupSyncServer } from '@/test/http';
import { pushManifest, sessionManifest, storeBlob } from '@/test/sessions';
import { GET as configGet } from '../../../sync/v1/config/route';
import { DELETE as syncRevoke } from '../../../sync/v1/shares/[id]/route';
import { GET as syncList, POST as syncCreate } from '../../../sync/v1/shares/route';
import { GET as sharedAudio } from '../shared/[token]/audio/route';
import { GET as sharedTranscript } from '../shared/[token]/transcript/[format]/route';
import { GET as ownerAudio } from '../sessions/[syncId]/audio/route';
import { PATCH as ownerPatch } from '../sessions/[syncId]/route';
import { DELETE as webRevoke } from './[id]/route';
import { GET as webList, POST as webCreate } from './route';

setupSyncServer();

const ALICE = 'alice@example.com';
const BOB = 'bob@example.com';
const ORIGIN = { origin: 'http://server', 'content-type': 'application/json' };

type ShareJson = {
  id: string;
  syncId: string;
  title: string | null;
  url: string;
  includeAudio: boolean;
  allowQuestions: boolean;
  createdAt: number;
  viewers: number;
  available: boolean;
};

const tokenOf = (share: ShareJson) => share.url.split('/s/')[1];

describe('share links in AUTH_MODE=api-key (#195)', () => {
  it('are not offered', async () => {
    await pushManifest('default', sessionManifest('s1'));
    const body = JSON.stringify({ syncId: 's1', includeAudio: true, allowQuestions: false });
    for (const res of [
      await webCreate(request('/api/web/v1/shares', { method: 'POST', body, headers: ORIGIN })),
      await webList(request('/api/web/v1/shares')),
      await webRevoke(request('/x', { method: 'DELETE', headers: ORIGIN }), ctx({ id: '00000000-0000-0000-0000-000000000000' })),
      await syncCreate(request('/api/sync/v1/shares', { method: 'POST', body })),
      await syncList(request('/api/sync/v1/shares')),
      await sharedTranscript(request('/x'), ctx({ token: 'a'.repeat(43), format: 'md' })),
    ]) {
      expect(res.status).toBe(404);
    }
    expect((await (await configGet(request('/api/sync/v1/config'))).json()).sharing).toBe(false);
  });
});

describe('share links behind authz-proxy (#195)', () => {
  let proxy: AuthzDevServer;
  let proxyUrl: string;

  beforeAll(async () => {
    proxy = await createAuthzDevServer(
      { users: [{ username: ALICE, roles: ['convoscribe'] }, { username: BOB, roles: ['convoscribe'] }] },
      { port: 0, host: '127.0.0.1', target: null, ui: false },
    );
    proxyUrl = (await proxy.listen()).url;
  });

  afterAll(() => proxy.close());

  beforeEach(() => stubServerEnv({ AUTH_MODE: 'authz-proxy', AUTHZ_PROXY_URL: proxyUrl, SYNC_API_KEY: '' }));

  const as = async (username: string) => {
    await fetch(`${proxyUrl}/__authz/dev/active`, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ username }),
    });
    const { token } = (await (await fetch(`${proxyUrl}/__authz/dev/token`)).json()) as { token: string };
    return { 'x-auth-request-jwt': token, authorization: '' };
  };

  const share = async (user: string, syncId: string, options = { includeAudio: true, allowQuestions: false }) => {
    const res = await webCreate(
      request('/api/web/v1/shares', { method: 'POST', body: JSON.stringify({ syncId, ...options }), headers: { ...ORIGIN, ...(await as(user)) } }),
    );
    return { res, json: (res.status === 201 ? await res.json() : null) as ShareJson };
  };

  const audioAs = async (user: string, token: string, query = '') =>
    sharedAudio(request(`/api/web/v1/shared/${token}/audio${query}`, { headers: await as(user) }), ctx({ token }));

  const transcriptAs = async (user: string, token: string, format = 'md') =>
    sharedTranscript(request(`/x`, { headers: await as(user) }), ctx({ token, format }));

  async function aliceSession(syncId = 's1') {
    const audio = await storeBlob(ALICE, 'RIFF-alice-recording');
    return pushManifest(ALICE, sessionManifest(syncId, { title: 'Stand-up', audio }));
  }

  it('are offered to devices', async () => {
    expect((await (await configGet(request('/api/sync/v1/config', { headers: await as(ALICE) }))).json()).sharing).toBe(true);
  });

  it('are made by the owner, with a link holding a fresh token', async () => {
    await aliceSession();
    const { res, json } = await share(ALICE, 's1');
    expect(res.status).toBe(201);
    expect(json).toMatchObject({ syncId: 's1', title: 'Stand-up', includeAudio: true, allowQuestions: false, viewers: 0, available: true });
    expect(json.url).toMatch(/^http:\/\/server\/s\/[A-Za-z0-9_-]{43}$/);
    expect(json).not.toHaveProperty('token');
    expect(tokenOf((await share(ALICE, 's1')).json)).not.toBe(tokenOf(json));
  });

  it('use the address the reverse proxy forwarded', async () => {
    await aliceSession();
    const res = await webCreate(
      request('/api/web/v1/shares', {
        method: 'POST',
        body: JSON.stringify({ syncId: 's1', includeAudio: true, allowQuestions: true }),
        headers: { ...(await as(ALICE)), 'content-type': 'application/json', origin: 'https://sync.example.com', 'x-forwarded-host': 'sync.example.com', 'x-forwarded-proto': 'https' },
      }),
    );
    expect(((await res.json()) as ShareJson).url).toMatch(/^https:\/\/sync\.example\.com\/s\//);
  });

  it('are refused for another user’s session, a bad body, or another site', async () => {
    await aliceSession();
    expect((await share(BOB, 's1')).res.status).toBe(404);
    const bad = await webCreate(
      request('/api/web/v1/shares', { method: 'POST', body: JSON.stringify({ syncId: 's1', includeAudio: 'yes' }), headers: { ...ORIGIN, ...(await as(ALICE)) } }),
    );
    expect(bad.status).toBe(400);
    const crossSite = await webCreate(
      request('/api/web/v1/shares', {
        method: 'POST',
        body: JSON.stringify({ syncId: 's1', includeAudio: true, allowQuestions: false }),
        headers: { 'content-type': 'application/json', origin: 'http://evil.example', ...(await as(ALICE)) },
      }),
    );
    expect(crossSite.status).toBe(403);
  });

  it('give a signed-in viewer the transcript, and the recording only when included', async () => {
    await aliceSession();
    const withAudio = tokenOf((await share(ALICE, 's1')).json);
    const textOnly = tokenOf((await share(ALICE, 's1', { includeAudio: false, allowQuestions: false })).json);

    const md = await transcriptAs(BOB, withAudio);
    expect(md.status).toBe(200);
    expect(await md.text()).toMatch(/^# Stand-up\n/);
    expect(await (await transcriptAs(BOB, textOnly, 'vtt')).text()).toMatch(/^WEBVTT\n/);

    const audio = await audioAs(BOB, withAudio);
    expect(audio.status).toBe(200);
    expect(await audio.text()).toBe('RIFF-alice-recording');
    expect((await audioAs(BOB, withAudio, '?download=1')).headers.get('content-disposition')).toMatch(/Stand-up\.wav/);

    expect((await audioAs(BOB, textOnly)).status).toBe(404);
    expect((await audioAs(BOB, textOnly, '?download=1')).status).toBe(404);
    expect((await audioAs(BOB, textOnly, '?clean=1')).status).toBe(404);
  });

  it('need a signed-in user, and a token that opens', async () => {
    await aliceSession();
    const token = tokenOf((await share(ALICE, 's1')).json);
    expect((await sharedTranscript(request('/x', { headers: { authorization: '' } }), ctx({ token, format: 'md' }))).status).toBe(401);
    expect((await transcriptAs(BOB, 'b'.repeat(43))).status).toBe(404);
    expect((await transcriptAs(BOB, 'nonsense')).status).toBe(404);
  });

  it('never reach the owner’s routes: a viewer gets 404 there', async () => {
    const pushed = await aliceSession();
    await share(ALICE, 's1');
    const bob = await as(BOB);
    expect((await ownerAudio(request('/x', { headers: bob }), ctx({ syncId: 's1' }))).status).toBe(404);
    const patch = await ownerPatch(
      request('/x', { method: 'PATCH', body: JSON.stringify({ baseRevision: pushed.revision, edit: { kind: 'title', title: 'Mine now' } }), headers: { ...ORIGIN, ...bob } }),
      ctx({ syncId: 's1' }),
    );
    expect(patch.status).toBe(404);
    expect((await getDocumentMeta(ALICE, 'session', 's1'))!.revision).toBe(pushed.revision);
  });

  it('stop working once revoked, from the web or a device, by the owner only', async () => {
    await aliceSession();
    const a = (await share(ALICE, 's1')).json;
    const b = (await share(ALICE, 's1')).json;

    const bobRevoke = await webRevoke(request('/x', { method: 'DELETE', headers: { ...ORIGIN, ...(await as(BOB)) } }), ctx({ id: a.id }));
    expect(bobRevoke.status).toBe(404);
    expect((await transcriptAs(BOB, tokenOf(a))).status).toBe(200);

    const revoked = await webRevoke(request('/x', { method: 'DELETE', headers: { ...ORIGIN, ...(await as(ALICE)) } }), ctx({ id: a.id }));
    expect(revoked.status).toBe(204);
    expect((await transcriptAs(BOB, tokenOf(a))).status).toBe(404);

    const device = await syncRevoke(request('/x', { method: 'DELETE', headers: await as(ALICE) }), ctx({ id: b.id }));
    expect(device.status).toBe(204);
    expect((await audioAs(BOB, tokenOf(b))).status).toBe(404);
    expect((await syncRevoke(request('/x', { method: 'DELETE', headers: await as(ALICE) }), ctx({ id: 'not-an-id' }))).status).toBe(404);
  });

  it('don’t open while the session is in the trash', async () => {
    const pushed = await aliceSession();
    const token = tokenOf((await share(ALICE, 's1')).json);
    await deleteDocument(ALICE, 'session', 's1', pushed.revision);
    expect((await transcriptAs(BOB, token)).status).toBe(404);
    expect((await audioAs(BOB, token)).status).toBe(404);
    await restoreSession(ALICE, 's1');
    expect((await transcriptAs(BOB, token)).status).toBe(200);
  });

  it('are listed to their owner, by session, on the web and to devices', async () => {
    await aliceSession('s1');
    await aliceSession('s2');
    await share(ALICE, 's1');
    await share(ALICE, 's2', { includeAudio: false, allowQuestions: true });

    const web = (await (await webList(request('/api/web/v1/shares', { headers: await as(ALICE) }))).json()) as { shares: ShareJson[] };
    expect(web.shares.map((s) => s.syncId).sort()).toEqual(['s1', 's2']);

    const created = await syncCreate(
      request('/api/sync/v1/shares', { method: 'POST', body: JSON.stringify({ syncId: 's2', includeAudio: true, allowQuestions: false }), headers: await as(ALICE) }),
    );
    expect(created.status).toBe(201);
    const device = (await (await syncList(request('/api/sync/v1/shares?syncId=s2', { headers: await as(ALICE) }))).json()) as { shares: ShareJson[] };
    expect(device.shares).toHaveLength(2);
    expect(device.shares.every((s) => s.syncId === 's2' && s.url.includes('/s/'))).toBe(true);

    const bobs = (await (await syncList(request('/api/sync/v1/shares', { headers: await as(BOB) }))).json()) as { shares: ShareJson[] };
    expect(bobs.shares).toEqual([]);
    expect((await syncList(request('/api/sync/v1/shares?syncId=../x', { headers: await as(ALICE) }))).status).toBe(400);
  });
});
