# ConvoScribe

ConvoScribe is an Android app for the Qualcomm Dragonwing Q-6690 that records conversations,
transcribes them on-device with sherpa-onnx (the NPU path uses the Nemotron Speech Streaming EN
0.6B model and the Hexagon NPU via QNN; the CPU path uses the Kroko streaming zipformer), labels
speakers with on-device diarization, and forwards the transcript to a user-configured
OpenAI-compatible endpoint for summaries and questions about the session. Sessions stay on the
device unless you turn on sync, which keeps them on your own self-hosted sync server and
brings them to your other devices.

## Features

- **Live, on-device speech-to-text** while recording. There is no
  automatic fallback between engines: until you pick one in Settings,
  the app uses the CPU, and switches to the NPU once Engine check has
  seen it work on the device.
  - **CPU** (default) — Kroko streaming zipformer, English and French.
  - **NPU** — Nemotron Speech Streaming EN 0.6B on the
    Hexagon DSP via sherpa-onnx's QNN backend, English only. Some
    Qualcomm devices have no usable NPU (the Boox Note Air 6C ships with
    it disabled). Engine check runs the NPU in a separate process, so a
    failure there is reported instead of closing the app.
- **Engine check** screen that runs an end-to-end pass on a bundled
  sample wave and reports the device, free storage, first-run QNN
  preparation time, real-time factor (RTF) and recognised text for
  whichever engine is requested. Reports can be copied / shared so
  you can attach them to a bug report.
- **On-device speaker diarization** after a recording stops. Each
  transcript line is labelled `Speaker 1`, `Speaker 2`, …, and a line
  that contains a speaker change is split there, using the recognizer's
  per-word timings. Rename a speaker (e.g. `Speaker 1` → `Alice`), or use
  *Re-identify speakers…* in the session menu to re-run it with a fixed
  number of people (2, 3, 4 or automatic). The count chosen before
  recording, or here, is kept with the session, and names you typed
  are kept.
- **Identify speakers when it suits you.** Settings → Speakers →
  *Identify speakers*: **Auto** (straight after the transcript, the
  default), **Charging** (at once if plugged in, otherwise the next time
  the device charges, even with the app closed) or **On demand**. A
  session that waits shows *Speakers pending*, and *Identify speakers
  now* on the session screen runs it whatever the setting. The setting
  covers Stop, import and re-transcription. Unplugging stops the run
  and the session waits for the next charge. A session interrupted by
  a crash also waits. Android 14+ gives a background job about 10
  minutes, so a very long session may not finish in the background; a
  notification then asks you to start it from the app. **Cancel** on
  the *Identifying speakers* notification or on the session screen
  stops a run in progress, whoever started it: the session goes back
  to *Speakers pending* with its transcript intact. Cancelled while
  charging, nothing is identified automatically until the charger is
  unplugged and plugged in again; *Identify speakers now* still works.
  *Identify speakers while recording* (on by default) lets an earlier
  session's speakers be identified while you record the next one. Turn
  it off if the live transcript lags or the phone gets hot while
  recording: identification then stops when you start recording, the
  session shows *Speakers pending*, and it picks up once you stop
  (following *Identify speakers*). This setting is not in backups, since
  it depends on the phone.
- **Record at once, whatever else is running.** Start is never held back
  by an earlier session's work. The server transcript after Stop and
  an import carry on, and their notification comes back once you stop;
  while you record, the notification and the floating control are the
  recording's. A re-transcription on the phone is stopped when you
  start, and the Record screen says so first. The session keeps its
  previous transcript, and you can re-transcribe it later.
- **Speed up speaker identification** (to compare, issue #56).
  Settings → Speakers → Advanced → *Voice model*: **ResNet34** (default) or
  **CAM++**, a lighter model (29 MB download, offered there). Known
  voices are always matched with ResNet34, so enrollments keep working.
  *Analysis step*: how far the 10 s analysis window moves each time,
  **1 s** (default), 2, 3 or 5 s; a longer step does less work. Session
  info shows the model, step and time of each session's last
  identification, with its real-time factor.
- **Known voices.** Enroll people in Settings → Speakers, or use
  *Remember this voice* when renaming a speaker. Each enrollment adds a
  voice sample (up to 5 per person); new recordings label matching
  speakers by name.
- **Per-conversation options.** Before tapping Start, pick the
  language (English / Français), the number of speakers, the expected
  participants and an optional title. They start from the Settings
  defaults and are kept with the session; *Set as default* saves them
  as the new defaults. A language whose model is missing is downloaded
  first.
- **Expected participants.** Known voices are only matched against the
  people expected in the conversation (or anyone). Edit them later from
  the session menu (*Participants…*), which offers to re-identify
  speakers.
- **Session info** shows the language, speaker count, participants and
  the engine and model that produced the transcript.
- **Re-transcribe in another language** from the session menu: the
  stored audio is transcribed again in the background, with progress
  and Cancel, and speakers are re-identified. Cancelling or a failure
  keeps the previous transcript; so does starting a recording while it
  runs on the phone.
- **Transcribe on your own server (optional).** Point Settings →
  Recording & transcription → *Transcription on a server* → *Your own server*
  at a self-hosted, OpenAI-compatible
  transcription server, such as NVIDIA Parakeet TDT 0.6B v3 on a GPU
  (see [Transcription server](#transcription-server)). *Re-transcribe*
  then offers *On the transcription server*, and with *Improve
  recordings on the server* on, every stopped recording and every
  import is transcribed there before speakers are identified. Live
  transcription while recording always stays on the device; if the
  server cannot be reached, the device transcript is kept. A transcript
  you edited by hand is never replaced automatically. Session info shows
  `server` and the server's model.
- **Home** (issue #108) has four sections in a bar along the bottom (a
  rail down the side on wide screens): **Recordings** (the session
  list), **Actions** (open action items, with a badge counting them),
  **Talking points** (your lists) and **Ask** (questions across
  sessions). The app opens on Recordings, and Back from another section
  returns there. Each section keeps its place while you switch.
- **Whisper Large-v3-Turbo on the phone** (optional, issue #158).
  Settings → *Recording & transcription* → *Whisper Large-v3-Turbo*: download it
  (about 0.8 GB for the NPU build on supported Snapdragon chips, 1 GB for
  the CPU elsewhere) and turn on *Transcribe again with Whisper* to have each
  stopped recording and each import transcribed again on the phone,
  usually more accurately than the live transcript. Live captions keep
  using Kroko / Nemotron, and the live transcript stays until Whisper is
  done; a transcript you edited is never replaced, and a failure or
  Cancel keeps the live one. *Re-transcribe…* in a session's menu offers
  *Whisper on this phone* once it is downloaded. It runs on the Hexagon
  NPU of Snapdragon chips Qualcomm publishes a build for (#159), and on
  the CPU elsewhere; on those chips the CPU model can be downloaded too,
  and *Run Whisper on the CPU* (#183) uses it instead, e.g. to compare
  their speed. *Transcribe while recording (experimental)* (#160)
  makes the live transcript come from Whisper too, a line a few seconds
  after each pause. See [*Whisper on the phone*](#whisper-on-the-phone).
- **Import an audio file** as a session: *Import audio…* in Recordings' menu, or
  share a voice note to ConvoScribe / *Open with* it from a file
  manager. Any format Android can decode (MP3, M4A/AAC, OGG/Opus,
  FLAC, AMR, WAV…) is converted to 16 kHz mono, stored as the
  session's recording and transcribed in the Settings language (on the
  transcription server when *Improve recordings on the server* is on, or
  with Whisper when *Transcribe again with Whisper* is on), then speakers
  are identified. It runs in the background with progress and
  Cancel; a cancelled or unreadable import leaves nothing behind.
- **Search across sessions** from Recordings (the search icon, or the
  search field on wide screens). Words are matched in session titles,
  transcript lines, speaker names and saved summaries, ignoring capitals
  and accents (*reunion* finds *Réunion*), each word as the start of a
  word. Results are grouped per session with the matching words
  highlighted and each line's time; tapping a line opens the transcript
  there with the player positioned on it (not playing), and a summary
  hit opens the Summary tab. Filter by language, date (last 7 / 30
  days, this year) and person. On e-ink the search waits for a longer
  pause in typing, so the screen refreshes once per burst. With the
  semantic search model installed (below), Search also finds what was
  said in other words or in the other language.
- **Edit the transcript.** Long-press a line (or use TalkBack's
  actions on it) for *Edit text*, *Change speaker* (to an existing
  speaker or a new one), *Merge with next*, *Split here* (at the
  cursor, snapped to a word) and *Delete line*; a snackbar offers
  *Undo* for the latest edit. Words you did not change keep their
  timings, so playback still highlights the word being said. Edited
  lines are marked *edited*. *Re-identify speakers* keeps the speakers
  you picked by hand and never splits a line whose text you corrected;
  *Re-transcribe* asks before replacing an edited transcript. Summary,
  Q&A, search and *Share* use the edited text. Editing is off while the
  session is recording, identifying speakers or being re-transcribed.
- **Continue a recording** from its session screen (mic button). The
  audio and transcript are appended to the same session, in its own
  language.
- **Foreground microphone service** keeps recording alive while the
  screen is off or the app is in the background, with Mark, Pause /
  Resume and Stop actions on the persistent notification.
- **Pause and resume** a recording (Record screen, notification,
  floating control or tile) without ending the session: the microphone
  is released, nothing is recorded or transcribed while paused, and
  the session is only diarized once you stop. The timer and the
  transcript times follow the recorded audio, so they stay in step
  with playback.
- **Mark moments** while recording, so the parts that matter are easy
  to find again: one tap on *Mark* on the Record screen, the
  notification (which then shows the count) or the floating control
  (every shape) marks the current point of the recording, also while
  paused (it marks the paused position). On the Record screen you can
  add a short note to the mark you just took; it is never required. In
  the session, each mark is a flag above the line being spoken at the
  time, with its note, and a tick on the seek bar; tap a flag to jump
  there. *Marks (n)* in the player (or *Marks* in the menu) lists them
  to jump to, edit the note of or delete. Summaries are asked to give
  marked moments priority, and the shared transcript includes them.
- **Notes from marks.** Once a session's speakers are identified, the
  language model turns each mark's short note into a full note, written
  from what was said in the minute before the mark and the half-minute
  after it, with speaker names (a mark without a note gets a note on
  what was being discussed). The notes are listed under the summary on
  the Summary tab: tap a mark's time to open the transcript there, and
  *Write notes* / *Regenerate notes* writes them again at any time,
  with progress and Stop. They are written one at a time and go on if
  you leave the session. Re-identifying speakers, renaming a speaker or
  re-transcribing marks a note *Outdated*; editing a mark's note removes
  its full note. The *Marks* list shows the start of each note and the
  shared transcript includes them. Turn the automatic notes off in
  Settings → AI & summaries (*Write notes for marks automatically*). Nothing
  is sent without an endpoint, and an unreachable one leaves the notes
  unwritten without an error.
- **Record from anywhere.** While a session is open and you switch to
  another app, a small **floating control** shows *Recording* or
  *Paused*, the time, Mark, Pause / Resume and Stop; drag it anywhere (it
  rests against the nearest side edge and remembers where), tap it to
  open the Record screen. It comes in three shapes, chosen in
  Settings → Recording & transcription or with the arrow on the control: **Minimal**
  (status dot, Mark, Pause / Resume, Stop; nothing on it changes by
  itself, and Mark answers with a vibration only, so an e-ink screen is
  never refreshed between taps), **Standard**
  (as above) and **Expanded** (also the last sentences transcribed;
  on e-ink it updates once per sentence, not per word). Minimal is the
  default on e-ink, Standard elsewhere. It needs Android's *Display over other apps*
  permission, which the app explains once (the first time you start a
  recording, or when you turn it on in Settings → Recording & transcription); without
  it, the notification is the control. A **Quick Settings tile**
  (*ConvoScribe*) starts a new recording with the Settings defaults
  from anywhere, and pauses or resumes an open one; it shows whether a
  session is recording or paused. Long-press it to start with a
  preset instead (see *Organise conversations*).
- **Crash-safe sessions** — sessions persist across restarts in a
  Room database; a recording interrupted by an `am force-stop` (also
  while paused) is recovered on next launch and lands in the session list with
  whatever transcript was already transcribed.
- **Summaries and Q&A** through any
  OpenAI-compatible `/v1/chat/completions` endpoint (vLLM,
  llama.cpp server, Ollama with `http://<host>:11434/v1`, OpenAI,
  …); answers stream token-by-token and are saved with the session.
  Summaries, notes and answers are shown formatted (headings, bold,
  lists) from the model's Markdown; Copy and share keep the Markdown.
  While a question waits for its first words, the Ask tab shows pulsing
  dots (still dots and *Generating answer…* on e-ink); on e-ink the
  answer is then redrawn once a second rather than word by word.
  A conversation longer than *Max transcript characters* is still
  covered in full: the summary is written in parts (notes on each part
  of the transcript, then the summary from the notes, with *Summarising
  part 2 of 5…* while it runs), and a question is answered from the
  parts of the transcript most relevant to it, picked on the device.
  Such answers say what they were based on (*Based on 18 of 92
  minutes…*).
- **Ask across sessions** — ask a question about all your past
  conversations (*What did Alice say about the budget last month?*)
  in Home's **Ask** section, also reached from the Search screen. Narrow it
  with the Search filters (person, language, date, tag). The sessions
  sharing the most words with the question are picked from the search
  index, their most relevant parts and saved summaries are sent to the
  language model, and the answer cites each session it used as chips
  (*Title · date · mm:ss*) that open the transcript at that line. Each
  answer says what it was based on (*Based on 7 excerpts from 4
  sessions*). The history is kept until *Clear history*; deleting a
  session keeps the answers that cite it, marked *Session deleted*.
  Matching is by words (ignoring case and accents), so a question
  worded differently from what was said may miss it, unless semantic
  search is installed.
- **Semantic search** — an optional on-device model (Google's
  EmbeddingGemma, about 202 MB, Gemma Terms of Use), downloaded from
  Settings → Search & organise, lets *Ask across sessions* also find what
  was said in other words or in the other language (*how much can we
  spend* finds *the budget is capped at 10k*, and English questions
  find French sessions). Each session is cut into passages of about
  1,200 characters, and the passages are turned into vectors in the
  background, even with the app closed: by default while the device is
  charging, like *Identify speakers*, or, with Settings → Search & organise → *Index sessions* → **Any time**, whenever the battery is not
  low. **Index now** in that section indexes every waiting session
  straight away, and *Index for semantic search* in a session's menu
  indexes just that one. A session whose
  transcript, speakers or summary change is indexed again. A question
  then picks sessions and excerpts by meaning as well as by words, and
  the answer says *matched by meaning*. Sessions not indexed yet still
  count by their words, and the screen says how many there are. Search
  uses the same passages: a query also finds sessions close to it in
  meaning (*money for the trip* finds *the holiday budget is 2,000
  euros*), within the same filters, and such hits are marked *Matched
  by meaning* with nothing highlighted; a line opens the transcript at
  the start of the passage that matched. Word matches show at once and
  the meaning matches join them a moment later. A query of one or two
  words keeps its word matches first, in the usual order, with the
  meaning matches after them; a longer query is ranked by both, so a
  natural question (*when did we talk about money for the trip?*) puts
  the closest sessions first. Without the model, or if it fails, Ask
  across sessions and Search match words only, as before. Settings shows how many sessions are indexed, and deleting the
  model drops the index. Engine check → *Semantic search* times the
  model and shows the app's memory use, to judge it on a CPU-only
  device.
- **Sync to your own server** (optional, off by default) — Settings →
  *Server & sync* keeps every finished session (recording, cleaned recording,
  transcript with word timings, speakers, summaries and questions,
  marks and tags) on the self-hosted [sync server](#sync-server) and
  on all your devices, in the background whenever a network is
  available (and when the app opens), never while recording. Record on
  the phone, then read, search and ask on the Boox: sessions from other
  devices arrive with their transcript first, and their recording
  follows on Wi-Fi (or on mobile data with *Download recordings on
  mobile data*); until then the session says *Audio downloading*.
  Edits made on any device, or in the server's web app (title, tags,
  speaker names, line text, action items; #84; talking points and
  talking-point lists, #104), reach the others. When
  the same session
  changed in two places, **changes to different parts all survive**
  (#90): a title renamed on a phone and a line corrected on the web both
  stay, tags, action items, marks and questions combine, and when both
  changed the same value the **most recently changed** wins. A recording
  continued or re-transcribed on one side wins with its transcript, the
  **longer recording** if both did, and everything else still merges. If
  a line was split or merged on one side, edits to that line on the other
  are lost (they're logged), and edits to other lines carry over. Every
  device ends on the same version. A
  delete wins over an edit unless the edited version has a longer
  recording. **Delete** removes a session from every device; the sync
  server keeps it in its trash for 30 days, where you can restore it
  from the server's web app (#81). Whoever runs the server can see each
  user's session count, storage and last activity, never their titles,
  transcripts or audio, and can set a storage quota: over it, new
  recordings stop uploading and Settings says the quota was reached,
  while edits and deletes still sync (#82). The server's admin can also
  choose what each account may use (#145): without sync, Settings says
  the account doesn't include it, and a language model, transcription or
  decision service the account isn't given isn't offered to the app. **Remove from this device** (in a session's menu) frees space here and keeps
  it on the server, where it shows greyed as *On server* in the list
  until you tap *Download*. Recordings move in parts of about 8 MB, so
  an interrupted upload or download resumes where it stopped and never
  leaves half a session. Turning sync on asks first, since recordings
  and transcripts leave the device; API keys are never uploaded.
  Settings shows when it last synced, how many sessions are waiting to
  upload or download and the last error, with **Sync now**. With sync
  off, no server or no network, everything else works as before.
  Known voices, presets, your summary templates and (#102) talking-point
  lists sync too (#70):
  adding, editing or deleting one on a device does the same on the
  others, the most recent edit wins, and a preset keeps its tags and
  template by name. Items both devices already had (say after
  restoring a backup) merge into one on the first sync. A session's
  semantic-search vectors travel with it, so a device that has the
  same embedding model and the same text uses them instead of indexing
  the session again; otherwise it indexes the session itself, as
  before. Talking-point lists need a server that knows the
  `talking-points` kind (after `server-v0.9.0`); an older one keeps
  syncing everything else.
- **Action items as a checklist** (issue #31). A summary's action
  items become a checklist on the Summary tab, below the summary. The
  model lists them again as JSON after the summary (the bullet list is
  read when that is missing or broken), with who will do each one
  (matched to the speakers and participants), a due date when one was
  said, and the moment it was agreed. Tick an item off, edit its text,
  owner and due date, or delete it. Tap its time to go to that moment
  in the transcript. Its menu also shares it as text or adds it to the
  calendar (an all-day event on its due date). Regenerating keeps what
  you ticked, edited or deleted and adds only new items. Home's
  **Actions** section lists every session's unticked items, by session or
  by owner. Items are backed up and synced with their session.
  Summaries saved before this version get items when regenerated.
- **Talking points** (issue #102). Before a conversation, list what you
  mean to raise. On the Record screen, under *Talking points*, type points
  or *Attach a list*. Keep reusable lists in Home's **Talking points**
  section (issue #108), one row per point that you can move up or down
  (issue #111). To bring in a list kept elsewhere, use *Paste points* or paste
  several lines into a point (issue #114). Each line becomes a point, bullets
  and numbers are dropped, and points already there are left out. The Record
  screen's *Talking points* takes a paste the same way. *Record with this list* on a list
  opens the Record screen with it attached. Under the lists, *Not covered
  last time* shows points left unticked in conversations from the last 14
  days (at most 10), and tapping one opens that session's Summary tab.
  While recording, a card above the
  live transcript shows *Talking points: n of m covered*. Tick each point
  as it comes up (the recording time is noted), or add one. A long list
  scrolls inside the card. The *Not covered first* chip lists the points
  still to raise at the top, keeping their order. The app remembers your
  choice. Afterwards the
  points head the session's Summary tab, even without a language model.
  There you can tick, untick, edit, reorder, delete and add them, and tap a
  covered point's time to play from there. Each conversation keeps its own
  copy: ticking never changes the list, and editing a list never changes
  past conversations. Presets don't carry talking points, and applying a
  preset keeps the ones you typed. Lists are backed up and sync like
  templates (the most recent edit wins). A session's points sync with it
  and merge point by point. Lists can also be written, and a session's
  points ticked and edited, in the server's web app (issue #104), which is
  handy for typing a list on a laptop before the meeting. On a phone or a
  narrow window, the lists are the checklist button in the web app's top bar
  (issue #110). An app older than this one drops a session's
  talking points if it edits that session.
  With a language model set up, the points also **tick themselves** while
  you record (issue #103). Every *Check talking points every* seconds
  (Settings → AI & summaries → Advanced: 15 by default, 5 to 300, 0 turns it
  off), the speech since the last check, plus 20 seconds before it, and the
  points not covered yet go to the language model in the background. The
  speech sent is cut to fit *Max transcript characters*. Each point the
  model names is ticked at the time it was discussed. A point you ticked or
  unticked by hand is never sent or changed. Pause stops the checks,
  Resume starts them again, and one more check reads the end of the
  conversation after Stop. Checks run one at a time and share the language
  model with mark notes and titles. A failed check never disturbs the
  recording: it is retried on the same speech after a wait that doubles
  each time, up to 5 minutes. After two failures in a row, the card says
  quietly that checks aren't working and to tick by hand. The note goes
  once a check succeeds.
  These checks ask the language model for **low reasoning** (issue #136):
  a model that reasons at length answers in 30 s or more and turns down
  points that were only partly covered. With the sync server's model, the
  server decides how its model is asked (`LLM_LOW_REASONING`, see the
  server README). With your own, turn on *Ask for low reasoning in
  talking-point checks* (see *Language model* below).
  A **decision model** (Settings → AI & summaries → *Decision model*,
  issue #101) can do these checks instead, with no language model needed.
  It is experimental and off by default: see *Decision model for talking
  points* below.
- **Live assist** (issue #50) — while recording, a question asked aloud
  ("what did we agree last time on the launch date?") gets a short answer
  on the Record screen, drawn from earlier in the conversation and from
  past sessions. It is opt-in: the *Live assist* switch on the Record
  screen turns it on for this recording, and Settings → AI & summaries →
  *Live assist on by default* starts every recording with it on (off by
  default). It needs a language model, and **sends the last minutes of
  speech to it while you record**, not only when you ask for a summary.
  Turning it on first checks the language model answers (3 s); if not,
  the switch says *Endpoint not reachable* and stays off.
  Each new transcript line goes through a cheap on-device filter
  (English and French: a sentence of the line ends in `?` or starts with a
  question word or inverted verb, so *I can't remember. Can you remind me
  whether…* counts; at least 4 words, rhetorical tags like *…, right?* or
  *n'est-ce pas ?* left out), so most lines never reach the model. When
  the recognizer closes the `?` after a pause as a line of its own, the
  recorder joins it to the line before (in the saved transcript too), and
  that line is checked again (issue #147). A
  line that passes goes, with the last 2 minutes of transcript and
  excerpts from earlier in this session and from past sessions (found as
  in *Ask across sessions*), to the language model with low reasoning,
  which either answers in at most two sentences with where it comes from,
  or says there is nothing to answer. While a question is being answered
  the live assist panel says *Answering “…”*; when it gets no answer, the
  panel says *No answer found…* for that question, or *Couldn't get an
  answer…* when it timed out or failed, until the next question
  (issue #152). One question is asked at a time and a new answer appears
  at most every 20 s; questions heard meanwhile wait, at most 3, and are
  asked newest first, unless they were heard more than 90 s ago. A
  question gets 30 s in all. Answers appear whole (no streaming), newest
  on top, at most 3, so e-ink redraws once per answer; the status line is
  plain text too, so it redraws only when it changes. **Pin** keeps one
  as a mark at the moment of the question, with `Q: … / A: …` as its
  note, so it shows in the transcript, Marks and summaries; the others
  are dropped at Stop. If the language model stops answering mid-meeting,
  live assist says it is paused and the next question tries again; the
  recording and transcription are never affected. The expanded floating
  control shows how many answers are waiting, and *Answering…* while a
  question is being answered; the minimal and standard shapes don't
  change. Logcat (`live assist`) says what happened to each question:
  asked, waiting, dropped, no answer, card or failed. With the semantic search model installed,
  *Match past sessions by meaning* also finds past sessions that say the
  same thing in other words; it runs on the device next to
  transcription, so it is off by default and not backed up. Nothing is
  spoken, and live speakers aren't known, so answers don't say who asked.
- **Summary templates** — pick how a summary is laid out: *Meeting*
  (the default: overview, key points, decisions, action items),
  *Interview*, *Lecture / talk notes*, *1:1*, *Client / patient visit*
  or *Brief* (3–5 bullets). Choose one for each conversation before
  recording (with *Set as default*), or switch on the Summary tab and
  Regenerate. Each summary shows which template wrote it. Settings →
  AI & summaries → Templates adds, edits, duplicates and deletes your own
  templates; built-ins can be duplicated, not edited. Every template
  keeps the same rules: write in the transcript's language, keep
  speaker names, and don't invent facts.
- **English and French** — pick Français for a conversation (or as
  the default in Settings) to download the French model (~71 MB) and
  transcribe French speech with the CPU engine. Settings shows each
  language's model status ("installed" / "missing").
- **Play back a session's recording** from its session screen: play /
  pause, a seek bar, ±10 s skip and 1× / 1.5× / 2× speed. Tap a
  transcript line to play from there; while playing, the current line
  is highlighted (and the current word, for lines recorded with word
  timings) and the list follows along until you scroll by hand — tap
  *Follow* or seek to resume. Playback stops when you leave the screen.
- **Noise cleanup (optional).** For recordings made in noisy places,
  Settings → Recording & transcription → *Noise cleanup* downloads a small speech-enhancement model
  (GTCRN, about 0.5 MB) and can clean new recordings by default; the
  Record screen has a *Clean up noise* switch per conversation. Live
  cleaning writes a cleaned copy (`<id>.clean.wav`) next to the
  original, sample for sample, and the player switches between
  *Cleaned* and *Original*. A finished or imported session can be
  cleaned afterwards (*Clean up audio* in the menu; it transcribes again,
  keeping speaker names) and *Remove cleaning* deletes the copy. The
  recognizer hears the cleaned audio blended half and half with the
  original: fully cleaned audio sounds better but transcribes worse,
  and the blend keeps transcripts at least as good (see
  `scripts/eval/eval_cleanup.py`). Speakers are identified from the
  original. *Engine check* → *Check noise cleanup* says whether the
  device can clean while recording; otherwise clean afterwards.
- **Organise conversations.**
  - **Tags** group conversations by project, client or anything else.
    Add them on the Record screen (*Tags*) or from a conversation's menu
    (*Tags…*); type a new name or tick existing ones (matched ignoring
    case). Tags show on the session cards and under a conversation's
    header. Once conversations are tagged, a row of tag chips above the
    Home list narrows it to conversations with *any* ticked tag, and
    Search has a tag filter. Settings → Search & organise → Tags renames tags
    (onto another tag's name merges them) and deletes them; the
    conversations themselves are kept.
  - **Automatic summaries** (issue #29). With Settings → AI & summaries →
    *Summarise conversations automatically* on (it is off by default), a
    conversation is summarised with its template once it is finished: its
    speakers identified, identification failed, or left for you to
    identify (Settings → Speakers, *On demand*). It needs a
    language model, skips a conversation that already has a summary, and
    fails quietly (summarise by hand from the Summary tab).
  - **Automatic titles.** After the first summary, a conversation that
    still has its date as its title (*Recording 2026-03-04 09:05*) is
    renamed by the language model to a short title in its language,
    with *Undo* on the snackbar and *Restore “…”* in the menu
    afterwards. A title you typed, a preset's title, an imported file's
    name or a rename is never changed. Turn it off in Settings →
    AI & summaries (*Name conversations automatically*).
  - **Presets** keep the options of a recurring conversation: language,
    speakers, participants, a title, tags, the summary template and
    noise cleanup. The title can hold `{date}` and `{time}`, filled in
    when recording starts (*Weekly sync {date}*). Save one with *Save
    as preset…* on the Record screen, pick it in *Preset* above the
    options, or manage them in Settings → Search & organise → Presets.
    Long-pressing the Quick Settings tile lists the presets and starts
    a recording with the one you pick (or opens the Record screen with
    it when the microphone permission or the models are missing).
- **Share or save the audio** from the session menu (*Share audio*,
  *Save audio…*) as an M4A (AAC, about 0.5 MB a minute), encoded on
  demand with a progress dialog you can cancel.
- **Share transcript** to any system share-sheet target (notes app,
  email, …) and rename sessions / speakers from the overflow menu.
- **Export a conversation** (issue #29) from the session menu
  (*Export…*): pick a format, what to include (*Transcript and marks*;
  *Summary, action items and talking points*; *Questions and answers*)
  and where it goes.
  - Formats: **plain text**; **Markdown** with YAML front matter (title,
    date, duration, language, speakers, participants, tags), action
    items and talking points as task lists and marks as quotes, ready
    for a notes app such as Obsidian; **SRT** and **WebVTT** subtitles,
    one cue per line headed by the speaker, long lines split into
    several cues of at most two 42-character rows timed from the words;
    **JSON** for scripts, with segments, word timings, marks, summary,
    items, points and questions (schema in
    [`docs/export-json.md`](docs/export-json.md)); **Word** (.docx) and
    **PDF**, laid out with headings, lists and quotes. Subtitles hold the
    transcript only.
  - Destination: the **share sheet**, or **a folder** picked once with the
    system picker (an Obsidian vault folder, Downloads, a cloud drive) and
    remembered. Files are named `yyyy-MM-dd <title>.<ext>`; exporting
    again replaces the file of that name, so a note stays up to date (two
    conversations with the same day and title share one file). If the
    folder was deleted or its access removed, the app forgets it and asks
    for it again.
  - The PDF uses the standard Helvetica fonts, which cover English, French
    and the other Western European languages; common symbols outside them
    get a stand-in (→ becomes `->`), emoji are left out and other scripts
    print as `?`. Markdown, Word and JSON keep every character.
- **Share a link to a conversation** (issues #195, #197) from the session
  menu (*Share link…*), once the conversation has synced to a sync server
  that offers sharing (one behind authz-proxy, with several users). The
  link opens a read-only copy in the server's web app for anyone signed in
  to it. Choose whether it includes the recording, and whether viewers may
  ask questions about it, answered by the server's language model and seen
  only by the viewer who asked. The link goes to the share sheet, where it
  can also be copied. The same dialog lists the conversation's links,
  each with how many people opened it, to send again or revoke. The server
  keeps the links; see the server README, *Sharing a session*.
- **Designed for phones and e-ink.** A teal design system (colours,
  type, shapes and spacing in `ui/theme/`) with light and dark
  themes, and an **E-ink** display mode — black on white, flat
  outlined surfaces, no animations or ripples, larger touch targets
  and text. Settings → Appearance → *Display*: **Auto** (E-ink on an
  Onyx Boox, Standard elsewhere), **Standard** or **E-ink**. On
  Android 12+ Standard mode can take its colours from the wallpaper
  (*Use device colours*).
- **Session cards** in Recordings show the date, duration, number of
  speakers and whether a session is recording, identifying speakers
  or failed, with Delete in each card's menu. A card also says how many
  action items are still open and how many talking points were covered
  (*2 open actions · 3 of 4 points*), when it has any (issue #108). The Record screen shows
  a live **microphone level** meter, and each speaker keeps one colour
  on their chip and lines, also after a rename.
- **In-app updates.** When you open the app (at most every 30
  minutes) and from a background job every hour while it is closed
  (never while a recording is open), the app asks GitHub for a newer release. One
  found in the background is announced by a notification. It is
  offered on Home, also after a restart: *View notes*, *Update*, *Not now* or *Skip this version*. The
  APK downloads in the background with a progress notification
  (resuming after a lost connection), is checked against the
  release's sha256 and against the installed app (same package,
  higher `versionCode`, same signing key), then goes to the system
  installer, which you confirm. Settings → About & updates shows the version,
  *Check for updates*, and switches for the automatic check (on) and
  for pre-releases (off).
- **Settings at a glance** (issue #98). Settings opens on an overview: *Server &
  sync* on top, then *Recording & transcription*, *Speakers*, *AI & summaries*,
  *Search & organise*, *Backup & restore*, *Appearance* and *About & updates*, each
  with its current state or a problem in one line. Each opens a page, with expert
  tuning under *Advanced*; in a window at least 840 dp wide, list and page show side
  by side. Choices apply at once and text fields save when you leave the page, so
  there is no Save button.
- **Back up and restore** (issue #25). Settings → Backup & restore → *Back up
  sessions…* saves one file, `convoscribe-backup-YYYYMMDD.zip`, wherever
  the system file picker allows (Downloads, a USB stick, a cloud
  drive). It holds every session (recording and cleaned copy,
  transcript with word timings, speakers and their names, summaries,
  questions and answers, marks and their notes, tags) plus known voices,
  summary templates, presets and settings. API keys are never written,
  nor device-specific settings (ASR engine, threads); a session still
  recording is left out. *Restore from backup…* adds the backup's
  sessions to this device; a session already here (matched by its
  stable id) is kept as it is, so restoring the same file twice changes
  nothing. *Also restore settings* (ticked) applies the backed-up
  settings once the restore finishes. Both run in the background with
  a progress notification and Cancel. Each session is restored whole
  or not at all: a cancelled or failed restore keeps the sessions it
  finished, and restoring again adds the rest. A backup from a newer
  version of the app, or a file that is not a backup, is refused
  before anything changes. Speakers are identified and sessions indexed
  for semantic search again by the usual jobs where needed. A backup is
  not encrypted: keep it somewhere private.

## Build

```bash
bash scripts/setup-toolchain.sh   # one-time, installs JDK, SDK, NDK, Node.js and builds the sherpa-onnx native libs
source scripts/env.sh
./gradlew ktlintCheck testDebugUnitTest lintDebug assembleDebug
```

### Screenshots

`ScreenshotTest` renders every screen with fake data (phone light,
dark and 200 % font, and the Boox in E-ink mode). A normal test run
only composes the screens; to write PNGs to
`app/build/outputs/roborazzi/`:

```bash
./gradlew testDebugUnitTest --tests '*ScreenshotTest*' -Proborazzi.test.record=true
```

## Install

Run `bash scripts/build-apk.sh` to build and copy the APK to `dist/convoscribe-<versionName>-debug.apk` (the wrapper prints the exact path). Add `--install` to also install it on the connected device once the build succeeds (set `ANDROID_SERIAL` to pick one of several).

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Later versions arrive in the app (Features → *In-app updates*): the
first install asks for Android's *Install unknown apps* access for
ConvoScribe, then every update shows the system prompt. Releases are
signed with the shared `app/debug.keystore` for now, so they install
over a debug build. Once releases get their own key (#16), a copy
signed with the old key cannot update in place: the app says so and
links to the release page, and you uninstall and reinstall once.
Uninstalling deletes the sessions, so first use Settings → Backup & restore →
*Back up sessions…* and save the file outside the app (e.g.
Downloads), then uninstall, install the new build and use *Restore
from backup…* (Features → *Back up and restore*). The same steps move
your sessions to a new device.

`usesCleartextTraffic="true"` is already enabled on `<application>`
so plain-HTTP local endpoints (e.g. `http://192.168.1.10:8000/v1`,
Ollama at `http://<host>:11434/v1`) work without a custom
`network_security_config`. Do not place a stricter network
security config on the app — that would block the local endpoint.

## Release

`scripts/release.sh` cuts a GitHub release in two halves. You run the
first; pushing the tag makes Tekton run the second.

1. **`prepare`** (locally) bumps `versionName` (minor by default;
   `--patch`, `--major` or `--version X.Y.Z`) and `versionCode` in
   `app/build.gradle.kts`, commits `chore(release): vX.Y.Z`, tags it
   `vX.Y.Z`, and pushes the branch and tag together. Releases come from
   `main` with a clean tree that is not behind `origin`.
2. **`publish`** (Tekton, on the `vX.Y.Z` tag push; see `.k8s-build.yaml`)
   asks an OpenAI-compatible LLM to write release notes from the git log
   since the previous `v*` tag, runs the verify gate and
   `assembleRelease`, and runs `gh release create` with
   `convoscribe-X.Y.Z.apk` and its `.sha256`. It does nothing if the
   release already exists, so re-running the pipeline is safe.

The release notes leave out commits that only touch `server/`, commits
users can't notice (tests, docs, refactors, CI) and release or eval
tooling (`release`/`eval` scopes). An issue that is all fixes is listed
under Fixed, not New. The sync
server releases on its own `server-vX.Y.Z` tags with
**`prepare-server`**, which works like `prepare` on the `version` in
`server/package.json`. Pushing the tag makes Tekton build the server
image; see [`server/README.md`](server/README.md#release).

Release builds are signed with the shared `app/debug.keystore` for now,
so they upgrade in place over debug installs (a dedicated release key is
#16).

```bash
bash scripts/release.sh prepare                    # 0.1.0 -> 0.2.0, push v0.2.0
bash scripts/release.sh prepare --patch --dry-run  # print the next version only
bash scripts/release.sh prepare-server             # server 0.1.0 -> 0.2.0, push server-v0.2.0
# publish runs in CI; locally, on a checkout of the tag:
LLM_API_KEY=... bash scripts/release.sh publish
LLM_API_KEY=... bash scripts/release.sh publish --dry-run   # notes and APK into dist/, any HEAD
bash scripts/release.sh publish --notes-file my-notes.md    # skip the LLM
```

The notes endpoint defaults to `http://llama-chat.llama:8080/v1`, model
`llama-chat` (`LLM_BASE_URL`, `LLM_MODEL`). The script asks the model for
little reasoning with `LLM_LOW_REASONING`, a JSON object merged into the
request. By default it carries every known `chat_template_kwargs` switch
(`reasoning_strength`, `enable_thinking`, `enable_reasoning`, `thinking`,
`reasoning_effort`), so a model change behind llama-chat keeps working.
Set it empty for servers that reject unknown fields. Reasoning counts
against `LLM_MAX_TOKENS` (default 12000). In an interactive shell both halves
ask before pushing or publishing (`--yes` skips the prompt).

If `publish` fails in CI after the tag is pushed (a failing test, say),
the tag stays without a release. Fix it and release the next patch with
`prepare --patch`. Alternatively, delete the tag
(`git push --delete origin vX.Y.Z && git tag -d vX.Y.Z`), revert the
version bump, and prepare again. For a transient failure (LLM down,
network), re-run the PipelineRun. To publish a tag again by hand, start
`container-build-pipeline` with `git-branch=refs/tags/vX.Y.Z` and
`git-revision` set to the tag's commit.

### sherpa-onnx is prebuilt for releases

The release never compiles sherpa-onnx. If its outputs are missing from
`app/`, it copies them from `$CONVOSCRIBE_SHERPA_PREBUILT` or extracts
them from the sherpa image with podman or docker. Three images
(Containerfiles in `docker/`, build context the repo root) make this
work in CI:

- `convoscribe-sherpa:<sherpa>-qnn<qnn>-ort<onnxruntime>-jni<version>` is a
  `FROM scratch` image holding only `/sherpa/jniLibs/arm64-v8a/*.so`
  (sherpa-onnx's libraries and the onnxruntime JNI library matching
  them) and `/sherpa/libs/*.jar`. Its tag comes from the pins in
  `scripts/build-sherpa-onnx.sh` and `scripts/build-onnxruntime-jni.sh`,
  so you rebuild it only when a pin changes.
- `convoscribe-sherpa-wasm:<sherpa>-emsdk<version>` holds sherpa-onnx
  built for the browser (`scripts/build-sherpa-onnx-wasm.sh`), which the
  server image copies in for the web app's Record page (#164). Built
  with `bash scripts/build-images.sh --push sherpa-wasm`, not part of
  `all`; rebuild it when a pin in that script changes.
- `convoscribe-android-builder:<sherpa tag>-tc<hash>` has JDK 17, the
  SDK (no NDK) and `gh`, with the sherpa outputs at `/opt/sherpa`.
  Tekton runs `scripts/release.sh publish` in this image. The exact tag
  is pinned in `.k8s-build.yaml`, so update it there after rebuilding.

```bash
buildah login registry.kieffer.me
bash scripts/build-images.sh --push              # both; the sherpa build takes 10-30 min
bash scripts/build-images.sh --push builder      # after a toolchain change only
bash scripts/build-images.sh --print-builder-image   # the image the Tekton task should use
# in-cluster plain-HTTP registry:
bash scripts/build-images.sh --push --tls-verify=false --registry docker-registry.docker-registry:5000
```

`publish` in Tekton reads `GH_TOKEN` and `LLM_API_KEY` from the
`convoscribe-release` Secret in the `builds` namespace. `GH_TOKEN` is a
fine-grained PAT for this repo with **Contents: read and write**; CI
never pushes to git, so that's only for `gh release create` and fetching
history. The script unshallows Tekton's shallow clone itself.

```bash
kubectl -n builds create secret generic convoscribe-release \
  --from-literal=GH_TOKEN=... --from-literal=LLM_API_KEY=... \
  --dry-run=client -o yaml | kubeseal -o yaml > convoscribe-release-sealed.yaml
```

## Boox / Onyx e-readers

Tested on a Boox Note Air 6C (Qualcomm QCS6690, Android 16):

- **No NPU.** The chip's NPU is disabled in hardware (the kernel log says
  `nsp part defective` and there is no `cdsp` remote processor), so use the
  CPU engine, which is the default until Engine check sees the NPU work.
  Engine check's "Check NPU" reports the failure without closing the app.
- **The CPU engine is fast enough.** Check CPU reports a real-time factor
  of about 0.03 (3.8 s of audio in 0.12 s with 4 threads).
- **Screen-off recording works.** Onyx refuses the recording wake lock
  (`WakeLock tag:ConvoScribe:recording … is forbidden` in logcat), but the
  foreground microphone service keeps the app running. In a 10-minute test
  with the screen off and the device dozing, the recording captured 610.7 s
  of audio in 611 s, with no gaps, while Android froze or killed other
  background apps. No settings change was needed.
- If recordings ever stop with the screen off on your device, exempt
  ConvoScribe from Onyx's app freezing and background restrictions in the
  Boox app-management settings, then test again.

## Manual testing

The agent loop cannot run on-device tests (the sherpa-onnx native
library only loads on real hardware). The owner-side checklist
that validates the PRD acceptance criteria is at
[`docs/MANUAL_TEST.md`](docs/MANUAL_TEST.md) — numbered checks
covering install, model download, both engines, recording,
diarization, renaming, sharing and exports, the LLM endpoint, summaries, Q&A,
French, deletion, crash recovery, performance, engine switching,
per-conversation options, the display modes and organising
conversations. A troubleshooting section shows how to read
`adb logcat`, where models live on disk, and how to clear app
data.

## Models

| bundleId | engine | bytes (sum of declared files) | what |
|---|---|---|---|
| `asr-en-nemotron-0.6b-560ms-qnn` | NPU | 609 181 848 (≈581 MB after the `.tar.bz2` is unpacked) | English speech recognition. Source archive `…-nemotron-speech-streaming-en-0.6b-560s-android-aarch64.tar.bz2` (421 938 876 compressed bytes). Provider `qnn`, `modelType = "nemo_transducer"`. `encoder.bin`/`decoder.bin`/`joiner.bin` QNN context binaries are produced on first run and cached. |
| `asr-en-kroko-2025-08-06` | CPU | 71 237 822 (≈68 MB) | English speech recognition. Streaming zipformer (`encoder.onnx`, `decoder.onnx`, `joiner.onnx`, `tokens.txt`, `test_wavs/0.wav`). `modelType = "zipformer2"`. |
| `asr-fr-kroko-2025-08-06` | CPU | 71 056 155 (≈68 MB) | French speech recognition. Same file layout as English without the test wave. `modelType = "zipformer2"`. |
| `seg-pyannote-3-0-int8` | CPU (always) | 1 540 506 (≈1.5 MB) | Speaker segmentation. `model.int8.onnx`. |
| `emb-wespeaker-resnet34-lm` | CPU (always) | 26 530 550 (≈25 MB) | Speaker embeddings. `wespeaker_en_voxceleb_resnet34_LM.onnx`. |
| `enh-gtcrn-simple` | CPU, optional | 535 638 (≈0.5 MB) | Noise cleanup (issue #37), downloaded from Settings only. `gtcrn_simple.onnx`, run by sherpa-onnx's streaming denoiser. |
| `asr-whisper-large-v3-turbo-int8` | CPU, optional | 1 036 613 791 (≈1.04 GB) | Whisper Large-v3-Turbo (issue #158), downloaded from Settings only. `turbo-encoder.int8.onnx`, `turbo-decoder.int8.onnx`, `turbo-tokens.txt`; sherpa-onnx offline recognizer, `modelType = "whisper"`. |
| `vad-silero` | CPU, optional | 643 854 (≈0.6 MB) | Silero voice activity detection, downloaded with Whisper. Cuts recordings into speech segments of at most 28 s for it. `silero_vad.onnx`. |
| `asr-whisper-turbo-npu-<chip>` | NPU, optional | ≈0.98 GB unpacked | Whisper Large-v3-Turbo for the NPU (issue #159), Qualcomm AI Hub's precompiled w8a16 build for one chip (Whisper-Large-V3-Turbo-Quantized; see [*Whisper on the phone*](#whisper-on-the-phone)). A zip of about 0.83 GB; `encoder.onnx`/`decoder.onnx` (onnxruntime EPContext wrappers) and `encoder.bin`/`decoder.bin` (QNN context binaries) are extracted. |
| `asr-whisper-large-v3-turbo-tokens` | optional | 816 730 (≈0.8 MB) | Whisper's token table (`turbo-tokens.txt`, the same file as in the CPU bundle), downloaded with the NPU build. |

Sources:

- NPU archive:
  `https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models-qnn-2/sherpa-onnx-qnn-nemotron-speech-streaming-en-0.6b-560s-android-aarch64.tar.bz2`
- English ASR: `https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06/resolve/main/<file>`
- French ASR: `https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-fr-kroko-2025-08-06/resolve/main/<file>`
- Segmentation: `https://huggingface.co/csukuangfj/sherpa-onnx-pyannote-segmentation-3-0/resolve/main/model.int8.onnx`
- Embeddings: `https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/wespeaker_en_voxceleb_resnet34_LM.onnx`
  (the `recongition` misspelling is in the upstream tag and must be preserved).
- Noise cleanup: `https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/gtcrn_simple.onnx`
- Whisper: `https://huggingface.co/csukuangfj/sherpa-onnx-whisper-turbo/resolve/2ca6ff69fc878651b770880507669577ac41c2ff/<file>`
  (pinned to a revision; the downloader checks exact sizes).
- Silero VAD: `https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx`
- Whisper for the NPU: `https://qaihub-public-assets.s3.us-west-2.amazonaws.com/qai-hub-models/models/whisper_large_v3_turbo_quantized/releases/v0.67.0/whisper_large_v3_turbo_quantized-precompiled_qnn_onnx-w8a16-qualcomm_<chip>.zip`
  (release v0.67.0 of [qualcomm/Whisper-Large-V3-Turbo](https://huggingface.co/qualcomm/Whisper-Large-V3-Turbo)).

Models are downloaded on first run into
`context.filesDir/models/<bundleId>/` — see the troubleshooting
section of `docs/MANUAL_TEST.md` for the exact path and how to
inspect / clear it with `adb shell`.

The download runs in a foreground service with a progress
notification and a Cancel action, so it keeps going with the screen
off or in another app, and leaving the setup screen does not stop it.
A dropped connection is retried with backoff once the network is
back, resuming each file (and the NPU archive, which is downloaded to
`models/<bundleId>.archive.part` and extracted once complete) from
where it stopped; Retry after a failure resumes the same way. The NPU
archive needs about twice its size free while it is unpacked.

## Architecture

Single-module Android app `:app`, Kotlin + Jetpack Compose,
Material 3. Source under `app/src/main/java/com/convoscribe/`,
one package per concern:

- `audio/` — PCM16 16 kHz primitives: `WavWriter`, `WavReader`,
  `MicAudioSource` (a thin `AudioRecord` wrapper).
- `models/` — `ModelCatalog` (the bundle table above),
  `ModelDownloader` (resumable HTTPS through `ResumableFetch`,
  retries, tar.bz2 extraction), `ModelDownloadManager` (the one
  app-wide download, run by `service/ModelDownloadService`),
  `ModelStore` (the on-disk layout and per-file presence check).
- `asr/` — engine-agnostic streaming interface:
  `StreamingTranscriber`, `TranscriberFactory`,
  `TranscriptEvent` (Partial / Final), `EndpointSegmenter`,
  `TextNormalizer`.
- `diarization/` — post-record diarization pipeline:
  `DiarizeSessionUseCase` (single rule: `runOrDefer` after Stop,
  import and re-transcription follows the *Identify speakers* setting
  and may leave the session `DIARIZATION_PENDING`; a cancelled run goes
  back to pending, and `cancel()` stops the run in progress for the
  user), `PendingDiarizationRunner` (the charging job's loop, oldest
  first; held by `PendingDiarizationScheduler` after a user cancel until
  the charger is unplugged), `Diarizer`, `SpeakerTurn`, `SpeakerAssigner`.
- `engine/sherpa/` — the only package that ever imports
  `com.k2fsa.sherpa.onnx`: `SherpaRecognizerBackend`,
  `SherpaTranscriberFactory`, `SherpaDiarizer`,
  `SherpaDiarizerFactory`, `SherpaInfo`, `SherpaAsrConfigs`,
  `QnnRuntime` (`prependAdspLibraryPath`).
- `data/` — Room database (`AppDatabase`), entities and DAOs for
  sessions, segments, speakers, chat messages; `SessionRepository`
  is the single façade the rest of the app reads / writes through.
  `SegmentFtsEntity` is an FTS4 index over transcript lines (kept in
  sync by Room's triggers) that `SessionSearch` queries for search.
  Hand edits (issue #26, schema v6) set `segments.textEdited` /
  `speakerEdited` and `sessions.transcriptEdited`; `TranscriptEditor`
  computes the edited rows and `TokenAligner` re-times edited text, and
  diarization honours the line flags.
  Marks (issue #30, schema v8) are `MarkEntity` rows: a recorded-audio
  time and an optional note per session, independent of the segments.
  Tags (issue #32, schema v12) are `TagEntity` rows (unique by their
  case-folded name) linked to sessions by `SessionTagEntity`; presets
  are `PresetEntity` rows behind `PresetStore`; `sessions.titleSource`
  says whether a title is the date default, typed, or automatic.
  Since schema v16 (issue #25) every session has a `syncId` (UUID) and
  an `updatedAt`. `SessionManifest` is a session in portable form (no
  local ids or paths, recordings referenced by SHA-256, child rows in a
  fixed order), so `SessionManifests.hash` changes only when the
  session does; `SessionRepository.snapshot` builds one and
  `applyManifest` creates or replaces a session from one in a single
  transaction, moving its recordings in last. Sync (#67) reuses both.
  Schema v17 (issue #68) adds sync's own bookkeeping, keyed by
  `syncId`: `sync_state` (the revision and manifest hash the server
  last accepted), `sync_tombstones` (sessions deleted after the server
  had them) and `file_hashes` (recording hashes by size and mtime, and
  an upload in progress). Schema v18 (issue #69) adds two-way sync:
  `sync_state` also keeps the newest revision the change feed showed,
  whether the server's version won a conflict, *Remove from this
  device* (with the title and length the list shows) and recordings
  still to download, and tombstones keep the deleted length for the
  conflict rule. Every write path stamps `sessions.updatedAt` through
  `SessionRepository.touch` for "most recently changed wins".
  Schema v21 (issue #102) adds `talking_point_lists` (library items, points
  one per line, behind `TalkingPointListStore`) and `talking_points` (a
  session's own copy, each point with a `pointId` UUID, `covered`,
  `coveredAtMs` and `byUser`). The manifest's `talkingPoints` is left
  out while empty, and `SessionMerge` merges the points by id.
  Schema v19 (issue #70) gives known-voice samples, presets and summary
  templates a `syncId` (and presets and templates an `updatedAt`),
  which backups now carry, and `sync_state.contentKey`, the text hash of
  the vectors the server holds for a session. `LibraryManifest` and
  `VectorsManifest` are their portable forms.
- `sync/ServerConfigClient`, `ServerOfferRefresher` — what the sync
  server provides (#94), kept in `AppSettings.serverOffer`;
  `AppSettings.llmBaseUrlInUse` / `asrServerUrlInUse` and
  `SettingsRepository.llmConfig()` / `asrConfig()` pick the server's or
  the user's own per service, without writing to the user's fields.
- `sync/` — two-way sync with the sync server (issues #68, #69):
  `SyncClient` (the `/api/sync/v1` routes, Bearer key), `BlobUploader`
  (resumable 8 MB parts), `FileHashCache`, and `SyncEngine`. A run reads
  the change feed into `sync_state`, pushes tombstones, then every
  session whose manifest hash differs from `sync_state` (recordings
  before the manifest), then downloads each session the server has
  newer when the local copy is unchanged or lost to a delete
  (applied with `applyManifest` before its recordings), and finally
  the recordings, through `ResumableFetch`, hash-checked before
  `attachRecording` puts them in place. A session changed both here and
  on the server is merged (#90): session pushes send `Sync-Merge: 1`, so
  a stale one gets `409`, and `data/SessionMerge` (pure, three-way)
  combines the two against `SyncBase`, the gzipped manifest of what last
  synced in `files/sync-base/`, named by `baseHash`. The result is
  applied with the server's version as the new base, so the normal push
  sends it. The conflict rule for deletes, and for apps without the
  header, lives on the server. It is run by `service/SyncJobService` (job 1104, any
  network; unmetered when only recordings wait), scheduled by
  `service/SyncScheduler` on a debounced Room invalidation of the
  session tables, so no write path is missed, and when the app opens.
  `SyncStatusStore` keeps what Settings shows and the feed cursor.
  After sessions, a run syncs the library (#70) through `LibraryKind`,
  one document per summary template, preset, known-voice sample and
  talking-point list (#102)
  (templates first, so presets resolve them by name): it downloads,
  then pushes changes with no recording length, so the most recent
  change wins. Deleted items are noticed as missing rows with a synced
  `sync_state`, so the stores need no hooks. Then semantic vectors, one
  `vectors` document per session through `SessionVectors`
  (`SemanticIndexRunner`): downloaded ones are kept only when the model
  id and the recomputed text hash match, and a device pushes its own
  only when the server has none for the session's current text.
- `backup/` — back up and restore (issue #25): `BackupFormat` (the zip
  layout: `backup.json` first, then each `sessions/<syncId>.json`
  followed by its `recordings/<sha256>.wav`, read in one pass),
  `PortableSettings`, and `BackupUseCase`, run by
  `service/BackupService` (`dataSync`, progress and Cancel).
- `export/` — conversation exports (#29): `SessionExportLoader` reads an
  `ExportSession`; pure formatters `TextExport`, `MarkdownExport`,
  `SubtitleExport` (SRT/WebVTT), `JsonExport`, and `ExportDocument`
  (blocks, with `MarkdownBlocks` for summaries) written by `DocxWriter`
  and `PdfWriter` (standard Helvetica, `HelveticaMetrics`), each tested
  with golden files under `app/src/test/resources/export/`;
  `SessionExporter` shares or saves through `ExportFolder` (a persisted
  Storage Access Framework tree).
- `settings/` — `SettingsRepository` (SharedPreferences),
  `AppSettings`, `SecretStore` (EncryptedSharedPreferences) for
  the LLM API key.
- `llm/` — `ChatClient` (OkHttp + kotlinx.serialization, SSE
  streaming), `LlmException`, `LlmMessage`, `PromptBuilder`,
  `SseParser`, `TranscriptTruncator`, `ActionItemsParser` (a summary's
  action items, #31); `SessionSummariser` (the Summary tab's run, and
  automatic summaries of finished sessions, #29), `MarkNotesWriter`,
  `AutoTitler` and `TalkingPointChecker` (follows the recording and ticks
  talking points, #103, with `TalkingPointWindow` and
  `TalkingPointAnswer`, or `DecisionTalkingPoints` with a decision
  model, #101) run their LLM calls on the application scope, one
  at a time. `LiveAssistant` (#50) follows the recording too: lines that
  pass `QuestionFilter` are answered from `CrossSessionRetriever`
  excerpts (`SearchAssistSources`) and read back by `AssistAnswer`.
- `decision/` — `DecisionClient` / `HttpDecisionClient`, laya-serve's
  `/v1/systemone/batch` (#101), and `DecisionConfig`.
- `recording/` — `RecordingController` (the audio + ASR loop),
  `RecordingState`, `RecordingStore`, `SessionRecovery` (the
  crash-recovery boot pass).
- `service/` — `RecordingService` (foreground microphone service),
  `ModelDownloadService` and `UpdateDownloadService` (`dataSync`
  download services sharing `DownloadLocks`), `DiarizationJobService`
  and `PendingDiarizationScheduler` (the persisted JobScheduler job that
  identifies pending speakers while charging, #11), notification text
  helper.
- `update/` — in-app updates (#15): `GitHubReleases` (the releases
  API), `SemVer`, `UpdateSelector` (which release to offer),
  `UpdateDownloader` (`ResumableFetch` + sha256), `ApkVerifier`
  (package, `versionCode`, signing key), `UpdateManager` (the app-wide
  check / download / install state), `PackageUpdateInstaller` and its
  receivers.
- `enginecheck/` — `DeviceInfo` (manufacturer / SoC / libcdsprpc /
  storage), `EngineCheckRunner`, `Report`.
- `ui/<screen>/` — one package per screen, Composable + ViewModel
  pair (`home`, with `HomeShell` hosting Home's sections, `record`,
  `session`, `settings`, `setup`, `enginecheck`, `organise` for tags,
  presets and the Talking points section); `ui/settings/` has one
  file per Settings page and the overview; `ui/update/` holds the update banner shared by Home
  and Settings; `ui/AppNavHost.kt` is the navigation graph;
  `ui/theme/` is the Material 3 theme.

Dependency injection is manual: `com.convoscribe.AppContainer` is
built in `com.convoscribe.ConvoApp : Application` and is the
single source of every singleton. ViewModels are constructed with
a `viewModelFactory { initializer { … } }` that reads from the
container.

## LLM endpoint

The LLM endpoint is configured in **Settings → AI & summaries**. With
*Use this server's services* on, the section first offers *Sync server's*
or *Specify my own* (see [Using the server's language model and
transcription](#using-the-servers-language-model-and-transcription));
the fields below are *Specify my own*:

- **Base URL** — the OpenAI-compatible base URL. Must end with
  `/v1`. Examples:
  - OpenAI: `https://api.openai.com/v1`
  - vLLM / llama.cpp server: `http://<host>:8000/v1`
  - Ollama: `http://<host>:11434/v1` (Ollama exposes an
    OpenAI-compatible shim on `/v1`)
- **API key** — optional, stored in `EncryptedSharedPreferences`.
- **Model name** — free text, e.g. `meta-llama-3.1-8b-instruct`.
  Tap **Test connection** to populate the chip list with model ids
  returned by the endpoint.
- **Max transcript characters** — how much transcript goes into one
  request, to fit the model's context window. The default 24 000
  characters is roughly 20–30 minutes of conversation. Longer
  transcripts are summarised in parts and questions about them use the
  most relevant parts (see *Summaries and Q&A* above), so raise it only
  if your model has room: a bigger budget means fewer, larger requests.
- **Check talking points every** — while recording, how many seconds
  between talking-point checks (issue #103). Default 15, 5 to 300; 0
  turns automatic ticking off. Shorter mostly resends speech the last
  check already read; a slow model sets the real pace, since checks never
  overlap.
- **Ask for low reasoning in talking-point checks** — off by default.
  On, talking-point checks (and only those) send `reasoning_effort:
  "low"` with your **Extra request fields** on top: a JSON object for a
  model with its own switch, a field set to `null` removing it. Many local
  models ignore `reasoning_effort`, so give them theirs, e.g. for
  llama.cpp `{"chat_template_kwargs": {"enable_thinking": false}}` (Qwen3)
  or `{"chat_template_kwargs": {"reasoning_strength": "none"}}` (Muse
  Glimmer). A model that refuses `reasoning_effort` (OpenAI's that don't
  reason) needs `{"reasoning_effort": null}`, or leave this off. Text that
  isn't a JSON object is shown as an error and not saved. With the sync
  server's language model, this is set on the server instead.

  Why: replaying a real 38-minute recording the way live checks run, a
  30B model with its default reasoning got 4 of 11 points right at 28 s a
  check, and 7 of 11 at 4.5 s a check with the least reasoning it allows.

The endpoint is contacted only by `llm/ChatClient.kt`. The
streaming path uses server-sent events (`data: {…}\n\n` chunks)
and surfaces partial tokens to the UI as soon as the SSE parser
sees the `delta.content` field.

## Decision model for talking points

Settings → AI & summaries → **Decision model** (issue #101) sets up a
[laya](https://huggingface.co/convaiinnovations/laya) decision service
(`laya-serve` 0.4.22 or later) to tick talking points while recording,
in place of the language model. laya answers typed questions about a
short text in one pass, in tens of milliseconds, and never writes text,
so there is nothing to parse.

- **Base URL** — where laya-serve answers, without a path, e.g.
  `http://laya.example.com:8080`. With the sync server's services on,
  choose **Sync server's** instead (see below).
- **API key** — optional (laya-serve's `LAYA_API_KEY`), stored apart
  from the other keys.
- **Model** — the laya model, `english` or `multilingual`; blank lets
  laya pick by the language of each line.
- **Test connection** saves, then asks one small decision and names the
  model that answered.
- **Check talking points with the decision model (experimental)** — off
  by default (issue #136), the sync server's decision service included.
  On sends the checks to laya instead of the language model. Installs from
  before #136 had it on without choosing it, so it is turned off once on
  upgrade.

Without a decision model, or with that switch off, the language model
checks talking points exactly as described above. A check with laya is
timed, retried and reported the same way; it doesn't wait for the
language model's other work.

How a check asks laya (`llm/DecisionTalkingPoints.kt`): every
transcript line since the last check is a state of its own, and the
points not covered yet go to it as `choice` questions, at most 5 points
each, spread evenly, plus *none of these*. Each question is filled up to
5 points with the conversation's points already ticked, which are never
ticked again. A point is ticked at the first line where it is the answer
with a probability of at least 0.5. All lines go in one
`POST /v1/systemone/batch` call (64 lines per call).

Why this way: the English laya model reads only about 320 tokens of
text per question and silently drops the rest, and asking about a whole
stretch of transcript was near chance. A line at a time, it judged 29 of
34 points right over three test meetings (one in French), ticking 2 of
17 points that weren't discussed. With only one or two options per
question it ticked far too many (8 of 17), hence the filling.

Why it is now experimental (#136): replayed the way live checks run over
a real 38-minute recording with 11 points, laya ticked only 3 at the
right time and 8 minutes before they came up. Each of about 90 checks
over a meeting is a chance to tick a point too early, and it adds up.
The language model with low reasoning got 7 to 9 of 11 with no early
ticks. Running laya on the device, fine-tuned for talking points, is #138;
comparing it with TypeSafe Jev is #139.

## Transcription server

Settings → Recording & transcription → **Transcription on a server** (issue #58) sends stored
recordings to a self-hosted server for a more accurate transcript than
the efficiency-focused on-device models. As for the language model, the
sync server's can be used instead of typing one in (see [Using the
server's language model and
transcription](#using-the-servers-language-model-and-transcription)):

- **Base URL** — the OpenAI-compatible base URL, ending in `/v1`, e.g.
  `https://asr.example.com/v1` or, inside a trusted network,
  `http://parakeet-asr.asr:8000/v1`. A plain `http://` address works
  but sends recordings unencrypted; Settings warns about it.
- **API key** — optional, sent as `Authorization: Bearer …`, stored
  encrypted apart from the LLM key.
- **Model name** — optional; blank uses the first model the server
  lists. *Test connection* lists them.
- **Improve recordings on the server** — after Stop, and for imports.

The app calls `POST {base}/audio/transcriptions` with the session's
16 kHz mono WAV (`file`), `response_format=verbose_json`,
`timestamp_granularities[]=word` and `=segment`, `language` and
`model`. It reads `segments[{start,end,text}]` as transcript lines and
`words[{word,start}]` as word timings. The word timings let speaker
identification split a line at a speaker change and playback highlight
the word being said, so use a server that returns them. A server that
only returns `text` still works, as one line. The whole recording is
uploaded in one request (about 115 MB per hour of audio), so allow
large request bodies on any proxy in front of it.

Tested with NVIDIA Parakeet TDT 0.6B v3 (25 European languages,
including English and French) behind such an endpoint on an RTX 2080 Ti:
30 minutes of audio in about 50 s, upload included. Any server with the
same API, such as speaches (faster-whisper), works too.

`ServerTranscriberLiveTest` checks a real server from the JVM:

```bash
CONVOSCRIBE_ASR_SERVER=http://parakeet-asr.asr:8000/v1 \
CONVOSCRIBE_ASR_SAMPLE_WAV=/path/to/16k-speech.wav \
./gradlew :app:testDebugUnitTest --tests '*ServerTranscriberLiveTest'
```

## Whisper on the phone

Whisper Large-v3-Turbo (#158) is an on-device, whole-recording engine
next to the transcription server. It does not stream (it reads 30 s at
a time), so by default the live transcript while you record stays with
the streaming engine:

- **After Stop and for imports**, with *Transcribe again with Whisper*
  on. With *Improve recordings on the server* also on, the server goes
  first and Whisper is used only if the server fails.
- **Re-transcribe…** → *Whisper on this phone*, whatever the setting.
- **Engine check** → *Check Whisper* times loading the model and
  transcribing the English sample clip apart (the real-time factor is
  the transcription alone) and shows what it heard.
- **While recording** (experimental, #160), with *Transcribe while
  recording (experimental)* on. See [*Live Whisper*](#live-whisper-experimental).

How it works: Silero VAD cuts the recording into speech segments of at
most 28 s, and Whisper turns each into one transcript line. The model is
loaded for each recording and released afterwards.

- **On the NPU** (#159), on a chip Qualcomm publishes a Whisper build
  for: the app runs that precompiled w8a16 build (8-bit weights, 16-bit
  activations, about 1 GB) through onnxruntime's QNN execution provider
  on the Hexagon NPU. It computes Whisper's log-mel features itself,
  quantizes them, and decodes greedily, 200 tokens at most per segment.
  onnxruntime's Java API has no uint16 tensors, so a one-node CPU model
  (`Cast` int16 → uint16, which keeps the bits) makes the build's uint16
  inputs. Qualcomm's float build runs its encoder about three times
  slower and is 2 GB. onnxruntime's CPU fallback is off, so a model the
  NPU cannot run fails instead of crawling.
- **On the CPU** everywhere else: sherpa-onnx's offline Whisper
  recognizer with the int8 export (about 1 GB), with the Settings
  thread count.
- **On the CPU by choice** (#183): on a chip with an NPU build, the
  Whisper card also offers *Download the CPU model*, at any time, and
  *Run Whisper on the CPU* (off by default, not backed up). With it on
  and the CPU model downloaded, Whisper runs on the CPU everywhere it is
  used, Engine check included, even where the NPU works. What is on
  record about the NPU is kept, so turning it off goes back to the NPU
  without a new check. To compare the two on one phone, run Engine check
  → *Check Whisper* with the switch on, then off; the report's
  `--- Whisper ---` block has `runsOn`, `cpuChosen` and the RTF.
  Since #184 the switch is the *Run Whisper on* choice below, and an old
  *Run Whisper on the CPU* reads as *CPU*.
- **On the GPU** (#184, experimental), on any chip: *Run Whisper on* →
  *GPU*, then *Download Whisper for the GPU* (about 1.62 GB). The app
  runs Whisper Large-v3-Turbo converted for LiteRT (fp16 weights, fixed
  shapes, the same encoder/decoder interface as Qualcomm's NPU build, so
  the same greedy decoder drives both) through LiteRT 2.4.1's
  `CompiledModel` (since #186; LiteRT 1.4.2's `Interpreter` before): the
  encoder on the GPU (fp16, with CPU fallback disabled), the decoder on
  the CPU (XNNPack, with the Settings thread count). The decoder runs once
  per token; on LiteRT 1.4.2, copying its 70 MB of attention caches to the
  GPU on every call cost more than the GPU saved (25 ms against 17 ms a
  token on a Snapdragon 8 Elite). LiteRT 2.x can keep buffers on the GPU
  between calls, so a GPU decoder may pay off now; it has not been timed.
  The first load compiles the encoder for the phone's GPU and caches it. If
  LiteRT does not support the GPU, or loading or decoding fails, the
  failure is recorded and Whisper falls back to the NPU (when verified)
  or the CPU for that call and the next ones; choosing *GPU* again
  retries. Engine check → *Check Whisper* times the GPU while it is
  chosen (`engine: whisper-gpu`; the report also has `processor`,
  `gpuDownloaded` and `gpuFailed`), and its result decides whether
  recordings use it; it also shows the encoder's time per window and
  the decoder's per token (as do the NPU's checks). The first GPU build
  ran only 68 of the encoder's 2911 ops on the GPU (the delegate keeps
  the largest run of ops it supports), which made it 12–15 times slower
  than the CPU; the conversion script now writes the encoder out so the
  delegate takes all of it.

**Run Whisper on** (#183, #184) picks NPU (only on a chip with an NPU
build), GPU or CPU; nothing chosen means the NPU once it is verified,
otherwise the CPU. Each processor has its own download. Not backed up.

**Why no Google Tensor NPU** (#184): LiteRT reaches Tensor's NPU only
for the G5 and G6 (Pixel 10 and 11), through a Tensor SDK in sign-up
beta, with ahead-of-time compiled models delivered through Google Play;
ConvoScribe is installed from GitHub releases. The GPU path covers the
Tensor G4 (Pixel 9a) and every other phone instead.

**Making the GPU build**: `bash scripts/convert-whisper-litert.sh`
converts `openai/whisper-large-v3-turbo` (about 14 GB of memory; the
Python environment goes under `$CONVOSCRIBE_TOOLCHAIN`), checks the
encoder suits LiteRT's GPU delegate (`gpu_check.py`: every tensor with a
batch of 1, no broadcast the delegate refuses; a failure there would
leave most of the encoder on the CPU without any error on the phone),
checks the result transcribes the sample clip exactly as transformers
does, and
writes `encoder.tflite`, `decoder.tflite`, `metadata.json`, a model card
and `SHA256SUMS` to `dist/whisper-litert/`, printing the sizes
`ModelCatalog.WHISPER_GPU` lists. Those files are uploaded as they are
(one download per file, no archive) to
https://huggingface.co/edkief/whisper-large-v3-turbo-litert, and
`WHISPER_GPU_BASE` is pinned to the upload's revision.
The GPU path moved to LiteRT 2.x's Kotlin API (`CompiledModel`) in #186,
which the Kotlin 2.4 upgrade (#190) made possible and the Tensor NPU work
needs; the Tensor NPU itself is still blocked (see *Why no Google Tensor
NPU* above). LiteRT 2.x has no `GpuDelegate`: `litert-gpu` is only the
native GPU accelerator, loaded by `litert`.

### Live Whisper (experimental)

*Transcribe while recording (experimental)* on the Whisper card makes
Whisper write the live transcript in place of Kroko / Nemotron (#160).
Silero VAD cuts the incoming audio at pauses of 0.5 s, and each stretch
of speech becomes a line once Whisper has decoded it. *Longest segment*
(5–28 s, default 10 s) cuts a long stretch without a pause, so a
monologue doesn't wait 28 s for its first line. Both take effect from
the next recording; neither is backed up.

What it costs:

- **Lag.** A line appears a few seconds after the pause that ends it:
  the segment's length plus Whisper's time for it. There are no partial
  captions while someone talks. The Record screen says *Whisper is
  transcribing N segments…* while segments wait.
- **CPU, battery and heat.** Whisper reads a 30 s window whatever the
  segment's length, so a short segment costs about as much as a long
  one: a shorter *Longest segment* means more decodes per minute, and
  slightly lower accuracy where a segment is cut. The NPU build keeps up
  easily; on the CPU, Whisper can fall behind on a slow phone.
- **Memory.** The model stays loaded for the whole recording: about
  1 GB on the CPU or the NPU.
- **Word times** are spread evenly over each line (Whisper's own are
  #161), so tap-to-seek and the speaker split of a line are
  approximate.

Recording never waits for Whisper: when it falls behind, segments queue
in memory (about 64 KB per second of speech) and nothing is dropped.
Pause and Stop wait for the queue to empty, so Stop can take a while
after a long backlog. If Whisper fails on the NPU it carries on on the
CPU (as after Stop); if it can't run at all, the recording continues
without a live transcript and the Record screen says so: use
*Re-transcribe…* afterwards. Speakers are identified after Stop as
usual. *Transcribe again with Whisper* skips a transcript live Whisper
already made; *Improve recordings on the server* still applies. Whisper
must be downloaded; otherwise the recorder uses the streaming engine.

### Which chips use the NPU

The app reads the chip from `Build.SOC_MODEL` (Android 12 and later;
earlier versions use the CPU) and picks the matching build from
[Qualcomm AI Hub release v0.67.0](https://huggingface.co/qualcomm/Whisper-Large-V3-Turbo):

| Chip (`SOC_MODEL`) | Qualcomm build |
|---|---|
| Snapdragon 8 Gen 1 (`SM8450`) | `snapdragon_8gen1` |
| Snapdragon 8 Gen 2 (`SM8550`), QCS8550 | `qcs8550_proxy` (compiled for the same SoC id as the SM8550) |
| Snapdragon 8 Gen 3 (`SM8650`) | `snapdragon_8gen3` |
| Snapdragon 8 Elite (`SM8750`, `SM8750-AC`) | `snapdragon_8_elite_for_galaxy` |
| Snapdragon 8 Elite Gen 5 (`SM8850`) | `snapdragon_8_elite_gen5_for_galaxy` |
| Snapdragon 8 Elite Gen 6 (`SM8950`) | `snapdragon_8_elite_gen6` |
| Snapdragon 8 Elite Extreme Gen 6 (`SM8975`) | `snapdragon_8_elite_extreme_gen6` |
| Dragonwing IQ-8275 (`QCS8275`) | `qcs8275` |
| Dragonwing IQ-9075 (`QCS9075`) | `qcs9075` |

Every other chip uses the CPU, including the Boox's QCS6690. Qualcomm
also publishes builds for the SA8775P, SA7255P and SA8295P (QNN context
binaries only, with no onnxruntime wrapper) and for the X Elite and X2
Elite (Windows PCs); those use the CPU too. A suffix in `SOC_MODEL`
(`SM8750-AC`) is ignored, so the standard 8 Elite uses the Galaxy build
(the same SoC id).

On such a chip, Settings downloads the NPU build (a zip of about 0.83 GB,
unpacked on the phone, so about 1.8 GB must be free while it unpacks)
instead of the CPU model. Right after the download the app **checks it
in a separate process** (the engine check's NPU probe), so a native
crash on the NPU cannot close the app. Whisper uses the NPU only once
that check passed. If it fails, or a later recording fails on the NPU,
the failure is recorded and Whisper uses the CPU instead: the same
recording is transcribed again on the CPU when that model is
downloaded, and otherwise the live transcript is kept and Settings
offers the CPU model (1 GB). *Check the NPU again* in Settings, or
*Check Whisper* in Engine check, runs the check again.

Settings and Engine check say where Whisper runs and why: on the NPU
(with the chip), or on the CPU because the chip has no build, the NPU
build is not downloaded, not checked yet, or failed (with the error).
Each session records `npu` or `cpu` as its engine.

**Word timings.** The published export has no attention outputs, so
Whisper reports no word times of its own. Each Whisper line borrows
them from the live transcript (Kroko / Nemotron) of the same audio:
matching words keep the live engine's times, and the others are placed
between their neighbours (the same alignment as editing a line). An
import, or a transcript without word times, gets a quick streaming pass
first, which takes about 3 % of the audio's length. With nothing to
borrow from, words are spread evenly over their segment. Tapping a word
to seek, playback highlighting and splitting a line at a speaker change
keep working. Whisper's own word times are #161.

Not yet: an experimental live mode (#160).

## Sync server

[`server/`](server/README.md) holds the self-hosted sync server (#67), a
Next.js app with Postgres and S3-compatible storage. It sits beside the
Android project with its own gate (`bash scripts/server-gate.sh`), container
image and `server-vX.Y.Z` releases. Its README covers the API,
development, configuration and deployment.

To sync a phone (#68): deploy the server, then in Settings → *Server & sync* enter
its address (`https://sync.example.com`, without `/api/…`) and the API key
(`SYNC_API_KEY`, or your `sk_authz_…` key behind authz-proxy), and turn on
*Sync sessions*. Behind authz-proxy with device sign-in set up (#95, see
[*Device sign-in*](server/README.md#device-sign-in)), tap **Sign in** under
the address instead: the proxy's page opens in the browser, you approve a
key for the device, and the app collects it, so no key is typed. The key
appears in the proxy's key list as *ConvoScribe on <phone model>*, where
you revoke it; the app then asks you to sign in again. *Use an API key
instead* keeps the pasted key. Do the same on every device. Each uploads its finished
sessions and downloads the others' (#69); a session that changed in two
places is merged on the device, so changes to different parts all survive
(#90). When both changed one value the most recent change wins, then (for
a perfect tie) the higher manifest hash; a continued or re-transcribed
recording wins with its transcript, the longer if both were; and a delete
wins unless the other version has a longer recording. Until every device
is updated, an older app can still replace a whole session, by the longer
recording, then the most recent change. The
reverse proxy must accept request bodies of at least 8 MB. Syncing known
voices, presets, templates and semantic vectors (#70) needs a server
from `server-v0.4.0`; an older one keeps syncing sessions and the app
skips the rest.

Open the server's address in a browser, on a laptop or a tablet, to read
your sessions there (#80): sign in (with `SYNC_API_KEY`, or through
authz-proxy), browse them by day, tag and date with a preview of each,
and open one to read its transcript beside its summary, action items,
marks and questions while its recording plays; tap a sentence to play
from it. Search the words of all your transcripts and summaries there
too, and open a result at the matching line (#83).
*Record* records there too (#164, #165), for a computer without the app:
the transcript appears live, made on the computer by the same speech model
as the phone's CPU engine, and on *Stop* the recording uploads in the
background and becomes an ordinary session that syncs to your phones.
Recording needs no network; an upload cut off resumes, and a recording
interrupted by a reload or a crash can be recovered when the web app is
opened again. Chrome and Safari on macOS are the targets. See
[*Recording in the browser*](server/README.md#recording-in-the-browser).
Recordings and transcripts (Markdown, SRT or WebVTT) download from there.
You see only your own sessions. A session deleted there or on a device
waits in the web app's trash for 30 days (#81): restoring it brings it
back to the web and to every device, with its recording; after 30 days,
or when you empty the trash, it is gone for good. Once a day the server
also removes storage nothing uses any more (old versions of sessions,
abandoned uploads), so deleting finally frees space. See the
[server README](server/README.md#web-app) and its *Trash and clean-up*.

### Using the server's language model and transcription

A sync server whose operator set its upstream variables (#93, see the
[server README](server/README.md)) also provides a language model and a
transcription server to its users. A device uses them with nothing else
typed in (#94):

1. In Settings → *Server & sync*, enter the address and API key as for sync.
2. Turn on **Use this server's services**. The app asks the server what
   it provides (`GET /api/sync/v1/config`), then shows one confirmation
   naming the server, its language model, its transcription and its
   decision model (#101), and what goes to each: transcripts to the
   language model (summaries, questions, names and mark notes, also
   automatically, and while recording to tick talking points and, with
  live assist on, to answer questions), recordings
   to transcription only when you transcribe again on the server, and
   the latest transcript lines to the decision model while recording to
   tick talking points. Nothing is sent to any before you accept.
3. *Language model*, *Transcription server* and *Decision model* now
   each offer **Sync server's** or **Specify my own**. A service you hadn't set up starts
   on the server's; one you had keeps your own until you switch.
   *Improve recordings on the server* stays off until you turn it on.

This is separate from *Sync sessions*: either works without the other,
and turning one off leaves the other as it is. The app reaches the
services at `/api/ai/v1/llm`, `/api/ai/v1/asr` and `/api/ai/v1/decision` on the sync server with
the sync key; the upstream addresses and keys stay on the server, and
your own keys are never sent there.

- What you typed into your own fields is never changed. It is hidden
  while the server's is in use, and used again when you switch back or
  turn the services off.
- A service the server doesn't provide shows as not available. A server
  without the endpoint (`server-v0.9.0` or older) provides nothing, so
  the switch stays off and the app behaves as before.
- The app keeps the last answer and asks again when it comes to the
  foreground (at most hourly) and when you save a new key. A refused key
  or no network keeps the last answer, so the services keep working.
- Saving a different server address turns the services off, since you
  accepted them for the old server; *Sync sessions* is left as it is.
- Backups hold none of this: no server-provided address, and restoring
  settings doesn't change which source each service uses.

## Model licences

Every model bundled by the on-device ASR / diarization pipeline
is used under its upstream licence; Settings → About & updates shows the
same list with each model name + licence + source URL.

- **Nemotron Speech Streaming EN 0.6B** — NVIDIA Open Model
  License, https://www.nvidia.com/en-us/agreements/enterprise-software/nvidia-open-model-license/
- **Kroko streaming EN / FR** — CC-BY-SA 4.0
  (Banafo Kroko ASR community models,
  https://huggingface.co/Banafo/Kroko-ASR). Attribution is shown
  in this README and in Settings → About & updates.
- **pyannote segmentation 3.0** — MIT.
- **WeSpeaker ResNet34-LM** — Apache-2.0.
- **GTCRN** (optional noise cleanup) — MIT, https://github.com/Xiaobin-Rong/gtcrn.
- **Whisper Large-v3-Turbo** (optional) — MIT, https://github.com/openai/whisper.
- **Silero VAD** (optional, with Whisper) — MIT, https://github.com/snakers4/silero-vad.
- **Whisper-Large-V3-Turbo for Qualcomm devices** (optional, the NPU
  build) — Apache-2.0, https://huggingface.co/qualcomm/Whisper-Large-V3-Turbo
  (Qualcomm AI Hub Models v0.67.0).
- **Whisper Large-v3-Turbo for the GPU** (optional, #184) — MIT, OpenAI's
  model converted for LiteRT by `scripts/convert-whisper-litert.sh`,
  https://huggingface.co/edkief/whisper-large-v3-turbo-litert.
- **sherpa-onnx** — Apache-2.0, https://github.com/k2-fsa/sherpa-onnx.
- **LiteRT 2.4.1 and its GPU accelerator** — Apache-2.0,
  https://github.com/google-ai-edge/LiteRT.
- **Qualcomm AI Runtime (QAIRT) 2.51 QNN libraries**
  (`libQnnHtp.so`, `libQnnHtpPrepare.so`, `libQnnSystem.so`,
  `libQnnHtpV{68,69,73,75,79,81,85}{Skel,Stub}.so`) — redistributed
  unmodified under the Qualcomm licence, from the public QAIRT SDK; see
  https://softwarecenter.qualcomm.com/catalog/item/Qualcomm_AI_Runtime_Community.

The bundled QualComm QNN runtime libraries ship unmodified so the
NPU backend (Hexagon DSP via `libcdsprpc.so`) can be reached at
runtime. All of `app/src/main/jniLibs/` and `app/libs/*.jar` are
git-ignored build artifacts.

## Native engine (sherpa-onnx + Qualcomm QNN)

The on-device ASR and diarization engine is
[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) pinned to
**v1.13.8**. The published Android AAR does not include the Qualcomm QNN
backend, and the prebuilt QNN demo APKs ship without speaker
diarization, so we compile the native library from source with both
features enabled.

`scripts/build-sherpa-onnx.sh` (called automatically at the end of
`scripts/setup-toolchain.sh`):

1. Shallow-clones the `v1.13.8` tag of `k2-fsa/sherpa-onnx` into
   `~/.local/share/convoscribe-toolchain/sherpa-onnx-build/`.
2. Downloads the **Qualcomm AI Runtime (QAIRT) SDK 2.51.0.260929** (a
   public 3 GB zip from Qualcomm, checked against its sha256) and
   extracts only the QNN C headers and the Android HTP runtime. QNN 2.51
   is what Qualcomm's precompiled Whisper builds need (issue #159).
3. Runs the upstream `build-android-arm64-v8a.sh` with
   `SHERPA_ONNX_ENABLE_QNN=ON`, `SHERPA_ONNX_ENABLE_SPEAKER_DIARIZATION=ON`,
   `SHERPA_ONNX_ENABLE_TTS=OFF`, `SHERPA_ONNX_ENABLE_BINARY=OFF`,
   `SHERPA_ONNX_ENABLE_C_API=OFF`, `SHERPA_ONNX_ENABLE_JNI=ON` and
   `BUILD_SHARED_LIBS=ON`. This fetches a prebuilt onnxruntime **1.29.0**
   (`csukuangfj/onnxruntime-libs`) and links it as a shared library.
   That runtime has no QNN execution provider (sherpa-onnx's own NPU
   models call the QNN SDK directly); the next script swaps it.
4. Copies `libsherpa-onnx-jni.so` + `libonnxruntime.so` from
   `build-android-arm64-v8a/install/lib/` and the QNN runtime
   (`libQnnHtp.so`, `libQnnHtpPrepare.so`, `libQnnSystem.so`,
   `libQnnHtpV{68,69,73,75,79,81,85}{Skel,Stub}.so`) into
   `app/src/main/jniLibs/arm64-v8a/`.
5. Verifies the resulting `libsherpa-onnx-jni.so` exports both
   `Java_com_k2fsa_sherpa_onnx_OfflineSpeakerDiarization` and the
   `prependAdspLibraryPath` symbol (QNN path) and binds to onnxruntime
   `VERS_1.29.0`.
6. Downloads `sherpa-onnx-1.13.8.aar`, checks its sha256 against
   `633c24321e06b1fe79feafa03ea16cbc0f8a286641e2da3559bac91bdb13bd96`,
   and extracts the AAR's `classes.jar` into
   `app/libs/sherpa-onnx-classes-1.13.8.jar` (the AAR itself is **not**
   used as a dependency because its bundled native libs have no NPU).

The build takes **10-30 minutes** on a fresh checkout. Re-runs are
idempotent: a second `bash scripts/build-sherpa-onnx.sh` prints
`sherpa-onnx native libs OK` and exits 0. The versions it built are
recorded in `app/src/main/jniLibs/arm64-v8a/.runtime-versions`, so a
tree built with older pins is rebuilt automatically. Pass `--force` to
wipe `$WORK` and rebuild from scratch.

After an upgrade of the QNN runtime, Nemotron's cached context binaries
(`encoder.bin`, `decoder.bin`, `joiner.bin` next to the model) are
compiled again on the next NPU start: the app stamps them with the QNN
version that wrote them (`qnn-runtime.txt`).

### onnxruntime JNI library

Semantic search and Whisper on the NPU run through onnxruntime's Java
API (the `onnxruntime-android` AAR). Neither that AAR's runtime nor
sherpa-onnx's has the QNN execution provider Whisper needs, so the app
ships Microsoft's `onnxruntime-android-qnn` runtime of the same version
instead: both export `VERS_1.29.0`, which sherpa-onnx's JNI library and
the Java JNI library bind to (Android refuses any other version). 1.29.0
is the newest `onnxruntime-android-qnn` on Maven.
`scripts/build-onnxruntime-jni.sh` (also run by
`scripts/setup-toolchain.sh`):

1. Downloads `onnxruntime-android-qnn-1.29.0.aar` from Maven Central and
   checks its sha256.
2. Copies its `libonnxruntime.so` and `libonnxruntime4j_jni.so` over
   the ones in `app/src/main/jniLibs/arm64-v8a/`. The QNN libraries stay
   the QAIRT 2.51 ones from the step above, not Maven's `qnn-runtime`.
3. Checks that both JNI libraries bind to `VERS_1.29.0` and that the
   runtime has the QNN provider compiled in (`QnnBackendManager` and its
   `backend_path` option; every build merely names
   `QNNExecutionProvider`).

The packaging rules in `app/build.gradle.kts` keep these two libraries
over the AAR's. Run it again after rebuilding sherpa-onnx.

## Test

```bash
source scripts/env.sh
./gradlew ktlintCheck testDebugUnitTest lintDebug assembleDebug
bash scripts/server-gate.sh   # the sync server in server/: lint, typecheck, vitest
```

To measure speaker attribution on real recordings, and to tune the
clustering threshold, use the desktop evaluation tool in
[`scripts/eval/`](scripts/eval/README.md). It runs the app's models and
settings with sherpa-onnx's Python package and scores hand-labelled
recordings. The default clustering threshold, 0.75, was chosen with its
benchmark of AMI meetings and synthetic conversations; the old default,
0.5, found 2–4 times too many speakers.

The `testDebugUnitTest` phase runs JUnit 4 + Robolectric +
Turbine in the JVM; sherpa-onnx classes are never instantiated in
unit tests (their native library cannot load on the JVM), only the
`*Config` data classes are touched. The full suite runs in ~17 s
with `unitTests.maxParallelForks = 1`.
