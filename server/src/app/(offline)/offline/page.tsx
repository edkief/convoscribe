import { LogoMark } from '../../(web)/_components/Icons';
import { Recorder } from '../../(web)/_components/record/Recorder';
import { UploadQueue } from '../../(web)/_components/UploadQueue';
import { OfflineNotice } from './OfflineNotice';

export const dynamic = 'force-static';

/**
 * The Record screen with no server (#177). The service worker keeps this
 * page and shows it whenever a page of the web app can't be loaded, so the
 * installed web app opens offline straight to recording. It holds no data
 * of anyone's: recordings wait on this computer, in the queue, until the
 * server can be reached and the browser is signed in.
 */
export default function OfflinePage() {
  return (
    <div className="offline-shell">
      <header className="offline-bar">
        {/* A full load, out of this static page and through sign-in. */}
        {/* eslint-disable-next-line @next/next/no-html-link-for-pages */}
        <a href="/" className="brand" aria-label="ConvoScribe">
          <LogoMark />
          <span>ConvoScribe</span>
        </a>
        <div className="offline-foot">
          <UploadQueue />
        </div>
      </header>
      <div className="page">
        <header className="page-head">
          <div>
            <p className="eyebrow">New session</p>
            <h1>Record</h1>
          </div>
        </header>
        <OfflineNotice />
        <Recorder />
      </div>
    </div>
  );
}
