import { and, asc, eq } from 'drizzle-orm';
import { shareMessages } from '@/db/schema';
import type { Excerpts } from './qa-prompt';
import type { LlmMessage } from './llm-client';
import { db } from './db';
import type { Message } from './transcript-export';

/** A viewer's questions and answers about a share (#196), oldest first, as the Q&A panel shows them. */
export async function viewerQa(shareId: string, viewer: string): Promise<Message[]> {
  const rows = await db()
    .select()
    .from(shareMessages)
    .where(and(eq(shareMessages.shareId, shareId), eq(shareMessages.viewer, viewer)))
    .orderBy(asc(shareMessages.id));
  return rows.map((row) => ({
    role: row.role,
    content: row.content,
    createdAt: row.createdAt.getTime(),
    templateName: null,
    coveredMs: row.coveredMs,
    totalMs: row.totalMs,
  }));
}

/** A viewer's earlier rounds as the conversation sent with their next question. */
export const viewerHistory = (messages: Message[]): LlmMessage[] =>
  messages.map((m) => ({ role: m.role === 'USER' ? 'user' : 'assistant', content: m.content }));

/** Save a viewer's question and the answer to it (#196), never into the owner's session. */
export async function saveViewerQa(
  shareId: string,
  viewer: string,
  { question, answer, askedAt, excerpts }: { question: string; answer: string; askedAt: Date; excerpts: Excerpts | null },
): Promise<void> {
  await db()
    .insert(shareMessages)
    .values([
      { shareId, viewer, role: 'USER', content: question, createdAt: askedAt },
      { shareId, viewer, role: 'ASSISTANT', content: answer, coveredMs: excerpts?.coveredMs ?? null, totalMs: excerpts?.totalMs ?? null },
    ]);
}
