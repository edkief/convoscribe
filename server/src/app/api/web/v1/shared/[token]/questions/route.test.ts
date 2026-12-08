import { createAuthzDevServer, type AuthzDevServer } from '@authz-proxy/sdk/dev';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { shareMessages } from '@/db/schema';
import { setServices } from '@/lib/access';
import { db } from '@/lib/db';
import { noteActivity } from '@/lib/owners';
import { viewerQa } from '@/lib/share-questions';
import { createShare, revokeShare } from '@/lib/shares';
import { ctx, request, setupSyncServer } from '@/test/http';
import { answer, events, fakeLlm, manifestOf } from '@/test/llm-upstream';
import { pushManifest, sessionManifest } from '@/test/sessions';
import { POST } from './route';

setupSyncServer();

const ALICE = 'alice@example.com';
const BOB = 'bob@example.com';
const CAROL = 'carol@example.com';
const ORIGIN = { origin: 'http://server', 'content-type': 'application/json' };

/** The env the fake language model stubs before each test, filled in once the proxy listens. */
const env: Record<string, string> = { AUTH_MODE: 'authz-proxy', SYNC_API_KEY: '' };
const llm = fakeLlm(answer('Alice said hello [00:00].'), env);

let proxy: AuthzDevServer;
let proxyUrl = '';

beforeAll(async () => {
  proxy = await createAuthzDevServer(
    { users: [ALICE, BOB, CAROL].map((username) => ({ username, roles: ['convoscribe'] })) },
    { port: 0, host: '127.0.0.1', target: null, ui: false },
  );
  proxyUrl = (await proxy.listen()).url;
  env.AUTHZ_PROXY_URL = proxyUrl;
});

afterAll(() => proxy.close());

const as = async (username: string) => {
  await fetch(`${proxyUrl}/__authz/dev/active`, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ username }),
  });
  const { token } = (await (await fetch(`${proxyUrl}/__authz/dev/token`)).json()) as { token: string };
  return { 'x-auth-request-jwt': token, authorization: '' };
};

const ask = async (user: string, token: string, question: string, headers: Record<string, string> = ORIGIN) =>
  POST(request('/x', { method: 'POST', body: JSON.stringify({ question }), headers: { ...headers, ...(await as(user)) } }), ctx({ token }));

async function shared(allowQuestions = true) {
  const pushed = await pushManifest(ALICE, sessionManifest('s1', { title: 'Stand-up' }));
  const share = await createShare(ALICE, 's1', { includeAudio: true, allowQuestions });
  return { pushed, share };
}

describe('POST /api/web/v1/shared/<token>/questions (#196)', () => {
  it('answers a viewer and saves the round for them alone, never in the session', async () => {
    const { pushed, share } = await shared();
    const res = await ask(BOB, share.token, 'Who said hello?');
    expect(res.status).toBe(200);
    const sent = await events(res);
    expect(sent.at(-1)).toEqual({ done: true });
    expect(sent.some((e) => typeof e.text === 'string')).toBe(true);

    expect(llm.calls).toHaveLength(1);
    expect(JSON.stringify(llm.calls[0])).toContain('Hello there.');
    expect(llm.calls[0].at(-1)).toEqual({ role: 'user', content: expect.stringContaining('Who said hello?') });

    const mine = await viewerQa(share.id, BOB);
    expect(mine.map((m) => [m.role, m.content])).toEqual([
      ['USER', 'Who said hello?'],
      ['ASSISTANT', 'Alice said hello [00:00].'],
    ]);
    expect(await viewerQa(share.id, CAROL)).toEqual([]);

    const { meta, manifest } = await manifestOf(ALICE, 's1');
    expect(meta.revision).toBe(pushed.revision);
    expect(manifest.messages).toEqual([]);
  });

  it('sends a viewer’s own earlier rounds along, and nobody else’s', async () => {
    const { share } = await shared();
    await events(await ask(CAROL, share.token, 'Carol’s question'));
    await events(await ask(BOB, share.token, 'First question'));
    await events(await ask(BOB, share.token, 'And then?'));
    const last = JSON.stringify(llm.calls.at(-1));
    expect(last).toContain('First question');
    expect(last).not.toContain('Carol’s question');
    expect((await viewerQa(share.id, BOB)).filter((m) => m.role === 'USER')).toHaveLength(2);
  });

  it('is refused when the link doesn’t allow questions', async () => {
    const { share } = await shared(false);
    const res = await ask(BOB, share.token, 'Who said hello?');
    expect(res.status).toBe(403);
    expect(await res.json()).toEqual({ error: 'questions_not_allowed' });
    expect(llm.calls).toEqual([]);
  });

  it('is refused to a viewer not given the language model, and without one', async () => {
    const { share } = await shared();
    await noteActivity(BOB);
    await setServices(BOB, ['sync']);
    const refused = await ask(BOB, share.token, 'Who said hello?');
    expect(refused.status).toBe(403);
    expect(await refused.json()).toEqual({ error: 'service_not_allowed', service: 'llm' });

    env.LLM_UPSTREAM_URL = '';
    try {
      const { stubServerEnv } = await import('@/test/env');
      stubServerEnv(env);
      const none = await ask(CAROL, share.token, 'Who said hello?');
      expect(none.status).toBe(404);
      expect(await none.json()).toEqual({ error: 'not_offered' });
    } finally {
      delete env.LLM_UPSTREAM_URL;
    }
    expect(llm.calls).toEqual([]);
  });

  it('is 404 for the owner, a revoked link, and anyone not signed in', async () => {
    const { share } = await shared();
    expect((await ask(ALICE, share.token, 'Mine?')).status).toBe(404);
    const anonymous = await POST(
      request('/x', { method: 'POST', body: JSON.stringify({ question: 'x' }), headers: { ...ORIGIN, authorization: '' } }),
      ctx({ token: share.token }),
    );
    expect(anonymous.status).toBe(401);
    await revokeShare(ALICE, share.id);
    expect((await ask(BOB, share.token, 'Still there?')).status).toBe(404);
  });

  it('refuses a blank question and another site', async () => {
    const { share } = await shared();
    expect((await ask(BOB, share.token, '   ')).status).toBe(400);
    expect((await ask(BOB, share.token, 'Hi', { origin: 'http://evil.example', 'content-type': 'application/json' })).status).toBe(403);
  });

  it('loses the viewers’ questions when the link is revoked', async () => {
    const { share } = await shared();
    await events(await ask(BOB, share.token, 'Who said hello?'));
    expect(await db().select().from(shareMessages)).toHaveLength(2);
    await revokeShare(ALICE, share.id);
    expect(await db().select().from(shareMessages)).toEqual([]);
  });
});
