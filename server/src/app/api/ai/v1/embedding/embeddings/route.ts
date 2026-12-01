import { proxyToUpstream } from '@/lib/ai-proxy';
import { authed } from '@/lib/http';

// The server's embeddings service (#180), OpenAI's POST /embeddings, for a
// device that has no model of its own. It comes with the language model.
export async function POST(req: Request) {
  return authed(req, 'llm', () => proxyToUpstream(req, 'embedding', '/embeddings'));
}
