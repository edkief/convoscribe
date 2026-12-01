import { afterEach, describe, expect, it } from 'vitest';
import { resetAiProxy } from './ai-proxy';
import { ndjsonResponse } from './ndjson';

const wait = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

describe('ndjsonResponse', () => {
  afterEach(() => resetAiProxy());

  it('sends an empty line while the model is silent, which readers skip (#179)', async () => {
    await resetAiProxy({ keepaliveMs: 30 });
    const res = ndjsonResponse<{ text: string }>(new Request('http://server/x'), 'test', async (send) => {
      send({ text: 'a' });
      await wait(150);
      send({ text: 'ab' });
    });
    const lines = (await res.text()).split('\n');
    expect(lines[0]).toBe('');
    expect(lines[1]).toBe('{"text":"a"}');
    expect(lines.slice(2, -2).length).toBeGreaterThanOrEqual(3);
    expect(lines.slice(2, -2).every((line) => line === '')).toBe(true);
    expect(lines.slice(-2)).toEqual(['{"text":"ab"}', '']);
  });

  it('starts with an empty line, and sends no other keepalive while events keep coming', async () => {
    await resetAiProxy({ keepaliveMs: 1000 });
    const res = ndjsonResponse<{ n: number }>(new Request('http://server/x'), 'test', async (send) => {
      for (let n = 0; n < 3; n++) send({ n });
    });
    expect(await res.text()).toBe('\n{"n":0}\n{"n":1}\n{"n":2}\n');
  });
});
