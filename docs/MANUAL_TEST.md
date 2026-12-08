# Manual on-device test guide

This guide walks the owner through validating ConvoScribe on a
real Qualcomm Dragonwing Q-6690 device. The agent loop cannot run
on-device tests (no emulator, no instrumented JVM, the sherpa-onnx
native library refuses to load off-device), so the project's PRD
acceptance criteria depend on this checklist being run by hand.

Each check has a **Steps** block ("what you do") and an **Expected**
block ("what should be true afterwards"). Please tick the box, copy
the report values into the matching row of
[`.ralph/artifacts/TASK-29/report.md`](../../.ralph/artifacts/TASK-29/report.md),
and file any deviation under "Troubleshooting" below.

The shared log tag the app uses is `ConvoScribe`; the native engine
adds `sherpa-onnx`. The combined filter is:

```bash
adb logcat -s ConvoScribe:I sherpa-onnx:I AndroidRuntime:E
```

Dev environment that the scripts expect:

```bash
source scripts/env.sh
./gradlew installDebug
```

Run `bash scripts/build-apk.sh` to build and copy the APK to `dist/convoscribe-<versionName>-debug.apk` (the wrapper prints the exact path). `installDebug` and `build-apk.sh` produce the same APK; `build-apk` also runs the full verify command (ktlint + tests + lint + assemble) and writes the versioned copy. Add `--install` to also install it on the connected device once the build succeeds (set `ANDROID_SERIAL` to pick one of several).

Install (same as the README):

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

---

## 1. Install

**Steps**

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

**Expected** — `Success` from `adb`; the launch icon appears in the
device app drawer as "ConvoScribe"; launching it lands on the model
setup screen (or the home screen if you've already downloaded the
model before).

## 2. First-launch model download

**Steps**

1. Open ConvoScribe. On a fresh install the model setup screen
   appears; tap **Download**. On Android 13+ allow notifications when
   asked (denying them does not stop the download).
2. Observe the progress bar and the **Downloading speech models**
   notification (MB done / total, Cancel); on a slow link it takes
   ~5–10 minutes for the NPU bundle (~420 MB compressed body,
   ≈610 MB extracted).
3. Mid-download, turn on airplane mode for ~30 s, then turn it off.
   Watch the bar and the notification.

**Expected** — while the network is down, the screen and the
notification say the download resumes when back online; once the
network is back the bar continues from the byte count it had reached
(no "start over" jump), for a plain file as well as for the NPU
archive. After the download, the NPU bundle shows **Unpacking…** with
a percentage. Once complete, the screen pops to **Home** and the
notification changes to **Speech models downloaded**. The logcat line
below appears once when the download completes:

```
I ConvoScribe(12345): model download completed bytesDone=… bundles=…
```

### 2a. Download in the background (issue #10)

Run on the Samsung device and on the Boox, with a fresh install (or
the models deleted in Settings).

1. Tap **Download**, then turn the screen off for a few minutes.
   Turn it on: the download has kept going (the bar is further on),
   and it completes with the screen off.
2. Start again; press Home and use another app for a while, then
   come back: the setup screen shows the live progress.
3. From Settings, open the model download for another language
   (`back` route), tap **Download**, press Back, then reopen it: the
   screen re-attaches to the running download instead of starting a
   second one.
4. Tap **Cancel** in the notification (or on the screen): the
   download stops, the notification goes away and
   `adb shell run-as com.convoscribe ls files/models` shows no
   `.part` / `.archive.part` files left.
5. Start again, then force-stop the app (`adb shell am force-stop
   com.convoscribe`) mid-file. Reopen and tap **Download**: it
   resumes from the partial file (logcat shows `resuming <file> from
   byte N`, and the bar starts from the earlier byte count).
6. Android 15+: after a long time in the background the system may
   stop a `dataSync` service; the notification then says the download
   failed with **Android paused the download**, and **Retry** resumes
   it.

## 2b. Engine check — NPU

**Steps**

1. From Home, open **Engine check**. The card at the top shows the
   device metadata (Manufacturer, Model, SoC, Android, Free storage,
   CDSP library present, HTP skel libraries).
2. Verify **Free storage ≥ 1.5 GB** before the first NPU run; if
   it is below 1.5 GB the screen shows the warning banner.
3. Tap **Check NPU**. The label flips to **Running… (the first NPU
   run prepares the model and can take minutes)**.
4. When the result card appears, copy the full report via the
   **Copy report** button.

**Expected** — first NPU start runs the one-time QNN context
preparation and may take several minutes; later runs are much
faster. The report includes:

* Device: Manufacturer / Model / SoC / Android
* First run: `…` ms (the time spent compiling the QNN context the
  first time; subsequent runs show `0 ms`)
* Init: `…` ms (recognizer ctor)
* Audio: `…` ms (WAV reader pre-flight)
* Processing: `…` ms (decode of the bundled sample wave)
* RTF: a real-time factor `< 0.5` on the NPU (lower is better)
* Text: the recognised transcript from the sample `test_wavs/0.wav`

If RTF is `> 1.0` or `Text:` is empty, the recognizer cannot reach
the Hexagon DSP — see Troubleshooting §1 below.

## 2c. Engine check — CPU

**Steps**

1. From the Engine check screen, tap **Check CPU**.
2. Copy the report.

**Expected** — the CPU engine starts immediately (no one-time
preparation) and produces a higher RTF (typically `0.6` – `1.2` on
the Q-6690). The recognised text matches what the NPU produced
(allowing for case normalisation).

## 3. Microphone permission

**Steps**

1. From Home, tap **New recording**. The system permission dialog
   appears the first time.
2. Tap **Deny**.
3. Return to Home, then tap **New recording** again. The dialog
   reappears.
4. Tap **Allow**.

**Expected** — Denying leaves the screen on a "Microphone
permission is required to record" caption; allowing takes the user
to the recording screen with a **Start** button.

## 4. Live transcription

**Steps**

1. On the recording screen with the NPU engine selected, tap
   **Start**.
2. Two people speak English conversationally for 2 minutes.
3. Watch the live partial text field.

**Expected** — partial text appears within ~1 s of speech; final
lines appear below the partial as the recognizer closes them
(typically every 1–3 s).

## 5. Screen-off during recording

**Steps**

1. With recording still going, press the power button to turn the
   screen off.
2. Wait 30 seconds.
3. Turn the screen back on.
4. *Long recording (issue #124, optional).* Start a recording, turn
   the screen off and leave it recording for more than an hour.
   Every so often, run `adb shell dumpsys power | grep ConvoScribe`.
5. Stop the recording, and while its speakers are identified, start
   a new one. Pause it, then run the same command.

**Expected** — the persistent recording notification is visible
throughout; tapping it brings the app back to the recording screen
with the session still in `RECORDING`; the **Stop** action on the
notification stops the session.

- Step 4: a `ConvoScribe:recording` wake lock is listed throughout
  the recording, also after the first hour (it is renewed every half
  hour), and the audio has no gap. Devices that refuse the lock (see
  *Boox / Onyx* in the README) list none; skip the step there.
- Step 5: the lock is still listed while the earlier session's
  speakers are identified, and goes away once they are, while the new
  session stays paused.

## 6. Post-stop diarization

With Settings → Speakers → *Identify speakers* on **Auto** (the
default). The other modes are covered in §25.

**Steps**

1. Tap **Stop** on the recording screen.
2. Watch the session-detail screen for "Identifying speakers…".
3. Note the wall-clock time between **Stop** and the appearance of
   the **Speaker 1** / **Speaker 2** labels.

**Expected** — the duration is roughly `audio_length_ms / 1000`
seconds for the post-stop diarization pass; for a 2-minute
recording expect ~15–60 s. Each recognised line is prefixed by a
speaker label.

## 7. Rename speakers and session, restart

**Steps**

1. Open the session's overflow menu → **Rename speaker**, rename
   `Speaker 1` to `Alice` and `Speaker 2` to `Bob`. Save.
2. **Rename session** to a name of your choice.
3. Press Home to leave the session. Force-stop ConvoScribe
   (`adb shell am force-stop com.convoscribe`) to ensure a cold
   start.
4. Relaunch ConvoScribe.

**Expected** — the session still appears in Home with the renamed
title; opening it shows the lines as `Alice: …` / `Bob: …`.

## 8. Share transcript

**Steps**

1. From the session-detail screen, tap the overflow menu (top right)
   → **Share transcript**.
2. Pick a notes app from the system share sheet.

**Expected** — the notes app receives a plain-text version of the
formatted transcript (one line per segment, speaker label included).

## 9. LLM endpoint

**Steps**

1. From Home, open **Settings**.
2. Open **AI & summaries**.
3. Pick an OpenAI-compatible endpoint you have running (vLLM,
   llama.cpp server, Ollama with `http://<host>:11434/v1`, …). The
   base URL must end with `/v1`.
4. Paste the API key (if the endpoint needs one).
5. Type the model id (e.g. `meta-llama-3.1-8b-instruct`).
6. Tap **Test connection**.

**Expected** — the result line reads `Connected – N models: …`
and a chip list appears with the model ids. On failure
(`HTTP 401`, network unreachable, bad base URL), the line reads
`Failed: …` and the chips disappear.

## 10. Summarise

**Steps**

1. In a session that has transcript, open the **Summary** tab.
2. Tap **Summarise**.

**Expected** — a streaming summary appears token by token; the
final summary is saved with the session so a future open shows it
without regenerating. It is formatted: section headings, bold text
and bullet / numbered lists render as such, with no raw `#`, `**` or
`- ` markers (same for the notes under marks). **Copy** puts the raw
Markdown on the clipboard.

## 11. Ask questions (context)

**Steps**

1. In the same session, open the **Ask** tab.
2. Ask "When did they say they would follow up?"
3. Ask "Who said that?" (a follow-up that needs prior context).

**Expected** — right after Send, a bubble with three pulsing dots
appears on the answer side (on e-ink: three still dots and
*Generating answer…*) until the first words arrive; then both
questions stream token by token, with the answers formatted
(lists, bold) rather than raw Markdown. The second
answer uses the first question's answer / the transcript as
context (no "I don't have context for this question" error).
Stop while the dots show removes them.

## 12. French

**Steps**

1. Tap **New recording**, pick **Français** under **Language** (the
   default comes from **Settings** → **Recording & transcription**).
2. Tap Start; if the French bundle (~71 MB) is missing, setup opens,
   downloads it and returns to the Record screen. Tap Start again.
3. Speak French for ~30 s.

**Expected** — the CPU engine is used (the selector shows
"French uses the CPU engine" hint); partial text appears within
~1 s and resembles the French you spoke.

## 13. Delete session

**Steps**

1. From Home, swipe-to-delete (or overflow → delete) a session.

**Expected** — the session disappears from the list; the on-disk
`recordings/<sessionId>.wav` and the database row are removed
(see §5 in Troubleshooting to verify with `adb shell`).

## 14. Force-stop during recording

**Steps**

1. Start a recording and speak for ~30 s.
2. While recording is in progress, run
   `adb shell am force-stop com.convoscribe`.
3. Relaunch ConvoScribe.

**Expected** — on relaunch the session appears in the list with
status `TRANSCRIBED` and the partial transcript captured so far
(Step 14 exercises the `SessionRecovery` pass in
`recording/SessionRecovery.kt`).

## 15. Performance (CPU%)

**Steps**

1. Start a recording with the NPU engine selected.
2. While recording is in progress, in another terminal:

   ```bash
   adb shell top -m 5 -b -n 1 | head
   ```

3. Stop, switch the engine to CPU in **Settings**, start another
   recording, repeat `adb shell top -m 5`.

**Expected** — the NPU run shows a higher user-space CPU% for the
recognizer process but a lower total CPU because the Hexagon DSP
does the heavy work; the CPU run shows the opposite. The model
download (~450 MB compressed) and diarization (CPU-only) both
saturate the CPU.

## 16. Engine switching NPU → CPU → NPU

**Steps**

1. With the **NPU** engine selected, run a fresh recording, speak
   English for ~30 s, stop.
2. Open **Settings** → **Recording & transcription**, tap **CPU**,
   start a recording, speak English for ~30 s,
   stop.
3. Switch back to **NPU**, start a recording, speak English for
   ~30 s, stop.

**Expected** — three sessions in Home, each with a transcript. The
NPU sessions after the first one are fast to start (the QNN
context binaries are cached next to the encoder/decoder/joiner
shared libraries).

## 17. Per-conversation options

**Steps**

1. Tap **New recording**: Language, Number of speakers, Expected
   participants and Title show the Settings defaults.
2. Pick **Français**, 2 speakers, a title; record ~20 s, stop.
3. Tap **New recording** again: the defaults are back (English,
   Automatic, no title). Record ~20 s in English, stop.
4. Open Settings: language and speaker count are unchanged.
5. Tap **New recording**, choose Français and 3 speakers, tap
   **Set as default**, then go back. Open **New recording** again.

**Expected** — no visit to Settings is needed for steps 2–3; each
session keeps its own language (overflow → **Session info**) and
title. After step 5 the Record screen and Settings both start from
Français / 3. *Continue recording* on the French session stays in
French, and *Re-identify speakers…* preselects 2.

## 18. Expected participants

**Steps**

1. Enroll two people (Settings → Speakers), e.g. Alice and Bob.
2. Start a recording with only **Alice** expected; have Bob speak.
3. After diarization, overflow → **Participants…**, tick Bob too,
   Save, accept **Re-identify speakers now?**.

**Expected** — in step 2 Bob's voice is never labelled "Bob" (it is
"Alice" only if it matches her, else "Speaker N"). After step 3 Bob
is matched. **Session info** lists the participants.

## 19. Session info on older sessions

**Steps**

1. Install this build over a build from before issue #6 that has
   existing sessions; open an old session → overflow → **Session info**.

**Expected** — language and speaker count are as before; engine and
model show "unknown". New sessions show e.g. `cpu` /
`asr-en-kroko-2025-08-06`.

## 20. Re-transcribe in another language

**Steps**

1. Open an English session with a summary, overflow →
   **Re-transcribe…**, pick Français (download it first if asked),
   confirm.
2. Watch the banner and notification progress; leave the app.
3. Repeat on another session and tap **Cancel** halfway (banner or
   notification).
4. Re-transcribe another session on the phone and, halfway, open the
   Record screen and tap **Start** (issue #123). Record a minute, then
   stop.

**Expected** — the dialog warns that the summary and questions were
based on the old transcript. Step 1 replaces the transcript with a
French one, speakers are identified again, and names you typed are
kept. Once the new transcript shows, the notification switches to
*Identifying speakers…* and disappears when that finishes; it never
stays behind at its last percentage (issue #43). After the cancel in
step 3 the previous transcript, language and speakers are unchanged.
In step 4 the Record screen says above **Start** that recording stops
the re-transcription, and Start stays available. The recording starts
normally, the session that was being re-transcribed keeps its previous
transcript, language and speakers, and logcat shows no
`re-transcribed session=` line for it.

---

## 21. Display mode and the new design (issue #4)

**Steps**

1. On a phone, open the app: Home shows session cards (date,
   duration, speakers, a status badge while recording / identifying
   speakers / failed) and a teal **New recording** button. Delete a
   session from its card's ⋮ menu; long-press still works.
2. Settings → **Appearance**: switch **Display** between Auto,
   Standard and E-ink. The app re-themes at once, without a restart.
3. On the **Boox Note Air 6C**, with Display on **Auto**: the app is
   black on white with outlined cards, no ripple on taps and no
   scrolling animation (the live transcript and the playing line
   jump). Standard turns the colours back on; E-ink works on a phone
   too.
4. On Android 12+, Standard mode: turn **Use device colours** on and
   off; the colours follow the wallpaper, then return to teal. The
   switch is hidden in E-ink.
5. Record ~30 s: the timer, the **Recording** badge and the
   microphone level meter move while you speak and the meter drops
   when you are silent.
6. Open a diarized session, rename *Speaker 2* (chip or line): the
   chip's dot and that speaker's lines keep the same colour.
7. System dark mode on (Standard): every screen is dark and readable.
8. System font size at the largest setting (200 %): Record, Session
   and Settings stay usable; choices become radio lists, the session
   tabs scroll, nothing is cut off mid-word.
9. With TalkBack, the icon buttons (Settings, ⋮, share, mic, send,
   delete) announce what they do.

**Expected** — as described in each step; no behaviour changed
compared with the previous build (recording, diarization, playback,
summaries and questions work as in checks 4–20).

---

## 22. Import audio (issue #3)

Prepare, on the device (e.g. in `Download/`), a few minutes of
two-person speech in each of: **MP3**, **M4A** (AAC), **OGG/Opus**
(a messenger voice note), **FLAC**, and **stereo WAV at 44.1 kHz**
and **at 48 kHz**. Also a corrupt file (rename a `.txt` to `.mp3`)
and a video-free file with no audio track if you have one.

```bash
# e.g. from one source file, with ffmpeg on the host:
ffmpeg -i talk.wav -ac 2 -ar 44100 talk-44k.wav
ffmpeg -i talk.wav -ac 2 -ar 48000 talk-48k.wav
ffmpeg -i talk.wav talk.mp3 && ffmpeg -i talk.wav -c:a aac talk.m4a
ffmpeg -i talk.wav -c:a libopus talk.ogg && ffmpeg -i talk.wav talk.flac
adb push talk-44k.wav talk-48k.wav talk.mp3 talk.m4a talk.ogg talk.flac /sdcard/Download/
```

**Steps**

1. Home → ⋮ → **Import audio…**, pick `talk.mp3`. Watch the banner
   (*Reading the file…*, *Decoding the audio…*, *Transcribing… N %*)
   and the notification.
2. Repeat step 1 for the M4A, OGG/Opus, FLAC and both WAV files.
3. From a file manager, long-press a file → **Open with** →
   ConvoScribe. From a messenger (or the Files app), **Share** a voice
   note → ConvoScribe.
4. Start a long import, turn the screen off for a minute, then come
   back.
5. Start another import and tap **Cancel** (banner or notification)
   while it is transcribing.
6. Import the corrupt file, and the file without audio.
7. Start a recording, then share a file to ConvoScribe. Then start an
   import and open **New recording**.
8. Switch the language to Français in Settings with the French model
   not downloaded, then import a file.

**Expected**

- Steps 1–3: each import opens a new session titled after the file
  name (renamable), with playback, a transcript with sensible text
  and line timings (tap a line: playback starts at that point), and
  speakers identified afterwards. Rename, *Re-identify speakers…*,
  Summary and Ask work as for a recording; *Session info* shows the
  Settings language and the engine. The notification follows each
  step as soon as it starts: it says *Identifying speakers* as soon as
  transcription ends, not after a delay at the last percentage
  (issue #43).
- Step 4: the import keeps going with the screen off and the app in
  the background; progress resumes on screen.
- Step 5: the import stops; no new session appears and
  `files/recordings/` has no new WAV (`cache/imports/` is empty).
- Step 6: a snackbar says the file can't be read / has no audio; no
  session is created.
- Step 7: the share is refused with *Something is already recording
  or importing…*. During the import, **New recording** starts at once
  (issue #123): the recording notification shows while you record, the
  import carries on and its notification comes back after **Stop**, and
  the imported session is complete.
- Step 8: the app opens setup for the French model; after the
  download it returns to Home and the import starts. Backing out of
  setup instead shows *Importing needs the transcription models…*.

## 23. Record from anywhere (issue #7)

Run this on an **Android 14+** phone and on the **Boox**. Add the
tile first: pull down Quick Settings twice → edit (pencil) → drag
**ConvoScribe** into the active tiles. For the permission-denied
path, revoke *Display over other apps* first:

```bash
adb shell appops set com.convoscribe SYSTEM_ALERT_WINDOW deny
```

**Steps**

1. Fresh install (or *Clear data*). New recording → Start. Read the
   *Control recordings from other apps?* dialog and tap **Not now**.
   Speak for ~20 s, then switch to another app.
2. Back in ConvoScribe, tap **Pause** on the Record screen; wait 30 s
   while speaking; tap **Resume** and speak another ~20 s. Stop.
3. Start another recording, switch to another app and use the
   notification: **Pause**, wait, **Resume**, **Stop**.
4. Grant the permission: Settings → Recording & transcription → **Allow display over
   other apps** (or `adb shell appops set com.convoscribe
   SYSTEM_ALERT_WINDOW allow`). Start a recording and switch to
   another app.
5. On the floating control: **Pause**, wait 30 s, **Resume**; drag it
   to the other side and to the bottom, release; tap its time to open
   the Record screen; leave again; **Stop** from the control.
6. Turn Settings → Recording & transcription → *Floating control over other apps* off,
   start a recording, switch to another app. Turn it back on.
7. Force-stop ConvoScribe (`adb shell am force-stop com.convoscribe`)
   or swipe it from Recents. Open another app, pull down Quick
   Settings and tap **ConvoScribe**. Speak, then tap the tile twice
   (pause, resume), then Stop from the notification.
8. Repeat step 7 with the screen locked (tile from the lock screen).
   Repeat once with the microphone permission revoked
   (`adb shell pm revoke com.convoscribe android.permission.RECORD_AUDIO`).
9. Start a recording, Pause, then `adb shell am force-stop
   com.convoscribe`. Open the app.
10. Pause a recording and leave it paused for more than an hour (or as
    long as practical) with the screen off.

**Expected**

- Step 1: the dialog appears once; after *Not now* it never appears
  again on later Starts. No floating control appears (no permission);
  the notification shows *Recording – mm:ss* with **Pause** and
  **Stop**.
- Step 2: while paused the badge says *Paused*, the timer stops, the
  level meter is gone, the status-bar mic indicator turns off and the
  notification says *Paused – mm:ss* with **Resume**. After resuming,
  the timer continues from where it stopped. The session has one
  recording (no second *Identifying speakers* run before Stop); the
  words before the pause end their line; on playback the speech after
  the pause follows straight on, and tapping a line after the pause
  plays that line (times are aligned with the audio).
- Step 3: the notification actions work from another app; the
  service stays in the foreground while paused.
- Steps 4–5: the control appears over the other app within a second,
  shows *Recording* / *Paused* and the time, and follows the session
  from any of the three places. It follows the finger, rests against
  the nearest side edge, and comes back at the same place next time;
  it hides while ConvoScribe is in front and disappears on Stop. On
  the Boox (e-ink mode) it is outlined with no shadow and nothing
  animates.
- Step 6: no control while switched off; the notification still works.
- Step 7: a recording starts with the Settings defaults without
  opening the app (a blink at most). The tile shows *Recording*, then
  *Paused*, then *Recording*, then goes back to *Record* after Stop.
  **Write down whether this works on Android 14+ and on the Boox; if
  the start or a resume from the background fails (no audio, or a
  `ForegroundServiceStartNotAllowedException` / `SecurityException`
  in logcat), note the Android version and the exact message.**
- Step 8: from the lock screen the tile asks to unlock first, then
  starts. Without the mic permission the tile opens the Record screen,
  whose Start asks for the permission.
- Step 9: the session is in the list as a finished session, with its
  transcript up to the pause and its audio playable.
- Step 10: the session is still paused, the notification is still
  visible, and Resume records again.

## 24. In-app update (issue #15)

The app checks `api.github.com/repos/edkief/convoscribe/releases` and
offers a release newer than its own `versionName`. To have something
to update to, install a build that is **older than the latest
release**. Build it with a lower version, without committing the
change (the shared `app/debug.keystore` signs it like the releases):

```bash
sed -i 's/versionCode = .*/versionCode = 1/; s/versionName = ".*"/versionName = "0.0.1"/' app/build.gradle.kts
./gradlew installDebug
git checkout app/build.gradle.kts
```

To publish a test release instead, use `scripts/release.sh publish
--draft` on a throwaway tag (a draft is not offered; publish it in the
GitHub UI for the test and delete it after) or a pre-release (offered
only with *Include pre-releases* on).

The automatic check runs at most once every 30 minutes: when the app
comes to the foreground (a fresh start or a return to a running app)
and from a periodic background job (issue #41). To make it due again
(this also forgets a found offer, a skipped version and the
notification already posted):

```bash
adb shell run-as com.convoscribe rm shared_prefs/updates.xml
adb shell am force-stop com.convoscribe
```

To run the background job now, with the app closed (job id 1102;
`adb shell dumpsys jobscheduler com.convoscribe` shows it scheduled
every hour, needing a network):

```bash
adb shell cmd jobscheduler run -f com.convoscribe 1102
```

Filter logcat with `adb logcat -s ConvoScribe:I` (lines start with
`update check:` / `update install status=`).

**Steps**

1. Start ConvoScribe (old build). Within a few seconds Home shows
   *ConvoScribe X.Y.Z is available*. Tap **View notes**: the release
   notes appear; close them.
2. Tap **Not now**: the banner goes. Settings → About & updates shows
   *Version 0.0.1 (1)* and the same offer. Force-stop and reopen: the
   banner is back (the offer is remembered) but logcat shows no new
   `update check:` line (checked less than 30 minutes ago).
3. Clear the throttle (above), reopen, tap **Skip this version**.
   Clear the throttle again and reopen: no banner. Settings → About & updates →
   **Check for updates** still offers it (a manual check ignores the
   skip).
4. Tap **Update**. A *Downloading ConvoScribe X.Y.Z* notification
   with progress and Cancel appears. Turn the screen off for a minute,
   then switch to another app; come back: the download kept going.
5. Tap **Cancel** in the notification: it stops, and `adb shell
   run-as com.convoscribe ls files/updates` is empty. Tap **Update**
   again; force-stop mid-way, reopen, **Update**: logcat shows
   `resuming convoscribe-X.Y.Z.apk from byte N`.
6. When done, the notification says *ready to install*. Start a
   recording, go back to Home and tap **Install**: a message says to
   finish the recording first. Stop it.
7. Fresh install only (or after turning the access off in system
   Settings → Apps → ConvoScribe → *Install unknown apps*): tap
   **Install**. A dialog explains the access; **Open settings**, turn
   it on, press Back: the system install prompt appears. Tap
   **Cancel** on it: the banner shows **Install** again.
8. **Install** → confirm. ConvoScribe closes; a notification says
   *ConvoScribe updated to X.Y.Z*. Tap it: the app opens on the new
   version (Settings → About & updates), every session is still there and plays.
   `files/updates` is empty.
9. Signature mismatch: build the old version with a different key
   (move `app/debug.keystore` aside for the build so the per-machine
   debug key signs it, `adb uninstall com.convoscribe`, then
   `./gradlew installDebug`; put the keystore back). Run steps 1 and
   4: after the download the banner says the release is signed with a
   different key and offers **Open release page**; nothing is
   installed and `files/updates` is empty.
10. Settings → About & updates → turn *Check for updates automatically* off,
    clear the throttle and reopen: logcat shows no `update check:`
    line. **Check for updates** still works. With *Include
    pre-releases* on, a pre-release newer than the installed version is
    offered too.
11. Offline (airplane mode) with the throttle cleared: no banner, no
    error. **Check for updates** says it could not reach GitHub.
12. Return to a running app (issue #41): open ConvoScribe, press Home
    (do not swipe it away), clear the throttle with only the `rm`
    line above (no force-stop), then reopen it from the launcher:
    logcat shows `update check:` and the banner appears without the
    app restarting.
13. Background check (issue #41): clear the throttle, swipe
    ConvoScribe away from recents, then run the job (above). Within a
    few seconds a *ConvoScribe X.Y.Z is available* notification
    appears. Dismiss it, set the device clock 9 hours ahead and run
    the job again: logcat shows a new `update check:` but no second
    notification for the same version. Set the clock back.
    Tap it: Home shows the banner. Repeat with *Check for updates
    automatically* off: `dumpsys jobscheduler` no longer lists job
    1102.

**Expected**

- Steps 1–3: the banner and About follow the offer, the throttle and
  the skip as described; app start is not delayed (the list shows at
  once, the banner appears later).
- Step 4: the download survives screen-off and app switching.
- Steps 5–6: Cancel deletes the part file; a force-stop resumes; no
  install while a recording is open.
- Steps 7–8: the access is explained once; the system prompt always
  appears; the new version starts with all sessions. **Write down the
  device and Android version, and whether the post-update notification
  appeared.**
- Step 9: the certificate check refuses the update with the
  reinstall message (this is the #16 path).
- Steps 10–11: no requests with the automatic check off; failures are
  silent on start and reported on the manual check.
- Steps 12–13: a running app checks when it comes back to the front;
  the closed app checks from the job and notifies once per version;
  the job follows the switch.

## 25. Identify speakers while charging / on demand (issue #11)

Charging can be simulated over adb instead of using a cable.
`dumpsys battery unplug` makes the device report it is on battery;
`dumpsys battery set ac 1` makes it report it is plugged in;
`dumpsys battery reset` returns to the real state. The charging job
can be forced to run with `adb shell cmd jobscheduler run -f
com.convoscribe 1101`, and `adb shell dumpsys jobscheduler | grep -A5
com.convoscribe` shows whether it is scheduled. Follow `adb logcat -s
ConvoScribe` for `diarization deferred`, `speaker job scheduled`,
`charging job:` and `diarization interrupted` lines.

**Steps**

1. Settings → Speakers → *Identify speakers* → **On demand**. Record
   ~30 s and tap **Stop**. Also import a file (§22) and re-transcribe a
   session (§20).
2. On the session screen, tap **Identify speakers now**.
3. *Identify speakers* → **Charging**, `adb shell dumpsys battery
   unplug`. Record two short sessions and stop each one.
4. Swipe ConvoScribe away from Recents (or `adb shell am kill
   com.convoscribe`), then `adb shell dumpsys battery set ac 1` (or
   plug in a real charger with the screen off and wait).
5. Still in **Charging**, while plugged in: record and stop.
6. Record a session of 10+ minutes in **Charging**, unplugged. Plug in,
   wait for `charging job: identifying speakers` in logcat, then
   unplug (or `dumpsys battery unplug`).
7. Start identifying speakers on a long session, then force-stop the
   app (`adb shell am force-stop com.convoscribe`) while the session
   shows *Identifying speakers…*. Reopen the app.
8. With a session pending, switch to **Auto**. Nothing should start.
   Plug in.
9. Android 14+: a session of an hour or more in **Charging**,
   unplugged, then plug in and leave it.
10. Cancel (issue #64). Record ~5 minutes in **Auto** and stop. While
    *Identifying speakers…* shows, tap **Cancel** on the notification.
    Then tap *Identify speakers now* and, on the session screen, tap
    **Cancel** under *Identifying speakers…*.
11. With two sessions pending in **Charging**, plug in, wait for
    `charging job: identifying speakers`, open the session being
    identified and tap **Cancel**. Stay plugged in for a few minutes;
    then force-stop and reopen the app, still plugged in.
12. Unplug (`dumpsys battery unplug`), then plug in again.
13. Import a file (§22); while the notification says it is identifying
    speakers, tap **Cancel** on it.
14. Recording while speakers are identified (issue #121). In **Auto**,
    record 15+ minutes and tap **Stop**. While *Identifying speakers…*
    shows, start a new recording and keep it going until logcat shows
    `diarization engine session=` for the first session, then a few
    minutes more. Stop it.
15. As step 14 with Settings › *Improve recordings on the server* on:
    tap **Start** right after **Stop**, while the first session is still
    being transcribed on the server (issue #123). Keep recording until
    logcat shows `re-transcribed session=` and then `diarization engine
    session=` for the first session, then a few minutes more. Stop it.
16. Record and stop twice in a row, the second stop while the first
    session is still *Identifying speakers…*. With *Improve recordings
    on the server* on, also stop the second while the first is still
    being transcribed on the server.
17. While recording, open another session and tap **Identify speakers
    now**. Keep recording until it finishes.
18. Settings › Speakers › *Identify speakers while recording* off
    (issue #123). In **Auto**, record 5+ minutes and stop. While
    *Identifying speakers…* shows, start a new recording; record a few
    minutes, open the first session from Recordings, then stop.
19. Still off: while recording, open another session and tap
    **Identify speakers now**, then stop the recording.

**Expected**

- Step 1: each one ends with the transcript, a *Speakers pending* badge
  in the list and *Speakers not identified yet* on the session; no
  *Identifying speakers* notification. A re-transcribed session keeps
  its old speaker names on the new lines.
- Step 2: speakers are identified as usual (the
  *Identifying speakers* notification appears); a re-transcribed
  session keeps the names typed before.
- Step 3: the banner also says *Waiting for the charger*; the job is
  scheduled.
- Step 4: with the app closed, both sessions are identified one after
  the other, oldest first; opening the app shows them labelled.
  **Write down the device, Android version and how long it took.**
- Step 5: identified straight away, as in **Auto**.
- Step 6: the session goes back to *Speakers pending* within a few
  seconds of unplugging (not *Speaker detection failed*, not stuck on
  *Identifying speakers*) and is done on the next charge. **Write down
  how long the stop took.**
- Step 7: on reopening, the session is *Speakers pending*, and it is
  identified on the next charge.
- Step 8: no work starts on the switch; pending sessions are
  identified once plugged in.
- Step 9: if the job is stopped after about 10 minutes, a notification
  *Speakers not identified yet* appears; tapping it opens the app,
  where **Identify speakers now** finishes it. **Write down whether it
  happened and how long the session was.**
- Step 10: within a few seconds the CPU drops, the notification goes
  away and the session shows *Speakers not identified yet* with its
  transcript. Logcat shows `diarization interrupted ... byUser=true`.
  **Write down how long the stop took.**
- Step 11: the run stops, logcat shows `speaker job held until the
  next charge`, and nothing starts again while plugged in, also after
  the restart. *Identify speakers now* still works.
- Step 12: `speaker job hold lifted` on unplugging; both sessions are
  identified once plugged in.
- Step 13: the imported session is kept with its transcript and shows
  *Speakers not identified yet*.
- Steps 14–15: the recording notification, the floating control and
  the timer keep going when the first session's speakers are
  identified. The second session's duration matches how long it really
  ran, and logcat shows no `recording stopped` for it before you tap
  **Stop**.
- Step 16: both sessions get their speakers, one after the other;
  neither is left *Speakers pending*.
- Step 17: the notification stays the recording one (timer, Mark,
  Pause, Stop) while speakers are identified, the recording carries on
  afterwards, and the other session shows its speakers.
- Step 15, in addition: Start works at once; nothing says a session is being
  re-transcribed. The notification and the floating control are the
  recording's throughout: timer, Mark, Pause, Stop, never the server's
  percentage. The first session ends up with the server transcript
  (*Session info* shows `server`) and its speakers. If the server was
  unreachable, it keeps the device transcript instead.
- Step 16 with the server on: the second session's server transcript starts only after
  the first one's (logcat: two `re-transcribed session=` lines, one
  after the other). The notification shows each one's progress in
  turn, and both sessions end with the server transcript and their
  speakers.
- Step 18: when you start, logcat shows `diarization interrupted
  session=<first> byUser=false forRecording=true` and the CPU drops.
  The first session shows *Speakers pending* while you record. After
  **Stop**, `diarization resumed after recording session=<first>`
  appears, both sessions get their speakers, and nothing is held
  until the next charge.
- Step 19: the other session shows *Speakers pending* until you stop.
  Then `diarization resumed after recording` appears and its speakers
  are identified.

## 26. Floating control shapes (issue #21)

Run this on a phone and on the **Boox**, with *Display over other
apps* allowed and Settings → Recording & transcription → *Floating control over other
apps* on. On a fresh install (or *Clear data*), do not touch the
*Shape* setting before step 1.

**Steps**

1. Open Settings → Recording & transcription and read *Shape*. Start a recording and
   switch to another app.
2. Tap the arrow (**˅**) at the end of the control three times,
   looking at the control after each tap. Drag it to the left edge
   before the second tap.
3. In **Minimal**, leave the Boox recording for 30 s while speaking,
   with the control over a static page (a document or the launcher),
   and watch the control.
4. Tap the dot in Minimal; leave the app again. Pause and Resume from
   the control in each shape.
5. In **Expanded**, speak a few sentences. On the phone, then on the
   Boox, watch the text.
6. With TalkBack on, move through the control in each shape.
7. Stop. Open Settings → Recording & transcription, choose another shape, start a
   recording and leave the app. Turn *Floating control over other
   apps* off and on.
8. Set the system font size to the largest and repeat step 5 on the
   phone.

**Expected**

- Step 1: *Shape* shows **Minimal** on the Boox and **Standard** on
  the phone. It is only shown while the floating control is on.
- Step 2: the shapes go Standard → Expanded → Minimal → Standard on
  the phone (Minimal → Standard → Expanded → Minimal on the Boox). The
  arrow points down (*Show more*) except on Expanded, where it points
  up (*Show less*). The control stays against the edge it rests on, at
  the same height, fully on screen, also after it grows. Settings →
  Recording & transcription → *Shape* follows each change.
- Step 3: **no refresh flashes** on the Boox for the whole 30 s;
  Minimal shows no time and no text.
- Step 4: the dot opens the Record screen. Pause/Resume works in every
  shape; in Minimal only the dot colour and the Pause/Play icon change.
- Step 5: the card shows *Listening…* until the first sentence, then
  the end of the last two sentences, with the newest words always
  visible (a leading *…* when cut). On the phone the words being
  recognised appear live; on the Boox the text changes only when a
  sentence is finished, and the card never changes size.
- Step 6: TalkBack reads *Recording* / *Paused* on the dot in Minimal,
  and *Show more* / *Show less* on the arrow.
- Step 7: the control opens in the shape chosen in Settings; turning
  it off and on keeps the shape.
- Step 8: the last words are still visible at the end of the card,
  not cut off.

## 27. Search across sessions (issue #24)

Run this on a phone and on the **Boox**. You need a few sessions:
at least one in French with accented words (e.g. *réunion*, *été*),
one in English, a renamed speaker (e.g. *Élodie*), a session with a
saved summary, and sessions on different days. To check the upgrade,
install this build **over** v0.4.0 with those sessions already
recorded, without clearing data.

**Steps**

1. On the phone, tap the search icon on Home (on the Boox, the
   *Search conversations…* field above the list).
2. Type `reunion` (no accent), then `RÉUNION`, then `reun`.
3. Type the renamed speaker's name without accents (`elodie`), then a
   word from the saved summary, then a word from a session title.
4. Type two words that are said in the same line, then two words that
   are never in the same line, title or summary.
5. Tap a transcript line in the results.
6. Go back and tap a summary result; go back and tap a session's
   title.
7. Choose *Français* in the language chip, *Last 7 days* in the date
   chip, then a person in the third chip; set them back to *Any*.
8. On the Boox, type a word of six letters at a normal speed and
   watch the screen; then type and press the keyboard's Search key.
9. Delete a session that matched and search again; re-transcribe or
   re-identify speakers on another and search for one of its words.

**Expected**

- Step 2: all three find the French lines with *réunion*; the matched
  word is highlighted (bold; also underlined on the Boox) and each
  line shows its speaker and time. Results are grouped per session,
  newest first; *Show N more lines* reveals the rest.
- Step 3: the speaker, summary and title each find their session; the
  card shows *Speakers* or *Summary* with the match highlighted.
- Step 4: a line with both words is found; no result for words that
  are never together.
- Step 5: the session opens on the Transcript tab, scrolled to that
  line, which is highlighted; the player shows the line's time and is
  **not playing**. Play starts from there.
- Step 6: the summary result opens the Summary tab; the title opens
  the Transcript tab at the top.
- Step 7: each filter narrows the results at once; with no match the
  screen says so and mentions the filters.
- Step 8: the Boox refreshes the results **once** after you stop
  typing (no refresh per letter); the Search key shows results at once.
- Step 9: the deleted session no longer appears; the re-processed
  session is found by its new text.
- After the upgrade from v0.4.0, sessions recorded before it are found
  too.

## 28. Edit the transcript (issue #26)

Run this on a phone and on the **Boox**, on a diarized session with at
least three speakers' worth of lines and word timings (recorded with
this build or v0.3.0+). To check the upgrade, install over v0.5.0
without clearing data first.

**Steps**

1. Long-press a line. Choose *Edit text*, fix a word (e.g. a name) and
   add a comma, then Save. Play the line.
2. Tap *Undo* in the snackbar.
3. *Change speaker* on a line → another existing speaker; then on
   another line → *New speaker* named `Dana`.
4. *Merge with next* on a line; *Split here* on a long line with the
   cursor inside a word in the middle.
5. *Delete line*, then *Undo*.
6. Edit one line, then delete another, then tap *Undo* on the second
   snackbar only.
7. Session menu → *Re-identify speakers…* → Automatic.
8. Summarise, ask a question about the corrected word, share the
   transcript, and search Home for the corrected word.
9. Session menu → *Re-transcribe…*, pick a language, confirm.
10. With TalkBack on, focus a line and open the actions menu
    (swipe up then right, or the TalkBack menu → Actions).
11. Start re-identifying speakers and long-press a line while it runs.

**Expected**

- Step 1: the line shows the new text and *edited* after its time;
  playback still highlights word by word, including on the changed word.
- Step 2: the original text comes back without the *edited* mark.
- Step 3: the lines show their new speaker; `Dana` appears as a chip.
- Step 4: the two lines become one (first line's speaker and time);
  the split gives two lines at the word boundary nearest the cursor,
  the second starting at that word's time. The dialog previews both.
- Step 5: the line disappears, then returns in place.
- Step 6: the snackbar for the delete undoes the delete only; the
  edit stays.
- Step 7: the lines whose speaker you picked keep that person (and
  `Dana` stays a speaker); the corrected line is not split or rewritten.
- Step 8: summary, answer, shared text and search all use the corrected
  text.
- Step 9: a *Discard your edits?* dialog appears first; Cancel keeps the
  transcript. After confirming, the new transcript has no *edited* marks.
- Step 10: TalkBack offers *Edit text*, *Change speaker*, *Merge with
  next*, *Split here*, *Delete line* (merge absent on the last line).
- Step 11: long-press does nothing while speakers are being identified
  (or the session is recording / re-transcribing).
- On the Boox, the menu and dialogs appear without animation and the
  *edited* mark is readable in black and white.

## 29. Summary templates (issue #27)

Run this with a working LLM endpoint, on a phone and on the **Boox**.
To check the upgrade, install over v0.5.0 without clearing data first,
using a session that already has a summary.

**Steps**

1. Open the session summarised before the upgrade, Summary tab.
2. Settings → AI & summaries. Change *Default template* to *Brief*, then
   go back to Home and tap Record.
3. On the Record screen, change *Summary template* to *Interview* and
   record a short two-person conversation. Open it, Summary tab →
   Summarise.
4. On the same session, pick *Brief* in the Template picker and tap
   Regenerate. Leave the session and open it again.
5. Settings → AI & summaries → Templates → *Duplicate* on *Meeting*. Edit
   the copy: name `Standup`, instructions `Three bullet lists: done,
   next, blockers.` Save.
6. On a session, pick `Standup` and Regenerate.
7. *New template* with an empty name or instructions.
8. Delete `Standup` (confirm), then open the session from step 6.
9. Record a conversation without touching the template, and import
   an audio file; summarise both.

**Expected**

- Step 1: the old summary is still there with no template line; the
  picker shows the current default.
- Step 2: the Record form starts on *Brief*.
- Step 3: the summary has context, questions and answers, quotes and
  follow-ups; *Written with the Interview template* above it.
- Step 4: a 3–5 bullet summary, *Written with the Brief template*;
  the picker still shows *Brief* after reopening.
- Step 5: `Standup` appears under *Your templates* with Edit,
  Duplicate and Delete; built-ins have Duplicate only. The editor shows
  the fixed opening and guardrail lines around the instructions.
- Step 6: three bullet lists in the transcript's language with the
  speakers' names; *Written with the Standup template*.
- Step 7: Save stays disabled.
- Step 8: the template is gone; the session's picker shows *Meeting*,
  and the old summary still says *Standup* until regenerated.
- Step 9: both use the default template (*Brief* from step 2).
- On the Boox, the picker menus and the editor dialog appear without
  animation and are readable in black and white.

## 30. Mark moments while recording (issue #30)

Run this on a phone and on the **Boox** (floating control in
*Minimal*), with the floating control on. To check the upgrade, install
over the previous version without clearing data first.

**Steps**

1. Open a session recorded before the upgrade.
2. Start a recording. After ~10 s tap *Mark* (right of Stop) on the
   Record screen, then *Add note* in the snackbar and type `budget`.
3. Switch to another app. Tap the flag on the floating control in each
   shape (use the arrow to change shape); on the Boox, in *Minimal*.
4. Pull down the notification and tap *Mark*.
5. Pause (anywhere), wait 10 s, tap *Mark* in the notification, then
   resume and stop.
6. Open the session. Look at the transcript and the seek bar; tap a
   flag. Tap *Marks (n)* in the player, then a mark.
7. In the Marks list, edit a note, then delete a mark (confirm).
8. Share the transcript to a notes app.
9. With a working LLM endpoint, Summary tab → Summarise.
10. Continue recording the session (mic icon), tap *Mark* once, stop.
11. Delete the session.

**Expected**

- Step 1: the session opens as before; no flags, no ticks, no
  *Marks* button, and *Marks* is disabled in the menu.
- Step 2: *Marked at 00:10* (or so); the note dialog saves `budget`.
- Step 3: each tap vibrates; the control does not redraw (on the Boox
  the screen does not flash) and the notification text gains
  *· n marks*.
- Step 4: the count in the notification goes up at once.
- Step 5: the paused mark has the paused time (the timer did not
  move).
- Step 6: each mark is a flag with its time (and note) above the line
  being spoken then, and a tick on the seek bar at that point; tapping
  a flag or a list row seeks there.
- Step 7: the note changes in the list and the transcript; the deleted
  flag and tick disappear.
- Step 8: each mark is a `[mm:ss] ⚑ Mark: note` line above its line.
- Step 9: the summary gives the noted moments (e.g. `budget`) a
  prominent place.
- Step 10: the new mark sits after the old audio, near the end of the
  seek bar; the notification counted on from the existing marks.
- Step 11: the session and its marks are gone.

## 31. Noise cleanup (issue #37)

Run this on a phone and on the **Boox**, in a noisy room (a radio or
a fan next to the phone works). To check the upgrade, install over the
previous version without clearing data first.

**Steps**

1. Open a session recorded before the upgrade: *Session info*.
2. Settings → Recording & transcription → *Noise cleanup*: look at the card, then *Download the
   cleanup model*.
3. Settings → Recording & transcription → *Engine check* → *Check noise cleanup*.
4. Back in Settings, look at the *Noise cleanup* card again.
5. Record screen: turn *Clean up noise* on, *Set as default*, Start.
   Speak for ~30 s over the noise, pause 10 s, resume, speak, Stop.
6. Open the session. Play a few seconds; tap *Cleaned* in the player,
   then *Original*. Look at *Session info*.
7. Continue recording the session (mic icon) for 10 s, stop.
8. Record a second conversation with *Clean up noise* off. Open it,
   menu → *Clean up audio* → *Clean up*. Cancel once half-way, then run
   it again to the end.
9. Menu → *Remove cleaning* → *Remove*.
10. Settings → Recording & transcription → *Noise cleanup* → *Delete the cleanup model*. Open the
    first session and play it; menu → *Clean up audio*.
11. Delete both sessions.

**Expected**

- Step 1: *Noise cleanup: Not cleaned*; nothing else changed.
- Step 2: before the download, *Clean new recordings* is greyed out;
  the download shows progress, then *Cleanup model installed*.
- Step 3: a *Live noise cleanup* card with the cleanup real-time
  factor, the combined factor with the selected engine, and a verdict.
  The Boox is expected to say it may fall behind or is too slow.
- Step 4: the verdict line matches step 3 (a warning when live cleaning
  is not recommended).
- Step 5: the switch shows the same warning when the device is too
  slow; *Noise cleanup on* under the timer while recording and paused;
  the live transcript keeps up (no growing delay after Stop).
- Step 6: playback starts on the cleaned recording, with less
  background noise; switching keeps the position. *Session info* names
  the cleanup model.
- Step 7: the continued part is cleaned too; both versions have the
  same length and the lines still match the audio.
- Step 8: *Cleaning up audio… n%* then *Re-transcribing… n%*; Cancel
  keeps the old transcript and the session uncleaned; the second run
  replaces the transcript and adds the player toggle. Speaker names
  are kept.
- Step 9: the toggle disappears and the original plays; the transcript
  stays.
- Step 10: the cleaned session still plays its cleaned recording;
  *Clean up audio* on the other one asks to download the model in
  Settings.
- Step 11: `adb shell run-as com.convoscribe ls files/recordings` lists
  neither `<id>.wav` nor `<id>.clean.wav`.

## 32. Long sessions (issue #28)

Use a session of 20 minutes or more with a summary and a few questions
from before the upgrade; install over the previous version without
clearing data. A smaller budget makes the same session "long" without
recording for an hour.

**Steps**

1. Open the session, Ask tab: look at the old answers.
2. Settings → AI & summaries → Advanced → *Max transcript characters* `2000`, then go back.
3. Summary tab → Regenerate. Watch the line next to Stop.
4. Regenerate again and tap Stop while it says *Summarising part 2 of
   …*.
5. Regenerate a third time, and turn the LLM server off (or the phone's
   Wi-Fi) half-way through the parts.
6. Ask tab: ask about something said only in the middle of the
   session. Then ask a follow-up such as "Who said that?".
7. Close and reopen the session, Ask tab.
8. Settings: set *Max transcript characters* back to `24000`. Ask a
   question in a short session (under 10 minutes).

**Expected**

- Step 1: the old answers show no *Based on …* line.
- Step 3: *Summarising part 1 of N…* up to *part N of N*, maybe
  *Combining the parts…*, then *Writing the summary…* and the summary
  streams in. It covers the beginning, the middle and the end of the
  conversation, with the selected template's layout.
- Step 4: the previous summary is still shown; nothing half-done
  replaces it.
- Step 5: an error banner with Retry; the previous summary stays.
- Step 6: the answer uses the middle of the conversation (not "not in
  the transcript"), with timestamps from there, and has a line *Based
  on X of Y minutes, the parts most relevant to the question*. The
  follow-up is answered about the same moment.
- Step 7: each answer from step 6 still shows its *Based on …* line.
- Step 8: a single summary call and answers with no *Based on …* line,
  as before the upgrade.

## 33. Notes from marks (issue #48)

Needs a working LLM endpoint and *Identify speakers* on **Auto**.
Install over the previous version without clearing data.

**Steps**

1. Open a session with marks recorded before the upgrade, Summary tab.
2. Record about two minutes with two people. Mark once with the note
   `budget` while the budget is discussed, and once without a note.
   Stop, and wait for the speakers to be identified.
3. Open the session, Summary tab, without tapping anything.
4. Rename *Speaker 1* (e.g. to `Alice`), back to the Summary tab.
5. Tap *Regenerate notes*; tap Stop while it says *Writing note 1 of 2…*.
6. Tap *Regenerate notes*, leave the session at once, and come back
   after a minute.
7. Tap a mark's time in a card.
8. Open *Marks (n)* in the player, edit the `budget` note, back to the
   Summary tab.
9. Share the transcript.
10. Turn the LLM server (or Wi-Fi) off, tap *Regenerate notes*.
11. Settings → AI & summaries: turn *Write notes for marks automatically*
    off. Record a short session with a mark, stop.
12. Settings → Speakers → *Identify speakers* **While charging**, unplugged:
    turn the automatic notes back on and record a short session with a
    mark. Plug in, close the app, wait for the charging job, reopen.
13. On the Boox (e-ink): step 5 again, watching the screen.

**Expected**

- Step 1: the old marks are listed under *Notes from marks (n)*, each
  *Not written yet*; the old summary is unchanged.
- Step 3: both cards have a full note within a minute or so, using
  speaker names; the `budget` one is about the budget, the other says
  what was being discussed. `adb logcat -s ConvoScribe` shows
  `mark notes written session=<id> notes=2`.
- Step 4: both cards say *Outdated: … Regenerate to update.*
- Step 5: the progress line and Stop show; after Stop nothing is half
  written and the notes not yet rewritten stay as they were.
- Step 6: the notes were written while you were away, with `Alice`.
- Step 7: the Transcript tab opens with the player at the mark.
- Step 8: the edited mark's card is back to *Not written yet*; the
  Marks list shows the start of the other note under its time.
- Step 9: each `⚑ Mark` line is followed by its full note, indented.
- Step 10: an error banner with Retry and Dismiss; the notes stay.
- Step 11: the new session's card says *Not written yet*.
- Step 12: the note is written after the speakers are identified by the
  charging job.
- Step 13: each card changes once, when its note is complete; the
  screen is not redrawn word by word.

## 34. Organise conversations: tags, automatic titles, presets (issue #32)

Needs a working LLM endpoint for steps 6–9. Install over the previous
version without clearing data, with some conversations already
recorded, one of them renamed by hand.

**Steps**

1. Open Home.
2. New recording: *Tags* → type `Acme`, add it, tick it, Done. Record a
   few seconds and stop. Open another old conversation, menu → *Tags…*,
   type `acme` and `Weekly`, Done.
3. Back on Home, tick the `Acme` chip, then also `Weekly`, then untick
   both. Tick `Weekly` and, from a conversation's menu, remove its tag.
4. Search for a word from a tagged conversation and set the tag filter.
5. Settings → Search & organise → Tags: rename `Weekly` to `ACME`; then delete
   `Acme`.
6. Record about a minute about one topic with the title left empty,
   stop, Summary tab → Summarise, and wait.
7. Tap *Undo* on the snackbar. Summarise again.
8. Do step 6 again, leave the session as soon as the summary finishes,
   and come back. Menu → *Restore “Recording …”*.
9. Summarise the conversation renamed by hand before the upgrade, and an
   imported one. Then Settings → AI & summaries: turn *Name conversations
   automatically* off and do step 6 again.
10. On the Record screen set French, 3 speakers, a participant, title
    `Weekly sync {date} {time}`, tag `Acme`, template *Interview*.
    *Save as preset…* → `Weekly`. Leave and come back to the Record
    screen; pick *Preset* → `Weekly`, change the speaker count, then
    pick `Weekly` again. Record and stop.
11. Settings → Search & organise → Presets: edit `Weekly` (rename it, change the
    tags), add a new preset, delete one.
12. Long-press the Quick Settings tile; pick `Weekly`. Stop from the
    notification. Long-press it again while a recording is open.
13. Revoke the microphone permission in system settings, long-press the
    tile and pick `Weekly`.
14. On the Boox (e-ink): steps 1–3 and 10.

**Expected**

- Step 1: the conversation renamed by hand and imported ones keep their
  titles; nothing else looks different; no tag chips yet.
- Step 2: both conversations show `Acme` (one tag, first spelling kept)
  on their cards and under the header; the second also `Weekly`.
- Step 3: the list shows only the `Acme` conversations, then those with
  either tag, then all. A filter that matches nothing shows *No
  conversations with these tags* with *Clear filter*; a tag that is on
  no conversation disappears from the chips.
- Step 4: only conversations with that tag are in the results.
- Step 5: the rename merges the two (one `Acme`-named tag with both
  conversations); after the delete the conversations have no tags and
  are still there.
- Step 6: a few seconds after the summary the title changes to a short
  topic title (at most six words, in the conversation's language) and
  a snackbar *Renamed to “…”* offers *Undo*. `adb logcat -s AutoTitler`
  shows `auto title session=<id>`.
- Step 7: the date title is back and the second summary does not
  rename it.
- Step 8: the title changed while you were away; the menu restores the
  date title.
- Step 9: none of these titles change.
- Step 10: the new conversation is titled `Weekly sync 2026-… …` with
  today's date and time, tagged `Acme`, in French with the Interview
  template. *Preset* shows `Weekly` until an option is changed, then
  *None*.
- Step 11: the list shows the changes; the Record screen's *Preset*
  picker offers the same presets.
- Step 12: the picker lists *Settings defaults* and the presets; picking
  one starts recording at once (notification) with its options. With a
  recording open, the long-press opens the Record screen instead.
- Step 13: the Record screen opens with the preset applied and asks for
  the permission on Start.
- Step 14: chips and dialogs are outlined, black on white, and redraw
  once per change.

## 35. Voice model and analysis step (issue #56)

Install over the previous version without clearing data, with at least
one enrolled known speaker and a recorded conversation of a few minutes
with two or more people.

**Steps**

1. Open an older conversation → menu → *Session info*.
2. Settings → Speakers → Advanced. Check *Voice model* and *Analysis step*.
3. On that conversation, *Re-identify speakers…* → Automatic. Open
   *Session info*.
4. Settings → Speakers → Advanced → *Voice model* → CAM++. Re-identify the same
   conversation before downloading it, then open *Session info*.
5. Tap *Download CAM++*; wait for it to finish. Re-identify again and
   open *Session info*.
6. Set *Analysis step* to 3 s. Re-identify again and open *Session
   info*. Compare the speakers with step 3.
7. Record a short conversation with the enrolled person speaking.
8. Set *Voice model* back to ResNet34 and *Analysis step* to 1 s.
9. On the Boox (e-ink): step 2.

**Expected**

- Step 1: *Speaker identification* shows `unknown`.
- Step 2: ResNet34 and 1 s are selected on an existing install, as on a
  fresh one.
- Step 3: *Speaker identification* reads `ResNet34, 1 s step, took
  mm:ss (… × real time)`. `adb logcat -s ConvoScribe` shows `diarizer
  embedding=emb-wespeaker-resnet34-lm stepS=1.0` and a `diarization
  engine … rtf=…` line.
- Step 4: the section says ResNet34 is used until CAM++ is downloaded
  and offers *Download CAM++ (29.3 MB)*. The run still succeeds and
  Session info says ResNet34; logcat shows `voice model
  emb-wespeaker-campplus-lm not downloaded`.
- Step 5: while downloading the section shows *Downloading CAM++…*,
  then the button goes. Session info says CAM++, with a shorter time
  than step 3.
- Step 6: Session info says `3 s step`, with a shorter time than
  step 5. Speakers may differ slightly at short turns.
- Step 7: the enrolled person is still named (known voices use
  ResNet34 whatever the setting).
- Step 8: the next identification is the same as in step 3.
- Step 9: the choices are outlined, black on white.

## 36. Transcription server (issue #58)

Needs a reachable OpenAI-compatible transcription server, e.g. the
Parakeet server at `http://parakeet-asr.asr:8000/v1` from a device on
the cluster network (or an `https://` ingress in front of it), and a
recorded English conversation of a few minutes with two people.

**Steps**

1. Settings → Recording & transcription → *Transcription on a server*, open
   *Your own server*. Leave the address blank: the
   *Improve recordings on the server* switch is greyed out.
2. Enter `http://parakeet-asr.asr:8000/v1`, leave model blank, tap
   *Test connection*.
3. Enter an address that does not answer (e.g.
   `https://192.0.2.1/v1`), tap *Test connection*, then put the working
   one back.
4. Open the recorded conversation → menu → *Re-transcribe…*. Choose
   *On the transcription server* and confirm.
5. Repeat step 4 and tap *Cancel* on the progress banner while it runs.
6. *Session info* after step 4.
7. Turn on *Improve recordings on the server*. Record a short
   conversation and stop.
8. Edit a line of that conversation, tap *Continue recording*, say a
   few words and stop.
9. Turn on aeroplane mode (or stop the server), record a few seconds
   and stop.
10. With the server reachable again, *Import audio…* a voice note.
11. Turn *Improve recordings on the server* off, record and stop.

**Expected**

- Step 2: a warning under the address says recordings are sent
  unencrypted; the test reports `Connected – 1 model:
  parakeet-tdt-0.6b-v3`. Tapping the chip fills the model.
- Step 3: *Failed: Network error calling …*. Nothing else changes.
- Step 4: the dialog shows *Transcribe: On this device / On the
  transcription server* above the languages; picking the server
  selects English. The banner and notification (*Transcribing on the
  server*) show progress, which stops at 90 % while the server works.
  The transcript is replaced with punctuated, capitalised lines, and
  speakers are identified again, with the names kept. Playback still
  highlights words.
- Step 5: the previous transcript stays; no error.
- Step 6: the engine reads `server`, the model `parakeet-tdt-0.6b-v3`.
- Step 7: after Stop the notification says *Transcribing on the
  server*, then *Identifying speakers*; the transcript ends up
  punctuated and the engine is `server`. Cancel on the banner keeps
  the live transcript and speakers are still identified.
- Step 8: no server pass after Stop (the transcript was edited); the
  edit is kept.
- Step 9: after a short wait the live transcript is kept without an
  error, and speakers are identified. `adb logcat -s ConvoScribe` shows
  `re-transcription failed … (server=true)`.
- Step 10: the import is transcribed on the server (Session info:
  `server`). Stopping the server first falls back to the device engine.
- Step 11: no server pass; the engine is `cpu` or `npu`.

## 37. Ask across sessions (issue #49)

Run this on a phone and on the **Boox**, with a language model endpoint
set up in Settings. You need several sessions: a fact said in only one
**older** session (e.g. a name or a project), a French and an English
session, a renamed speaker (e.g. *Élodie*), a tagged session and a
session with a saved summary. To check the upgrade, install this build
**over** v0.13.0 with those sessions recorded, without clearing data.

**Steps**

1. On Home, tap **Ask** in the bottom bar. Go back to Recordings, open
   Search and tap the speech-bubble icon there.
2. Ask about the fact said only in the older session.
3. Tap each citation chip under the answer.
4. Ask a follow-up that does not repeat the topic (*Who said that?*).
5. Choose *Français* in the language chip and ask a question; then set
   it back and choose the renamed speaker in the person chip, then a
   tag, then *Last 7 days*.
6. Ask something none of the sessions talks about.
7. Ask a question and tap Stop while the answer streams; then turn
   Wi-Fi off, ask again, turn it back on and tap *Retry*.
8. Delete a session that an answer cites, and come back to the screen.
9. Leave the screen and come back; then menu → *Clear history*.
10. On the Boox, ask a question that gets a long answer and watch the
    screen; do the same on a session's Ask tab.

**Expected**

- Step 1: *Ask across sessions* opens, with the filter chips at the top
  and an empty state explaining it.
- Step 2: the answer states the fact, cites the older session as
  *(Title, yyyy-mm-dd, mm:ss)* in the text, and shows a chip
  *Title · yyyy-mm-dd · mm:ss* for it. Under the answer: *Based on N
  excerpts from M sessions*.
- Step 3: the session opens on the Transcript tab, scrolled to the cited
  line, with the player cued there and **not playing**.
- Step 4: the answer still knows what the previous question was about.
- Step 5: only sessions passing the filters are used (the citations show
  it); with a person chosen, lines by that person are preferred.
- Step 6: the answer says it is not in the conversations it was given;
  no invented facts.
- Step 7: Stop keeps the question and saves no answer; without network
  an error banner shows *Retry*, which answers with the filters the
  question was asked with.
- Step 8: the answer is still there; its chip for the deleted session
  reads *Session deleted · …* and cannot be tapped.
- Step 9: the questions and answers are still there after coming back;
  *Clear history* asks first, then empties the screen. Sessions and the
  session Ask tabs are untouched.
- Step 10: the answer appears in steps about once a second rather than
  word by word, on both screens; the phone still streams word by word.
- After the upgrade from v0.13.0, existing sessions are found and the
  history starts empty.

## 38. Semantic search (issues #61, #63)

Run this on the **Boox** (CPU only) and on a phone, with a language
model endpoint set up and the sessions from test 37. One **older**
session should say a fact in words a question would not use (e.g. *the
budget is capped at ten thousand euros*), and a French session should
hold a fact you will ask about in English. Install this build over the
previous one without clearing data.

**Steps**

1. Open Ask across sessions and ask *How much money can we spend?*
   Note the answer.
2. Settings → Search & organise: download the model. Watch the section
   while it downloads, and after.
3. Engine check → *Check semantic search*. Note the numbers.
4. Unplug, then plug in the charger with the screen off for ten
   minutes. Open Settings → Search & organise.
5. Open Ask across sessions and ask the question from step 1 again.
   Then ask in English about the fact said in French.
6. Edit a line of an indexed session (Transcript tab) so it states a
   new fact in other words. Charge again for a few minutes and ask
   about it.
7. Record a short new session and open Ask across sessions before
   charging.
8. On battery, open that session's menu → *Index for semantic search*.
   Open the menu again while it runs, and once it is done.
9. Record two more short sessions. Settings → Search & organise → **Index
   now**, on battery. Leave Settings and come back after a minute.
10. *Index sessions* → **Any time**. Record a short session, close the
    app and wait a few minutes on battery
    (`adb shell dumpsys jobscheduler | grep -A5 com.convoscribe` shows
    the job's constraints). Switch back to **While charging**.
11. Search (issue #63): with every session indexed, search *money we
    can spend* (no word of the older session's fact). Then search the
    English question about the French fact. Then search a two-word
    query that is said word for word in one session and paraphrased in
    another (e.g. *budget cap*). Then set the language filter to
    exclude the paraphrasing session and search again.
12. Tap a result marked *Matched by meaning*.
13. Settings → Search & organise → *Delete the semantic search model*,
    then ask the question from step 1 again and repeat the searches
    from step 11.

**Expected**

- Step 1: without the model, the older session is missed, or found
  only if a word matches; the answer has no *matched by meaning*.
- Step 2: a progress row, then *Index sessions* (**While charging**
  selected), *0 of N sessions indexed. Indexing runs while the device
  is charging.*, **Index now** and a delete button. The help text
  names the model's size and the Gemma licence line shows.
- Step 3: *Load the model*, *Index one passage*, *Read one question*,
  *App memory before* and *App memory at its peak* show; no error. On
  the Boox, note the numbers in the issue: one question should take
  well under a second, and the peak memory should not make the app
  close.
- Step 4: the count goes up (all sessions after enough charging). The
  phone stays responsive, and nothing runs while recording.
- Step 5: the older session's fact is cited, and the answer reads
  *Based on N excerpts from M sessions · matched by meaning*. The
  English question cites the French session.
- Step 6: after charging, the new wording is found.
- Step 7: a line under the filters says *1 session is not indexed for
  semantic search yet…*; questions still work, by words for that
  session.
- Step 8: the entry reads *Indexing for semantic search…* (disabled)
  while it runs, then disappears; Ask across sessions no longer counts
  the session as not indexed. During a recording or speaker
  identification, a message says the app is busy instead.
- Step 9: the count reaches the total without charging; **Index now**
  then disappears.
- Step 10: the job waits for *battery not low* rather than charging, and
  the session is indexed on battery. The Settings and Ask across texts
  say indexing runs whenever the battery is not low; switching back
  restores the charging wording and constraint.
- Step 11: the older session and the French session are listed, their
  lines marked *Matched by meaning* with nothing highlighted. Word
  results appear at once and the meaning results join them shortly
  after (on the first search the model loads first, which takes longer).
  For the two-word query, the session saying it word for word comes
  first with its words highlighted, and the paraphrasing session
  follows. With the language filter, the excluded session is not listed.
- Step 12: the transcript opens at the start of the passage that matched
  (the first line of the excerpt shown), with the player cued there.
- Step 13: the section offers the download again, the count disappears,
  and the answer is word-based as in step 1, without *matched by
  meaning*. The searches find only what shares their words, as before
  this build; nothing is marked *Matched by meaning*.

## 39. Back up and restore (issue #25)

Run this on a phone with at least three sessions: one diarized with a
renamed speaker, a summary, a question, a mark with a note and a tag;
one cleaned (noise cleanup); one imported. Have a known voice, a user
summary template (set as the default) and a preset. Set an LLM API key.
Install this build over the previous one without clearing data: the
sessions must still be there (database v16).

**Steps**

1. Settings → Backup & restore → **Back up sessions…**, save to Downloads. Leave
   the app while it runs (pull down the notification).
2. Copy the file to a computer: `adb pull /sdcard/Download/convoscribe-backup-*.zip`.
   `unzip -l` it, and `unzip -p … backup.json | grep -i sk-` (use part
   of your API key).
3. Start a backup again and tap **Cancel** in the notification.
4. Uninstall the app, reinstall this build and go through setup.
   Settings → Backup & restore → **Restore from backup…**, pick the file, leave
   *Also restore settings* ticked, **Restore**.
5. Open each restored session: play it, read the transcript and its
   speakers, the Summary and Ask tabs, the marks, the tags. Check
   Settings (LLM URL and model, default template), Settings → Speakers
   → known voices, and Presets.
6. Restore the same file again.
7. Start a restore and **Cancel** it halfway (on a backup with several
   long sessions). Then restore again.
8. Try to restore a file that is not a backup (any other zip or a
   photo).
9. Start a recording, then open Settings → Backup & restore → **Back up sessions…**.

**Expected**

- Step 1: a notification *Backing up sessions* with a percentage and
  Cancel, then *Backup saved — N sessions saved.*; Settings shows the
  same. A session still recording is not counted.
- Step 2: `backup.json` first, then `sessions/<uuid>.json` each
  followed by its `recordings/<sha256>.wav` (two for the cleaned
  session). No API key appears anywhere.
- Step 3: the notification goes away with no result, and no partial
  file is left in Downloads.
- Step 4: *Restoring sessions* with progress, then *Restore complete —
  N sessions restored.*
- Step 5: every session is as it was, including word-level highlight
  during playback, speaker names and colours, the cleaned recording, and
  the session's template. Settings, known voices, template and preset
  are back; the API key is empty and must be typed again. Sessions
  waiting for speakers get them from the charging job.
- Step 6: *0 sessions restored. N were already on this device.*;
  nothing is duplicated.
- Step 7: the cancelled restore leaves only complete sessions (each
  plays and has its transcript); restoring again adds the rest.
- Step 8: *Restore failed — This file is not a ConvoScribe backup.*;
  nothing changes.
- Step 9: a message asks to wait for the recording to finish; no file
  picker opens.

## 40. Sync: upload to the sync server (issue #68)

Run the server from `server/` (`docker compose up -d`, `pnpm dev`, see
`server/README.md`) or use a deployed one. Use a phone with at least
three sessions, one of them cleaned, and an LLM API key set. Install this
build over the previous one without clearing data (database v17).

**Steps**

1. Settings → *Server & sync*: enter the server address and API key, then turn
   on **Sync sessions**. Read the dialog, tap **Upload**.
2. Wait, or tap **Sync now**. On the server:
   `curl -H "Authorization: Bearer $KEY" $URL/api/sync/v1/changes`.
3. Rename a session and add a mark. Wait about a minute, or **Sync now**,
   then list the changes again.
4. Start a recording. Tap **Sync now** in Settings while it runs, then
   stop it after a minute.
5. Turn on airplane mode, rename a session and tap **Sync now**. Turn
   airplane mode off.
6. Record a session of about 10 minutes. While its recording uploads
   (watch the server log for `PUT …/parts/`), turn on airplane mode for
   a few seconds, then off.
7. Delete a synced session.
8. Change the API key to a wrong one and tap **Sync now**; put the right
   one back.
9. Turn **Sync sessions** off.
10. On the server, search the stored manifests for your LLM API key
    (`mc cat` / `aws s3 cp` each `docs/…json.gz` through `gunzip`).

**Expected**

- Step 1: the dialog names the server and says recordings and transcripts
  are uploaded. Nothing is uploaded if you cancel.
- Step 2: one change per session, `revision` 1; Settings shows *Last
  synced …* and no sessions waiting.
- Step 3: that session appears again with `revision` 2; the recording is
  not uploaded again (no `parts` requests in the server log).
- Step 4: nothing is uploaded while recording, and the recording is not
  disturbed. Shortly after Stop, the new session is uploaded (once its
  speakers are identified, if that runs straight away).
- Step 5: *Last sync failed: Network error …*; the rename stays on the
  phone. Once online, the next run uploads it and the error goes.
- Step 6: the upload carries on from the part it reached; the server
  never logs `400 hash_mismatch`, and the session's change shows up.
- Step 7: the change feed lists it with `deleted: true`.
- Step 8: *Last sync failed: HTTP 401 … (check the sync API key)*; local
  sessions are untouched.
- Step 9: Sync now and the status disappear; nothing more is uploaded.
- Step 10: no API key is found.

## 41. Sync: two devices (issue #69)

Use two devices, A (a phone) and B (the Boox), both on this build
(database v18) and both set up for the same sync server as in section 40.
A has a session with a cleaned recording, identified speakers, a summary,
a mark and a tag. B starts with no sessions of its own, or a few.

**Steps**

1. On A tap **Sync now**. On B, on Wi-Fi, open the app (or tap **Sync
   now**).
2. On B open A's session: play it, search for a word in it, and ask a
   question about it.
3. Put B on mobile data only, with *Download recordings on mobile data*
   off. On A record a new short session and sync. On B tap **Sync now**,
   open that session, then turn on *Download recordings on mobile data*.
4. On B rename the session, edit a line, rename a speaker and write a new
   summary. Sync B, then A.
5. Merge, longer recording wins: on both devices go offline. On A continue a
   synced session's recording for a minute; on B rename the same
   session. Bring B online and sync, then A, then B again.
6. Merge, most recent wins: offline on both, rename the same session
   on B, then a minute later differently on A. Sync A, then B.
7. On B delete a session. Sync B, then A.
8. Delete against a longer recording: offline on both; on A continue a
   synced session's recording, on B delete it. Sync A, then B.
9. On B choose *Remove from this device* on a session, confirm, and sync
   B twice. Then tap the greyed row (or *Download* in its menu).
10. On B, while a long recording downloads (watch `GET /blobs/…` in the
    server log), turn on airplane mode for a few seconds, then off.
11. Stop the server. On both devices record, edit and delete sessions,
    and tap **Sync now**. Start the server again and sync both.

**Expected**

- Step 1: A's session appears on B with its title, transcript, speakers,
  summary, mark and tag, and plays, cleaned or not, once its recording
  has arrived.
- Step 2: playback, search and Ask work as for a session recorded on B.
- Step 3: the session opens with its transcript and *Audio downloading*
  instead of the player; Re-identify speakers and Re-transcribe are
  disabled, and Settings counts it as waiting to download. Once mobile
  data is allowed, the recording arrives and the player appears.
- Step 4: A shows every change from B.
- Step 5: both devices end with A's longer recording and its transcript,
  under B's new title.
- Step 6: both devices show A's later title.
- Step 7: the session disappears from A.
- Step 8: the session stays on both devices with A's longer recording.
- Step 9: the delete dialog for a synced session says it deletes on
  every device; the remove dialog says it stays on the server. After
  removing, the session shows greyed with *On server*, is not downloaded
  again by later syncs, and is untouched on A and on the server.
  *Download* brings it back complete.
- Step 10: the download carries on from where it stopped; the session
  never shows half a transcript or a broken recording.
- Step 11: everything local works as usual while the server is down,
  with *Last sync failed* in Settings. Once it is back, both devices
  settle on the same sessions.

## 42. Sync: known voices, presets, templates and vectors (issue #70)

Use devices A and B as in section 41, both on this build (database v19)
and a server from `server-v0.4.0`. A has a known voice with a few
samples, a summary template of your own, a preset that uses that template
and a tag, and the semantic search model with its index up to date.
Install the semantic search model on B too.

**Steps**

1. On A tap **Sync now**, then on B.
2. On B look at Settings → Speakers → Known speakers, the summary templates and the
   presets. Start a recording from the preset and stop it.
3. On B search semantically for something in one of A's sessions, before
   B's charging job has run.
4. On B edit the template's body and the preset's title pattern, and
   delete one known voice. Sync B, then A.
5. Offline on both, edit the template on A, then a minute later
   differently on B. Sync A, then B, then A.
6. On B delete the preset. Sync B, then A.
7. Restore a backup of A onto a new install C, then turn on sync on C.
8. On A edit a line of a synced session, let the index catch up (or use
   *Index now*), and sync A, then B.
9. Point B at a server older than `server-v0.4.0`, add a template and
   record a session, and tap **Sync now**.

**Expected**

- Step 2: B has A's voice samples, template and preset. The preset picks
  A's template, its tag and its options, and identifies the known voice
  in the recording.
- Step 3: the search finds it straight away. Settings → Search & organise
  counts A's sessions as indexed, and `adb logcat -s ConvoScribe` shows
  no `semantic index: session=…` lines for them.
- Step 4: A shows the edits, and the voice is gone from A.
- Step 5: both devices end with B's later edit.
- Step 6: the preset disappears from A.
- Step 7: C shows each voice sample, template and preset once, not
  twice.
- Step 8: B shows the edited line and is not indexing that session
  again.
- Step 9: the session uploads and *Last sync* updates without an error;
  the template stays on B only.

## 43. Action items (issue #31)

Use a session of a few minutes where people agree on two or three
things to do, one with a day ("by Friday"), with its speakers named
(say Alice and Bob), and a working LLM endpoint. Use the Meeting
template. A second device set up for sync as in section 41 is needed
for step 10.

**Steps**

1. On the Summary tab tap **Summarise** and watch the text stream in.
2. Tick the first action item. Edit the second: change its text, set
   its owner to someone else and pick a due date. Delete the third and
   confirm.
3. Tap the time on an item.
4. On an item's menu tap **Share**, then **Add to calendar**, for an
   item with a due date and one without.
5. Tap **Regenerate**.
6. Switch the template to *Brief* and Regenerate, then back to
   *Meeting* and Regenerate.
7. Summarise a second session with action items. On Home tap
   **Actions** in the bottom bar; switch between *By session* and *By owner*.
8. In *Open actions* tick an item, then tap another one.
9. Delete the second session from Home and open *Open actions* again.
10. Sync the first session to the second device and open its Summary
    tab there; tick an item there and sync both ways.
11. Disable the calendar app (or use a device without one) and tap
    **Add to calendar**.

**Expected**

- Step 1: no `` ```json `` block or JSON ever shows, while streaming or
  after. *Action items (n)* lists the items under the summary, with the
  owners spelled as the speakers are, the due date the summary
  mentioned (as a date, e.g. *Due 7 Nov 2026* for "Friday") and a time.
  Copy copies the summary without the JSON.
- Step 2: the ticked item is struck through and the count drops; the
  edit shows at once; the deleted item is gone.
- Step 3: the Transcript tab opens and playback is placed at that time.
- Step 4: Share opens the share sheet with the text, owner, due date and
  session; the calendar app opens a new event titled with the item, an
  all-day event on its due date (no date chosen when it has none), with
  the rest in its description.
- Step 5: the ticked, edited and deleted items stay as you left them;
  nothing appears twice; the deleted one does not come back.
- Step 6: *Brief* keeps only the items you ticked or edited; back on
  *Meeting* the model's items return, still without duplicates.
- Step 7: items are grouped under each session (newest first, with its
  date), or under each owner (alphabetical, *No owner* last, each row
  naming its session).
- Step 8: the ticked item leaves the list; tapping the other opens its
  session at that moment (the Summary tab when it has no time).
- Step 9: that session's items are gone from *Open actions*.
- Step 10: the second device shows the same items in the same state,
  and the tick made there reaches the first.
- Step 11: a message says no calendar app can add the event; nothing
  crashes.

## 44. Sync server web app (issue #80)

Use a sync server from this release with at least one device synced to
it (section 40), including a session with a summary, action items and a
mark, and one with a cleaned recording. For step 8, a session of an hour
or more (over 1 GB of audio) synced to it. Steps 1 to 3 need the
production deployment behind authz-proxy; the rest work in either mode.

**Steps**

1. Behind authz-proxy, open `https://<sync server>/` in a browser signed
   out of the proxy.
2. Sign in through the proxy.
3. Behind authz-proxy, sign in as a second user who has synced too.
4. In `api-key` mode, open the server's address, enter a wrong key, then
   `SYNC_API_KEY`.
5. On a laptop, pick a tag in the sidebar, then a *From* and *To* range
   covering a few days, and tap *Apply*. Tap *Clear*. With more than 50
   sessions, tap *Older sessions* and then *Newest*.
6. Open the session with a summary. Tap a sentence, then an action item's
   time (*Actions* tab), then a mark's time (*Marks* tab) and a mark on
   the player's timeline. Let it play; press space, the arrow keys, *10*,
   *30* and the speed button. Scroll the transcript with the mouse wheel,
   then tap *Back to current line*.
7. From *Download*, get the recording, the cleaned recording, the
   transcript (Markdown) and the subtitles (SRT and WebVTT). Open the SRT next to the recording in a video
   player (VLC: *Subtitle → Add subtitle file*).
8. Open the long session, seek near its end, and download its recording.
9. From another site, submit a form to the sign-out route: on any other
   origin, run in the browser console
   `f=document.createElement('form');f.method='post';f.action='https://<sync server>/api/web/v1/sign-out';document.body.append(f);f.submit()`.
10. On a device, tap *Sync now* and check it still syncs; rename a
    session there, sync, and reload its page in the browser.
11. Tap *Sign out* (`api-key` mode), then open the library address.

**Expected**

- Step 1: the proxy's sign-in page, not the server's.
- Step 2: the library shows your sessions. If it shows the server's
  sign-in page instead, the proxy does not pass `X-Auth-Request-JWT`:
  set `AUTHZ_PROXY_DEBUG=1` on the server and check its log (server
  README, *Deployment*).
- Step 3: only that user's sessions; a session address of the first user
  is *404*.
- Step 4: the wrong key shows *That key is not this server's*; the right
  one opens the library. Sessions synced before this release are there
  too (the server log says how many it indexed at start).
- Step 5: sessions are grouped under *Today*, *Yesterday*, weekdays and
  dates, each with a preview, speakers, open actions and length; the tag
  is highlighted in the sidebar; the list narrows to that tag and those
  days (in your browser's time zone); *Clear* lists everything again;
  paging never repeats or skips a session.
- Step 6: playback starts at each time; the sentence being played is
  highlighted and kept in view until you scroll, then *Back to current
  line* returns to it; space pauses and resumes, the arrows step 5 s, *10*
  and *30* skip, the speed goes 1×, 1.25×, 1.5×, 2×, 0.75×. Summary,
  action items (done ones struck through), marks with their notes and
  questions match the app.
- Step 7: files named after the session; the subtitles follow the speech,
  labelled with the speakers.
- Step 8: it plays from near the end straight away, and the download
  completes; the server's memory stays flat (`kubectl top pod`).
- Step 9: the server answers *403* and you stay signed in.
- Step 10: the device syncs as before; the page shows the new title.
- Step 11: the sign-in page, in both cases.
- Steps 4 to 8 also on a tablet in landscape and portrait: below 1200 px
  the sidebar folds into a top bar and the tag filter moves next to the
  dates; below 900 px the notes panel sits above the transcript.

## 45. Trash, restore and clean-up (issue #81)

Use a sync server from this release with two devices synced to it
(section 41), *A* and *B*, both with sync on, and a browser signed in to
its web app (section 44). Start the server with `CLEANUP=dry-run` for
step 9, and have `psql` access to its database.

**Steps**

1. On *A*, open the delete confirmation of a synced session and read it.
   Delete it, then *Sync now* on *A* and on *B*.
2. In the browser, open *Trash*.
3. Tap *Restore* on that session. *Sync now* on *A* and *B*, and open it on
   both.
4. In the browser, open another session, leave the page open, rename that
   session on *A* and *Sync now* on *A*. Back in the browser, tap
   *Delete* and confirm.
5. Reload the page, tap *Delete* and confirm. *Sync now* on *A* and *B*.
6. Put *B* in airplane mode, delete a session on *B*, restore the same
   session from the browser's trash, then turn airplane mode off and tap
   *Sync now* on *B*.
7. In *Trash*, tap *Empty trash* and confirm, then try the restore address
   of an emptied session:
   `curl -X POST -H 'Origin: https://<sync server>' -H 'Authorization: Bearer <key>' https://<sync server>/api/web/v1/sessions/<syncId>/restore`.
8. From another site, in the browser console on any other origin, run
   `fetch('https://<sync server>/api/web/v1/trash',{method:'DELETE',credentials:'include'})`.
9. Wait for the first clean-up (a few minutes after the server starts),
   then run
   `select started_at, dry_run, report, error from cleanup_runs order by started_at desc;`
   and compare the report with a listing of the bucket
   (`aws s3 ls --recursive s3://<bucket>/users/ --summarize`).
10. Restart the server with `CLEANUP=on`, wait for the next run (or a day
    after the dry run), check `cleanup_runs` again, and list the bucket.
11. Open a session on a device, *Sync now*, and play it.

**Expected**

- Step 1: the confirmation says the server keeps the session in its trash
  for 30 days; it leaves *A*, then *B*.
- Step 2: the session is listed with when it was deleted and when it goes
  for good (30 days later); the sidebar's *Trash* shows the count, and
  *All sessions* no longer lists it.
- Step 3: it leaves the trash and is back in the library; both devices
  download it again, transcript first, then the recording, which plays.
- Step 4: the dialog says the session changed on a device since the page
  loaded; nothing is deleted.
- Step 5: the library opens without it, it is in *Trash*, and it leaves
  both devices.
- Step 6: *B*'s delete arrives after the restore and wins (a delete wins
  over the version it deleted): the session goes back to the trash and
  leaves *A*. Restoring it again brings it back for good.
- Step 7: *Trash* says it is empty; the restore answers *404*
  `not_in_trash`.
- Step 8: the server answers *403*; the trash is unchanged.
- Step 9: a dry run with a report of sessions purged, recordings,
  manifests and uploads; the bucket still holds everything. Nothing newer
  than 7 days is counted.
- Step 10: a run with `dry_run` false; the bucket shrinks by about what
  the report says. Live and trashed sessions are untouched.
- Step 11: syncing and playback work as before.

## 46. Admin users, status, clean-up and quotas (issue #82)

Use a sync server from this release behind authz-proxy, with two users: an
admin holding one of `ADMIN_ROLES`, and *U*, who is not an admin and has a
device syncing with at least one session and a recording. Sign in to the web
app as each, in separate browser profiles. Have one more finished session on
*U*'s device, not yet synced.

**Steps**

1. As *U*, look at the sidebar, then open `/admin/users` and `/admin/status`.
   Run `curl -i -H 'Authorization: Bearer <U's key>' https://<sync server>/api/web/v1/admin/status`.
2. As the admin, open *Users*.
3. Open *Status*.
4. Tap *Preview*, then wait for it to finish. List the bucket before and after
   (`aws s3 ls --recursive s3://<bucket>/users/ --summarize`).
5. Tap *Run clean-up* and confirm. While it goes, reload the page.
6. On *Users*, set *U*'s quota to a value below what *U* stores, for example
   `0.001` GB, and *Save*.
7. On *U*'s device, *Sync now* with the unsynced session. Open Settings → *Server & sync*.
8. On the same device, rename a session already synced, delete another, and
   *Sync now*.
9. On *Users*, empty *U*'s quota and *Save*. On the device, *Sync now*.
10. Stop S3 (or point the server at a wrong endpoint) and reload *Status*.
    Bring it back.
11. Stop Postgres and reload *Status*. Bring it back, and reload.

**Expected**

- Step 1: no *Admin* section; both pages answer *404*; `curl` answers *403*.
- Step 2: both users, with their sessions, trash, stored bytes and last
  activity. No title, tag, transcript or recording of *U*'s appears.
- Step 3: Postgres and S3 reachable; live, in the trash, unreferenced and in
  unfinished uploads add up to the total, which is near what the bucket holds
  (earlier versions of manifests are not counted). Clean-up shows its daily
  mode and when it last ran.
- Step 4: *Last preview* shows what a run would remove; the bucket is unchanged.
- Step 5: *Clean-up going…* while it runs, and a second start is not offered;
  *Last run* then shows when it ran and what it removed.
- Step 6: *U*'s row says *Quota reached*.
- Step 7: the session stays waiting; the error says `HTTP 507` and that the
  storage quota on the server is reached. Other sessions still sync.
- Step 8: the rename and the delete reach the server and other devices.
- Step 9: the waiting session uploads, and the error clears.
- Step 10: S3 *Unreachable*, the rest of the page still there; no endpoint,
  credential or error text on the page. The server's log says why.
- Step 11: Postgres *Unreachable*, with the stored figures and clean-up marked
  not available and the page otherwise working; no error text. After it is
  back, everything is reachable again.

## 47. Search in the server web app (issue #83)

Use a sync server from this release with sessions synced by a device from
**before** this release, without syncing again: one in French with accented
words (e.g. *réunion*), one with a recording and a transcript long enough to
scroll, one with two summaries, and a renamed speaker (e.g. *Élodie*). For
step 7 a second user on the same server, signed in with a separate browser
profile, and for step 8 the longest session you have.

**Steps**

1. Start the server on this release, wait for `session index: indexed …` in
   its log, and sign in. Don't let a device sync.
2. In the sidebar's search field type `reunion`, then `RÉUNION`, then `reun`.
3. Search for the speaker without accents (`elodie`), a word of a session's
   title, a word only in the latest summary, and one only in the older summary.
4. Search for two words said in the same line, then two never in the same line,
   title, summary or speaker name.
5. Open a transcript line from the results, then press play.
6. Go back and open each summary result.
7. As the second user, search for a word only the first user's sessions hold.
8. Search for a word near the end of the longest session and open it.
9. Delete a session that matched and search again; restore it from the trash
   and search again.
10. On a device, rename a session and edit a line, sync, and search for the new
    words and the old ones.
11. At a width under 1200 px, tap the search button in the top bar and search.
12. Search for a word on many lines (e.g. `the`).

**Expected**

- Step 1: the log counts the older sessions, and the bucket is unchanged.
- Step 2: all three find the French session; the matched word is marked, and
  each line shows its time and speaker. Sessions are newest first.
- Step 3: each finds its session, showing *Speakers*, the title, *Summary* or
  *Earlier summary* with the match marked.
- Step 4: the first finds the line; the second says *Nothing found*.
- Step 5: the session opens scrolled to that line, which is highlighted; the
  player shows its time and is **not playing**. Play starts from there.
- Step 6: the *Summary* tab is open; for an older summary, *Earlier summaries*
  is unfolded too. Nothing plays.
- Step 7: *Nothing found*.
- Step 8: the session is found and opens at the line.
- Step 9: gone from results while in the trash, found again once restored.
- Step 10: found by the new words, no longer by the old ones.
- Step 11: the search page opens with its own field, and fits the width.
- Step 12: three lines per session, *Show N more lines* for up to 50 in all, and
  a count of any beyond that.

## 48. Editing a session in the server web app (issue #84)

Use a sync server from this release and two devices signed in to it, A and B,
both synced, with a session that has a recording, two named speakers, a mark
with a written full note, a tag and two action items. Open it in a browser. For
step 9 you need a session pushed by a newer app, or one with `schema` raised in
a test manifest.

**Steps**

1. Rename the session with spaces around the new title, and with a title over
   100 characters.
2. Add a tag twice in different case, add one with two spaces inside, remove one.
3. Rename a speaker. Open the *Marks* tab.
4. Choose *Edit text*, tap a line whose words you can hear, change one word and
   add spaces at both ends, and press Ctrl/Cmd+Enter. Choose *Done editing*.
5. In the *Actions* tab tick both items quickly, one after the other. Edit one's
   text, clear its owner and set a due date. Delete the other.
6. Sync A and B, then open the session on each. Play the edited line.
7. Sync A and B again, and check the server's change feed or the session's
   revision.
8. Open the session in two browser tabs. Rename it in the first, then try to
   rename it in the second. Do the same with a rename on A, synced, in place of
   the first tab. Choose *Reload*.
9. Open the session from a newer app.
10. Rename the session on A without syncing, edit it on the web, then sync A.
11. Delete a session straight after editing it, then restore it.

**Pass**

- Step 1: the title is trimmed, and a long one stops at 100 characters.
- Step 2: the repeat isn't added, the inner spaces collapse to one, and the
  library's tag filter follows.
- Step 3: every line of that speaker shows the new name, and the full note says
  it was written before the transcript changed.
- Step 4: the line shows the cleaned text, with nothing lost around it.
- Step 5: both ticks stay, with no prompt to reload. The deleted item goes, and
  the tab's count follows.
- Step 6: both devices show every edit; the line is marked *edited*, and playback
  still highlights the unchanged words at the right time. The deleted item doesn't
  come back after a new summary.
- Step 7: the revision didn't change: no device pushed the edit back.
- Step 8: the second edit is refused, a banner asks you to reload, and what you
  typed is still in the field. After reloading the page shows the other change,
  which wasn't overwritten.
- Step 9: the session shows, says it can't be edited here, and has no edit controls.
- Step 10: both changes survive when they touch different parts of the session
  (#90), and every device and the web end on the same version. With an app older
  than that, the conflict rule applies to the whole session: with equal recordings
  the later change wins.
- Step 11: *Delete* works without a prompt to reload, and the restored session
  has the edits.

## 49. Merging a session changed in two places (issue #90)

Two devices A and B on one sync server, both with the same synced session, with
a recording, several lines of more than one word, a tag and a summary with action
items. Go offline on the device being edited unless a step says otherwise.

**Steps**

1. On A rename the session. On the web correct a line. Sync A.
2. Offline on both: on A rename the session and add a tag; on B correct a line,
   remove the other tag and rename a speaker. Sync A, then B, then A. Repeat with
   other edits, syncing B first.
3. Offline on both: on A tick one action item and delete another; on B edit both.
   Sync both twice.
4. Offline on both: add a mark and ask a question on each. Sync both twice.
5. Offline on both: rename the session on B, then a minute later differently on A.
   Sync B, then A, then B.
6. Offline on both: on A split a line; on B correct a different line, and correct
   the line A split. Sync both twice, with `adb logcat -s ConvoScribe` running on B.
7. Offline on both: on A re-transcribe the session or continue its recording; on
   B rename it, add a tag and correct a line. Sync both twice.
8. Offline on both: write a new summary on each. Sync both twice.
9. Leave B offline for more than 7 days while A edits the session and the server's
   clean-up runs, with B holding its own edit to a different part. Bring B online.
10. Offline on both: on A delete the session; on B rename it. Sync A, then B.
11. Install an app older than #90 on B. Rename the session on A and sync, correct a
    line on B without syncing, then sync B.

**Pass**

- Steps 1 to 4: every change is on both devices and on the web, with nothing
  duplicated, and the deleted item stays deleted.
- Step 5: both show A's later title.
- Step 6: both have A's split lines and B's correction to the other line. B's
  correction to the split line is gone, and the log says `edits lost` with its times.
- Step 7: both have A's recording and transcript, with B's title and tag. B's
  corrected line is gone, and the log says so.
- Step 8: each device shows one summary, the later one, and no action item twice.
- Step 9: B's edit and A's edits are all there.
- Step 10: the session is gone from both. A delete still beats an edit.
- Step 11: the session syncs, by the old rule: with equal recordings, the later
  change replaces the whole session.

## 50. Language model and transcription through the sync server (issue #93)

A sync server from this release, reachable from outside the cluster, with
`LLM_UPSTREAM_URL`, `LLM_MODEL`, `ASR_UPSTREAM_URL` and `ASR_MODEL` set (keys too
if the upstreams need them), and the device's sync key. A recording of at least
2 hours, and a session with a transcript. Give the device mobile data or a
network outside the cluster, so it can't reach the upstreams directly.

**Steps**

1. `curl -H "Authorization: Bearer <key>" https://<sync server>/api/sync/v1/config`,
   then the same without the header.
2. Settings → AI & summaries → *Language model*: base URL `https://<sync server>/api/ai/v1/llm`, the
   sync key as the API key, the server's model. Tap *Test connection*.
3. In the session, Summary tab → *Summarise*. While it streams, tap *Stop
   generating*, then summarise again to the end.
4. Settings → Recording & transcription → *Transcription on a server* → *Your own
   server*: address `https://<sync server>/api/ai/v1/asr`,
   the sync key, the server's model. Tap *Test connection*.
5. Open the 2-hour recording → menu → *Re-transcribe…* → *On the transcription
   server*. Watch the server's memory while it runs (`kubectl top pod`).
6. In both Settings sections, change the key to a wrong one and tap *Test
   connection*. Put the right key back.
7. Set `LLM_UPSTREAM_KEY` on the server to a wrong key (or stop the language
   model upstream), restart the server, and summarise again.
8. Remove `ASR_UPSTREAM_URL` from the server, restart it, repeat step 1 and tap
   *Test connection* in *Transcription server*.

**Pass**

- Step 1: `{"llm":{"model":"…"},"transcription":{"model":"…"}}`, with no upstream
  address or key anywhere; `401` without the header.
- Steps 2 and 4: `Connected – N models: …`, listing the upstream's models.
- Step 3: the summary streams token by token, not all at once at the end. After
  *Stop generating* the upstream's log shows the request ended early.
- Step 5: the transcript is replaced, as in section 36. The server's memory stays
  flat while the recording uploads.
- Step 6: `Failed: HTTP 401`, as for a wrong sync key.
- Step 7: the summary fails with `HTTP 502`, not `401`; the server's log has an
  `ai proxy:` line saying why, and the device shows nothing about the upstream.
- Step 8: `"transcription":null`, and the test fails with `HTTP 404`.

## 51. Using what the sync server offers (issue #94)

The sync server from section 50, with both upstreams set, and a device that
already syncs with it (section 40). A second sync server, or the same one
restarted with no upstream variables, for step 9. A session with a transcript.
On the device, a language model of your own in *Language model* and no
*Transcription server* address.

**Steps**

1. Install this build over the previous one. Open Settings → *Server & sync*, tap
   *Sync now*, and open a session that exists only on the server.
2. Turn on *Use this server's services*. Read the confirmation, then tap
   *Cancel*.
3. Summarise a session, and check the server's log.
4. Turn it on again and tap *Use*.
5. Look at *Language model* and *Transcription server*.
6. Summarise a session, ask a question about it, and re-transcribe it *On the
   transcription server*.
7. In *Language model*, choose *Sync server's*, summarise again, then choose
   *Specify my own*.
8. Turn *Sync sessions* off, summarise again, then turn it back on. Turn *Use
   this server's services* off.
9. With *Use this server's services* on, point the device at the server without
   upstreams: change the address, save, and turn the services on.
10. Put the real address back and turn the services on. Turn on aeroplane mode,
    leave the app and come back.
11. Settings → Backup & restore* → back up, then restore that backup with its settings.

**Pass**

- Step 1: sync works as before: *Last synced* updates and the session opens with
  its recording. Nothing in *Language model* or *Transcription server* changed.
- Step 2: the confirmation names the server, its language model and its
  transcription with their models, and says transcripts and recordings go there.
- Step 3: no request reaches the server's `/api/ai/v1` routes; the summary uses
  your own language model.
- Step 4: the section lists `Language model: <model>` and `Transcription:
  <model>`. *Improve recordings on the server* is still off.
- Step 5: *Language model* is on *Specify my own*, with your fields as they were.
  *Transcription server* is on *Sync server's*, saying `Provided by the sync
  server: <model>`, with no address fields.
- Step 6: the summary and answer come from your own model; the re-transcription
  goes through the sync server (`/api/ai/v1/asr` in its log).
- Step 7: the summary goes through `/api/ai/v1/llm`; back on *Specify my own*,
  your base URL, key and model are still there and used again.
- Step 8: the services keep working with *Sync sessions* off; turning the
  services off leaves *Sync sessions* on and both sections show your own fields.
- Step 9: changing the address turns the services off. Turning them on says the
  server provides neither, and the switch stays off.
- Step 10: the services are on again without retyping anything, and with no
  network the section still lists what the server provides.
- Step 11: the backup has no sync server address or `/api/ai` address
  (`unzip -p <backup> backup.json`); after the restore the services and the
  choice in each section are as they were.

## 52. Finding your way around Settings (issue #98)

Needs a phone, and if you have one a window at least 840 dp wide (a large
tablet or an unfolded device). Run steps 1 to 7 on a Boox in e-ink mode too.

**Steps**

1. From Home, open **Settings**. Read each line of the overview without scrolling.
2. Open **Speakers**. Note that *Advanced* is closed and shows its values. Open it.
3. Go back with the arrow, then open **Server & sync**. Change the address, press
   system back twice, then open Settings again.
4. Open **Recording & transcription**, tap *Engine check*, come back. Rotate the
   device.
5. Open **Backup & restore**, tap *Back up sessions…*, cancel the file picker.
6. With the floating control on and *Display over other apps* denied, read the
   overview. Do the same with the sync server stopped and *Sync sessions* on, after
   a *Sync now*.
7. With TalkBack on, move through the overview and an *Advanced* row.
8. In a session with no language model set up, Summary tab → **Open Settings**. In
   a session with no cleanup model, menu → clean up → **Open Settings**.
9. In the wide window, open Settings and pick pages from the list. Type in a text
   field, pick another page, come back. Press back.

**Expected**

- Step 1: eight rows with their current state; Server & sync is on top and says
  *Not connected* or the server's host. There is no Save button.
- Step 2: *Clustering threshold*, *Voice match threshold*, *Voice model* and
  *Analysis step* appear in place, with no animation on e-ink.
- Step 3: the first back returns to the overview, the second leaves Settings, and
  the new address is still there.
- Steps 4 and 5: each time you are back on the same page.
- Step 6: each problem is written on its row with a warning icon, including on e-ink.
- Step 7: rows are read as buttons; *Advanced* is read as collapsed, then expanded.
- Step 8: the first opens AI & summaries, the second Recording & transcription.
- Step 9: list and page show side by side; what you typed is kept; back leaves
  Settings.

## 53. Talking points (issue #102)

Needs two devices syncing to one server for steps 6 and 7. Run steps 1 to 4 on a
Boox in e-ink mode too.

**Steps**

1. Home → **Talking points** in the bottom bar → *New list*. Name it
   *Weekly* and type *Budget* in *Point 1*. Press Next on the keyboard and type
   *Hiring*, then tap *Add point* and type *Office*. Tap *Add point* again and
   remove the blank row. Save. Edit it, move *Office* up, rotate the device
   halfway through typing in a point, move *Office* back down, and save. Repeat
   the edit with the font size at its largest.
2. On the Record screen, under *Talking points*, type *budget* and add it, then
   *Attach a list* → *Weekly*. Pick a preset, then *Settings defaults*.
3. Start recording. Tick *Hiring*, add *Holidays* in the card, untick *Hiring*, tick
   it again. Pause and resume. Fold the card away and open it again.
4. Stop. On the Summary tab, tap *Hiring*'s time, edit *Office*, move it up, delete
   *Holidays* and add *Parking*. Do the same with no language model set up.
5. Continue the recording from the session screen.
6. Sync both devices. On the second device, tick *Office* in that session; on the
   first, edit *Budget*. Sync both twice.
7. Edit *Weekly* on the second device, sync both. Delete it on the first, sync both.
8. Back up, wipe the app's data, restore.
9. With TalkBack on, move through the list editor, the Record card and the
   Summary section.

**Expected**

- Step 1: each point is its own row; Next and *Add point* each add a row and put
  the cursor in it. *Move up* is greyed out on the first row and *Move down* on the
  last. The list shows *3 points* and the first ones, in the order saved; the rows,
  their text and their order survive rotation. At the largest font the buttons sit
  under each field and nothing is cut off.
- Step 2: *budget* is listed once (the list's *Budget* is left out), followed by
  *Hiring* and *Office*. The preset fills the options and is shown as active; the
  points stay through both picks.
- Step 3: the card ends at *Talking points: 1 of 4 covered*; a ticked point says
  *Covered* and the time it was last ticked. Points are kept after resuming.
- Step 4: the player jumps to *Hiring*'s time on the Transcript tab; each change
  shows at once. Without a language model the points still show, above *Open
  Settings*.
- Step 5: the card shows the session's points, as they were.
- Step 6: both devices end with the ticked *Office* and the edited *Budget*.
- Step 7: the edit, then the delete, reach the first device. Sessions keep their points.
- Step 8: the lists and every session's points come back, ticks and times included.
- Step 9: in the editor each field is read as *Point 1*, *Point 2*…, and its
  buttons as *Move “Budget” up*, *Move “Budget” down* and *Remove “Budget”*
  (*Point n* for a blank row). Each point is read with *Covered* or *Not covered
  yet*; the card title is read as a heading, expanded or collapsed.

## 54. Talking points tick themselves (issue #103)

Needs a language model set up. For step 5, point it at an address that does not
answer (for example `http://10.255.255.1:8000/v1`).

**Steps**

1. Settings → AI & summaries → Advanced: check that *Check talking points every* is
   15. Set it to 2 and save, then to 1000 and save, then back to 15.
2. Record a conversation with the points *Budget*, *Hiring* and *Office move*. After
   a few seconds, talk about the budget for half a minute. Tick *Office move* and
   untick it at once.
3. Pause for a minute, then resume and talk about hiring. Just before Stop, mention
   the office move in a sentence, then Stop at once.
4. Record with no talking points for a minute, with logcat filtered on
   `talking points`.
5. With the language model unreachable, record with points for two minutes while
   talking. Then make the model reachable again and go on talking about a point.
6. Set the interval to 0 and record with points while talking about them.
7. Record with a dozen points and tick a few by hand. Scroll the card, then turn on
   *Not covered first*. Stop, and start another recording with points.

**Expected**

- Step 1: the field reads 5, then 300, then 15 after each save. The Advanced summary
  shows the interval.
- Step 2: *Budget* ticks itself within about half a minute, at a time inside the
  budget talk. *Office move* stays unticked, even after the office is mentioned in
  step 3.
- Step 3: nothing is ticked while paused. *Hiring* ticks after resuming. On the
  Summary tab, *Office move* is still unticked (it was unticked by hand), and
  *Budget* and *Hiring* show their times.
- Step 4: no check is logged.
- Step 5: recording, the timer and the transcript carry on without a dialog or
  toast. After about 45 seconds the card says *Can't check talking points
  automatically right now. Tick them by hand.*, and logcat shows one warning, not
  one per check. Ticking by hand works. Once the model answers again, within 5
  minutes, the note goes and the point ticks.
- Step 6: nothing ticks itself; points tick by hand as before.
- Step 7: the points scroll inside the card while the chip stays in view. With the
  chip on (it shows a check mark), unticked points come first in their own order,
  and a point moves down once ticked. The next recording starts with the chip still
  on.

## 55. Talking points in the server web app (issue #104)

Use a sync server from this release and two devices signed in to it, A and B,
both synced, with a list *Weekly* made on A (*Budget*, *Hiring*, *Office*) and a
recorded session with those points, *Budget* ticked automatically. Open the web
app in a browser.

**Steps**

1. Open *Talking points* in the sidebar. *New list*: name it *Board*, type
   *Revenue*, press Enter, type *Churn*, move *Churn* up, add an empty point, and
   *Create list*.
2. Edit *Weekly*: rename it *Weekly 1:1*, add a point with spaces around it, remove
   *Office*, and save. Sync A and B and open their lists.
3. On A, edit *Board* and sync. In the browser, without reloading, edit *Board* and
   save, then try to delete it. Choose *Reload*.
4. Delete *Board* in the browser. Sync A and B.
5. Open the session's *Talking points* tab. Tap *Budget*'s time. Untick *Budget*,
   tick *Hiring*, edit *Office*, add *Parking*, remove *Hiring*.
6. Sync A and B and open the session on each. On A, record a continuation with
   *Budget* talked about.
7. Edit a point on A without syncing, tick a different one on the web, then sync A.
8. Sign in as another user (authz-proxy) and open *Talking points*.
9. Narrow the window below 1200 px, then to phone width (390 px, or a phone),
   signed in as an admin (#110). Open the session list and tap the checklist
   button in the top bar. Create a list with two points, move one, edit it,
   and delete it.

**Pass**

- Step 1: *Board* lists *Churn*, then *Revenue*; the empty point is gone.
- Step 2: both devices show *Weekly 1:1* with the cleaned new point and without
  *Office*, after one sync each.
- Step 3: the save and the delete are refused, a banner asks you to reload, and
  after reloading the page shows A's edit.
- Step 4: *Board* is gone from both devices. The session that used *Weekly* still
  has its own points.
- Step 5: the player jumps to *Budget*'s time. Every change shows at once, and each
  point says *Covered* or *Not covered* beside its circle.
- Step 6: both devices show every change. *Budget*, unticked by hand, is not ticked
  again automatically.
- Step 7: both changes survive (#90), and every device and the web end on the
  same version.
- Step 8: only that user's lists show.
- Step 9: the top bar shows Talking points, Search, Admin, Trash and Sign out at
  both widths, all on screen (the logo loses its name at phone width). The
  checklist button opens *Talking points* and stays highlighted there. Every
  change works and the page never scrolls sideways.

## 56. Home's sections (issue #108)

Have a few sessions, some with open action items and some with talking points
(one point left unticked), and at least one talking-point list. Run on a phone,
and on a Boox in e-ink mode.

**Steps**

1. Open the app. Tap each item in the bottom bar: Recordings, Actions, Talking
   points, Ask.
2. In Recordings scroll down, switch to Actions, then back to Recordings.
3. On Actions, press Back. Press Back again.
4. Open Search from Recordings and tap its speech-bubble icon.
5. On Talking points, tap *Record with this list* on a list, then go back.
   Rotate the device on the Record screen before going back.
6. Tick an open action item, then look at the badge and at that session's card.
7. Tap a point under *Not covered last time*.
8. Check Settings → Search & organise and Recordings' ⋮ menu.
9. Set the system font size to the largest. Turn the phone to landscape, or use
   a tablet or the Boox.

**Expected**

- Step 1: each section opens with its own title; the app starts on Recordings.
  Actions has a badge with the number of open items. Only Recordings has *New
  recording*; Talking points has *New list*.
- Step 2: Recordings is still scrolled where it was.
- Step 3: the first Back goes to Recordings; the second leaves the app.
- Step 4: the app goes back to Home on the Ask section.
- Step 5: Record opens with the list's points under *Talking points*, attached
  once, also after rotating. With models missing, setup opens first, as for *New
  recording*.
- Step 6: the badge and the card's *open actions* count go down by one.
- Step 7: that session opens on its Summary tab, with the point unticked.
- Step 8: neither has a Talking points or Open actions entry any more.
- Step 9: the bar's labels stay readable (a long one may end in *…*); on a wide
  window the bar is a rail down the left side, with labels wrapping.

## 57. Paste talking points (issue #114)

Copy this block from a note or an email, with its line breaks:

```
- Budget
* Hiring
1. Office move
2) [ ] Parking

-5 degrees
budget
```

Have a list *Weekly* with the point *Budget*. Run the app steps on a phone and on
a Boox in e-ink mode; run the web steps in a browser, with the window wide and at
phone width.

**Steps**

1. App: Home → **Talking points** → edit *Weekly* → *Paste points*. Paste the
   block, rotate the device, then tap the add button. Save.
2. App: *New list*, name it *Pasted*, long-press *Point 1* and paste the block.
   Save.
3. App: on the Record screen, paste the block into *Add a talking point*. Then
   *Paste points*, paste it again, and cancel. Start and stop a short recording.
4. App: with the font size at its largest, open *Paste points* in a list.
5. App: with TalkBack on, open *Paste points* and move through the dialog.
6. Web: open *Talking points*, edit *Weekly*, choose *Paste points*, paste the
   block, choose the add button, and save. Then paste the block into a point's
   field, and save again.

**Expected**

- Step 1: before you add them, the button reads *Add 4 points*. The text is still
  there after rotating. *Weekly* ends with *Budget*, *Hiring*, *Office move*,
  *Parking* and *-5 degrees*, with no blank row between *Budget* and *Hiring*.
- Step 2: the row becomes *Budget*, and *Hiring*, *Office move*, *Parking* and
  *-5 degrees* follow it, one row each. Markers and the checkbox are gone, and
  *budget* (a repeat) is left out.
- Step 3: the paste adds the five points at once. The second paste's button reads
  *Add 0 points* and can't be tapped. The session has the five points.
- Step 4: the dialog scrolls; its field and buttons can all be reached.
- Step 5: the field is read as *Talking points, one per line* and the button with
  its count.
- Step 6: the panel's button reads *Add 4 points*, and the list saves with the five
  points in that order on the web and, after a sync, on the device. Pasting into
  a field adds nothing new to a list that already has them: the field goes blank.
  At phone width the panel fits without scrolling sideways.

## 58. Summarise a session in the web app (issue #117)

Run the server with `LLM_UPSTREAM_URL` (and `LLM_MODEL` if the upstream serves
several models) set. You need a session with speakers and a mark but no
summary, a long one (over an hour), and one user template, *Standup*, written
on a device and synced. Use a browser with the window wide, then at phone
width.

**Steps**

1. Open the session without a summary. Open the *Summary* tab, keep
   *Meeting*, and choose *Summarise*.
2. Once it has saved, tick one action item and delete another. Choose
   *Standup* and *Regenerate*.
3. Choose *Regenerate* again and press *Stop* while the text streams in.
4. Open the long session and choose *Summarise*.
5. Start a summary, and while it streams, rename the session on a device and
   sync.
6. Sync a device, and open the session in the app.
7. Restart the server without `LLM_UPSTREAM_URL` and reload the session.

**Expected**

- Step 1: the button reads *Summarise*. A line says the summary is being
  written, and the text streams in with no JSON block showing. Once saved, the
  summary shows under *Meeting* and today's time. The *Actions* tab lists its
  items, with owners spelled as the speakers are.
- Step 2: the button reads *Regenerate*. The new summary follows the
  *Standup* template and replaces the first, with no *Earlier summaries*. The
  ticked and the deleted items stay ticked and deleted; the others are
  replaced. Reloading keeps *Standup* selected.
- Step 3: the text disappears, and the summary from step 2 shows unchanged.
  Reloading shows the same.
- Step 4: the line says *Taking notes on part 1 of N…* and counts up, then
  *Writing the summary from the notes…*, and the summary covers the whole
  conversation, end included.
- Step 5: the stream ends with *Not saved: this session changed somewhere
  else*, and the *Reload* banner shows. After reloading, the device's title
  shows and the summary is unchanged.
- Step 6: the app shows the web summary, its template and its action items,
  with the ones ticked and deleted in step 2 as they were.
- Step 7: the *Summary* tab shows the saved summary with no template picker or
  button. A session without a summary has no *Summary* tab.
- At phone width the picker and button fit without scrolling sideways.

## 59. Ask about a session in the web app (issue #118)

Run the server with `LLM_UPSTREAM_URL` (and `LLM_MODEL` if the upstream serves
several models) set. You need a session with speakers and a summary but no
questions, and a long one (over an hour) in which a name comes up once, near
the end. Use a browser with the window wide, then at phone width.

**Steps**

1. Open the short session's *Q&A* tab. Type a question about what one speaker
   said, and press Enter.
2. Ask a follow-up that only makes sense after the first, like *Why did they
   say that?*
3. Ask another question and press *Stop* while the answer streams in.
4. Open the long session's *Q&A* tab and ask about the name.
5. Start a question, and while it streams, rename the session on a device and
   sync.
6. Sync a device, and open the short session's *Ask* tab in the app.
7. On the web, choose *Clear* on the short session, then *Clear* in the
   dialog. Sync the device.
8. Restart the server without `LLM_UPSTREAM_URL` and reload both sessions.

**Expected**

- Step 1: the tab says questions and answers appear there, with a question
  field. Your question shows with *Writing the answer…*, then the answer
  streams in, with times like [00:12]. Once saved, the field is empty, and
  the tab's count reads 1.
- Step 2: the answer follows on from the first round.
- Step 3: the question and the partial answer disappear, the question stays
  in the field, and reloading shows only the first two rounds.
- Step 4: the answer names the moment. Under it: *Based on N of M minutes,
  the parts most relevant to the question*, with M the session's length.
- Step 5: the stream ends with *Not saved: this session changed somewhere
  else*, the *Reload* banner shows, and the question stays in the field.
  After reloading, the device's title shows and there is no new round.
- Step 6: the app shows the questions and answers from the web, in order,
  and the long session's answer has the same coverage note.
- Step 7: the tab is empty, the summary is unchanged, and after the sync the
  app's *Ask* tab is empty too.
- Step 8: the long session's *Q&A* tab shows its round with no field and no
  button except *Clear*. The cleared session has no *Q&A* tab.
- At phone width the field and buttons fit without scrolling sideways.

## 60. Title, talking points and mark notes in the web app (issue #119)

Run the server with `LLM_UPSTREAM_URL` set, as in §58. You need:

- **A**: a session recorded with *Name conversations automatically* off, so
  it still has its date-based title, with no summary.
- **B**: a session with a title you typed and a summary, three talking
  points (one discussed in the conversation, one not, and one you unticked
  by hand in the app), and three marks: one with no full note, one whose
  full note was written before you edited a line, and one with a current
  full note.

Use a browser with the window wide, then at phone width.

**Steps**

1. On B, press the sparkle beside the title.
2. Press *Put back* under the title.
3. On B's *Talking points* tab, press *Check points*.
4. On B's *Marks* tab, press *Write notes* and press *Stop* after the first
   note. Then press *Write notes* again and let it finish.
5. On A, summarise from the *Summary* tab.
6. On B, start *Write notes* and, while it runs, rename the session on a
   device and sync.
7. Sync a device and open A and B in the app.
8. Restart the server without `LLM_UPSTREAM_URL` and reload B.

**Expected**

- Step 1: the button reads *Naming… Stop*, then a title of a few words
  replaces yours, with *Named automatically. Put back “<your title>”* under it.
- Step 2: your title is back and the line under it is gone.
- Step 3: the tab reads *Checking the transcript…*, then *1 point ticked.*
  The discussed point is ticked with a time that plays the moment. The
  undiscussed point and the one set by hand are unchanged, and *Check points*
  is gone if no open point is left.
- Step 4: after *Stop*, no note is saved and the tab still reads *2 marks
  need a note.* The second time it reads *Writing note 1 of 2…*, then *2 of
  2*, and both notes show; the current note is unchanged and the stale note
  loses *Written before the transcript changed*.
- Step 5: after the summary streams in, the tab reads *Naming the session…*,
  then A's title is a few words about the conversation, with *Put back* under it.
- Step 6: *Not saved: this session changed somewhere else* and the *Reload*
  banner. After reloading, no new note was saved.
- Step 7: the app shows A's new title, B's ticked point with its time, and
  B's full notes.
- Step 8: no sparkle, no *Check points* and no *Write notes*. *Put back*
  still shows for an automatic title.
- At phone width the buttons and messages wrap without scrolling sideways.

## 61. Export a conversation, and automatic summaries (issue #29)

You need a French conversation of a few minutes with two speakers, one of
them renamed (*Élodie*), a mark with a note, a summary with action items,
talking points and one question asked. Also install a notes app that opens a
folder of Markdown files (Obsidian, or any file manager), a video player that
loads subtitles (VLC), and apps that open DOCX and PDF.

**Steps**

1. Open the conversation, open the menu and choose *Export…*. Check the
   dialog, then keep *Markdown*, all three boxes ticked and *Share…*, and
   choose *Export*. Send it to a notes app or Drive.
2. *Export…* again, choose *Save to a folder*, then *Choose folder…*, and pick
   (or create) an Obsidian vault folder. Choose *Export*.
3. Rename a speaker, then export *Markdown* to the folder again.
4. Export each other format to the folder: *Plain text*, *SRT*, *WebVTT*,
   *JSON*, *Word* and *PDF*. While *SRT* or *WebVTT* is selected, look at the
   *Include* boxes.
5. Save *Share audio*'s M4A next to the `.srt` (or export the audio with
   *Save audio…* into the same folder) and open the M4A with the subtitles in
   VLC.
6. Open the `.docx` and the `.pdf`.
7. Untick *Transcript and marks* and *Questions and answers*, export *Word*.
   Untick everything.
8. In a file manager, delete the export folder (or in Android Settings → Apps
   → ConvoScribe, clear its storage access). Export to the folder again.
9. Restart the app and open *Export…* again.
10. Settings → AI & summaries: turn on *Summarise conversations
    automatically*. Record a new conversation of a minute and stop. Do it
    again with Settings → Speakers → *On demand*.
11. With *Summarise conversations automatically* on, re-identify the speakers
    of a conversation that already has a summary.

**Expected**

- Step 1: the dialog lists the seven formats, the three *Include* boxes and
  *Share…* / *Save to a folder*. The share sheet offers a `.md` file named
  `yyyy-MM-dd <title>.md`. It opens with front matter (title, date, duration,
  language, speakers, participants, tags), the summary, the action items and
  talking points as task lists, the transcript with the mark as a quote, and
  the questions. The accents read correctly and *Élodie* appears, not
  *Speaker 1*.
- Step 2: the folder's name shows (*Save to <folder>*), and a snackbar says
  *Saved <file> in <folder>*. The note opens in Obsidian.
- Step 3: there is still one file of that name; it now has the new speaker
  name. Obsidian shows the updated note.
- Step 4: with *SRT* or *WebVTT* selected, only *Transcript and marks* can be
  ticked and a line says subtitles hold the transcript only. Each file has the
  right extension, and *Export* remembers the format chosen last.
- Step 5: the subtitles follow the speech, each headed by its speaker, at most
  two lines; a long line is split over several subtitles in order, none
  overlapping the next.
- Step 6: both open with the title, a grey line with the date and length,
  headings, the summary's bullets and bold text, the task lists, the
  transcript with bold times and speakers, the marks as indented quotes, and
  the questions. French accents, `œ`, `«»` and `’` print correctly in the PDF,
  which has a page number at the foot of each page.
- Step 7: the Word file has the title and the summary, items and points only.
  With nothing ticked, *Export* is greyed out.
- Step 8: a snackbar says the export folder is no longer available, with
  *Choose*; it opens the folder picker. Until a folder is picked, the dialog
  shows *Save to a folder* and *Choose folder…*, and *Export* is greyed out
  with it selected.
- Step 9: the dialog opens on the last format, boxes and destination, with the
  folder picked in step 8.
- Step 10: once the speakers are identified (or straight after the transcript
  under *On demand*), the Summary tab shows a summary written with the
  conversation's template, with its action items, without opening the
  conversation first. With the language model unreachable, nothing is shown
  and *Summarise* still works.
- Step 11: the summary is not replaced.

## 62. Talking points ticked by a decision model (issue #101)

Needs a laya decision service (laya-serve 0.4.22 or later, e.g.
`http://laya.llama:8080`), a language model, and for steps 6 and 7 a sync
server with `DECISION_UPSTREAM_URL` set to it and
`DECISION_FOR_TALKING_POINTS=on`. Since #136 the decision model is
experimental and off by default: turn *Check talking points with the decision
model (experimental)* on after step 1.

**Steps**

1. Settings → AI & summaries → *Decision model* → *Your own decision service*:
   enter the laya address, leave Model blank, *Test connection*.
2. Enter `http://laya.llama:8080/v1` (a wrong path) and *Test connection*; then
   put the right address back and test again.
3. Record with the points *Mobile release*, *Backend hiring*, *Coffee machine*,
   *Security audit* and *Team offsite*. Talk about the release date for a few
   sentences, then hiring, then mention that the coffee machine is broken. Say
   nothing about the audit or the offsite. Watch logcat on `talking points`.
4. Turn *Check talking points with the decision model* off, and record with the
   same points while talking about the release.
5. Turn it back on. Stop laya (or enter an address that does not answer) and
   record with points for two minutes while talking; then make it answer again.
6. On a device connected to the sync server, turn on *Use this server's
   services*. Then, in *Decision model*, choose *Sync server's* and record as in
   step 3.
7. In the web app, open a session with open talking points and *Check points*.
   Then remove `DECISION_UPSTREAM_URL`, restart the server, and *Check points*
   again.

**Expected**

- Step 1: *Connected – answered by its english model* (or *multilingual*). The
  *Check talking points with the decision model (experimental)* switch appears,
  off.
- Step 2: the test fails with HTTP 404 and says the decision service needs
  laya-serve 0.4.22 or later.
- Step 3: the release, hiring and coffee machine points tick within about half a
  minute each, at the line where they came up; the audit and offsite stay
  unticked. Checks are logged without waiting on the language model.
- Step 4: the language model ticks the release point, as in section 54.
- Step 5: as section 54 step 5: no dialog, the quiet note after about 45 seconds,
  and points tick again once laya answers. The language model is not used in
  the meantime.
- Step 6: the confirmation names a decision model; the Server & sync status lists
  *Decision model: the server's default model*. The points tick as in step 3.
  Settings → overview shows *Talking points: decision model* on the AI row.
- Step 7: with the decision service, the check takes a second or two and ticks the
  points discussed; a long session shows its batches as steps. Without it, the
  language model checks as in section 60.

## 63. Talking-point checks ask for low reasoning (issue #136)

Needs a reasoning language model behind llama.cpp (e.g. Muse Glimmer 30B or
Qwen3), reachable directly and through a sync server you can restart. For
step 5, an install from before #136 with a decision service set up.

**Steps**

1. Settings → AI & summaries → your own language model. In *Advanced*, leave
   *Ask for low reasoning in talking-point checks* off. Record with three points
   and talk about one for a minute. Note how long each check takes in logcat
   (`talking points`), or in the model server's log.
2. Turn *Ask for low reasoning* on. Type `{"chat_template_kwargs": {` in *Extra
   request fields*, then complete it to the model's switch, e.g.
   `{"chat_template_kwargs": {"reasoning_strength": "none"}}` for Glimmer or
   `{"chat_template_kwargs": {"enable_thinking": false}}` for Qwen3. Save, and
   record as in step 1.
3. On a device using the sync server's language model, open *Advanced*. Record
   as in step 1 with the server's `LLM_LOW_REASONING` unset.
4. Set the server's `LLM_LOW_REASONING` to the model's switch (as in step 2),
   restart the server, and record as in step 1. In the web app, *Check points*
   on a session with open points.
5. Upgrade the old install to this build and open Settings → AI & summaries →
   *Decision model*.

**Expected**

- Step 1: checks take as long as the model's full reasoning (tens of seconds
  for a 30B reasoning model).
- Step 2: while the JSON is incomplete, the field shows *Not a JSON object:
  saving keeps the fields saved before*. Once complete, the error goes, and
  checks take a few seconds. Summaries, questions and titles are as slow as
  before: only talking-point checks change.
- Step 3: *Advanced* shows no reasoning switch, only a line saying the server
  sets this. Checks take as long as in step 1: the server passes them through.
- Step 4: checks take a few seconds, as in step 2; the web app's *Check points*
  is quick too. The model server never sees an `X-Convoscribe-Reasoning`
  header.
- Step 5: *Check talking points with the decision model (experimental)* is off,
  and the language model ticks points. Turning it on sticks across restarts.

## 64. Live assist (issue #50)

Needs a language model you can stop and start (your own endpoint is easiest),
two or three past sessions where a decision was said out loud (e.g. "we set the
launch to March 3"), the Boox (e-ink, CPU engine) and a phone. For step 7, the
NPU engine (Nemotron) on the phone.

**Steps**

1. Settings → AI & summaries → *Live assist*: check *Live assist on by default*
   is off. With no language model set up, start a recording.
2. Set up the language model and start a recording. Turn on *Live assist*.
3. Ask aloud a question a past session answers ("What did we agree last time on
   the launch date?"), then one this recording answered a few minutes earlier,
   then a rhetorical one ("That went well, right?"), a statement and small talk
   ("How are you?").
4. Ask two questions within 10 s of each other. Then *Pin* one card and
   *Dismiss* another. Stop, and open the session.
5. Record again with live assist on, and stop the language model's server (or
   turn off Wi-Fi to a home server) mid-recording. Ask a question, keep talking
   for a minute, then start the server again and ask another.
6. With the language model stopped, turn *Live assist* off and on again.
7. On each device and engine (Boox CPU English, CPU French, phone NPU), say five
   questions and note in logcat (`live assist`) or on screen whether the
   transcript lines end in `?`.
8. With the floating control on, leave ConvoScribe while recording with an
   answer showing, and switch the control between its three shapes.
9. With the semantic search model installed, turn on *Match past sessions by
   meaning* and ask a question in other words than the past session used.
10. Turn on *Live assist on by default*; start a recording; back up and
    restore on another device.
11. With live assist on, say a question as the second sentence of a line and
    pause before its end, e.g. "I can't remember. Can you remind me whether we
    support private link" … (2 s) … (issue #147).
12. With live assist on, ask a question a past session answers and watch the
    live assist panel until its card appears; then ask one nothing answers
    ("What is the Wi-Fi password at the Lisbon office?"). On the Boox, and on
    the phone with the floating control in its expanded shape and ConvoScribe
    in the background (issue #152).
13. Ask three questions within 10 s of each other, then stay quiet for a
    minute (issue #152).

**Expected**

- Step 1: the Record screen shows no *Live assist* switch.
- Step 2: the switch says recent speech is sent, then *Checking the language
  model…* for at most 3 s, then *Listening for questions.*
- Step 3: a card appears for the first two (answer in at most two sentences
  with the session and time it comes from), only once complete; on the Boox the
  screen refreshes once per card. No card for the others: if one reached the
  language model (the rhetorical one may not), the panel says *No answer
  found in this conversation or past sessions for “…”* until the next
  question.
- Step 4: the second question's card comes about 20 s after the first (one
  every 20 s at most). The pinned
  card is a mark at the time of the question with `Q: …` / `A: …` as its note,
  in the transcript and Marks; the dismissed one and any other card are gone.
- Step 5: recording and the live transcript never stop or slow down. After the
  failed question the card says *Paused: the language model stopped
  answering…*; the question after the restart clears it and gets a card.
- Step 6: *Endpoint not reachable. Live assist is off.* within 3 s; the switch
  is off.
- Step 7: note which engines write `?`. Questions without it are still
  answered when they start with a question word or inverted verb.
- Step 8: the expanded shape shows *1 answer*, and tapping it opens the Record
  screen. The minimal and standard shapes look exactly as without live assist
  and don't redraw on the Boox when an answer arrives.
- Step 9: the past session is found and cited. Transcription keeps up.
- Step 10: the recording starts with live assist on. The restored device has
  *Live assist on by default* on and *Match past sessions by meaning* off.
- Step 11: a card appears for the question. If the recognizer writes a `?`
  after the pause, it ends the question's line on the Record screen and in the
  saved transcript; there is no line holding only `?`.
- Step 12: within a few seconds of each question the panel says *Answering
  “…”* with the question, and the expanded floating control shows
  *Answering…*. The first ends in a card, the line going back to *Listening
  for questions.*; the second in *No answer found … for “…”*, and the
  floating badge goes away. On the Boox the line changes without
  flicker or animation, once when the answer starts and once when it ends.
- Step 13: a card for each, newest question first, about 20 s apart. Logcat
  (`live assist`) shows the other two waiting their turn.

## 65. Services per user and upstream status (issue #145)

Use a sync server from this release behind authz-proxy, with a language
model, transcription server and decision service set up, an admin, and *U*,
who is not an admin and has a device syncing with the server's language
model and at least one synced session.

**Steps**

1. As the admin, open *Status*.
2. Point `ASR_UPSTREAM_URL` at an address nothing answers on (or stop the
   transcription server), restart, and reload *Status*. Put it back.
3. Open *Users*. Look at *U*'s services.
4. Tap *Model* on *U*'s row. On *U*'s device, open Settings → *Server &
   sync* and refresh what the server offers; then open a session in the web
   app as *U*.
5. Tap *Sync* on *U*'s row. On the device, *Sync now*. In *U*'s browser,
   reload the library.
6. Tap *Use default* on *U*'s row. *Sync now* on the device and reload *U*'s
   browser.
7. Set `DEFAULT_USER_SERVICES=sync`, restart, and sign in as a user the
   server hasn't seen before. Reset it afterwards.

**Expected**

- Step 1: Postgres, S3, authz-proxy, the language model (with its model),
  transcription and the decision service, each *Reachable* with a time.
  Without a decision service set up, it says *Not configured*.
- Step 2: transcription *Unreachable*, the rest unchanged; the page shows no
  address or error text, and the server's log says why.
- Step 3: every pill lit, and *Default* beside them.
- Step 4: the pill goes dark and *Use default* appears. The device no
  longer offers the server's language model; the session page has no
  *Summary* or *Q&A* model actions, no sparkle by the title. Sync still works.
- Step 5: the device's sync stops with `HTTP 403` and says the account
  doesn't include sync; the browser shows *No sessions here for you*. The
  admin still reaches the admin pages.
- Step 6: everything lit again; sync completes and the library is back.
- Step 7: the new user's row shows only *Sync* lit, with *Default*.

## 66. Sign a device in through the browser (issue #95)

Use a sync server from this release behind authz-proxy (with API key
requests, authz-proxy #95), set up as in *Device sign-in* in
[`server/README.md`](../server/README.md#device-sign-in): the public client
with `convoscribe://api-key`, `DEVICE_SIGN_IN_CLIENT_ID`, and the
`/api/public/` bypass. Start with a device that has no sync key.

**Steps**

1. `curl https://sync.example.com/api/public/v1/sign-in`.
2. Settings → *Server & sync*: type the server's address and wait a moment.
3. Tap **Sign in**. In the browser, sign in to the proxy if asked, look at
   the request, and approve it.
4. Back in the app, turn on *Sync sessions* and *Sync now*.
5. Open the proxy's key list.
6. Sign out on the device, then **Sign in** again and **decline** in the
   browser.
7. **Sign in** again. While the approval page is open, end ConvoScribe
   (`adb shell am kill com.convoscribe`, or swipe it away from recents),
   approve, and tap *Open ConvoScribe* if the browser stays put. Then open
   the app on *Server & sync*.
8. **Sign in** and leave the approval page unanswered for 15 minutes.
9. Revoke this device's key in the proxy's key list, then *Sync now*.
   Open Settings.
10. Tap *Use an API key instead* and paste a key you made by hand in the
    proxy.
11. Point the app at a server in `api-key` mode, or remove the bypass rule.

**Expected**

- Step 1: JSON naming the proxy's browser address, the client and the
  roles (`null` for all), and nothing else.
- Step 2: **Sign in** under the address, with *Use an API key instead*; no
  key field.
- Step 3: the browser opens on the proxy's page, naming the registered
  client, *ConvoScribe on <your phone>*, *Never expires* and the roles (or
  the all-roles warning). After approving, the browser returns to the app,
  which says *Signed in*, with no key shown or typed.
- Step 4: sync completes.
- Step 5: the key *ConvoScribe on <your phone>*, with its description.
- Step 6: after the decline, *The sign-in was declined.* and still no key.
- Step 7: the app comes back signed in; the key was collected after the
  restart.
- Step 8: *The sign-in wasn't approved in time.*
- Step 9: sync fails with `HTTP 401`; the card says the key was refused,
  with **Sign in again**, and the overview's *Server & sync* row says
  *Sign in again* with a warning. Signing in again restores sync.
- Step 10: the pasted key works as before.
- Step 11: the card is the address and the API key, as before, with no
  **Sign in**.

## 67. Whisper Large-v3-Turbo on the phone (issue #158)

Use a device whose chip has **no** Whisper NPU build (the Boox, or any
non-Snapdragon phone; see section 68 for the others), with the English
CPU model installed, about 2.5 GB free and a 2–3 minute English
recording with two speakers.

**Steps**

1. Settings → *Recording & transcription* → *Whisper Large-v3-Turbo*: **Download Whisper**.
2. Engine check → **Check Whisper**.
3. Turn on *Transcribe again with Whisper*. Record the conversation,
   then **Stop**.
4. In the finished session, tap a word in the middle of a line, play,
   and watch the highlight.
5. Edit a line by hand. Record a short continuation of the session and
   stop.
6. Import an audio file.
7. On another session, *Re-transcribe…* → *Whisper on this phone*;
   **Cancel** from the notification halfway.
8. With a transcription server set up and *Improve recordings on the
   server* also on, stop the server (or point it at a wrong address),
   then record and stop.
9. Settings → **Delete Whisper**.

**Expected**

- Step 1: before the download the card says Whisper will run on the CPU
  because Qualcomm publishes no NPU build for this chip. The download
  shows progress; afterwards the card says *Runs on the CPU* with the
  same reason, and the switch is enabled. Settings → About lists
  Whisper and Silero VAD (MIT).
- Step 2: the card says Whisper runs on the CPU; then a time, a
  real-time factor and the clip's text. Note the RTF on the bug report.
  *Copy report* has a `--- Whisper ---` block with `runsOn: cpu` and
  `npuBuild: none for this chip`.
- Step 3: the live transcript appears while recording as before. After
  Stop the notification says *Transcribing with Whisper* with progress,
  then speakers are identified. Session info shows the model
  `asr-whisper-large-v3-turbo-int8` (engine `cpu`).
- Step 4: playback starts at (or within a second of) the tapped word;
  the highlight follows the speech. A line with a speaker change is
  split there.
- Step 5: the edited transcript is not replaced by Whisper.
- Step 6: the import uses Whisper (session info) and its words are
  seekable.
- Step 7: the old transcript is kept, unchanged.
- Step 8: the server fails quietly and Whisper transcribes the session.
- Step 9: the card offers the download again; the switch is disabled
  and nothing is re-transcribed after Stop.

## 68. Whisper on the NPU, and the runtime upgrade (issue #159)

Use a phone with a supported Snapdragon chip (see README → *Which chips
use the NPU*; e.g. 8 Gen 3 or 8 Elite) and Android 12 or later, about
2 GB free, the English models, and a 2–3 minute English recording.
The app ships QNN 2.51 and onnxruntime 1.29 (Microsoft's QNN build) since this change, so start
with the regression checks.

**Steps**

1. Regression, before anything else: Engine check → **Check NPU**
   (Nemotron) and **Check CPU** (Kroko). Record 30 s with each engine.
2. Settings → *Recording & transcription* → *Whisper Large-v3-Turbo*:
   read the card, then **Download Whisper for the NPU**.
3. Wait for the download to finish, and watch the card.
4. Engine check → **Check Whisper**. *Copy report*.
5. Turn on *Transcribe again with Whisper*. Record the conversation and
   **Stop**. Open the session's info.
6. *Re-transcribe…* → *Whisper on this phone* on a French session (or
   French audio).
7. Force an NPU failure by damaging the decoder without changing its
   size (the app checks sizes): `adb shell run-as com.convoscribe dd
   if=/dev/zero of=files/models/asr-whisper-turbo-npu-<chip>/decoder.bin
   bs=4096 count=16 conv=notrunc` (the chip id from `run-as
   com.convoscribe ls files/models`), then record and stop again. Then
   tap **Download the CPU model instead**, then **Check the NPU again**,
   and record and stop once more.
8. Settings → **Delete Whisper**, then **Download Whisper for the NPU**
   again.
9. Settings → **Delete Whisper**.

**Expected**

- Step 1: both checks pass as before the upgrade, with a similar RTF.
  The first NPU start after the upgrade compiles Nemotron's context
  binaries again (the long first-run message), once. Both recordings
  transcribe live. The app does not crash at launch (onnxruntime's
  telemetry provider is removed from the manifest).
- Step 2: the card says *This phone's Snapdragon … can run Whisper on its
  NPU* and the button shows about 0.8 GB (the w8a16 build), with
  *Download the CPU model (1.04 GB)* under it (#183, section 74).
- Step 3: after the download, *Checking Whisper on the NPU…* for up to a
  minute, then *Runs on the NPU (Snapdragon …)*. The app stays open
  during the check.
- Step 4: the card says it runs on the NPU; the result has a time, an
  RTF clearly below the CPU's (section 67) and the clip's text. The
  report has `engine: whisper-npu` and `runsOn: npu`.
- Step 5: after Stop the notification says *Transcribing with Whisper*;
  the transcript is Whisper's, with seekable words. Session info shows
  the model `asr-whisper-turbo-npu-<chip>` and engine `npu`.
- Step 6: the French session is transcribed in French on the NPU.
- Step 7: without the CPU model, the recording keeps its live transcript
  and the app stays open; Settings says *The NPU failed (…)* and offers
  the CPU model. After the CPU download the check fails again (the app
  stays open) and the card says *Runs on the CPU: the NPU failed (…)*;
  the next recording is transcribed with Whisper on the CPU (session
  engine `cpu`).
- Step 8: after Delete and a fresh download the check passes and the
  card says *Runs on the NPU*.
- Step 9: the NPU build, tokens, VAD and any CPU model are removed; the
  card offers the NPU download again.

## 69. Live Whisper, experimental (issue #160)

Use a phone with Whisper downloaded (section 67 or 68), and a
conversation of a few minutes with natural pauses, including one stretch
of 20 s or more without a pause.

**Steps**

1. Settings → Whisper card with Whisper deleted: look at *Transcribe
   while recording (experimental)*. Download Whisper.
2. Turn it on. Leave *Longest segment* at 10 s. Turn on *Transcribe
   again with Whisper* too.
3. Record the conversation for 2–3 minutes; Pause for a few seconds in
   the middle, then Resume. Stop.
4. Open the session's info, play it and tap a few words.
5. Set *Longest segment* to 5 s and record the 20 s stretch again; then
   28 s and again.
6. On the CPU (a phone without an NPU build, or the CPU model only):
   record 3 minutes of continuous talk and watch the Record screen.
   Stop.
7. Turn the setting off and record 30 s.

**Expected**

- Step 1: the switch is greyed out until Whisper is downloaded; then the
  *Longest segment* slider appears under it when it is on.
- Step 3: the Record screen shows no captions while someone talks; each
  line appears a few seconds after a pause, and *Whisper is
  transcribing N segments…* while it works. Pause shows the line before
  the pause. Stop flushes the last line. Nothing is lost from the
  recording; speakers are identified after Stop. The *Transcribing with
  Whisper* notification does **not** appear after Stop.
- Step 4: session info shows the Whisper model and `npu` or `cpu`.
  Tapping a word seeks close to it (word times are spread evenly).
- Step 5: at 5 s, lines arrive every ~5 s during the long stretch; at
  28 s, one late line. The phone warms faster at 5 s.
- Step 6: if Whisper falls behind, N grows but recording continues and
  the timer keeps running; Stop shows *Finishing…* until the queue is
  empty, then every line is there.
- Step 7: live captions come from Kroko / Nemotron again.

## 70. Keep recording while browsing the web app (issue #175)

Use the web app in Chrome or Safari on a computer with a microphone, with
the English speech model downloaded on *Record*, and at least one session in
the library.

**Steps**

1. On *Record*, start recording with *Live transcript* on, and speak for a
   few seconds.
2. While speaking, open *All sessions*, then a session, and play it for a moment.
3. Search for a word from the sidebar, then filter the library by a date and
   *Clear*.
4. Open *Talking points* and *Trash*, then click the recording indicator in
   the sidebar.
5. Go to the library again and stop from the indicator.
6. Narrow the window below 1200 px, record again and open a session.
7. While recording, reload the page; first cancel, then reload anyway.
   Open the upload panel.

**Expected**

- Steps 2–4: no link or form is held, and the browser never asks before
  leaving. The sidebar shows a pulsing red dot, *Recording* and the time,
  which keeps counting. The search and filters show their results without a
  full page load (the indicator stays and keeps counting).
- Step 4: *Record* shows the running recording: its clock, the level, every
  transcript line spoken while away, and the partial line. While there, the
  indicator is not a link.
- Step 5: the indicator shows *Saving…*, then disappears; the recording
  uploads and appears in the library with its transcript.
- Step 6: the top bar shows the dot, the time and Stop (without the word).
- Step 7: the browser asks before reloading; cancelling keeps the recording
  going. After the reload the upload panel offers to *Recover* it (#165).

## 71. Install the web app and record offline (issue #177)

Use a deployed server (not `pnpm dev`, where the service worker is off),
Chrome and Safari on macOS with a microphone, and a browser signed in to the
web app. Under authz-proxy, `/api/public/` must be let past ForwardAuth.

**Steps**

1. Open the library. In Chrome, install the web app from the address bar; in
   Safari, *File* → *Add to Dock*. Open the installed app.
2. On *Record*, download the English speech model.
3. Turn Wi-Fi off (or stop the server). Quit the installed app and open it
   again.
4. Open a session link from history, or type `/search` in the address bar
   of a browser tab.
5. Record 30 s with *Live transcript* on, and stop.
6. Record again, and reload during the recording; *Recover* it.
7. Turn Wi-Fi back on. Wait, or focus the window.
8. Deploy a new server version while a tab is recording; stop, close every
   tab of the web app, and open it again online, then offline.
9. Under authz-proxy: sign out of the proxy (or let the sign-in expire), go
   offline, record, come back online.

**Expected**

- Step 1: the app opens in its own window with the ConvoScribe icon and
  name.
- Steps 3–4: instead of the browser's error page, a page with the logo and
  *Record*, saying you're offline (or, with the network up and the server
  down, that the server couldn't be reached). No sidebar or library.
- Step 5: the live transcript appears; after Stop the upload status in the
  bar shows the recording waiting.
- Step 6: the upload panel offers *Recover*, and the recording comes back
  with its lines.
- Step 7: both recordings upload and appear in the library with their
  transcripts. *Try the library again* opens the library.
- Step 8: the recording isn't disturbed. Afterwards the offline page is the
  new version's, and recording offline still works.
- Step 9: the queue says the sign-in has expired; *Sign in again* opens the
  library through the proxy's sign-in, and the queue then uploads.

## 72. Long model answers through the sync server (issue #179)

Use a deployed sync server with a language model (this build or later), the
app connected to it with *Use the server's services* on and its language
model chosen, a dozen or more past sessions, and *Max transcript
characters* at 60000 or more, so *Ask across sessions* sends a long prompt.

**Steps**

1. After updating the server, bring the app back to the foreground more than
   an hour after its last check (or save the sync key again in Settings), so
   it reads that the server runs jobs.
2. In *Ask across sessions*, ask a question that needs several sessions
   (*What did we decide about the budget, across all meetings?*). While the
   answer streams, go back to Home, wait 30 s, and open Ask again.
3. Ask another question, and turn on airplane mode as soon as the first words
   show. Wait a minute, turn it off.
4. Ask another question, and swipe the app away from recents while it
   answers. Wait two minutes, open the app and Ask.
5. Ask another question and tap *Stop*.
6. Summarise a long session (an hour or more) and lock the phone while it
   writes; unlock after a minute.
7. On the server, `curl -N` a streamed chat completion with a long prompt
   (`-H 'Accept: text/event-stream'`, `"stream": true`) through the reverse
   proxy.
8. Point the app at its own language model endpoint instead, and repeat
   step 2.

**Expected**

- Step 2: the answer keeps going: Ask shows it still streaming, or already
  saved with its citations. It is never asked twice (the server log shows
  one call).
- Step 3: the answer pauses, then carries on from where it was, without
  repeating or losing words.
- Step 4: Ask shows the answer, saved with its citations, without asking
  again.
- Step 5: the answer stops; the question stays and *Retry* asks again.
- Step 6: the summary finishes and is saved.
- Step 7: `: keepalive` lines arrive every 15 s while the model reads the
  prompt, then the answer; the proxy doesn't cut the stream.
- Step 8: Ask works as before; leaving the screen stops the answer, as it
  always did with your own endpoint.

## 73. Ask across sessions in the web app (issue #180)

Use a deployed sync server with a language model, signed in to its web app,
with a dozen or more synced sessions in at least two languages, some tagged
and some with named speakers. For steps 6 to 9, also set up an embeddings
service serving EmbeddingGemma 300m (`EMBEDDING_UPSTREAM_URL`, see the
server README, *Embeddings*) and restart the server.

**Steps**

1. Open *Ask* in the sidebar (on a phone-width window, the sparkle icon at
   the top). Ask a question several sessions answer (*What did we decide
   about the budget?*).
2. Tap a citation chip under the answer.
3. Ask a follow-up (*and who said it?*).
4. Pick a language, *Last 7 days*, a speaker and a tag in turn, asking the
   same question each time. Then pick filters no session passes.
5. Ask a question and, while it is being written, go to the library, wait
   30 s, and come back to *Ask*. Ask another and tap *Stop*, then *Ask
   again*. Delete a session an answer cites, then reload *Ask*.
6. With the embeddings service: watch the server log after the restart.
7. Ask a question in other words than any session uses (*when are we
   relocating?* about a session that says *office move*), in a language
   other than that session's too.
8. Record a new session in the web app or on a phone, wait a minute, and ask
   about it by meaning.
9. Stop the embeddings service and ask again. Start it again.
10. *Clear history*.

**Expected**

- Step 1: the answer streams in, then shows chips naming each cited session,
  its day and moment, and *Based on N excerpts from M sessions*.
- Step 2: the session opens at the cited line.
- Step 3: the answer follows on from the first (the earlier exchange was
  sent along).
- Step 4: the answer only draws on sessions passing the filters, and the
  question shows the filters under it. With none passing: *No session passes
  these filters.*
- Step 5: the answer is there (or still streaming) when you come back.
  *Stop* stops it and keeps the question; *Ask again* answers it. The
  deleted session's chip shows *Session deleted* and links nowhere.
- Step 6: `semantic index:` lines count the sessions to index, then the
  sessions indexed, until none are left.
- Step 7: the session is cited, and the answer says *matched by meaning*.
- Step 8: it is found by meaning once indexed. Before that, the answer says
  one session was matched by words only.
- Step 9: the answer still comes, from words alone, without *matched by
  meaning*; the log says the service failed, then indexing carries on once
  it is back.
- Step 10: the history is empty. Sessions are unaffected.

## 74. Whisper on the CPU on an NPU chip (issue #183)

Since issue #184 the *Run Whisper on the CPU* switch is the *Run Whisper
on* choice (section 75): "turn on" means choosing **CPU**, "turn off"
choosing **NPU**.

Use a phone with a supported Snapdragon chip (as in section 68), about
2.5 GB free, and the English models.

**Steps**

1. Settings → *Recording & transcription* → *Whisper Large-v3-Turbo*
   with Whisper deleted: read the card.
2. **Download Whisper for the NPU** and wait for the NPU check to end.
3. Tap **Download the CPU model (1.04 GB)**.
4. Engine check → **Check Whisper**. *Copy report*.
5. Settings → turn on **Run Whisper on the CPU**. Engine check →
   **Check Whisper**. *Copy report*.
6. With *Transcribe again with Whisper* on, record 30 s and **Stop**.
   Open the session's info.
7. Turn **Run Whisper on the CPU** off, and record and stop again.
8. Kill and reopen the app; look at the switch.

**Expected**

- Step 1: both downloads are offered, the NPU build first. *Run Whisper
  on the CPU* is shown, disabled.
- Step 2: the card says *Runs on the NPU (Snapdragon …)*, and still
  offers *Download the CPU model*. The switch stays disabled.
- Step 3: after the download the CPU button is gone and the switch is
  enabled, off; the card still says it runs on the NPU.
- Step 4: the report has `runsOn: npu`, `cpuChosen: false`,
  `engine: whisper-npu` and an RTF.
- Step 5: the card says *Runs on the CPU, as chosen below, not on the NPU
  of this phone's Snapdragon …*. The report has `runsOn: cpu`,
  `cpuChosen: true`, `engine: whisper-cpu` and the CPU's RTF, normally
  higher than step 4's.
- Step 6: the session is transcribed with Whisper; session info shows
  `asr-whisper-large-v3-turbo-int8` and engine `cpu`.
- Step 7: no *Checking Whisper on the NPU…*; the card says *Runs on the
  NPU* at once and session info shows engine `npu`.
- Step 8: the switch keeps its last position.
- On a phone without an NPU build (e.g. the Boox or a Pixel) the card has
  one CPU download and no *Run Whisper on the CPU* switch, as in
  section 67.

## 75. Whisper on the GPU (issue #184, experimental)

The first build was 12–15 times slower than the CPU on a Snapdragon 8
Elite (its encoder ran almost entirely on the CPU); this checks the
rebuilt one. Most useful on a
Google Tensor phone (Pixel 9a / Tensor G4 above all), then any phone
without a Snapdragon NPU build, then a Snapdragon one to compare all
three. About 3 GB free.

**Steps**

1. Settings → *Recording & transcription* → *Whisper Large-v3-Turbo*,
   with Whisper deleted: under *Run Whisper on*, choose **GPU**.
2. **Download Whisper for the GPU (1.62 GB)** and wait for it.
3. Engine check → **Check Whisper**. *Copy report*.
4. **Check Whisper** again.
5. Settings → **Download the CPU model**, choose **CPU**, Engine check →
   **Check Whisper**, *Copy report*. On a Snapdragon phone with the NPU
   build, also choose **NPU** and check again.
6. Choose **GPU** again. With *Transcribe again with Whisper* on, record
   a minute of speech and **Stop**. Open the session's info.
7. Turn on *Transcribe while recording (experimental)*, record a minute
   and stop.
8. Force a GPU failure: `adb shell run-as com.convoscribe rm
   files/models/asr-whisper-turbo-gpu-litert/decoder.tflite`, then
   *Re-transcribe…* → *Whisper on this phone* on a session.
9. Choose **CPU**, then **GPU** again; read the card.

**Expected**

- Step 1: the card says *The GPU is chosen; download its build to use
  it.* and offers *Download Whisper for the GPU*. On a Snapdragon phone
  the choice has NPU, GPU and CPU; elsewhere GPU and CPU.
- Step 2: the card says *Runs on the GPU (experimental).*
- Step 3: the report's `--- Whisper ---` block has `runsOn: gpu`,
  `processor: gpu`, `gpuDownloaded: true`, `engine: whisper-gpu`, a
  `loadMs`, the RTF, `encoderMs` (one window) and `decoderMs` with its
  ms/step, and the sample's text ("Ask not what your country can do for
  you…"). The card shows *Encoder* and *Decoder* rows too. The first load
  compiles the encoder for the GPU and can take a while.
- Step 3, on a Snapdragon 8 Elite: the encoder takes a few seconds at
  most, not about a minute, and the decoder about 17–20 ms per token. An
  encoder near a minute means the GPU delegate is again taking only part
  of it.
- Step 4: `loadMs` is lower than step 3's (the compiled GPU program is
  cached); the RTF is about the same.
- Step 5: `engine: whisper-cpu` (and `whisper-npu`, with its own
  `encoderMs` and `decoderMs`) with their RTFs.
  **Post the three reports (and the phone model) on issue #184.**
- Step 6: the session is transcribed; session info shows
  `asr-whisper-turbo-gpu-litert` and engine `gpu`. Note how warm the
  phone gets.
- Step 7: lines arrive a few seconds after each pause, as with the CPU
  or the NPU.
- Step 8: the re-transcription still finishes, on the CPU (or a
  verified NPU); the card says *The GPU failed (…); choose GPU again to
  retry.* and the report has `gpuFailed`.
- Step 9: the failure line is gone and the card says the GPU build must
  be downloaded (the deleted file); **Download Whisper for the GPU**
  brings it back.
- If LiteRT does not support the phone's GPU, step 3 shows an error
  *LiteRT does not support this phone's GPU* and recordings use the CPU.
- After updating from a build on LiteRT 1.4.2 (before #186), step 3's
  first load compiles the encoder afresh (the cache key changed), and
  step 4's is quick again. The transcript matches the old build's, and
  `encoderMs` and the decoder's ms/step are no worse than the old
  build's reports on #184; **post both on #186**.

## 76. Share a conversation by link in the web app (issue #195)

Use a deployed sync server behind authz-proxy, with two users (Alice and
Bob) who can both sign in, and a synced session of Alice's that has a
recording. Use two browsers (or a private window) so both stay signed in.

**Steps**

1. As Alice, open the session and press *Share*. Choose *Everything, with
   the recording* and *Make link*. Make a second link with *Everything except
   the recording*.
2. As Bob, open the first link. Play the recording, tap a line, and download
   the transcript and the recording.
3. As Bob, open the second link. Try the *Download* menu.
4. As Bob, open *Shared* in the sidebar (the share icon at the top on a
   phone-width window).
5. As Alice, open her own link.
6. As Alice, open *Shared*. *Copy link* on the first link, then revoke it.
7. As Bob, reload the first link's page and *Shared*.
8. As Alice, delete the session, then as Bob open the second link. As Alice
   restore it from the trash, and as Bob open it again.
9. Sign out as Bob and open the second link.
10. On a server in `api-key` mode, open a session.
11. On a server with a language model (#196), as Alice, make a link with
    *Viewers may ask questions about it* ticked, after asking a question of
    her own on the session page. As Bob, open it and ask two questions on the
    *Q&A* tab, the second a follow-up (*and who agreed?*). Reload.
12. As Carol (a third user), open the same link. Then, as Alice, reload her
    session page, and revoke the link.

**Expected**

- Step 1: *Link copied.* shows the new link (`/s/` and 43 characters). Both
  links are listed in the dialog, the second as *Transcript, no recording*.
- Step 2: the page says *Shared by alice…*, with transcript, summary, tabs and
  player, and no pencil, *Delete*, *Share*, *Summarise*, *Suggest title* or
  question field. Playback and downloads work.
- Step 3: no player, and the *Download* menu has only the transcript and
  subtitles. The banner says the recording isn't shared.
- Step 4: *Shared with me* lists the session, with Alice's name.
- Step 5: Alice lands on her own session page, not the read-only one.
- Step 6: *Shared by you* lists both links, each opened by 1 person. The
  copied text is the link. After *Revoke*, the link is gone from the list.
- Step 7: the first link is *not found*; *Shared with me* still lists the
  session through the second link.
- Step 8: while the session is in the trash the link is *not found*, and
  Alice's *Shared by you* says the link isn't opening. After the restore it
  opens again.
- Step 9: the proxy asks Bob to sign in, then the session opens.
- Step 10: there's no *Share* button and no *Shared* link; `/shared` is *not
  found*.
- Step 11: the answers stream in, and the follow-up builds on the first.
  After the reload both rounds are still there, and Alice's question is
  under *The owner's questions*. Through a link without the option, the
  *Q&A* tab has no question field.
- Step 12: Carol sees none of Bob's questions. Alice's *Q&A* tab shows only
  her own. After revoking, Bob's link is *not found*.

## 77. Share a link from the app (issue #197)

Use a phone signed in to a sync server behind authz-proxy (see §66), with
sync on, and a second user who can sign in to the web app.

**Steps**

1. Open a conversation that hasn't synced yet (record one with the network
   off), and open the session menu.
2. Turn the network on and wait for sync, then open the menu again. Choose
   *Share link…*.
3. Choose *Everything except the recording*, tick *Viewers may ask
   questions*, and *Make link and send*. Pick *Copy* in the share sheet.
4. Open the copied link in a browser signed in as the second user.
5. Back in the app, open *Share link…* again. *Send or copy* the link.
   Then *Revoke* it, and confirm.
6. Reload the link in the browser.
7. Turn the network off and try *Make link and send*.
8. Connect the app to a server in `api-key` mode and open a synced
   conversation's menu.

**Expected**

- Step 1: there's no *Share link…*.
- Step 2: the dialog lists no links yet.
- Step 3: the share sheet opens with the link (`…/s/` and 43 characters).
- Step 4: the conversation opens read-only, without the recording, with a
  question field on the *Q&A* tab.
- Step 5: the link is listed as *Transcript, no recording · questions
  allowed*, opened by 1 person. After *Revoke* it leaves the list.
- Step 6: *not found*.
- Step 7: *The sync server couldn’t be reached. Try again.*, and nothing
  changes.
- Step 8: there's no *Share link…*.

## Troubleshooting

### 1. QNN errors (DSP not reachable)

QNN errors with the code `14001` mean the engine cannot reach the
Hexagon DSP. To confirm:

```bash
adb logcat -s sherpa-onnx ConvoScribe AndroidRuntime | head -100
```

Check `uses-native-library` is present in the manifest:

```bash
grep uses-native-library app/src/main/AndroidManifest.xml
# should print: <uses-native-library android:name="libcdsprpc.so" android:required="false"/>
```

Check the userspace library actually exists on the device:

```bash
adb shell ls -l /vendor/lib64/libcdsprpc.so
```

If the file is missing, the Q-6690 BSP is incomplete — install the
vendor image and retry.

If the error persists, force the engine to re-prepare the QNN
context binaries by deleting them (they will be re-generated on the
next NPU run; this takes minutes):

```bash
adb shell run-as com.convoscribe ls files/models/asr-en-nemotron-0.6b-560ms-qnn
# delete the .bin files only; keep the .so files
adb shell run-as com.convoscribe rm \
    files/models/asr-en-nemotron-0.6b-560ms-qnn/encoder.bin \
    files/models/asr-en-nemotron-0.6b-560ms-qnn/decoder.bin \
    files/models/asr-en-nemotron-0.6b-560ms-qnn/joiner.bin
```

### 2. Where models live

```bash
adb shell run-as com.convoscribe ls -l files/models/
# sub-folders: asr-en-kroko-2025-08-06, asr-fr-kroko-2025-08-06,
#              seg-pyannote-3-0-int8, emb-wespeaker-resnet34-lm,
#              asr-en-nemotron-0.6b-560ms-qnn
```

Delete any of those sub-folders to redownload from scratch. The NPU
folder also caches `encoder.bin`, `decoder.bin`, `joiner.bin` next
to the shared libraries — wiping those forces a re-prepare.

### 3. Cleartext traffic denied

Some local LLM servers (Ollama out of the box) and transcription
servers answer on plain HTTP.
`usesCleartextTraffic="true"` is already set on the `<application>`
in the manifest, so `http://<host>:11434/v1` is allowed. If you
have placed a stricter `networkSecurityConfig` XML on the app, add
an exception for the local subnet.

### 4. Clear app data

When the only sane option is a fresh start (DB corrupt, settings
wedged, model checksums stale):

```bash
adb shell pm clear com.convoscribe
```

This wipes the database, the recordings, the downloaded models and
the SharedPreferences in one shot. You will need to redownload the
model.

### 5. Storage paths (for verification)

```bash
adb shell run-as com.convoscribe find files -type f | head
```

Expect:

```
files/recordings/<sessionId>.wav
files/models/<bundleId>/<file>
files/models/<bundleId>/<archive-extracted-dir>/…
files/convoscribe.db
files/convoscribe.db-shm
files/convoscribe.db-wal
```

### 6. Capturing a useful bug report

For a single-record bug, one command gathers everything:

```bash
adb logcat -d -s ConvoScribe:I sherpa-onnx:I AndroidRuntime:E \
    > convoscribe-$(date +%Y%m%d-%H%M%S).log
adb shell run-as com.convoscribe tar -cf - files \
    | tar -xf - -C convoscribe-$(date +%Y%m%d-%H%M%S)-files
```

Attach both to the issue.
