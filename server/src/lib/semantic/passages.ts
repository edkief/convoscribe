import { createHash } from 'node:crypto';
import { chunkTranscript, type PromptLine } from '../summary-prompt';
import { sessionView } from '../transcript-export';

/*
 * The passages a session is embedded as (#180), cut exactly as the app's
 * `SemanticPassages` cuts them, so line ranges and text hashes agree with
 * the vectors devices push: a summary passage, then transcript passages of
 * [PASSAGE_CHARS]. Lines are every transcript line in time order, as the app
 * has its segments, blank ones included, unlike the session page's lines.
 */

/** About 300 tokens: well within the model's 512 with the prompt. */
export const PASSAGE_CHARS = 1200;

/** `firstLine` / `lastLine` of the summary passage. */
export const SUMMARY_LINE = -1;

export type Passage = { firstLine: number; lastLine: number; text: string };

/** The summary passage (if `summary` is not blank) then the transcript passages, in time order. */
export function passagesOf(lines: PromptLine[], summary: string | null | undefined): Passage[] {
  const out: Passage[] = [];
  const trimmed = summary?.trim();
  if (trimmed) out.push({ firstLine: SUMMARY_LINE, lastLine: SUMMARY_LINE, text: trimmed.slice(0, PASSAGE_CHARS * 2) });
  for (const chunk of chunkTranscript(lines, PASSAGE_CHARS, 0)) {
    const text = lines
      .slice(chunk.firstLine, chunk.lastLine + 1)
      .map((line) => (line.speaker?.trim() ? `${line.speaker}: ${line.text}` : line.text))
      .join('\n');
    out.push({ firstLine: chunk.firstLine, lastLine: chunk.lastLine, text });
  }
  return out;
}

/** A hash of `passages` that changes whenever their text or boundaries do (the app's `SemanticPassages.hash`). */
export function passagesHash(passages: Passage[]): string {
  const digest = createHash('sha256');
  for (const passage of passages) {
    digest.update(`${passage.firstLine}:${passage.lastLine}:`);
    digest.update(passage.text, 'utf8');
    digest.update(Buffer.from([0]));
  }
  return digest.digest('hex');
}

/** A session manifest's lines as the passages take them: every line, in time order. */
export function passageLines(manifest: unknown): PromptLine[] {
  return sessionView(manifest).lines.map(({ startMs, endMs, speaker, text }) => ({ startMs, endMs, speaker, text }));
}

/** A session manifest's passages, from its lines and latest summary. */
export function sessionPassages(manifest: unknown): Passage[] {
  return passagesOf(passageLines(manifest), sessionView(manifest).summaries.at(-1)?.content);
}

/**
 * For each of the session page's lines (non-blank, `spoken`), its index among
 * every line, which passages count in.
 */
export function spokenToAll(manifest: unknown): number[] {
  const out: number[] = [];
  sessionView(manifest).lines.forEach((line, i) => {
    if (line.text.trim() !== '') out.push(i);
  });
  return out;
}
