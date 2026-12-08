# ConvoScribe sync server

The self-hosted server the app syncs sessions to (#67). It is a Next.js 16
app (Node, TypeScript) with Postgres for the index and S3-compatible storage
for recordings and transcripts. It lives beside the Android project and has
its own gate, image and release; nothing in Gradle sees it.

Devices upload sessions to it (#68), and download the sessions of other
devices from it (#69). It decides conflicts between devices (see *Conflict
rule* below), so every device settles on the same version. It also serves a
web app (#80, see *Web app* below) where you sign in from a browser to
read, search, play and download your sessions (#83), delete them, and restore
them from the trash (#81, see *Trash and clean-up* below). Admins also see who uses
the server and how much they store, whether its storage and the services it
offers can be reached, run clean-up, set quotas, and choose what each user may
use (#82, #145, see *Admin pages* below). Behind authz-proxy, users can share
a session with other users by link, read-only (#195, see *Sharing a session*
below).

It can also offer its users a language model and a transcription server
(#93, see *Language model and transcription* below), so devices reach them
with their sync key and never hold the upstream address or key. With a
language model, the web app can also summarise a session (#117, see
*Summarising a session* below), answer questions about one (#118, see
*Asking about a session* below), and suggest its title, check its talking
points and write its marks' notes (#119, see *Titles, talking points and mark
notes* below).

## Web app

Open the server's address in a browser (`https://sync.example.com/`).
Signing in depends on `AUTH_MODE`:

- **`api-key`**: the sign-in page asks for `SYNC_API_KEY`. It sets an
  `HttpOnly`, `SameSite=Strict` cookie (`Secure` over https) holding an
  HMAC of its issue time keyed by `SYNC_API_KEY`, never the key itself.
  A sign-in lasts 30 days; changing the key signs every browser out.
  *Sign out* clears the cookie.
- **`authz-proxy`**: the proxy signs you in before the request reaches the
  server, and adds a signed `X-Auth-Request-JWT` that `@authz-proxy/sdk`
  verifies against the proxy's JWKS. *Sign out* goes to
  `WEB_SIGN_OUT_URL`, and is hidden when that is not set.

You see only your own sessions and talking-point lists. From the web app you
can edit a session (*Editing a session*, below) and delete it, which moves it to
the trash (#81), and write the talking-point lists your devices attach before
Start (#104).

On a laptop or a tablet in landscape, a sidebar holds a search field and lists
your sessions, your talking-point lists, your tags with how many sessions carry each, the trash, the
size of the recordings you store (trash included) and who is signed in; below
1200 px wide it folds into a top bar, with record (#164), talking points (#110), search and
trash buttons beside *Sign out*, and for admins a button to the admin pages. On
a phone the bar shows the logo without the name, so every button fits.

- **Library** (`/`): your sessions, newest first and grouped by day (in
  the browser's time zone), 50 to a page. Each row shows the title, the
  start of the latest summary (else of the transcript), the tags, the
  speakers, how many action items are open, the length and the time.
  Filter by tag (sidebar) and by a date range. The list comes from
  Postgres (`session_index`), never from S3.
- **Session** (`/sessions/<syncId>`): title, date, length, language, tags
  and speakers, *Delete* (see *Trash and clean-up*), and a *Download* menu (the recording, the cleaned
  recording when there is one, the transcript as Markdown, and subtitles
  as SRT or WebVTT). The transcript fills the page as speaker turns, each
  mark between them where it was made; beside it, a panel holds the
  latest summary (earlier ones folded away), the talking points, the action
  items, the marks and the questions and answers, one tab each. A player stays at the
  bottom: play, back 10 s, forward 30 s, a timeline showing the marks,
  speed and mute; space plays and pauses, the arrow keys step 5 s. Tap a
  sentence, a mark, an action item's time or where a talking point was
  covered to play from there. The
  sentence being played is highlighted and kept in view; scroll away and
  *Back to current line* returns to it. With a language model offered, the
  *Summary* tab is always there and can write the summary (*Summarising a
  session*, below), and the *Q&A* tab is always there and can answer
  questions (*Asking about a session*, below).
- **Search** (`/search?q=`): finds words in your transcripts, summaries,
  session titles and speaker names, by the same rules as the app's search:
  case and accents don't matter (`reunion` finds *Réunion*), the start of a
  word is enough, and every word has to be in the same line, summary, title
  or speaker name. Results are grouped per session, newest first, 20 sessions
  to a page, with the matched words marked. A session lists up to 50 matching
  lines, and says how many more there are. A line opens the session scrolled
  to it and highlighted, with the player there but not playing (`?line=`). A
  summary opens the *Summary* tab (`?tab=summary`, with `&earlier=1` to unfold
  older summaries). Search reads Postgres only, and never finds another
  user's sessions or anything in the trash. Tag and date filters, and meaning
  rather than words, are for the app.
- **Talking points** (`/talking-points`, #104): your talking-point lists, by
  name, each with its points in order. *New list* and the pencil open the same
  form: a name, and the points, one field each, with buttons to move one up or
  down or remove it (Enter in a point adds one after it). *Paste points*, or
  pasting several lines into a point, adds a point per line: bullets and numbers
  are dropped and points already in the list are left out (#114). *Save* sends
  the whole list. Names and points are cleaned as in the app (spaces collapsed, at most
  300 characters, blank points dropped). Deleting a list removes it from your
  devices; conversations it was attached to keep their own copy of the points.
  The page reads Postgres (`talking_point_lists`), never S3. A list is a library
  item like a summary template: a web change is a new revision of its document,
  which devices download at their next sync, and the most recent change wins. A
  save or delete from a page older than the list is refused, and the page asks
  you to reload.
- **Record** (`/record`, #164): record a conversation in the browser, with a
  live transcript made on your computer. See *Recording in the browser*, below.
- **Trash** (`/trash`): sessions deleted in the last 30 days, here or on a
  device, the most recently deleted first, each with when it was deleted
  and when it goes for good. *Restore* brings one back; *Empty trash*
  removes them all for good.
- **Shared** (`/shared`, #195, `authz-proxy` mode only): sessions other users
  shared with you, and the links you made to yours. See *Sharing a session*,
  below.

A manifest from a newer app version is shown as far as the server
understands it, with a note.

### Recording in the browser

*Record* (#164) records from the microphone. Choose the language (English or French), then
press the button. With *Live transcript* on and that language's speech model
downloaded, the transcript appears as you speak. It is made on your computer
by sherpa-onnx compiled to WebAssembly, with the same Kroko streaming model as
the phone's CPU engine. *Download* fetches the model once (about 71 MB, from
Hugging Face, plus the runtime from this server), and the browser keeps it until
you delete it. Recording never downloads anything. If the computer is too slow
to keep up, or the model fails to load, the transcript stops and the recording
goes on, saved without one. The page shows how fast transcription runs (under 1×
keeps up).

The recording is the phone's format (WAV, 16-bit, 16 kHz mono), written as it
arrives to the browser's private storage (OPFS). On *Stop* it joins an upload
queue kept in IndexedDB. The queue sends it in 8 MB parts from any page of the
web app, then creates the session (`POST /api/web/v1/sessions`). The session is
an ordinary one: it appears in the library and syncs to your devices, which can
identify its speakers. Once a session exists, its recording is deleted from the
browser.

**Browsers.** Chrome and Safari on macOS are the targets. Other Chromium
browsers should work, and Firefox is best effort. Recording needs OPFS with
sync access handles in workers, AudioWorklet and IndexedDB. Recovery after a
crash also needs Web Locks. Where they are missing, the page says it can't record.

**What survives:**

- **No network.** Recording and transcription need none, and the web app
  opens on *Record* without one (see *Installing, and recording offline*,
  below). A lost connection
  during upload pauses it, and it resumes from the parts the server already
  has: at once when the browser says it is back online, else after a wait of
  2 s, doubling to a minute.
- **A reload, a closed tab or a crash while recording.** The recording is
  flushed to disk every 5 s, and each finished transcript line is saved as it
  comes. Opening the web app again offers to *Recover* the recording, up to
  the last few seconds, with the lines finished by then, or to *Discard* it.
- **A reload or a crash while uploading.** The queue carries on when the web
  app is opened again, from the parts the server has. Sending a step twice
  never makes a second session.
- **An expired sign-in.** A `401`, or authz-proxy redirecting to its sign-in
  page, pauses the queue and keeps it. *Sign in again* reloads the page
  through sign-in, and the queue continues. Signing in from another tab
  works too, once you come back.

**What does not survive:**

- clearing the site's data, or closing a private window;
- the browser evicting the site's storage when the disk is nearly full. The
  page asks the browser to keep the storage persistent, which it may grant
  to a site you use.

**Recording while you browse** (#175). The recording belongs to the tab, not
the Record page: you can open the library, a session, search or anything else
in the web app while it runs, and the live transcript keeps going. The sidebar
(or the top bar) shows that a recording is running and for how long. Click it
to go back to *Record*, with the transcript so far, or stop the recording
there. Only leaving the web app itself (reloading, closing the tab, signing out
or following a link to another site in the same tab) would end it, and the
browser warns first. If you go ahead, the recording can be recovered as above.
The browser also warns before you leave while recordings wait to upload.

**Installing, and recording offline** (#177). The web app can be installed:
*Install* in Chrome's address bar (or ⋮ → *Cast, save and share* → *Install
page as app*), *File* → *Add to Dock* in Safari. Installed or not, it works
with no connection once opened online since the server was last updated: a
service worker (`public/sw.js`) keeps this version's scripts and a Record page
of its own (`/offline`). When a page can't be loaded, because there is no
network or a proxy says the server is down, that page is shown instead: it
records, makes the live transcript with a speech model already downloaded,
and lists the waiting uploads and any recording to recover. Recordings made
there upload once the server can be reached and the browser is signed in; if
the sign-in has expired, *Sign in again* opens the library through sign-in.
The library, search, sessions, talking points, the admin pages and the
language model need the server, as do downloading a speech model and
signing in. The service worker keeps nothing of yours, only the web app's
own files, and never answers for the API. It doesn't run in development
(`pnpm dev`).

A new server version takes over once every tab of the web app has been
closed, so a tab that is recording keeps its own scripts. Under authz-proxy,
installing needs `/api/public/` let past ForwardAuth (step 3 of *Device
sign-in*): browsers fetch the manifest and its icons without cookies.

**Waiting uploads.** The status line in the sidebar (or the top bar) shows what
is uploading. It opens a panel listing every recording still on this computer:
its date, length and size, then its progress, the reason the last try failed,
or why the server refused it. A refused one can be retried. Any recording
not being sent can be deleted, which removes it from the browser for good.
When the web app opens, it also deletes recordings neither queued nor in
progress, left behind by a crash.

### Editing a session

On a session's page you can rename it, add and remove tags, rename a speaker,
correct a line (*Edit text*, then tap the line; Ctrl/Cmd+Enter saves), tick,
edit or delete an action item, and tick, untick, edit, remove or add a talking
point (#104). A title the model wrote, here or in the app, can be put back to
the one it replaced (*Put back*, #119). A point ticked or unticked here counts as by hand, so the app's
automatic checks (#103) leave it alone; unticking forgets when it was covered.
The *Talking points* tab shows when the session has points, or, to add some,
when the panel has other tabs. Reordering a session's points is for the app. Splitting, merging or deleting lines and changing
a line's speaker are for the app.

An edit is one more device's change: a new revision of the manifest, which
devices download when they next sync and don't push back. It follows the app's
rules, so a corrected line gets the same text and word timings as in the app
(`src/lib/token-aligner.ts`, tested with the same cases as the app's
`TokenAligner`), and fields this server doesn't know are kept. A session from a
newer app than the server knows is shown but can't be edited.

An edit is made from the revision the page shows. If the session changed since,
on a device or in another tab, nothing is overwritten and the page asks you to
reload. In the other direction, a device with unsynced changes merges them with
the web edit (#90, see *Conflict rule*), so both survive. An app older than that
can still replace a web edit, because the longer recording, then the later change,
wins for the whole session.

### Summarising a session

When the server offers a language model (`LLM_UPSTREAM_URL`, #117), a
session's *Summary* tab has a template picker and *Summarise*, or
*Regenerate* once there is a summary. The templates are the app's built-in
ones and your own, synced from your devices. The session's template is chosen
to start with, else *Meeting*. The summary streams in as the model writes it.
*Stop* cancels the model and saves nothing; so does closing the page.

The server writes the summary as the app does, with the same prompts. Your
speaker names and marks are included, and the model is told the recording
date in the browser's time zone, so it can write out due dates. A transcript
longer than `LLM_MAX_TRANSCRIPT_CHARS` is summarised in parts: notes on each
part, combined while they are still too long, then the summary from them. The
tab says which part it is on.

Once it is done, the summary is saved as a web edit (*Editing a session*):
one new revision with this summary in place of the earlier ones, its action
items merged in and the template kept for next time. Action items you ticked,
edited or deleted stay as they are; the model's others are replaced, and an
item that repeats one you kept is left out. Devices download it at their next
sync. If the session changed while the summary was being written, nothing is
saved and the page asks you to reload.

As in the app, a session whose title is still the date-based default is named
from its new summary (#119). The tab says *Naming the session…* while the model
writes the title, and summary and title are saved as the same revision. The
title it replaced can be put back. If naming fails, the summary is saved
anyway with the old title. The app's *Name conversations automatically*
setting stays on each device, so the server can't see it and always names a
session that still has its default title.

### Asking about a session

When the server offers a language model (#118), a session's *Q&A* tab has a
field to ask about the conversation. Enter or *Ask* sends the question
(Shift+Enter starts a new line), and the answer streams in under it. *Stop*
cancels the model and saves nothing, and so does closing the page. If it
fails, the question stays in the field to try again.

The server asks the model as the app does, with the same prompts. The
session's earlier questions and answers (the last three rounds) go with the
question as the conversation, so a follow-up like *who said that?* works. A
transcript longer than `LLM_MAX_TRANSCRIPT_CHARS` is answered from its parts
most relevant to the question, and to the question before it, which are
picked by matching words (BM25), as on a device. Such an answer says how much
of the conversation those parts cover: *Based on 18 of 92 minutes, the parts
most relevant to the question*.

The question and the answer are saved as a web edit (*Editing a session*):
one new revision, which devices download at their next sync. If the session
changed while the answer was being written, nothing is saved and the page
asks you to reload. Your question stays in the field. *Clear* removes every
question and answer of the session, but not its summary. A device keeps the
removal when it merges, as it does for one made in the app.

### Asking across sessions

*Ask* in the sidebar (#180) asks a question about all your conversations, as
the app's *Ask across sessions* does, when the server offers you a language
model. Narrow it with the filters: a language, a period (*Last 7 days*,
*Last 30 days*, *This year*), a speaker, or a tag. The answer draws on the
parts of any session most relevant to the question and cites each one: a
chip under the answer names the session, its day and the moment, and opens
the session at that line. A cited session deleted since shows as *Session
deleted*. Under each answer, *Based on N excerpts from M sessions* says how
much it drew on.

The excerpts are picked as on a device, with the same prompt: the sessions
with the most lines sharing a word with the question (and with the question
before it, for a follow-up), at most 20, or the newest five when none does.
Each is cut into chunks, its summary first, and the chunks are ranked by
matching words (BM25). No session takes more than 40% of
`LLM_MAX_TRANSCRIPT_CHARS`. The app and the server read the same test cases
(`src/lib/cross-session.cases.json`), so both pick the same excerpts and read
the same citations. Citations are read in the form the prompt asks
for, `(title, date, mm:ss)`, and in the heading's own form, which models
often copy, `(title — date (language), mm:ss, mm:ss)`: each time cited
becomes a chip.

With an embeddings service (*Embeddings* below), meaning counts as well as
words: sessions close to the question in meaning become candidates even when
they share no word with it, and chunks are ranked by fusing both rankings, as
in the app. Such an answer says *matched by meaning*, and how many sessions
had no vectors yet and took part by words only. Without the service, or when
it fails, the answer comes from words alone.

The answer is written by a server job (#179): leave the page, close the tab,
or lose the connection, and the answer is still written and saved. Coming
back shows it, or follows it while it is still being written. *Stop* ends
it; the question stays, and *Ask again* asks it again. Your questions and
answers are kept on the server, per user, and are not synced to the app,
which keeps its own. *Clear history* removes them all.

#### Embeddings

An optional embeddings service (`EMBEDDING_UPSTREAM_URL`) lets questions
match by meaning. It must serve **EmbeddingGemma 300m** behind an
OpenAI-compatible `POST /embeddings`, for example llama.cpp's `llama-server
--embeddings` with an EmbeddingGemma GGUF. The server asks it as the app asks
its own copy of the model: questions with the prompt `task: search result |
query: `, passages with `title: none | text: `. It keeps the first 256 values
of each vector and makes it unit length.

The server keeps its own passage vectors (`passage_vectors`, with a
`passage_index_state` row per session), derived from the sessions as search
text is. A session is cut into the passages the app cuts: its summary, then
transcript passages of about 1200 characters. One background loop embeds
every session that has no vectors yet, newest first, at start-up and then
after each push. It skips a session whose text has not changed, waits while
a session is still recording, and backs off while the service is down,
logging lines that start `semantic index:`. The first run embeds every
session once: about one call per 16 passages, a passage being about a
minute of conversation. A session sent to the trash loses its vectors, and a
restore embeds it again.

Phones that have EmbeddingGemma installed push their own vectors (`vectors`
documents). The server uses them instead of embedding a session itself, but
only when they were made by the model `EMBEDDING_MODEL_ID` names, from the
same text. By default that id is `server:<EMBEDDING_MODEL>/256`, which no
phone uses, so the server embeds everything itself. That is always correct,
just more work. Set it to the app's id, `text-embeddinggemma-300m-q4/256`,
only once the service's vectors are shown to agree with the app's. A
different build of the model (another quantisation or runtime) can give
vectors different enough to rank passages differently. To check, run the
live comparison against a server holding sessions a phone has indexed. It
fails unless the vectors agree closely (mean cosine 0.95 or more, and 80% of
each passage's five nearest neighbours the same):

```sh
AGREEMENT_SYNC_URL=https://<sync server> AGREEMENT_SYNC_KEY=<sync key> \
AGREEMENT_EMBEDDING_URL=http://<embeddings service>/v1 [AGREEMENT_EMBEDDING_MODEL=<model>] \
  pnpm vitest run src/lib/semantic/agreement.test.ts
```

Changing `EMBEDDING_MODEL` or `EMBEDDING_MODEL_ID` embeds every session again.

### Titles, talking points and mark notes

When the server offers a language model (#119), three smaller actions run as
they do in the app, with the same prompts:

- **Suggest title**, the sparkle beside the title: the model names the session
  from its summary, or from its transcript when there is none, in a few words
  in the session's language. The new title replaces the current one, whatever
  it was. *Put back* under the title restores the one it replaced (the title
  from before the model's first one, after several suggestions).
- **Check points**, on the *Talking points* tab when some are open: the model
  reads the whole transcript and ticks the points it finds discussed, with the
  time to play from. A transcript longer than `LLM_MAX_TRANSCRIPT_CHARS` is
  read in parts; a point found in one part isn't asked about again. Points
  ticked or unticked by hand are neither sent nor changed, and a point already
  ticked stays ticked. The model is asked for low reasoning the server's way
  (`LLM_LOW_REASONING`, #136), as a device's live check is. When the server
  has a decision service (`DECISION_UPSTREAM_URL`, #101) and
  `DECISION_FOR_TALKING_POINTS=on`, it reads the transcript instead, a line at
  a time as the app does (see the app README's *Decision model for talking
  points*), in batches of 64 lines with a step for each. *Check points* then
  shows even without a language model. It is off by default: laya as shipped
  ticks points before they come up on real recordings.
- **Write notes**, on the *Marks* tab when a mark has no full note, or one
  written before the transcript changed: the model writes each from the mark's
  note and the transcript around it (a minute before, half a minute after).
  The tab counts the notes as they are written.

Each action is a web edit (*Editing a session*) saved as one new revision once
it is done, or none if nothing changed. *Stop*, or closing the page, cancels
it and saves nothing, including the notes already written. If the session
changed in the meantime, nothing is saved and the page asks you to reload.

### Sharing a session

Behind authz-proxy, the owner of a session can give other users of this
server a link to read it (#195). In `api-key` mode there is one user, so
sharing isn't offered: there is no *Share* button or *Shared* page, and the
share routes answer `404`.

- **Making a link.** *Share* on a session page opens a dialog with the
  session's links. *Make link* creates a new one and copies it. If the session
  has a recording, choose whether viewers get it: *everything*, or
  *everything except the recording*. A session can have several links, each
  with its own choice, and each revoked on its own. Devices make and revoke
  links through the sync API (below).
- **The link** is `https://<server>/s/<token>`. The token is 32 random bytes in
  base64url (256 bits). The server keeps it (`shares.token`) so the owner can
  copy the link again. Opening it needs a sign-in to this server, so a leaked
  link reveals nothing to anyone without an account.
- **The shared page** shows what the owner's page shows: transcript,
  summaries, talking points, action items, marks and the owner's questions
  and answers, with downloads of the transcript. It never offers editing,
  deleting or any language-model action. The recording plays and downloads
  only when the link includes it; otherwise its URLs answer `404`. The page
  sends no `Referer` (so the token doesn't reach sites it links to) and asks
  not to be indexed. The owner opening their own link goes to their session
  page. Viewers don't need sync (#145): the link is what lets them in.
- **Shared with me.** Opening someone else's link records it
  (`share_views`), and the *Shared* page lists it until the link stops
  opening. The same page lists *Shared by you*: every link you made, with
  what it shares, how many people opened it, *Copy link* and *Revoke*.
- **Revoking** deletes the link and every viewer's entry at once; the next
  request through it is `404`. A link to a session in the trash doesn't open,
  and opens again if the session is restored. Purging the session from the
  trash deletes its links.
- **Questions** (#196). Where the server offers a language model, *Share*
  also offers *Viewers may ask questions about it*. Through such a link, a
  viewer who was given the language model (#145) asks about the session from
  the *Q&A* tab. Questions are answered as the owner's are (*Asking about a
  session*), with the viewer's own earlier questions sent along. Each
  viewer's questions and answers are kept for that viewer and link
  (`share_messages`). They are never written to the session, so the owner,
  their devices and other viewers don't see them. The owner's own Q&A stays
  readable under *The owner's questions*. Revoking the link, or purging the
  session, deletes them.

### Admin pages

For admins only (#82): in `api-key` mode the one user, behind authz-proxy
whoever holds one of `ADMIN_ROLES`. The sidebar shows them an *Admin* section.
To anyone else the pages answer `404` and their API `403`. They show counts,
bytes and times, and never another user's titles, transcripts or audio.

- **Users** (`/admin/users`): everyone seen by this server, with their
  sessions, what is in their trash, the bytes they store, their last
  activity (noted at most every 5 minutes, from devices and the web app),
  their quota, and the services they may use (#145, see *Services per
  user*).
- **Status** (`/admin/status`): whether Postgres and S3 can be reached, and
  (#145) the language model, transcription, decision service and
  embeddings service (#180), each with
  its model or *Not configured*, and authz-proxy in that mode. Each
  upstream is asked a cheap question (`GET /models`, the decision service's
  `/health`, authz-proxy's `/.well-known/jwks.json`) with its key, every
  time the page loads, and must answer `2xx` within 5 s. The page itself
  doesn't wait: each row shows a spinner and is asked for on its own once
  the page is up, so a slow upstream holds back only its own row; a refused key
  counts as unreachable;
  bytes stored across all users, split into live, in the trash, unreferenced
  and in unfinished uploads; and clean-up, with its daily mode, when it last
  ran, what it removed, and *Preview* and *Run clean-up*. Why a dependency
  can't be reached goes to the server's log, never to the page. The page
  still renders with Postgres or S3 down. `/api/health` stays a liveness
  check that touches neither.

The stored figures come from Postgres, so reading them costs no S3 calls.
They leave out earlier versions of manifests, which Postgres does not track;
a clean-up preview reports those old enough to remove. A manifest pushed
before #82 counts once a background job at startup has read its size.

**Quotas.** Set one per user on the *Users* page, in GB (powers of 1000);
empty is no limit, the default. Usage is recordings, current and trashed
manifests and parts of unfinished uploads, so a trashed session counts until
it is purged. Over quota, starting an upload or sending a part answers `507
quota_exceeded`, and the app's sync error says the quota was reached. A
recording the server already holds still counts as stored, and manifests are
never refused, so edits and deletes always work, and an upload whose parts all
arrived can still finish. Uploads running at once can pass the quota by about a
part each.

**Services per user (#145).** Each user may be given any of four services:
**Sync** (devices syncing, and the web app's library, which shows what was
synced), **Model** (the language model), **Transcription** and **Decision**
(the decision service). On the *Users* page a pill per service lights up when
the user has it, and a tap switches it and saves; a dashed pill is a service
this server isn't set up with, which can still be given for when it is.
Until an admin chooses, a user has `DEFAULT_USER_SERVICES` (every service
when unset, so a server upgraded to this keeps working as before), and *Use
default* goes back to it. A user only appears once they have signed in or
synced, so set the default to start new users on less, e.g. `sync`. A change
applies to the user's next request.

A service a user isn't given:

- answers `403 {"error":"service_not_allowed","service":"<id>"}` on its
  routes, `sync` for `/api/sync/v1/*` and the web app's library routes, and
  `llm`, `asr` or `decision` for `/api/ai/v1/<id>/*` (`llm` for the
  embeddings service, which comes with the model). A wrong key is still
  `401` first. `GET /api/sync/v1/config` and `whoami` answer every user;
- is left out of the user's `GET /api/sync/v1/config`, so the app doesn't
  offer it;
- without sync, the web app's pages send the user to a page saying their
  account doesn't include sync; an admin keeps the admin pages. The app's
  sync stops and its error says to ask the admin;
- without the language model, a session's model actions (*Summarise*,
  *Q&A*, *Suggest title*, *Check points*, *Write notes*) are hidden and their
  routes answer `403`. *Check points* uses the decision service only for a
  user given it, and otherwise the language model.

The `api-key` mode's one user is the admin, and can be limited the same way.

## API

| Endpoint | Auth | Response |
|---|---|---|
| `GET /api/health` | none | `200 {"status":"ok"}` |
| `GET /api/public/v1/offline` | none | `200 {"build":"…","urls":["/offline",…]}`: what the service worker keeps for recording offline (#177); `503` if the build's files can't be read |
| `GET /api/public/v1/app/manifest` | none | the web app manifest (#177) |
| `GET /api/public/v1/app/icon/<size>` | none | the web app's icon as a PNG, `<size>` 180, 192 or 512 |
| `GET /api/public/v1/sign-in` | none | `200 {"authzProxy":{"url":"…","clientId":"…","roles":[…]\|null}}`, or `{"authzProxy":null}` without device sign-in; see *Device sign-in* |
| `GET /api/sync/v1/whoami` | `Authorization: Bearer <key>` | `200 {"owner":"…"}`, or `401` with `WWW-Authenticate: Bearer` |

Every route below needs the same `Authorization: Bearer <key>` and answers
`401` without it. Each acts for the key's owner only. Errors are JSON
`{"error": "<code>", …}`.

**Blobs** are recordings, named by the lower-case hex SHA-256 of their bytes.

| Endpoint | Response |
|---|---|
| `HEAD /api/sync/v1/blobs/<sha>` | `200` with `Content-Length` if stored, `404` if not. A `200` also keeps the blob from clean-up for its grace period, for the push about to refer to it |
| `GET /api/sync/v1/blobs/<sha>` | The bytes; `Range: bytes=a-b` gives `206` |
| `POST /api/sync/v1/blobs/<sha>/uploads` | `201 {"id"}` to start an upload, or `200 {"exists":true}` |
| `GET /api/sync/v1/blobs/<sha>/uploads/<id>` | `{"parts":[{"n","size"}]}` received so far, for resuming; `404` if unknown |
| `PUT /api/sync/v1/blobs/<sha>/uploads/<id>/parts/<n>` | `204`. Parts are numbered from 1, at most 16 MB each (devices send 8 MB); sending a part again replaces it |
| `POST /api/sync/v1/blobs/<sha>/uploads/<id>/complete` | `200 {"size"}` once the assembled bytes hash to `<sha>`; `400 hash_mismatch` discards them; `409 parts_missing` if a part number is skipped |

**Documents** are synced items. Their `kind` is `session`, `voice` (one
known-voice sample), `preset`, `template` (a summary template),
`vectors` (a session's semantic vectors, under the session's sync id)
(#70) or `talking-points` (a talking-point list, #102). Library items and vectors are sent with `Sync-Duration-Ms: 0`, so
the conflict rule comes down to the most recent change. The
body of a document is the app's manifest (JSON). The server reads only the
recordings it refers to (objects with a `sha256` and a `size`), which must
all be stored first.

| Endpoint | Request | Response |
|---|---|---|
| `PUT /api/sync/v1/documents/<kind>/<syncId>` | Manifest body, optionally `Content-Encoding: gzip`. Headers `Sync-Base-Revision` (0 for new), `Sync-Manifest-Hash` (SHA-256 of the uncompressed body), `Sync-Duration-Ms`, `Sync-Changed-At` (ms since epoch) | `200` with the new index entry. From a stale base revision the push is still accepted, as the next revision, if it wins the conflict rule; otherwise `409 conflict` with `current`. With `Sync-Merge: 1` (sessions, #90) a stale push against a live version is always `409`, for the app to merge. Repeating the current manifest is `200` with no new revision. `422 missing_blobs` with `missing`, `400 hash_mismatch` |
| `GET /api/sync/v1/documents/<kind>/<syncId>` | | The manifest, with `Sync-Revision`, `Sync-Seq`, `Sync-Duration-Ms`, `Sync-Changed-At` and `Sync-Manifest-Hash` headers. `410` with `current` if deleted, `404` if unknown |
| `DELETE /api/sync/v1/documents/<kind>/<syncId>` | `Sync-Base-Revision`; `Sync-Duration-Ms`, the length of the deleted version (optional) | `200`, leaving a tombstone (`deleted: true`, a new revision); a session goes to the trash for 30 days. Deleting again is `200`. From a stale base revision the delete wins unless the current recording is longer than `Sync-Duration-Ms`, else `409` with `current`; without the header a stale delete is `409`. `404` if unknown |
| `GET /api/sync/v1/changes?since=<seq>&limit=<n>` | `limit` 1 to 500, default 100 | `{"changes":[…], "next", "more"}`: index entries written after `since`, oldest first. Pass `next` as `since` while `more` is true |

**Share links** (#195) are offered behind authz-proxy (`sharing` in
`/config`); otherwise each answers `404 not_offered`. A share is `{"id",
"syncId", "title", "url", "includeAudio", "allowQuestions", "createdAt",
"viewers", "available"}`: `url` is the full link, `viewers` how many other
users opened it, `available` false while the session is in the trash.

| Endpoint | Request | Response |
|---|---|---|
| `GET /api/sync/v1/shares` | `?syncId=` for one session's | `200 {"shares":[…]}`, the newest first |
| `POST /api/sync/v1/shares` | JSON `{"syncId", "includeAudio", "allowQuestions"}` | `201` with the share. `404` for a session the caller doesn't have, or deleted; `400 invalid_body` |
| `DELETE /api/sync/v1/shares/<id>` | | `204`; `404` for a share the caller doesn't have |

**Language model and transcription** (#93) are offered when the operator
sets `LLM_UPSTREAM_URL` or `ASR_UPSTREAM_URL` (see *Configuration*), and a
decision service (#101) with `DECISION_UPSTREAM_URL`. The
server passes a fixed set of OpenAI-compatible routes to each upstream;
nothing a caller sends picks the upstream or the path. Point the app's
language model or transcription server address at
`https://<sync server>/api/ai/v1/llm` or `…/api/ai/v1/asr`, with the sync
key as the API key.

| Endpoint | Passed to the upstream as |
|---|---|
| `GET /api/sync/v1/config` | Not passed on. `200 {"llm": {"model", "jobs": true} \| null, "transcription": {"model"} \| null, "decision": {"model"} \| null, "embedding": {"model", "modelId"} \| null, "sharing"}`: what this server offers the caller, `model` being `LLM_MODEL`, `ASR_MODEL`, `DECISION_MODEL` or `EMBEDDING_MODEL` (null when not set), `jobs` that the language model also runs jobs (#179, below), and `modelId` the id the server's vectors carry, as `vectors` documents name theirs (#180), and `sharing` (a boolean) whether the caller can share sessions by link (#195): only behind authz-proxy, and for a user given sync. The embeddings service comes with the language model; a service the caller wasn't given is null (#145), and the route answers users without sync too. It never names an upstream address or key. An older server answers `404`, meaning it offers nothing |
| `GET /api/ai/v1/llm/models` | `GET <LLM_UPSTREAM_URL>/models` |
| `POST /api/ai/v1/llm/chat/completions` | `POST <LLM_UPSTREAM_URL>/chat/completions` |
| `GET /api/ai/v1/asr/models` | `GET <ASR_UPSTREAM_URL>/models` |
| `POST /api/ai/v1/asr/audio/transcriptions` | `POST <ASR_UPSTREAM_URL>/audio/transcriptions` |
| `POST /api/ai/v1/decision/v1/systemone` | `POST <DECISION_UPSTREAM_URL>/v1/systemone` |
| `POST /api/ai/v1/decision/v1/systemone/batch` | `POST <DECISION_UPSTREAM_URL>/v1/systemone/batch` |
| `GET /api/ai/v1/decision/health` | `GET <DECISION_UPSTREAM_URL>/health` |
| `GET /api/ai/v1/embedding/models` | `GET <EMBEDDING_UPSTREAM_URL>/models` |
| `POST /api/ai/v1/embedding/embeddings` | `POST <EMBEDDING_UPSTREAM_URL>/embeddings` |

A **decision service** (#101), a laya-serve (0.4.22 or later, for the batch
endpoint), is offered the same way when `DECISION_UPSTREAM_URL` is set: the
app ticks talking points with it, at `https://<sync server>/api/ai/v1/decision`
with the sync key, and the config answer gains `"decision": {"model"} | null`
(`model` being `DECISION_MODEL`). Apps that predate it ignore the field.

- The caller's `Authorization` is replaced by `Bearer <*_UPSTREAM_KEY>`, or
  dropped when no key is set (an upstream inside the cluster may need
  none). Only `Content-Type`, `Content-Length` and `Accept` are passed
  on, and only `Content-Type` comes back.
- **Low reasoning (#136).** A device marks its talking-point checks with
  `X-Convoscribe-Reasoning: low`, since a live check needs an answer in
  seconds. With `LLM_LOW_REASONING` set, the server merges that JSON object
  into such a chat completion, its fields winning, and sends the rewritten
  body (so this one request is read whole first). Each model has its own
  switch, and only the server knows which model it runs; devices never send
  model-specific fields here. Without `LLM_LOW_REASONING`, or without the
  header, the request passes through untouched. The header itself is never
  passed upstream. A marked request whose body isn't a JSON object is
  refused with `400 invalid_body`.
- Both bodies stream: answers arrive token by token
  (`Cache-Control: no-transform`), and a recording passes through without
  being held in memory. A caller going away, or *Stop generating*, cancels
  the upstream call. The server waits up to 15 minutes for the upstream to
  answer or to send more, as the app does.
- **Keepalives (#179).** A model reading a long prompt, or queued behind
  another request, can send nothing for minutes, and every hop on the way
  (the reverse proxy, the phone's network) may close a silent connection.
  A chat completion asking for server-sent events (`Accept:
  text/event-stream`) therefore opens with a `: keepalive` comment line,
  so its headers go out at once (Next sends none before the first bytes),
  and gets another after every 15 seconds of silence; every SSE client
  ignores them. If the upstream
  hasn't even answered after 10 seconds, the server answers `200` itself
  and keeps the stream alive until it does; a failure after that comes as
  an OpenAI-style error event, `data: {"error": {"code", "message"}}` (the
  upstream's own error object for a `4xx` it passes back), since the status
  is already sent. The web app's NDJSON routes, and job streams, send an
  empty line instead, first and after 15 seconds of silence.
- A service with no upstream answers `404 not_offered`, and one the user
  wasn't given `403 service_not_allowed` (#145, see *Services per user*).
- An upstream `400`, `404`, `413`, `422` or `429` is passed back as it is:
  the request was at fault. Anything else answers `502` with
  `upstream_rejected` (the upstream refused its key: `401` or `403`),
  `upstream_error` (another failure, or a redirect) or
  `upstream_unreachable` (no connection, or no answer in time). A `502` is
  never a bad sync key, which stays `401`. The detail is only in the server
  log, as a line starting `ai proxy:`.

**Language-model jobs** (#179) are chat completions the server runs on its
own, for answers that may take longer than a connection lasts: a device
starts one, follows its text as it comes, and after losing the connection
(or the screen that asked) follows it again from where it got to. The
model is asked once. They need the language model, and act for the key's
owner only; another owner's job, or one that's gone, is `404`.

| Endpoint | Request | Response |
|---|---|---|
| `POST /api/ai/v1/jobs/chat/completions` | An OpenAI-style chat request, up to 2 MB, of which only `messages` (system, user and assistant turns with text) counts: the server's model answers as it does for the web app. `X-Convoscribe-Reasoning: low` as for the proxy | `202 {"id"}`. `429 too_many_jobs` with `LLM_JOBS_PER_OWNER` of the owner's jobs running, `400 invalid_body`, `404 not_offered` |
| `GET /api/ai/v1/jobs/<id>?from=<n>` | `from`: characters of the answer already read, default 0 | NDJSON: `{"text","from"}` with the answer from offset `from`, live while the job runs, then `{"done":true}` or `{"error"}`: an upstream code as for the proxy, `empty_reply`, `cancelled`, or `interrupted` when the server restarted under the job. Empty lines are keepalives. Going away ends the stream, never the job |
| `DELETE /api/ai/v1/jobs/<id>` | | `204`: a running job is cancelled (its upstream call too) and kept as `cancelled`; a finished one is forgotten, as a device does once it has saved the answer |

A job's answer is saved in Postgres (`llm_jobs`) at most every second while
it runs, never its request. Jobs running when the server stops end as
`interrupted` at the next start, and finished jobs are deleted a day after
they finish.

**Web** routes are what the web app's pages call. They take the browser's
sign-in (a Bearer key works too), answer `401` without it, and refuse a
`POST`, `PUT`, `PATCH` or `DELETE` whose `Origin` is not this server (`X-Forwarded-Host`,
else `Host`) with `403 cross_site`. Another owner's session or list is `404`. Every route
but sign-in, sign-out, the admin API and the `shared/<token>` routes needs sync (#145), and the model
actions the model they use; without it, `403 service_not_allowed`.

| Endpoint | Request | Response |
|---|---|---|
| `POST /api/web/v1/sign-in` | Form field `key` (`api-key` mode) | `303` to `/` with the sign-in cookie, or to `/sign-in?error=1`. `404` in `authz-proxy` mode |
| `POST /api/web/v1/sign-out` | | `303` to `/sign-in`, clearing the cookie; in `authz-proxy` mode to `WEB_SIGN_OUT_URL` (or `/`) |
| `POST /api/web/v1/blobs/<sha>/uploads` | | Upload a recording from the browser (#163), as a device does: `201 {"id"}` to start, or `200 {"exists":true}` when it is already stored. `507 quota_exceeded` with no room left |
| `GET /api/web/v1/blobs/<sha>/uploads/<id>` | | `{"parts":[{"n","size"}]}` received so far, for resuming; `404` if unknown |
| `PUT /api/web/v1/blobs/<sha>/uploads/<id>/parts/<n>` | The part's bytes | `204`. Parts are numbered from 1, at most 16 MB each; sending a part again replaces it. `507` over the quota |
| `POST /api/web/v1/blobs/<sha>/uploads/<id>/complete` | | `200 {"size"}` once the assembled bytes hash to `<sha>`; `400 hash_mismatch` discards them; `409 parts_missing` with `received` if a part number is skipped |
| `POST /api/web/v1/sessions` | JSON `{"syncId", "audioSha", "durationMs", "createdAt", "language", "lines": [{"startMs","endMs","text","tokens"?: [{"ms","text"}]}], "title"?, "zone"?, "asrModel"?}` (#163): a `syncId` the browser chose, the uploaded recording's SHA-256, `createdAt` in ms since the epoch, a language code (`en`, `fr`), the browser's IANA time zone and the speech model's id | `201 {"syncId","revision"}`: the server writes the schema-1 manifest, `DIARIZATION_PENDING` with `asrEngine` `browser` (null with `asrModel` when not given), and a blank title is `Recording yyyy-MM-dd HH:mm` in `zone` (else UTC), as on the phone. Sending the same request again is `200` with the same revision. `409 conflict` with `current` for another session under that `syncId`, or a deleted one; `422 missing_blobs` with `missing` before the recording is stored; `400 invalid_body`, `invalid_sync_id` or `invalid_sha256` |
| `GET /api/web/v1/sessions/<syncId>/audio` | `?clean=1` for the cleaned recording, `?download=1` to download it; `Range: bytes=a-b` | `audio/wav`, streamed from S3 (`206` for a range), so a recording of any size never sits in memory |
| `GET /api/web/v1/sessions/<syncId>/transcript/<format>` | `format` is `md`, `srt` or `vtt` | The transcript as a download named after the session; `404` for another format |
| `DELETE /api/web/v1/sessions/<syncId>` | JSON `{"baseRevision": n}`, the revision the page shows | `200 {"syncId","revision"}`, the session in the trash and its semantic vectors deleted. `409 conflict` if it changed since that revision, `404` if unknown or already deleted |
| `PATCH /api/web/v1/sessions/<syncId>` | JSON `{"baseRevision": n, "edit": {...}}`, with `edit` one of `{"kind":"title","title"}`, `{"kind":"tags","tags":[...]}`, `{"kind":"speaker","index","label"}`, `{"kind":"line","at","text"}`, `{"kind":"actionDone","at","done"}`, `{"kind":"action","at","text","owner","dueDate"}`, `{"kind":"actionDelete","at"}`, and for talking points (#104) `{"kind":"pointCovered","id","covered"}`, `{"kind":"point","id","text"}`, `{"kind":"pointAdd","text"}`, `{"kind":"pointDelete","id"}`, `{"kind":"qaClear"}` to remove the questions and answers (#118), and `{"kind":"titleRestore"}` to put back the title an automatic one replaced (#119); `at` is an index in the manifest's array, `id` a point's id | `200 {"syncId","revision"}`, the same revision if the edit changes nothing. `409 conflict` if it changed since that revision, `422 newer_schema` for a session from a newer app, `400 invalid_body` or `invalid_edit`, `404` if unknown or deleted |
| `POST /api/web/v1/sessions/<syncId>/summary` | JSON `{"baseRevision": n, "template"?: key, "zone"?: tz}` (#117) | NDJSON events: `{"step"}` while a long transcript is summarised in parts, `{"text"}` with the summary so far, then `{"done":true,"revision"}` once saved or `{"error"}` (`conflict`, `empty_reply`, `upstream_*`). Before it starts, a JSON error: `404 not_offered` without a language model, `409 conflict`, `422 newer_schema` or `empty_transcript` |
| `POST /api/web/v1/sessions/<syncId>/questions` | JSON `{"baseRevision": n, "question"}` (#118), the question up to 4000 characters | NDJSON events: `{"text"}` with the answer so far, then `{"done":true,"revision"}` once the question and answer are saved or `{"error"}` (`conflict`, `empty_reply`, `upstream_*`). Before it starts, a JSON error: `400 invalid_body` for a blank question, `404 not_offered` without a language model, `409 conflict`, `422 newer_schema` or `empty_transcript` |
| `POST /api/web/v1/sessions/<syncId>/title` | JSON `{"baseRevision": n}` (#119) | NDJSON: `{"done":true,"revision","title"}` once the title is saved (the same revision if it didn't change), or `{"error"}` (`conflict`, `empty_reply`, `upstream_*`). Before it starts, a JSON error: `404 not_offered` without a language model, `409 conflict`, `422 newer_schema` or `empty_transcript` (no summary and no transcript) |
| `POST /api/web/v1/sessions/<syncId>/points` | JSON `{"baseRevision": n}` (#119) | NDJSON: `{"step":{"part","parts"}}` before each part of a long transcript, then `{"done":true,"revision","ticked"}` (the same revision for none) or `{"error"}` (`conflict`, `unreadable_reply`, `upstream_*`). Before it starts, a JSON error: `404 not_offered`, `409 conflict`, `422 newer_schema`, `no_open_points` or `empty_transcript` |
| `POST /api/web/v1/sessions/<syncId>/mark-notes` | JSON `{"baseRevision": n}` (#119) | NDJSON: `{"progress":{"done","total"}}` as each note is written, then `{"done":true,"revision","written"}` once all are saved, or `{"error"}` (`conflict`, `empty_reply` when every note came back blank, `upstream_*`). Before it starts, a JSON error: `404 not_offered`, `409 conflict`, `422 newer_schema`, `no_marks` or `empty_transcript` |
| `GET /api/web/v1/ask` | | `200 {"messages":[{"id","role","content","filters","citations","excerptCount","sessionCount","semantic","unindexed","createdAt"}], "pending"}`: your questions across sessions and their answers (#180), oldest first. A citation is `{"syncId","title","date","line","atMs"}`, with `"deleted": true` once its session is gone. `pending` is `{"questionId","jobId"}` while the last question has no answer and its job is known (it may have failed: following it says so) |
| `POST /api/web/v1/ask` | JSON `{"question", "filters": {"language","range","speaker","tag"}, "zone"}`, the question up to 4000 characters, `range` one of `any`, `week`, `month`, `year`, and `zone` the browser's time zone for dates; or `{"retry": true, "zone"}` to ask the last question again | `202 {"questionId","jobId"}`: the question is saved and a language-model job answers it, saving the answer with its citations when done. `400 invalid_body`, `404 not_offered` without a language model, `409 busy` while the last question is being answered, `409 nothing_to_retry` |
| `GET /api/web/v1/ask/jobs/<jobId>?from=<n>` | | NDJSON as `GET /api/ai/v1/jobs/<id>`; the errors add `no_sessions`, when no session passes the filters |
| `DELETE /api/web/v1/ask/jobs/<jobId>` | | `204`: stops answering; the question stays |
| `DELETE /api/web/v1/ask` | | `204`: forgets every question and answer, stopping one being answered |
| `GET /api/web/v1/talking-points` | | `200 {"lists":[{"syncId","revision","name","points","createdAt","changedAt"}]}`, by name, from Postgres |
| `POST /api/web/v1/talking-points` | JSON `{"name", "points": [...]}` | `201 {"syncId","revision"}`: a new list, as a device would push it. `400 invalid_body` for a blank name or more than 200 points |
| `PUT /api/web/v1/talking-points/<syncId>` | JSON `{"baseRevision": n, "name", "points": [...]}` | `200 {"syncId","revision"}`, the same revision if nothing changed. Fields this server doesn't know are kept. `409 conflict` if it changed since that revision, `422 newer_schema` for a list from a newer app, `404` if unknown or deleted |
| `DELETE /api/web/v1/talking-points/<syncId>` | JSON `{"baseRevision": n}` | `200 {"syncId","revision"}`, leaving a tombstone devices delete it by. `409 conflict` if it changed since that revision, `404` if unknown or already deleted |
| `POST /api/web/v1/sessions/<syncId>/summary` | JSON `{"baseRevision": n, "template"?: key, "zone"?: tz}`: a template key (`meeting`, …, or `user:<name>`; else the session's, else Meeting) and the browser's IANA time zone (#117) | NDJSON, one event a line: `{"step": {"part","parts"} \| "combining" \| "writing"}` while a long transcript is summarised in parts, `{"step": "naming"}` while a session with its default title is named (#119), `{"text"}` with the summary so far (without its action items), then `{"done": true, "revision"}` once saved or `{"error"}`: `conflict` if the session changed meanwhile, `empty_reply`, or an upstream code as for the AI proxy. Nothing is saved without `done`. Before the stream starts: `404 not_offered` without a language model, `409 conflict`, `422 newer_schema` or `empty_transcript`, `404` if unknown or deleted |
| `POST /api/web/v1/sessions/<syncId>/restore` | | `200 {"syncId","revision"}`: the session is live again as a new revision. `404 not_in_trash` once purged, after 30 days, or for a session deleted before the trash existed |
| `DELETE /api/web/v1/trash` | | `200 {"purged"}`: every session in the trash removed for good |
| `GET /api/web/v1/shares` | `?syncId=` for one session's | As `GET /api/sync/v1/shares` (#195) |
| `POST /api/web/v1/shares` | JSON `{"syncId", "includeAudio", "allowQuestions"}` | As `POST /api/sync/v1/shares` |
| `DELETE /api/web/v1/shares/<id>` | | As `DELETE /api/sync/v1/shares/<id>` |
| `GET /api/web/v1/shared/<token>/audio` | Any signed-in user; as the session's `audio` | The recording of a shared session (#195); `404` when the link leaves it out, is revoked, or its session is in the trash |
| `GET /api/web/v1/shared/<token>/transcript/<format>` | Any signed-in user | The transcript of a shared session, as the session's `transcript` route |
| `POST /api/web/v1/shared/<token>/questions` | A signed-in user given the language model; JSON `{"question"}`, up to 4000 characters | NDJSON: `{"text"}` with the answer so far, then `{"done":true}` once the question and answer are saved for this viewer (#196), or `{"error"}` (`empty_reply`, `upstream_*`). Before it starts, a JSON error: `403 questions_not_allowed` when the link doesn't allow questions, `403 service_not_allowed`, `404 not_offered` without a language model, `422 empty_transcript`, `400 invalid_body`; `404` for the owner, who asks on their own page |
| `GET /api/web/v1/admin/users` | Admin | `200 {"users":[{"owner","sessions","trashed","bytes","quotaBytes","services","firstSeenAt","lastSeenAt"}]}`; `services` is null for a user on the default (#145) |
| `PUT /api/web/v1/admin/users` | Admin. JSON `{"owner", "quotaBytes"?: n, "services"?: [...]}`, at least one of them: `quotaBytes` null for no limit, `services` a list of `sync`, `llm`, `asr`, `decision`, or null for the default (#145) | `200` with the same, `400 invalid_body` for an unknown service, `404 unknown_owner` for someone not seen |
| `GET /api/web/v1/admin/status` | Admin | `200 {"postgres":{"ok","latencyMs"},"s3":{"ok","latencyMs"},"authzProxy","llm","asr","decision","storage":{"live","trash","unreferenced","uploads","total"}}`: `authzProxy` is `{"ok","latencyMs"}` in that mode, each upstream `{"ok","latencyMs","model"}`, and either null when not configured (#145); `storage` is null while Postgres is down |
| `GET /api/web/v1/admin/status/<check>` | Admin | `200 {"state"}` for one of `postgres`, `s3`, `authz-proxy`, `llm`, `asr`, `decision`: `state` as that field above (each upstream with its `model`), null when not configured; `404 not_found` for another name. What the status page asks for, row by row |
| `GET /api/web/v1/admin/cleanup` | Admin | `200 {"mode","run":{"running","last"},"preview":{"running","last"}}`: each `last` has `trigger`, `startedAt`, `finishedAt`, `report` and `failed`, never the error text |
| `POST /api/web/v1/admin/cleanup` | Admin. JSON `{"dryRun": bool}` | `202 {"id"}`: started in the background; `409 cleanup_running` while one of the same kind is going |

An index entry is `{kind, syncId, revision, seq, durationMs, changedAt,
manifestHash, deleted}`. `seq` orders every write of an owner, and writes of
one owner are serialised, so a device that saved `next` never misses one.

### Conflict rule

When a device pushes from a base revision that is no longer the current one
(another device changed the document since), `pushWins` in
`src/lib/documents.ts` compares the push with the current version: the
**longer recording** (`durationMs`) wins, then the **later `changedAt`**,
then the higher manifest hash, so a tie never flips between devices. Against
a tombstone, which keeps the length of the version it deleted, a push wins
only with a longer recording. A stale delete wins unless the current version
is longer than the one the device deleted (`deleteWins`). The loser gets
`409` with the current version and downloads it.

An app from #90 on doesn't leave a session to this rule. It sends
`Sync-Merge: 1` with a session push, so a stale push against a live version
always gets `409`; the app downloads the current version, merges it with its
own changes against the base copy it kept of what last synced
(`SessionMerge`), and pushes the result from the current revision. The merge is
on the device because the app knows the manifest schema and the server
deliberately doesn't, and the base is there because the server keeps no history
(clean-up removes old manifests). Tombstones and stale deletes still follow the
rule above, and apps without the header keep it for everything. Other kinds
don't merge.

A web edit doesn't use this rule: it is refused (`409`) from any revision but
the current one, so it never overwrites a change it didn't see.

### Storage

Postgres holds the index (`documents`, plus `document_blobs`, `blobs`,
`uploads` and `upload_parts`), `cleanup_runs`, and `session_index`, what the web app lists
and filters sessions by: title, date, length, language, status, tags,
speakers, a preview line, the number of open action items, the line count
and recording refs, copied from a session's
manifest in the same transaction as each push. It is read tolerantly (a
missing or unknown field is null) and is only for display; sync never
reads it. When the server starts it indexes, in the background and one
manifest at a time, every session whose row is missing or out of date,
such as those pushed before #80; the log says how many. The manifests stay
the source of truth, so deleting `session_index` rows is harmless: the
next start rebuilds them.

`session_text` is what search looks in (#83): one row per transcript line,
summary, speaker and title of a live session, with the text as shown and a
`tsvector` of its words. The server splits and folds the words itself, so
matching follows the app's rules whatever the language, and no Postgres
extension is needed. A text over 4000 characters takes several rows, so a very
long transcript stays fully searchable, though words either side of a cut
count as different places. Rows are written in the same transaction as each
push and restore, and removed when a session goes to the trash; a failure to
write them is logged and never fails the push. A two-hour session takes about
1.2 MB. After an upgrade, the same background indexing fills in sessions pushed
earlier, and until it is done they are missing from results. To rebuild the
rows, set `session_index.text_version` to 0 and restart.

`talking_point_lists` is what the *Talking points* page lists (#104): each live
list's name and points, copied from its manifest in the same transaction as each
push and removed with a delete. Like `session_index` it is only for display, and
the background indexing at startup fills in lists pushed before #104.

S3 holds every byte, under one prefix per
owner:

- `users/<owner>/blobs/<sha256>`: a verified recording.
- `users/<owner>/docs/<kind>/<syncId>/<manifestHash>.json.gz`: a manifest.
  It is named by its hash, so two devices pushing at once never overwrite
  each other's bytes.
- `users/<owner>/uploads/<id>`: an upload being assembled, until its hash
  is checked.

### Trash and clean-up

**Trash (#81).** Every session delete, from the web app or a device, moves
the session to the trash for 30 days. Devices see the usual tombstone and
delete it; the server keeps its last manifest and the recordings it refers
to (`documents.trashed_at` and `trashed_manifest_hash`, and its
`document_blobs` rows). Restoring it from the web app writes that manifest
back as a new revision, so every device downloads it again with its
recordings; its semantic vectors are not restored, and devices index it
again. Known voices, presets, templates and vectors are deleted outright.

A device that deleted a session while offline can still send that delete
after the session was restored: the delete wins as any stale delete does
(see *Conflict rule*), and the session goes back to the trash, to be
restored again.

After 30 days, or on *Empty trash*, a session is purged: its tombstone
stays for the change feed but keeps nothing, it can no longer be
restored, and clean-up removes its data. Sessions deleted before #81 kept
nothing and cannot be restored.

**Clean-up.** Once a day the server removes what nothing uses any more:

1. sessions in the trash for more than 30 days (purged as above);
2. uploads a device started more than 7 days ago and never finished: the
   multipart upload is aborted and its rows removed;
3. recordings no live or trashed session refers to;
4. manifests that are neither a document's current one nor a trashed
   session's, and objects an interrupted upload left behind.

Anything newer than 7 days is left alone, so a push in progress never
loses what it depends on: a recording counts as new again whenever a device
is told it is stored (`HEAD`, or an upload of it). Each removal re-checks
under the owner's lock that pushes also take, deletes the database row
first and the bytes before releasing the lock. The job runs from the
server process, checking hourly whether a day has passed since the last
scheduled run, so restarts neither skip nor repeat it. Objects outside the
key layout above are never touched.

`CLEANUP` sets it to `on` (default), `dry-run` or `off`. A dry run removes
nothing and records what a run would remove. Each run is a row in
`cleanup_runs` with its report (sessions purged, and the count and bytes of
recordings, manifests and uploads) and is logged:

```sql
select started_at, dry_run, report, error from cleanup_runs order by started_at desc limit 5;
```

Admins can also preview and run clean-up from the *Status* page (see *Admin
pages*). `CLEANUP` governs only the daily run: *Run clean-up* removes even
with `dry-run` or `off`. A run whose server died counts as going for 6 hours,
then shows as not finished.

On a server with existing data, start with `CLEANUP=dry-run`, compare the
first report with a listing of the bucket, then switch to `on`. A bucket
lifecycle rule that aborts incomplete multipart uploads after a few days
(on AWS, `AbortIncompleteMultipartUpload`) is no longer needed, but is a
harmless backstop.

## Development

Needs Node 24 and pnpm. `scripts/setup-toolchain.sh` installs both at the
pinned versions, and `source scripts/env.sh` puts them on `PATH`.

```bash
cd server
pnpm install
docker compose up -d   # Postgres on :5432, MinIO on :9000 (console :9001) with bucket "convoscribe"
cp .env.example .env
pnpm dev               # http://localhost:3000
curl -H "Authorization: Bearer dev-key-change-me-0123456789abcdef" localhost:3000/api/sync/v1/whoami
```

Open http://localhost:3000 and sign in with `SYNC_API_KEY` to use the web
app.

The Record page's live transcript (#164) runs sherpa-onnx compiled to
WebAssembly, served from `public/sherpa-onnx/<version>/` (gitignored).
Build it once; without it, the page still records, but with no transcript:

```bash
bash scripts/build-sherpa-onnx-wasm.sh   # from the repo root; installs emsdk, 5-15 min
```

The gate, which CI and the image build also run:

```bash
bash scripts/server-gate.sh   # from the repo root: install, then lint, typecheck and test
pnpm check                    # the same, inside server/
```

The tests need neither Postgres nor S3: they run on PGlite (Postgres in
WebAssembly) with every migration applied, and a filesystem blob store. The
`authz-proxy` tests run the
SDK's dev proxy in-process.

### Database

Drizzle, with the schema in `src/db/schema.ts` and migrations in `drizzle/`.
The server applies pending migrations when it starts. After changing the
schema:

```bash
pnpm db:generate   # writes the next migration into drizzle/
pnpm db:migrate    # applies it to DATABASE_URL without starting the server
```

## Configuration

Environment variables only. The server checks them when it starts, and
exits with the list of problems if any is missing or invalid.

| Variable | Required | Meaning |
|---|---|---|
| `DATABASE_URL` | yes | Postgres connection URL. |
| `S3_ENDPOINT` | no | S3-compatible endpoint, e.g. `http://minio:9000`. Blank for AWS. |
| `S3_REGION` | no | Default `us-east-1`. |
| `S3_BUCKET` | yes | Bucket for session data. It must exist. |
| `S3_ACCESS_KEY_ID`, `S3_SECRET_ACCESS_KEY` | yes | S3 credentials. |
| `S3_FORCE_PATH_STYLE` | no | `true` (default; MinIO and most self-hosted stores) or `false`. |
| `AUTH_MODE` | yes | `api-key` or `authz-proxy`; see below. |
| `SYNC_API_KEY` | `api-key` mode | The key devices send, at least 32 characters (`openssl rand -hex 32`). |
| `AUTHZ_PROXY_URL` | `authz-proxy` mode | Base URL of authz-proxy, reachable from the server. |
| `ADMIN_ROLES` | no | `authz-proxy` mode: comma-separated roles that make a user an admin. Default `role-authz-admin`. In `api-key` mode the one user is the admin. See *Admin pages*. |
| `DEVICE_SIGN_IN_CLIENT_ID` | no | `authz-proxy` mode: the authz-proxy client the app asks for a key through (#95), e.g. `convoscribe`. Setting it turns on device sign-in; see *Device sign-in*. Refused in `api-key` mode. |
| `DEVICE_SIGN_IN_PROXY_URL` | no | authz-proxy's address as a phone's browser reaches it, e.g. `https://auth.example.com`. Default `AUTHZ_PROXY_URL`, which is often an address only the cluster reaches. |
| `DEVICE_KEY_ROLES` | no | Comma-separated roles a device's key asks for, e.g. the role that admits users to ConvoScribe. Unset asks for all of the user's roles, current and future, and the approval page warns about that. |
| `WEB_SIGN_OUT_URL` | no | `authz-proxy` mode: where the web app's *Sign out* goes, e.g. the proxy's sign-out page. Without it the web app shows no *Sign out*. |
| `LLM_UPSTREAM_URL` | no | An OpenAI-compatible language model the server offers its users (#93), e.g. `http://llm.llm:8080/v1`: the base its `/chat/completions` hangs off. Blank offers none. |
| `LLM_UPSTREAM_KEY` | no | The key sent to it, never to a device. Leave blank for an upstream that needs none. |
| `LLM_MODEL` | no | The model devices should use, reported by `GET /api/sync/v1/config`. The web app's summaries use it too, else the first model the upstream lists. |
| `LLM_LOW_REASONING` | no | How talking-point checks ask the language model for little reasoning (#136): a JSON object merged into those chat requests, from devices (marked `X-Convoscribe-Reasoning: low`) and from the web app's *Check points*. Every model has its own switch, e.g. `{"chat_template_kwargs":{"reasoning_strength":"none"}}` (Muse Glimmer on llama.cpp), `{"chat_template_kwargs":{"enable_thinking":false}}` (Qwen3 on llama.cpp), `{"reasoning_effort":"low"}` (OpenAI's reasoning models). Change it with the model. Unset sends them as they come. Anything but a JSON object, or set without `LLM_UPSTREAM_URL`, is refused at startup. |
| `LLM_JOBS_PER_OWNER` | no | How many language-model jobs (#179) one user may have running at once: default `2`, at least `1`. A small model server answers one at a time anyway; more only queue there. |
| `LLM_MAX_TRANSCRIPT_CHARS` | no | How much transcript one summary or question call from the web app sends (#117, #118), as the app's *Max transcript characters*: default `24000`, at least `1000`. A longer transcript is summarised in parts, and a question about it is answered from its most relevant parts. |
| `ASR_UPSTREAM_URL`, `ASR_UPSTREAM_KEY`, `ASR_MODEL` | no | The same for an OpenAI-compatible transcription server, e.g. `http://parakeet-asr.asr:8000/v1`. A key or model without its URL is refused at startup. |
| `DECISION_UPSTREAM_URL`, `DECISION_UPSTREAM_KEY`, `DECISION_MODEL` | no | A laya decision service for talking-point checks (#101), e.g. `http://laya.llama:8080`: the base `/v1/systemone` hangs off, laya-serve 0.4.22 or later. `DECISION_MODEL` is the laya model (`english` or `multilingual`); blank lets laya pick by language. Offered to devices, and used by the web app's *Check points* when `DECISION_FOR_TALKING_POINTS` is on. A key or model without its URL is refused at startup. |
| `DECISION_FOR_TALKING_POINTS` | no | `on` or `off` (default `off`, #136): whether the web app's *Check points* uses the decision service rather than the language model. Experimental: on a real recording, laya as shipped ticked most points before they came up. Devices choose for themselves in Settings, also off by default. |
| `EMBEDDING_UPSTREAM_URL`, `EMBEDDING_UPSTREAM_KEY`, `EMBEDDING_MODEL` | no | An embeddings service serving EmbeddingGemma 300m (#180), e.g. `http://embeddinggemma.llama:8080/v1`: the base `/embeddings` hangs off. With it, asking across sessions in the web app matches by meaning as well as words, and every session is embedded in the background; see *Embeddings*. Offered to devices with the language model. A key or model without its URL is refused at startup. |
| `EMBEDDING_MODEL_ID` | no | The id the server's vectors are stored under, which decides whether devices' vectors are used (#180). Default `server:<EMBEDDING_MODEL>/256`: never. Set it to `text-embeddinggemma-300m-q4/256` only once the service is shown to agree with the app; see *Embeddings*. Needs `EMBEDDING_UPSTREAM_URL`. |
| `DEFAULT_USER_SERVICES` | no | The services of a user an admin hasn't chosen any for (#145): a comma-separated list of `sync`, `llm`, `asr` and `decision`, or `none`. Blank gives every service. An unknown name is refused at startup. See *Services per user*. |
| `CLEANUP` | no | The daily storage clean-up: `on` (default), `dry-run` (report only) or `off`. An admin's *Run clean-up* is not affected. See *Trash and clean-up*. |
| `PORT` | no | Default `3000`. |

### Auth modes

Devices always send `Authorization: Bearer <key>`. What the key is depends
on the mode:

- **`api-key`**: one user. The key must equal `SYNC_API_KEY` (compared in
  constant time), and the owner is `default`.
- **`authz-proxy`**: users behind authz-proxy. The key is the user's
  `sk_authz_…` API key. `@authz-proxy/sdk` resolves it through the proxy's
  `/api/auth/userinfo`, and the owner is the username.

Browsers sign in to the web app as described in *Web app*. The sync API
only ever takes the Bearer key: the web sign-in cookie does not
authenticate it.

### Device sign-in

In `authz-proxy` mode the app can get its key by signing in through a
browser instead of the user pasting one (#95). It uses authz-proxy's API
key requests: the app starts a request, the user approves it on the
proxy's page, and the app collects an ordinary `sk_authz_` key, named
`ConvoScribe on <phone model>`, that never expires. The user sees it in
the proxy's key list and revokes it there; a revoked key gets `401` and
the app asks to sign in again. Pasting a key keeps working.

To turn it on:

1. In authz-proxy, under Admin → Clients, register a **public** client
   (no secret, `token_endpoint_auth_method: none`), e.g. `convoscribe`,
   with the **API key requests** grant and the redirect URI
   `convoscribe://api-key`.
2. Set `DEVICE_SIGN_IN_CLIENT_ID` to its id, and `DEVICE_SIGN_IN_PROXY_URL`
   if `AUTHZ_PROXY_URL` is not the address a browser uses. Optionally set
   `DEVICE_KEY_ROLES`.
3. Let `/api/public/` past ForwardAuth: the app asks
   `GET /api/public/v1/sign-in` before it holds any key. With Traefik, a
   second router for the same service, without the forwardAuth middleware:

   ```yaml
   - match: Host(`sync.example.com`) && PathPrefix(`/api/public/`)
     kind: Rule
     priority: 100
     services:
       - name: convoscribe-server
         port: 3000
   ```

   With a plain Kubernetes Ingress whose forwardAuth comes from the
   `traefik.ingress.kubernetes.io/router.middlewares` annotation, add a
   second Ingress for the same host and service with the path
   `/api/public/` (`pathType: Prefix`) and without that annotation.
   Traefik ranks the longer rule first, so it wins over the main Ingress's `/`.

   Only that prefix is public: the device sign-in hints (the proxy, the
   client and the roles), and the web app's manifest, icons and list of
   static files (#177), none of them secret. It also lets the web app be
   installed (*Installing, and recording offline*). Everything else stays
   behind ForwardAuth.

To check: `curl https://sync.example.com/api/public/v1/sign-in` shows the
proxy's address and the client. A redirect to the sign-in page, or `401`,
means the bypass is missing, and the app offers only the pasted key.

## Deployment

The image is built from `server/` as its own context and needs only the
environment above. It listens on port 3000 as a non-root user, and its
health check is `GET /api/health`.

```bash
docker build -t convoscribe-server server
docker run --rm -p 3000:3000 --env-file server/.env convoscribe-server
```

Behind the reverse proxy, allow request bodies of at least 8 MB: sync uploads
recordings in parts of about 8 MB (#67). To check a deployment:

```bash
curl -H "Authorization: Bearer sk_authz_…" https://sync.example.com/api/sync/v1/whoami
head -c 9000000 /dev/urandom > /tmp/9mb
curl -o /dev/null -w '%{http_code}\n' -X POST --data-binary @/tmp/9mb \
  -H "Authorization: Bearer sk_authz_…" https://sync.example.com/api/health
```

A `413` from the second command is the proxy refusing the size. The server
itself answers `405`, because health only takes `GET`.

With a transcription upstream set, a whole recording is one request to
`/api/ai/v1/asr/audio/transcriptions`: about 115 MB per hour of audio, and a
silent wait while the upstream transcribes. On that path, the reverse proxy
must allow bodies of the longest recording you transcribe (about 230 MB
for two hours), must not buffer or time out a slow upload, and must wait at least
15 minutes for the answer. Traefik streams bodies and has no size limit
unless a `buffering` middleware sets one; check its entry point
`respondingTimeouts` (`readTimeout` is 60 seconds by default in recent
versions). For the
language model, the proxy must not buffer the streamed answer. The
upstream itself must accept the same upload size and time.

Language-model answers can take minutes too: a long prompt (the app's
*Ask across sessions* sends up to its *Max transcript characters* of
excerpts) is read before the first token, a request waits for a free slot
behind another, and a reasoning model thinks before it answers. Measured on
a llama.cpp server with a 60,000-character prompt, the first byte came 21
seconds after the request with the slot free, and 54 seconds when queued
behind another request, whose response headers alone took 48 seconds. The
server's keepalives (#179) keep such a stream from looking idle, so an idle
limit of 15 seconds or more on the proxy is enough. A limit on a request's
*total* time is not: the app runs its long calls (*Ask across sessions*,
summaries) as jobs when the server offers them, which a dropped connection
doesn't end, but a third-party client streaming
`/api/ai/v1/llm/chat/completions` still needs the proxy to allow as long as
its longest answer.

The server's image lifts Node's 5-minute limit on receiving a request,
through `http-timeouts.mjs` (loaded by `NODE_OPTIONS`); a connection is
instead closed after 15 minutes with nothing sent either way. Running the
server outside the image, start it with
`NODE_OPTIONS=--import=./http-timeouts.mjs` for the same.

To check, with a recording of the length you need, as the app sends it
(`Expect:` stops curl asking `100-continue`, which the app never does and
which gets past some of these limits; `--limit-rate` mimics a slow link):

```bash
curl -w '\n%{http_code} in %{time_total}s\n' -H 'Expect:' --limit-rate 200k \
  -H "Authorization: Bearer <key>" -F model=<model> -F file=@long.wav \
  https://sync.example.com/api/ai/v1/asr/audio/transcriptions
```

A `413`, or an HTML error page, comes from the reverse proxy; the server
itself answers JSON.

Behind authz-proxy, the web app needs the proxy to pass the signed
`X-Auth-Request-JWT` header on browser requests (its ForwardAuth response
headers) and to sign with RS256 (`JWT_ASYMMETRIC_SIGNING=true`), so the
server can verify it against `<AUTHZ_PROXY_URL>/.well-known/jwks.json`.
Open `https://sync.example.com/` in a browser: the library should show,
with your sessions. If it shows the sign-in page instead, set
`AUTHZ_PROXY_DEBUG=1` on the server and the SDK logs why each request was
not signed in.

## Release

The server releases on its own `server-vX.Y.Z` tags, separately from the
app's `vX.Y.Z`. From the repo root, on `main` with a clean tree:

```bash
bash scripts/release.sh prepare-server                    # 0.1.0 -> 0.2.0, push server-v0.2.0
bash scripts/release.sh prepare-server --patch --dry-run  # print the next version only
```

It bumps `version` in `server/package.json` (minor by default; `--patch`,
`--major` or `--version X.Y.Z`), commits `chore(release): server-vX.Y.Z`,
tags it, and pushes the branch and tag together. It refuses when nothing
under `server/` changed since the previous `server-v*` tag.

The image copies the Record page's speech runtime from the files-only
`convoscribe-sherpa-wasm` image (`SHERPA_WASM_IMAGE` in `Dockerfile`), so
the release never compiles it. Build and push that image once per pin in
`scripts/build-sherpa-onnx-wasm.sh`, before the first server release that
needs it:

```bash
bash scripts/build-images.sh --push sherpa-wasm
bash scripts/build-images.sh --print-sherpa-wasm-image   # matches SHERPA_WASM_IMAGE
```

Tekton builds the image from `server/` and pushes it as `<repo>/server`,
tagged `git-<sha>` and `latest` (see `.k8s-build.yaml`). It doesn't push a
`0.1.0` tag, because Tekton has no tags named after the git tag yet. App
release notes leave out commits that only touch `server/`.
