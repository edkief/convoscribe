import { sql } from 'drizzle-orm';
import {
  bigint,
  boolean,
  customType,
  index,
  integer,
  jsonb,
  pgSequence,
  pgTable,
  primaryKey,
  serial,
  text,
  timestamp,
} from 'drizzle-orm/pg-core';

/** Orders every document write across all owners; the change feed reads it (#67). */
export const changeSeq = pgSequence('change_seq');

/**
 * One synced document per owner, kind and sync id (#68). The manifest itself
 * lives in the blob store; this row is the index the conflict rule and the
 * change feed work from. A delete keeps the row as a tombstone; a deleted
 * session's tombstone also keeps its manifest and recordings in the trash
 * for 30 days (#81), so the web app can restore it.
 */
export const documents = pgTable(
  'documents',
  {
    owner: text('owner').notNull(),
    kind: text('kind').notNull(),
    syncId: text('sync_id').notNull(),
    revision: integer('revision').notNull(),
    seq: bigint('seq', { mode: 'number' })
      .notNull()
      .default(sql`nextval('change_seq')`),
    durationMs: bigint('duration_ms', { mode: 'number' }).notNull().default(0),
    changedAt: bigint('changed_at', { mode: 'number' }).notNull(),
    manifestHash: text('manifest_hash'),
    deleted: boolean('deleted').notNull().default(false),
    updatedAt: timestamp('updated_at', { withTimezone: true }).notNull().defaultNow(),
    /** When a deleted session went to the trash; null when live, purged, or deleted before #81. */
    trashedAt: timestamp('trashed_at', { withTimezone: true }),
    /** The manifest a restore brings back, while the session is in the trash. */
    trashedManifestHash: text('trashed_manifest_hash'),
    /**
     * The stored size of the current or trashed manifest, for usage (#82);
     * null once purged, and until the backfill reaches a document pushed
     * before #82.
     */
    manifestSize: bigint('manifest_size', { mode: 'number' }),
  },
  (t) => [primaryKey({ columns: [t.owner, t.kind, t.syncId] }), index('documents_owner_seq').on(t.owner, t.seq)],
);

/**
 * The blobs a document's current revision refers to, or a trashed
 * session's; clean-up removes any blob no row refers to (#81).
 */
export const documentBlobs = pgTable(
  'document_blobs',
  {
    owner: text('owner').notNull(),
    kind: text('kind').notNull(),
    syncId: text('sync_id').notNull(),
    sha256: text('sha256').notNull(),
  },
  (t) => [primaryKey({ columns: [t.owner, t.kind, t.syncId, t.sha256] })],
);

/** Blobs whose bytes are stored and verified, by content hash. */
export const blobs = pgTable(
  'blobs',
  {
    owner: text('owner').notNull(),
    sha256: text('sha256').notNull(),
    size: bigint('size', { mode: 'number' }).notNull(),
    /**
     * When the blob was last stored or confirmed to a device as stored;
     * clean-up's grace period counts from it, so a push about to refer to
     * the blob finds it still there (#81).
     */
    createdAt: timestamp('created_at', { withTimezone: true }).notNull().defaultNow(),
  },
  (t) => [primaryKey({ columns: [t.owner, t.sha256] })],
);

/** A blob upload in progress, resumable part by part. */
export const uploads = pgTable('uploads', {
  id: text('id').primaryKey(),
  owner: text('owner').notNull(),
  sha256: text('sha256').notNull(),
  storeUploadId: text('store_upload_id').notNull(),
  createdAt: timestamp('created_at', { withTimezone: true }).notNull().defaultNow(),
});

/** A part received for an upload, with the store's ETag for it. */
export const uploadParts = pgTable(
  'upload_parts',
  {
    uploadId: text('upload_id')
      .notNull()
      .references(() => uploads.id, { onDelete: 'cascade' }),
    n: integer('n').notNull(),
    size: bigint('size', { mode: 'number' }).notNull(),
    etag: text('etag').notNull(),
  },
  (t) => [primaryKey({ columns: [t.uploadId, t.n] })],
);

/**
 * What the web app lists and filters sessions by (#79, decision 3), copied
 * from each session's current manifest when it is pushed, so the library
 * never reads S3. The manifests stay the source of truth: a row can always
 * be rebuilt from them (see `backfillSessionIndex`). Any field the manifest
 * lacks or has in an unknown shape is null. A delete leaves the row; the
 * library joins `documents` to leave deleted sessions out.
 */
export const sessionIndex = pgTable(
  'session_index',
  {
    owner: text('owner').notNull(),
    syncId: text('sync_id').notNull(),
    /** The manifest this row was read from. */
    manifestHash: text('manifest_hash').notNull(),
    title: text('title'),
    /** When the session was recorded (ms since epoch); the push's `changedAt` when unknown. */
    createdAt: bigint('created_at', { mode: 'number' }).notNull(),
    durationMs: bigint('duration_ms', { mode: 'number' }),
    language: text('language'),
    status: text('status'),
    tags: text('tags').array().notNull().default(sql`'{}'::text[]`),
    speakerCount: integer('speaker_count'),
    /** Speaker labels, in speaker order. */
    speakers: text('speakers').array().notNull().default(sql`'{}'::text[]`),
    /** A line to recognise the session by: the start of its latest summary, else of its transcript. */
    preview: text('preview'),
    /** Action items neither done nor deleted. */
    openActions: integer('open_actions').notNull().default(0),
    lineCount: integer('line_count'),
    audioSha256: text('audio_sha256'),
    audioSize: bigint('audio_size', { mode: 'number' }),
    cleanAudioSha256: text('clean_audio_sha256'),
    cleanAudioSize: bigint('clean_audio_size', { mode: 'number' }),
    /** The `SEARCH_TEXT_VERSION` of this session's `session_text` rows; 0 until they are written (#83). */
    textVersion: integer('text_version').notNull().default(0),
    indexedAt: timestamp('indexed_at', { withTimezone: true }).notNull().defaultNow(),
  },
  (t) => [
    primaryKey({ columns: [t.owner, t.syncId] }),
    index('session_index_owner_created').on(t.owner, t.createdAt.desc(), t.syncId.desc()),
    index('session_index_tags').using('gin', t.tags),
  ],
);

/**
 * Talking-point lists (#104), copied from each list's current manifest when
 * it is pushed, so the web app's *Talking points* page never reads S3. Like
 * `session_index` it can be rebuilt from the manifests (see
 * `backfillTalkingPointLists`); a delete removes the row.
 */
export const talkingPointLists = pgTable(
  'talking_point_lists',
  {
    owner: text('owner').notNull(),
    syncId: text('sync_id').notNull(),
    /** The manifest this row was read from. */
    manifestHash: text('manifest_hash').notNull(),
    name: text('name').notNull(),
    /** The points, in order. */
    points: text('points').array().notNull().default(sql`'{}'::text[]`),
    createdAt: bigint('created_at', { mode: 'number' }).notNull(),
    /** When the list last changed (the push's `changedAt`), ms since epoch. */
    changedAt: bigint('changed_at', { mode: 'number' }).notNull(),
  },
  (t) => [primaryKey({ columns: [t.owner, t.syncId] })],
);

/**
 * A `tsvector` column, written as words joined by spaces. It takes them as
 * they are, without Postgres's parser, and is only ever matched against.
 */
const tsvector = customType<{ data: string; driverData: string }>({
  dataType: () => 'tsvector',
  toDriver: (value) => sql`array_to_tsvector(string_to_array(${value}, ' '))`,
});

/**
 * What search looks in (#83): one row per transcript line, summary, speaker
 * and title of a live session, so a match is the place it was found. A long
 * text takes several rows (`chunk`), which keeps each far under the 1 MB a
 * `tsvector` can hold. Like `session_index` it can be rebuilt from the
 * manifests. A session's rows go when it goes to the trash, and a restore
 * writes them again.
 */
export const sessionText = pgTable(
  'session_text',
  {
    owner: text('owner').notNull(),
    syncId: text('sync_id').notNull(),
    /** `title`, `speaker`, `summary` or `line`. */
    source: text('source').notNull(),
    /** A line's index on the session page; a summary's, counting back from the latest. */
    position: integer('position').notNull(),
    chunk: integer('chunk').notNull(),
    /** Where a line starts (ms). */
    startMs: bigint('start_ms', { mode: 'number' }),
    /** Who said a line. */
    speaker: text('speaker'),
    text: text('text').notNull(),
    /** The folded words of `text`, without positions: see `search-text.ts`. */
    words: tsvector('words').notNull(),
  },
  (t) => [
    primaryKey({ columns: [t.owner, t.syncId, t.source, t.position, t.chunk] }),
    index('session_text_words').using('gin', t.words),
  ],
);

/**
 * Everyone seen by this server (#79, decision 8; #82): when, how much they
 * may store, and what they may use (#145). A row appears on a user's first
 * authenticated request.
 */
export const owners = pgTable('owners', {
  owner: text('owner').primaryKey(),
  firstSeenAt: timestamp('first_seen_at', { withTimezone: true }).notNull().defaultNow(),
  lastSeenAt: timestamp('last_seen_at', { withTimezone: true }).notNull().defaultNow(),
  /** The most an owner may store, in bytes; null is unlimited. */
  quotaBytes: bigint('quota_bytes', { mode: 'number' }),
  /** The services an admin gave the owner (#145); null is `DEFAULT_USER_SERVICES`. */
  services: text('services').array(),
});

/** One run of storage clean-up (#81), with what it removed or, dry, would remove. */
export const cleanupRuns = pgTable('cleanup_runs', {
  id: serial('id').primaryKey(),
  /** `scheduled` (the daily run) or `manual`. */
  trigger: text('trigger').notNull(),
  dryRun: boolean('dry_run').notNull(),
  startedAt: timestamp('started_at', { withTimezone: true }).notNull().defaultNow(),
  finishedAt: timestamp('finished_at', { withTimezone: true }),
  report: jsonb('report'),
  error: text('error'),
});

/**
 * A chat completion the server runs on its own (#179), so an answer that
 * takes minutes outlives the request that asked for it: devices start one,
 * follow its text from any point, and come back to it after losing the
 * connection. Only the answer is kept, never the request; a job running
 * when the server stops ends as `failed` (`interrupted`) at the next start,
 * and finished jobs are deleted a day later.
 */
export const llmJobs = pgTable(
  'llm_jobs',
  {
    id: text('id').primaryKey(),
    owner: text('owner').notNull(),
    /** `running`, `done`, `failed` or `cancelled`. */
    status: text('status').notNull(),
    /** The answer so far, saved at most every second while it runs. */
    text: text('text').notNull().default(''),
    /** Why it failed: an `LlmError` code, `empty_reply` or `interrupted`. */
    error: text('error'),
    createdAt: timestamp('created_at', { withTimezone: true }).notNull().defaultNow(),
    updatedAt: timestamp('updated_at', { withTimezone: true }).notNull().defaultNow(),
    finishedAt: timestamp('finished_at', { withTimezone: true }),
  },
  (t) => [index('llm_jobs_owner_status').on(t.owner, t.status), index('llm_jobs_finished_at').on(t.finishedAt)],
);

/**
 * The web app's questions across sessions and their answers (#180), per
 * user. A question row names the job answering it; the job writes the
 * answer row when it is done, so leaving the page loses nothing. Not synced:
 * the app keeps its own history.
 */
export const askAcrossMessages = pgTable(
  'ask_across_messages',
  {
    id: serial('id').primaryKey(),
    owner: text('owner').notNull(),
    /** `user` or `assistant`. */
    role: text('role').notNull(),
    content: text('content').notNull(),
    /** A question's filters: `{ language, range, speaker, tag }`. */
    filters: jsonb('filters'),
    /** An answer's citations (`cross-session.ts` `Citation`s). */
    citations: jsonb('citations'),
    excerptCount: integer('excerpt_count'),
    sessionCount: integer('session_count'),
    /** An answer ranked by meaning as well as words. */
    semantic: boolean('semantic').notNull().default(false),
    /** Sessions passing an answer's filters that had no vectors yet, so took part by words only. */
    unindexed: integer('unindexed'),
    /** The job answering a question, or that wrote an answer. */
    jobId: text('job_id'),
    createdAt: timestamp('created_at', { withTimezone: true }).notNull().defaultNow(),
  },
  (t) => [index('ask_across_messages_owner').on(t.owner, t.id)],
);

/** Raw bytes, as Buffers. */
const bytea = customType<{ data: Buffer; driverData: Buffer }>({
  dataType: () => 'bytea',
});

/**
 * Each passage of a session embedded for meaning (#180): its lines (an index
 * among every line in time order; -1 for the summary), and its vector,
 * little-endian float32 as the app stores them. Derived from the session and
 * rebuilt as it changes; adopted from a device's `vectors` document when it
 * was made by the same model from the same text.
 */
export const passageVectors = pgTable(
  'passage_vectors',
  {
    owner: text('owner').notNull(),
    syncId: text('sync_id').notNull(),
    position: integer('position').notNull(),
    firstLine: integer('first_line').notNull(),
    lastLine: integer('last_line').notNull(),
    modelId: text('model_id').notNull(),
    vector: bytea('vector').notNull(),
  },
  (t) => [primaryKey({ columns: [t.owner, t.syncId, t.position] }), index('passage_vectors_owner_model').on(t.owner, t.modelId)],
);

/**
 * What a session's passage vectors were made from (#180): the model, the
 * session manifest they were read from and their text hash, so a new
 * manifest with the same text is not embedded again, and where they came
 * from (`device` or `server`).
 */
export const passageIndexState = pgTable(
  'passage_index_state',
  {
    owner: text('owner').notNull(),
    syncId: text('sync_id').notNull(),
    modelId: text('model_id').notNull(),
    manifestHash: text('manifest_hash').notNull(),
    textHash: text('text_hash').notNull(),
    source: text('source').notNull(),
    indexedAt: timestamp('indexed_at', { withTimezone: true }).notNull().defaultNow(),
  },
  (t) => [primaryKey({ columns: [t.owner, t.syncId] })],
);

/**
 * A link to one of an owner's sessions (#195), for other users of this server
 * to read it. The token is the link's secret: random, 256 bits, kept as-is
 * so the owner can copy the link again. `id` names the share to its owner,
 * for revoking, without putting the token in URLs that get logged. A share
 * opens only while its session is live; revoking deletes the row, and
 * purging the session from the trash deletes its shares.
 */
export const shares = pgTable(
  'shares',
  {
    id: text('id').primaryKey(),
    token: text('token').notNull().unique(),
    owner: text('owner').notNull(),
    syncId: text('sync_id').notNull(),
    /** Whether viewers may play and download the recording. */
    includeAudio: boolean('include_audio').notNull(),
    /** Whether viewers may ask questions about the session (#196). */
    allowQuestions: boolean('allow_questions').notNull(),
    createdAt: timestamp('created_at', { withTimezone: true }).notNull().defaultNow(),
  },
  (t) => [index('shares_owner_sync_id').on(t.owner, t.syncId)],
);

/**
 * Who opened a share (#195): a viewer's *Shared with me* list. Goes with the
 * share.
 */
export const shareViews = pgTable(
  'share_views',
  {
    shareId: text('share_id')
      .notNull()
      .references(() => shares.id, { onDelete: 'cascade' }),
    viewer: text('viewer').notNull(),
    firstOpenedAt: timestamp('first_opened_at', { withTimezone: true }).notNull().defaultNow(),
    lastOpenedAt: timestamp('last_opened_at', { withTimezone: true }).notNull().defaultNow(),
  },
  (t) => [primaryKey({ columns: [t.shareId, t.viewer] }), index('share_views_viewer').on(t.viewer)],
);

/**
 * A viewer's questions about a shared session and their answers (#196),
 * private to that viewer: never written to the owner's manifest. They go
 * with the share.
 */
export const shareMessages = pgTable(
  'share_messages',
  {
    id: serial('id').primaryKey(),
    shareId: text('share_id')
      .notNull()
      .references(() => shares.id, { onDelete: 'cascade' }),
    viewer: text('viewer').notNull(),
    /** `USER` or `ASSISTANT`, as in a manifest's Q&A messages. */
    role: text('role').notNull(),
    content: text('content').notNull(),
    /** For an answer from excerpts of a long transcript: the time they covered, of the whole. */
    coveredMs: bigint('covered_ms', { mode: 'number' }),
    totalMs: bigint('total_ms', { mode: 'number' }),
    createdAt: timestamp('created_at', { withTimezone: true }).notNull().defaultNow(),
  },
  (t) => [index('share_messages_share_viewer').on(t.shareId, t.viewer, t.id)],
);
