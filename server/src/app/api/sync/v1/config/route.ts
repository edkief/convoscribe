import { servicesOf } from '@/lib/access';
import { upstreamOf } from '@/lib/ai-proxy';
import { authed } from '@/lib/http';
import { embeddingModelId } from '@/lib/semantic/embedder';
import { sharingOffered } from '@/lib/shares';

/**
 * What this server offers a connected device (#93): its language model,
 * transcription and decision service (#101), each `{ model }` (null when
 * the operator names none) or null when not offered; the language model's
 * also says `jobs: true`, as it runs jobs at /api/ai/v1/jobs (#179). Its
 * embeddings service (#180), offered with the language model, is
 * `{ model, modelId }`: `modelId` names the vectors it makes, as `vectors`
 * documents name theirs; at /api/ai/v1/embedding/embeddings.
 * Devices reach them at the fixed /api/ai/v1 paths
 * on this server; no upstream address or key is ever sent. An older server
 * answers 404 here, meaning it offers nothing. A service the user was not
 * given (#145) is not offered to them; every user may ask, sync or not.
 * `sharing` says whether sessions can be shared by link (#195): with several
 * users only, behind authz-proxy, and to a user given sync.
 */
export async function GET(req: Request) {
  return authed(req, null, async (owner) => {
    const services = await servicesOf(owner);
    const offer = (service: 'llm' | 'asr' | 'decision') => {
      const upstream = services.has(service) ? upstreamOf(service) : null;
      return upstream ? { model: upstream.model ?? null } : null;
    };
    // The language model also runs jobs (#179) that outlive a request.
    const llm = offer('llm');
    const embedding = services.has('llm') ? upstreamOf('embedding') : null;
    return Response.json(
      {
        llm: llm && { ...llm, jobs: true },
        transcription: offer('asr'),
        decision: offer('decision'),
        embedding: embedding && { model: embedding.model ?? null, modelId: embeddingModelId() },
        sharing: sharingOffered() && services.has('sync'),
      },
      { headers: { 'cache-control': 'no-store' } },
    );
  });
}
