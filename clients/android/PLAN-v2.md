# Freefall for Android, round 2: phone-test fixes, permanent listening, a new look

## Context

Version 1 of the Android app is built and handed over (plan: `clients/android/PLAN.md`, phases 0 to 9; APK: `clients/android/dist/freefall-phase8.apk`). The user tried it on their own phone (an Honor with MagicOS, DeepSeek as the model provider) and reported six things. This plan handles them in four phases, numbered on from version 1. The UI makeover is the last one, as the user asked.

| # | What the user reported | What the code shows | Phase |
|---|---|---|---|
| 1 | Setting an alarm: it "scrolled too much and didn't hit" 5 am | (a) A scroll is one swipe that lifts while still moving (`swipe()` in `Acting.kt`), so wheels and lists keep rolling. (b) The swipe is centred on the model's point, so on a small wheel the finger can land beside it. (c) With DeepSeek the model points on a 0–1000 grid, but scroll amounts stay frame pixels (`grid_to_frame` in `src/freefall/commands.py`). (d) The Android prompt says nothing about pickers. (e) A Drive task ends after 10 turns or 120 s | 10 |
| 2 | Block Crush: "pieces went to the wrong place" | A drag is one stroke, and the model sees the result only after the piece has landed. Such games draw the piece above the finger, so a drop aimed at a cell lands off it, and a wrong drop cannot be taken back. The prompt has no advice for games; same 10 turns | 11 |
| 3 | A mode picked in the task box is not used for a spoken task | `Overlay.go()` never stores the pick; `listen()` reads the stored defaults | 10 |
| 4 | Wants listening that stays on, with a switch | Not built: voice is hold-to-talk only | 12 |
| 5 | Wants it to know the last 10 messages, and one word to make it work and one to stop it, also in the middle of a task | Not built. The brain has a memory message (`memory.set`) that the Android client never sends, and it refuses text while a task runs ("busy") | 12 |
| 6 | A UI makeover, "designed nicely", as the last phase | Plain framework widgets, colours as literals, no launcher icon | 13 |

Causes 1 and 2 come from reading the code. They were not reproduced: the test emulator has no wheel clock and no such game. The user's phone is the real test, so every phase ends with an APK and a few steps for them.

**Done means:** `clients/android/dist/freefall-v2.apk` installs over the app already on the phone, all six points are handled, and "Verification" passes.

## What stays as it is

`clients/android/PLAN.md` still governs. Its sections "How to work", "This machine", "The brain checks", "Protocol facts already checked" and "Rules that must hold" apply to every phase here. `clients/android/README.md` holds what was learnt since ("The checks", "Where this machine differs from PLAN.md", "Device facts"); where the two differ, the README wins. The agent reads these before its phase.

The limits that matter most, restated:

- One local commit per phase on branch `android`. Never push; no fork, tag or release.
- Never weaken a safety check to make something pass. The brain's `stale_target` check is one: it stays as it is, also for games.
- The manifest keeps exactly two permissions: `INTERNET` and `RECORD_AUDIO`.
- Only the test emulator: `ANDROID_SERIAL=emulator-5584` on every `adb` and Gradle call. No other emulator, AVD or phone is started, changed or addressed. Stop only programs you started yourself (no `./gradlew --stop`, `pkill`, `adb kill-server`).
- On the emulator nothing may download a speech model, a language pack or a voice, start Chrome or open a URL; use by hand happens in airplane mode. No app is installed from Play (it needs an account).
- Network: only the package sources PLAN.md names. Nothing about the user or this machine goes into any request.
- Stop and report when something needs an account, an API key, money, a new permission, or a change to the wording of a rule.
- Smallest thing that works; a `ponytail:` comment on every shortcut; timings and sizes in `Tuning.kt`; what is marked *verify* is tested on the emulator and written under "Device facts".
- Line numbers below are hints. Find things by name.

## Decisions

| Topic | Choice | Reason |
|---|---|---|
| What permanent listening may keep | Only what is said to Freefall | The user's answer. Other talk becomes text on the phone and is dropped |
| The game | Place things exactly, and let the model look before it lets go | The user's answer: pieces went to the wrong place |
| The look | Freefall's own: the orange drop, state colours, dark rounded panels, pill buttons | The user's answer |
| The phone | Honor, MagicOS: wheel pickers, a strict battery manager | The user's answer. Neither can be tested on the emulator |
| The two words | Work word "freefall" (also heard as "free fall"), stop word "stop"; both can be changed in the app | Recognisers differ, so the user must be able to pick words their phone hears well |
| Steering a running task | Stop it, then start a new task made of the first request plus what the user added | The brain's server refuses text while a task runs. This needs no change to it |
| Memory | The last 10 messages given to Freefall, in the app's memory only, sent with each task through the brain's own `memory.set` | The brain already has it: it adds the text to the planner prompt, keeps it out of logs, and then also remembers recent tasks for follow-ups |
| A finger that stays down | Upstream's own lines `move`, `hold mouse`, `release mouse` | The grammar stays as it is, and the brain already keeps a button held from one turn to the next |
| Task length | A setting "Longest task": 2 minutes (as now), 5 (the new default) or 15 | An alarm or a game needs more than 10 steps. Each step is a billed request to the provider |
| Builds | One APK per phase in `clients/android/dist/`, each installable over the one before | The user can try the alarm before the rest is built |

## Phase 10: exact scrolling, pickers, longer tasks, the remembered mode

Read first: `Acting.kt` (the `Gesture.Scroll` and `Gesture.Drag` branches, `swipe()`, `dispatch()`), `Tuning.kt`, `Overlay.kt` (`go()`, `give()`, `listen()`, `openBox()`), `FreefallService.startedBrain()`, `android_brain.start()`, and in the brain `_ANDROID_PROMPT`, `GRID_NOTE`, `system_prompt` and `build_context` (`src/freefall/brain/prompt.py`), `grid_to_frame` and its callers (`src/freefall/commands.py`).

1. **House-keeping.** Copy this plan to `clients/android/PLAN-v2.md`. In `app/build.gradle.kts` set `versionName = "0.2"` and `versionCode` to the phase number (10, then 11, 12, 13), so each APK installs over the one before. The client announces `freefall-android/0.2`.
2. **A gesture in parts** (`Acting.kt`). `dispatch` learns to send a gesture as parts, one `dispatchGesture` call after another. The first stroke is built with `willContinue = true`, each next one with `previous.continueStroke(path, 0, ms, willContinue)`, and its path starts where the last one ended. Wait for `onCompleted` between parts. A part that stays still is a path with one point (v1's tap is one, `Acting.kt:99`). Three rules: the parts together stay within `GESTURE_MAX_MS`; `onCancelled` on any part ends the whole gesture as `UserInterrupted`, as today; once the first part went out, the lift always goes out too, also when the coroutine is cancelled, so a finger is never left down. *verify:* the pointer stays down between two parts and the app under it sees one unbroken touch.
3. **Scroll** (Drive) becomes two parts. The finger goes down at the model's point and moves `amount × SWIPE_PER_PX + touch slop` against the scroll direction at a steady speed (`SWIPE_MS`, now 700). Then it stays still for `SWIPE_STILL_MS` (new, 150) and lifts. Android treats a pointer that has not moved for 40 ms as stopped, so the lift has no speed: nothing is flung, and a wheel settles on the nearest value. If the stroke would leave the visible scope, slide it back along its own line just far enough to fit; shorten it only when it is longer than the room there is.
4. **Prompt** (`_ANDROID_PROMPT`). Reword the scroll line: the finger goes down at X Y, the content moves by DY (DX), and nothing keeps rolling afterwards. Add a short paragraph on wheels and pickers:
   - a wheel shows the chosen value in the middle; `scroll` on it with DY equal to the distance between two neighbouring values moves it one value towards the one shown below the middle, and the same distance negative moves it towards the one above;
   - move at most three values per scroll, then look again; tapping the value just above or below the middle also moves one step on most wheels;
   - when the picker offers a keyboard or a number field, type the value;
   - read the chosen value, and AM or PM, before pressing the button that saves it.
5. **Scroll amounts on the grid.** For a provider that writes coordinates on the 0–1000 grid, `grid_to_frame` converts X Y and leaves DX DY alone, and the prompt still calls them pixels. The model measures a distance on the grid and the phone scrolls a different one. In Android sessions only, convert DX like X and DY like Y, and say so where the grid is announced (`GRID_NOTE`, the `Screenshot:` line of `build_context`). `grid_to_frame` does not know the platform: make the change where the brain does. Desktop sessions and the parity fixtures stay as they are.
6. **Longer tasks.** A new setting `Settings.longestTask` in minutes, 2, 5 (default) or 15, in the app's "The task box" section, with the line "Longer tasks make more requests to your model provider, and each one is billed." `startedBrain()` adds `max_seconds = minutes × 60` and `max_turns = minutes × 8` to the overrides it passes to `android_brain.start` (nothing for 2 minutes, which keeps upstream's own limits; a value a test sets in `brainConfig` wins). It already restarts the brain when the overrides change. The fields are in `src/freefall/config.py`.
7. **The remembered mode.** `Overlay.go()` writes the picked mode and scope to `Settings.mode` and `Settings.thisApp` (the setters exist) before it calls `give(...)`. `listen()` and `openBox()` already read them, so a spoken task uses the last pick and the box reopens on it. The idle bubble names the mode a spoken task will use. A new install still starts in Dry-run and Whole phone, and Drive still needs the Drive consent.
8. **Last task.** The service keeps a record of the last task, in memory only: app version, mode and scope, the request, every command line with its result (`ok` or the error), every `say`, how the task ended, and how long it took. Typed text is masked (`type "…" (12 chars)`). `MainActivity` shows it under "Last task" with a Copy button and a Clear button (rule 14). It is never written to disk or to logcat and never sent anywhere. Reason: when something fails on the user's phone, they can paste exactly what happened.
9. **Fixture.** A new screen behind a new intent extra (`wheel`), so the existing screens and their element numbers do not change: two stock `NumberPicker`s (0–23 and 0–59) and a read-out "wheel H M".

**Check.** Device tests in `ActingTest`:
- a Drive scroll by N pixels moves the fixture's list by N ± 8 (this replaces the 0.7 to 1.3 range in `driveScrollMovesAboutTheAmount`), and the list has not moved one second later;
- a scroll by 1, 2 and 3 wheel pitches, in both directions, moves the wheel by exactly that many values; a tap on the neighbouring value moves it by one;
- a scroll longer than the wheel is tall, asked at the wheel's centre, still moves the wheel;
- *verify:* in Background, the scroll action on a `NumberPicker` moves it by exactly one value.

Other tests: picking Drive in the box and pressing Go stores it, the box reopens on Drive, a spoken task (fake recogniser) runs in Drive, and fresh settings give Dry-run; the Android prompt holds the wheel paragraph, and DX DY are converted on the grid for Android and not for desktop (`tests/test_android_platform.py`); the brain is started with the limits of the chosen task length; the last-task record holds the lines, masks typed text, and appears in neither logcat nor the app's files. All v1 checks still pass. The APK is copied to `dist/freefall-phase10.apk`.

## Phase 11: placing things exactly (the game)

Upstream already has lines for a pointer that stays down: `move X Y`, `hold mouse`, `release mouse` ("press or release a button at the pointer; move while held drags", `prompt.py:59`). Version 1 left them out on Android. With them the model can pick a piece up, move it, look at the next screenshot (the piece hovering, the game's mark where it would land), correct, and only then let go.

Checked in the brain: the button stays held from one turn to the next within a task (`loop.py`: `_planned_held = set(self.gate.held)` at each turn; `_let_go_before_exit` runs only when a run ends). `hold mouse` is refused unless a `move` or `click` came first (`loop.py:1394`). `stale()` checks a `move` in a 17-pixel box around its point and does not check `hold mouse` or `release mouse`, where a `drag` is checked over its whole rectangle, so a board with a little movement is refused far less often. A turn may hold 6 strokes and 40 moves (`commands.py:95`).

Read first: the parts of `loop.py`, `dispatch.py` and `safety/gate.py` that handle `hold`, `release` and `move`; `Lines.kt:220` and `Session.kt:347-357` (where the client answers these lines today); `Executor.swift` for what the Mac app does with them.

1. **Spike first** (*verify*, on the emulator, before anything else is built): a stroke dispatched with `willContinue = true` keeps its pointer down after the gesture completes, for at least 60 s; a screenshot can be taken meanwhile; a later `continueStroke` moves it. Also: a real touch by the user, and the screen going off, end it with a cancel for the app under the finger, not with a lift. If one of the first three fails, or one of the last two ends in a lift, stop and report.
2. **Trace** `hold mouse`, `move` and `release mouse` from the planner to the wire for an Android session in Drive, as PLAN.md did for the show lines. Build what the trace shows and report any difference from this plan. Send `client.state` only if the brain needs it to know what is held.
3. **Client.** Drive only: Background refuses these lines like `drag`, Guide refuses them like every acting line, Dry-run only plans them. `hold mouse right`, `hold KEY` and `release KEY` stay `bad_command`.

   | Line | No finger down | A finger is down |
   |---|---|---|
   | `move X Y` | Remembers the point and touches nothing (`noop`, as today) | The finger moves there in a straight line at a steady speed (`DRAG_MS`) and stays down |
   | `hold mouse` | The finger goes down at the remembered point (the last `move` or tap; with none, `bad_command`) and stays down | `bad_command` |
   | `release mouse` | `noop` | The finger stays still for `SWIPE_STILL_MS`, then lifts |
   | `wait MS` | As today | As today. The finger stays down, which makes a long press |
   | Any other line that acts | As today | `bad_command: a finger is down, release mouse first` |

   The touch guard applies to the point where the finger goes down and to every path it moves along (`along(scope, …)`): outside the visible scope the line is refused and the finger does not move. The parts come from Phase 10's dispatcher; the difference is that the lift waits for a later line. `drag` stays as it is, the line for a quick swipe; update the `ponytail:` comment on it.
4. **Letting go without acting.** A finger that is down must come up without dropping anything, however the task ends.
   - When a run ends by itself with the button held (done, the turn or time limit, an error), the brain undoes it itself: a `move` back to where the button went down, then `release mouse` (`_let_go_before_exit`). The client carries both out like any other line. Check in the trace that they reach an Android client.
   - When no line can arrive, the client does the same on its own: the finger moves back to where it went down, stays still, and lifts there. A dragged thing then goes back where it came from. This covers Stop (Volume Down twice, a spoken stop), a closed session, and no line for `HELD_MAX_MS` (new, 60 s: a model's answer can take a while). It is the client's clean-up, not a command, so it runs although Stop refuses every command. A let-go that comes back cancelled counts as done.
   - When the user touches the screen (the Stop button too), or the screen goes off or locks, Android cancels the touch itself. The client dispatches nothing (rule 11) and counts the finger as up: at once for the screen, and for a touch when its next part comes back cancelled, which is reported as interrupted by the user, as today.
   - After the client let a finger go, the brain must not go on believing it is held. The trace of step 2 settles how it learns this (the nack's `released` list, `client.state`), and a test covers it.
5. **Prompt** (`_ANDROID_PROMPT`). Add the three lines, worded for touch: `move X Y` aims at a point without touching; `hold mouse` puts the finger down there, and it stays down into the next turn; `release mouse` lifts it where it is. Add two short paragraphs:
   - *Placing something exactly* (a game piece, a slider, an item in a list): `move` to it, `hold mouse`, `move` to where it should go, and end the turn with the finger down. In the next screenshot find the thing itself: many apps draw it above the finger, and games mark where it would land. If that is not the place, `move` again by the difference; when it is, `release mouse`. For a thing that must be pressed long before it moves, write `wait 600` after `hold mouse`. Use `drag` for a quick swipe.
   - *Games:* one move per turn, then look; `wait` while things still move; keep what you learn in a `note` (how far above the finger a piece is drawn, how big a cell is); if the game needs faster reactions than this allows, say so and stop.

   The v1 test that the Android prompt holds neither `hold mouse` nor `move X Y` (`tests/test_android_platform.py:35`) changes on purpose; the other desktop words stay excluded.
6. **Fixture board.** A new screen behind the extra `board`: a grid of cells and a tray with one piece, drawn by one custom view. A touch on the piece picks it up. While held it is drawn a fixed distance above the finger, and the cell it would land in is marked. On lift it drops into that cell; it goes back to the tray when it is outside the grid or the touch is cancelled. Read-out: "board: tray", "board: over R,C", "board: in R,C".
7. **README, known limits.** Each placed piece takes two or more model requests and several seconds. A game that needs quick reactions, or whose board never stops moving (the brain refuses to act on a spot that changed since the model looked), cannot be played. A drop that the gate wants confirmed loses its finger when the user touches Allow. How well it plays depends on the model.

**Check.** Device tests against the board, in Drive:
- `move`, `hold mouse`, `move`, `release mouse`, aimed with the piece's distance above the finger allowed for, puts the piece in the aimed cell;
- after `hold mouse` and `move` with no release, the read-out says "over R,C" and a frame taken then shows the piece there; a second `move` changes the cell; `release mouse` drops it there;
- Stop while holding: the piece is back in the tray, and the read-out never showed "in". The same when `HELD_MAX_MS` passes (shortened for the test) and when the session closes;
- a line that acts while a finger is down is refused; `hold mouse` is refused in Background and Guide and touches nothing in Dry-run; a `move` whose path leaves the scope is refused and the finger stays; `hold mouse` aimed at the bubble is refused (rule 5).

Brain tests: the three lines and both paragraphs are in the Android prompt and not in the desktop ones; an Android session lets `hold mouse` through after a `move`; a run that ends with the button held sends the `move` back and `release mouse` to an Android session. All earlier checks still pass. The APK is copied to `dist/freefall-phase11.apk`.

## Phase 12: permanent listening, the two words, steering, memory

Read first: `Voice.kt`, `Overlay.listen()` and the bubble's touch handling, `FreefallService.task()`, `toRunningTask()` and `stop()`, `Session.sendText()`, `MemorySet` in the schema, `memory_hint` and the task history in `src/freefall/server/session.py`, `is_stop` in `src/freefall/audio/utterance.py`.

1. **What a heard sentence may do** is one pure function in `:core`, tested with `FakeRecogniser`. The work word matches at the start or the end of a sentence, ignoring case, punctuation, spaces inside the word, and a "hey" or "ok" before it.

   | Freefall is | Heard | Result |
   |---|---|---|
   | Idle | "freefall, open the clock" | A spoken task "open the clock", in the remembered mode and scope |
   | Idle | "freefall" alone | The sentence heard in the `BEFORE_WORD_MS` (20 s) before it becomes the task; if there is none, the bubble says how to give one |
   | Working | The stop word alone ("stop", "freefall stop") | Stop, the client's own |
   | Working | "freefall, cancel" or another of upstream's stop phrases | Stop |
   | Working | "freefall, make it 6 instead" | A steer (step 3) |
   | Either | Anything else | Nothing. It is kept for 20 s in memory as "the sentence before", then dropped |
   | Either, hold-to-talk | Any sentence (the hold addresses Freefall, no word needed) | Idle: a task, as in v1. Working: a stop phrase stops, anything else steers |

   Upstream's stop phrases come from the brain's own `is_stop`, through a small `is_stop(text)` function added to `android_brain.py`. While a confirmation is waiting, Freefall counts as working: voice can stop, which answers no, and can never answer yes.
2. **The listening loop** (`Overlay.kt`, `Voice.kt`). A switch `Settings.alwaysListen`, off by default. While it is on, the loop calls the existing `recogniser.listen()` again and again (one on-device session per call, at most `LISTEN_MAX_MS`).
   - The microphone is open only while: the screen is on and unlocked (the check in `Acting.kt:55`); no call is on (`AudioManager.getMode()` is normal); the microphone is allowed; a recogniser exists; Freefall's task box and consent question are closed. The existing `ACTION_SCREEN_OFF` receiver (`Overlay.kt:300`) ends the running session at once; listening starts again on `ACTION_USER_PRESENT`.
   - While Freefall speaks a reply, and for `SPEAK_GUARD_MS` (700) after, only the stop word counts, so it never obeys its own voice. `AndroidSpeaker` needs a "speaking now" flag for this.
   - A hold on the bubble takes the microphone from the loop and gives it back afterwards.
   - Errors: nothing heard, try again at once; busy, too many requests, disconnected: wait and try again; no language model, no permission, or `LISTEN_ERRORS_MAX` (5) errors in a row: switch off and show the reason on the bubble. Never start a download.
   - The bubble shows when the microphone is open.
   - `ponytail:` words said between two sessions are lost. Upgrade: one long session with `RecognizerIntent.EXTRA_SEGMENTED_SESSION`, if the phone's recogniser supports it.
3. **Steering** (`FreefallService`). Stop the running task, wait until it has ended, then start a new one in the same mode and scope. Its text is the first request, then "The user added while this was running:" and every addition since, newest last. `ponytail:` the model starts again from the screen as it is now. Upgrade: steering inside the brain (upstream's `add_utterance`).
4. **Memory.** The service keeps the last 10 messages given to Freefall (typed tasks, spoken tasks, steers) in memory only. Before each task's text, `Session` sends them as `memory.set {text}` (a new message in `:core`; oldest first, cut to the schema's 2000 characters keeping the newest). The brain then also keeps its own short history of finished tasks, which makes follow-ups like "now the same for 6" work. `memory_hint` says the memory comes "from the user's Mac": make it say phone in Android sessions.
5. **In the app** (`MainActivity`, "Voice" section, and the task box).
   - "Keep listening" switch. The first time it is turned on, this text is shown and needs a yes, which is stored: "While the screen is on and unlocked, the microphone stays open and your phone turns speech into text. Android shows its microphone dot. No sound leaves the phone. Only what you say to Freefall, with your word, becomes a task and goes to your model provider, together with the last 10 things you asked it. Everything else is dropped after a few seconds and never saved. Anyone the microphone hears can give a task with your word, so risky steps still ask on the screen, by touch. Listening uses more battery."
   - Two text fields, the work word and the stop word, and a "Try your words" line that shows the last sentence heard while this screen is open, so the user can pick words their phone hears well.
   - "Freefall remembers" with the remembered messages and a Forget button.
   - A quick "Keep listening" switch in the task box, shown once the text above was accepted.
6. **README.** The steps under "By the user, on their phone". For an Honor: let Freefall run in the background (Settings, Apps, App launch, manage manually), or the system may switch the service off; this is advice to check on the phone. *Verify on the phone:* whether the recogniser makes a sound each time a session starts. If it does, report it; the long session of step 2 is the first thing to try.

**Check.** `:core` tests: every row of the table; a sentence not said to Freefall sends nothing to the socket; `memory.set` goes out before the text, holds at most 10 messages and at most 2000 characters; a steer sends a stop and then one new task holding both texts, in the same mode and scope. App tests, with a fake in `Overlay.recogniser` as the Phase 8 tests do: the loop does not listen with the screen off, the phone locked, the box open or the switch off, and listens again after unlock; while Freefall speaks only the stop word acts; a hold on the bubble still works with the loop on; the switch needs the yes first; with the confirmation pill up, "allow" and "yes" change nothing and the stop word answers no; no heard sentence and no remembered message is in logcat or the app's files. Brain tests: the memory hint says phone for Android; `is_stop` through the bridge. All earlier checks still pass. The APK is copied to `dist/freefall-phase12.apk`.

## Phase 13: the makeover, then the hand-over

Read first: `app/Sources/FreefallClient/UI/Theme.swift` (colours at lines 16 to 33, type sizes, motion times), `BuddyViews.swift`, `docs/favicon.svg`, and the pictures of the Mac app in `assets/` (`freefall-app-states-dark.png`, `freefall-app-popover-light.png` and `-dark.png`, `freefall-app-confirm-light.png`, `freefall-app-onboarding-light.png`). They are the look to match.

1. **Colours and theme.** `res/values/colors.xml` and `values-night/colors.xml` with upstream's palette, and a Material 3 theme for the activity in `themes.xml` (the dependency `com.google.android.material:material:1.13.0` is already there). The overlay windows use the same colours: through a `ContextThemeWrapper` if Material widgets work in an overlay window (*verify*), otherwise framework widgets with shape drawables. Sizes stay in `Tuning.kt`.
2. **Surfaces.**

   | Surface | New look |
   |---|---|
   | Bubble | The drop from `docs/favicon.svg`. Its colour follows the state: idle and working `canopy` (working with a moving ring), microphone open `sky` with a ring, waiting for the user or paused `hold`, error `cutaway`, done `landed`. The label is a capsule beside it |
   | Stop | A red pill. The red stays `0xFFD93025` |
   | Task box | A dark rounded panel; the four modes as chips with one line each on what the mode does; scope; the listening switch; Go |
   | Confirmation pill, consent question | The same panel; Allow and Cancel as pill buttons; the countdown as a ring |
   | Dry-run and Guide marks | Kept. The Dry-run mark stays `0xFF00C853` |
   | The app's screens | A set-up checklist at the top (service on, key saved, microphone, Drive); each section a card with a status chip; Last task; the version |
   | Launcher icon | Adaptive: the drop on the brand gradient, with a monochrome layer |
3. **Motion.** Short fades and scale changes (upstream's 120 to 240 ms); none when the system's animator scale is 0.
4. **Accessibility.** Text contrast at least 4.5 to 1, measured: white on `canopy` is about 3 to 1, so text on orange uses the dark ink colour. Touch targets at least 48dp, content descriptions kept, usable at 200% font size, light and dark.
5. **Must not change.** Everything the tests pin: the bubble at the right edge near mid height, at least 48dp and inside `ownRects`; the texts "Listening", "Freefall", "Stop", "What should Freefall do?", a content description that starts with "Freefall" and contains "hold to talk", the consent lines, the message constants; the two colours above; the pill never covers Stop; the box cannot open while Stop shows. Rules 4 and 5: the whole area of every touchable window is in `ownRects` before the window shows, and nothing is drawn outside a window's bounds (no shadow that could reach a frame).
6. **Design review, without a pause** (the user's decision after approval: no waiting for their yes; the recommended look, Freefall's own, is used). After restyling, take emulator screenshots in light and dark of every bubble state, the task box, the pill, the consent question, the app's screens and the launcher icon. Compare them with the pictures named under "Read first" and with steps 1 to 5, fix what does not match, and go on to the hand-over. The screenshots go into the phase report. This session checks them again and shows them to the user together with the finished app; changes the user then asks for are a follow-up.
7. **Hand-over**, as Phase 9 of PLAN.md: a clean build, everything under "Verification" against the release build, the APK checked with `apksigner` and `aapt2`, the README brought up to date (what is new, the user's steps, known limits, device facts, and rules 12 to 14 in its table "Rules → named tests"), `dist/freefall-v2.apk` with its SHA-256.

**Check:** see "Verification".

## Changes to "Rules that must hold"

Rules 1 to 11 of PLAN.md stay, with their named tests. Two get an addition, and three are new. Each has a named test, added by the phase that brings the behaviour.

- **Rule 1, addition:** Dry-run is the default until the user picks another mode; the pick is remembered, also for spoken tasks.
- **Rule 7, addition:** a finger that Freefall holds down is lifted where it went down, dropping nothing, when the task stops or ends.
- **12.** Speech that is not said to Freefall starts nothing, goes to no brain and no provider, and is never written to disk or to the log.
- **13.** Voice can stop a task and can never approve anything: confirmations and consent are answered by touch only. The microphone is closed while the screen is off, the phone is locked or a call is on.
- **14.** What Freefall remembers (the last 10 messages, the last-task record) lives in memory only, is never written to disk or to the log, and the user can clear it.

## Not in this plan

- **Setting an alarm without touching the clock** (Android's set-alarm request). It needs a third permission and a new command, and exact scrolling is the general fix.
- **Listening while the screen is off or the phone is locked**, and telling the user's voice from other voices.
- **Steering inside the brain**, so that a running task takes the new sentence without starting again.
- **Fast games, and games whose board never stops moving.** Nothing here loosens `stale_target`.
- **Memory that survives a restart** of the phone or the service.
- **iOS, Google Play, a signing key of the user's own:** as in PLAN.md.
- **Three open points from version 1**, unchanged until the user decides: the limit on how long the model may look, whether an unreadable window may be left black (it would change rule 4), and which model does the safety check.

## Verification

Commands as in the README's "The checks": Gradle in `clients/android/` with `JAVA_HOME` and `ANDROID_SERIAL=emulator-5584` set, the emulator started with `./emulator.sh`, the brain checks through `./brain-checks.sh`.

| Check | Command | Passes when |
|---|---|---|
| Brain | `./brain-checks.sh` | No new failures against the baseline; `tests/test_android_platform.py` passes with the new cases |
| Session logic and voice routing | `./gradlew :core:test` | The v1 tests, the routing table, memory and steering pass |
| On the emulator | `./gradlew :app:connectedAndroidTest -PtestBuildType=release` | The v1 suite and the new tests pass: exact scroll, the wheel, the board and the held finger, the listening loop with a fake recogniser, the remembered mode, the last-task record |
| Rules | The two Gradle commands | Every rule, 1 to 14, has a named test that passes |
| The APK | `./gradlew clean :app:assembleRelease`, then `adb install -r` on the emulator | Signed, not debuggable, both ABIs, exactly two permissions, installs over v1, and the app starts |

**By the user, on their phone** (the only place where the Honor's wheels, the game and real speech can be tested; the emulator has no sound):

| After phase | Steps |
|---|---|
| 10 | Install `freefall-phase10.apk` over the app. In Drive: "set an alarm for 5 am". Pick Drive once in the task box, then hold the bubble and speak a task: it runs in Drive. If something fails: open Freefall, "Last task", Copy, and paste it into this session |
| 11 | Set "Longest task" to 15 minutes, open the game, and in Drive: "play this game". Watch whether it picks a piece up, pauses, and lets go on the right cells. If not, copy "Last task" |
| 12 | Voice, "Keep listening" on. Say "freefall, open the clock". While it works, say "stop". Start again and say "freefall, make it 6 instead". Say something without the word: nothing happens. Lock and unlock: the microphone dot goes and comes back. Note whether the phone makes a sound each time listening restarts |
| 13 | The finished app, with the screenshots of the design review |

## After approval

This session runs the plan as it ran version 1. It gives one phase at a time to an Opus 5.5 agent (`model: "opus"`), with this plan, PLAN.md, the README and the earlier phase reports as the brief, and re-runs each phase's check itself before accepting the phase. Version 1's phases took one to two hours each.

After each phase it tells the user the APK's path and the phone steps, and goes on with the next phase without waiting. What the user reports from the phone goes into the phase in progress or the next one. It waits for the user only at the stop conditions. The design of Phase 13 is not one of them: the user asked for no pause there, so the recommended look is built and they see it with the finished app.

Not assumed, each needs the user's yes:

- **Installing builds on their phone over USB** and reading Freefall's own log lines from it.
- **A test with a real model on the emulator.** The scripted test model cannot act in Drive, so only a real model can show whether the new prompt lines make a model set a wheel or place a piece. It would run on the fixture's wheel and board screens, needs a key from the user again, and costs a few cents. Without it, the user's phone is the first test with a real model.
