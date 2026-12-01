// Runs once when the server starts: fail fast on bad configuration, bring
// the database schema up to date, then index sessions pushed before the web
// app (#80) or search (#83) existed, talking-point lists pushed before the
// web app listed them (#104), and size manifests pushed before usage was
// tracked (#82) in the background, and schedule the daily storage
// clean-up (#81). Language-model jobs (#179) left running by the last
// process end as interrupted, and finished ones expire hourly. With an
// embeddings service, every session's passages are embedded in the
// background (#180).
export async function register() {
  if (process.env.NEXT_RUNTIME !== 'nodejs') return;
  try {
    const { env } = await import('./lib/env');
    env();
    const { migrateDb } = await import('./lib/db');
    await migrateDb();
  } catch (err) {
    // Next would log this and keep the process up, serving nothing.
    console.error(err);
    process.exit(1);
  }
  // Language-model jobs (#179) the last process was running can't finish now.
  const { expireJobs, recoverJobs, scheduleJobExpiry } = await import('./lib/llm-jobs');
  recoverJobs().then(
    (n) => {
      if (n) console.log(`llm jobs: ${n} interrupted by the restart`);
    },
    (err) => console.error('llm job recovery failed', err),
  );
  expireJobs().catch((err) => console.error('llm job expiry failed', err));
  scheduleJobExpiry();
  const { backfillManifestSizes, backfillSessionIndex, backfillTalkingPointLists } = await import('./lib/backfill');
  backfillManifestSizes().then(
    ({ filled, skipped }) => {
      if (filled || skipped) console.log(`manifest sizes: filled ${filled}, skipped ${skipped}`);
    },
    (err) => console.error('manifest size backfill failed', err),
  );
  backfillSessionIndex().then(
    ({ indexed, skipped }) => {
      if (indexed || skipped) console.log(`session index: indexed ${indexed} session(s), skipped ${skipped}`);
    },
    (err) => console.error('session index backfill failed', err),
  );
  backfillTalkingPointLists().then(
    ({ indexed, skipped }) => {
      if (indexed || skipped) console.log(`talking-point lists: indexed ${indexed} list(s), skipped ${skipped}`);
    },
    (err) => console.error('talking-point list backfill failed', err),
  );
  // Passage vectors for asking by meaning (#180), when an embeddings service is set up.
  const { startIndexer } = await import('./lib/semantic/index');
  startIndexer();
  const { env } = await import('./lib/env');
  const mode = env().CLEANUP;
  if (mode !== 'off') {
    const { scheduleCleanup } = await import('./lib/cleanup');
    scheduleCleanup(mode);
  }
}
