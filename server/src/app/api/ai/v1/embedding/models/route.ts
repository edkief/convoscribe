import { proxyToUpstream } from '@/lib/ai-proxy';
import { authed } from '@/lib/http';

// The server's embeddings service (#180): the models it offers. It comes with the language model.
export async function GET(req: Request) {
  return authed(req, 'llm', () => proxyToUpstream(req, 'embedding', '/models'));
}
