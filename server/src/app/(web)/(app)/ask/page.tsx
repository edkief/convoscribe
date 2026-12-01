import type { Metadata } from 'next';
import { upstreamOf } from '@/lib/ai-proxy';
import { filterOptions, history } from '@/lib/ask-across';
import { requireService } from '@/lib/web-identity';
import { AskAcross } from '../../_components/AskAcross';

export const metadata: Metadata = { title: 'Ask' };

/**
 * Ask across sessions (#180): a question about all of the signed-in user's
 * conversations, narrowed by language, date, speaker or tag, answered by the
 * server's language model from the most relevant parts of any session, with
 * citations to the moments it draws on. The answer is written by a job on
 * the server, so leaving the page and coming back finds it.
 */
export default async function AskPage() {
  const { owner, services } = await requireService('sync');
  const [initial, options] = await Promise.all([history(owner), filterOptions(owner)]);
  const canAsk = !!upstreamOf('llm') && services.has('llm');
  return (
    <div className="page ask-page">
      <header className="page-head">
        <div>
          <p className="eyebrow">Ask</p>
          <h1>Ask across sessions</h1>
        </div>
      </header>
      <AskAcross initial={initial} options={options} canAsk={canAsk} />
    </div>
  );
}
