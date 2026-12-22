# Freefall for Android

Freefall's agent on an Android phone: you give a task in words (typed in a floating bubble, or
spoken), and a model from a company you choose looks at the screen and shows, or takes, each step.
The brain runs inside the app; an accessibility service reads the screen and acts. Android 14 or newer.

The APK is `clients/android/app/build/outputs/apk/release/app-release.apk` once built (see Build).
It holds both ABIs (`arm64-v8a` for phones, `x86_64` for the emulator), is not debuggable, and is
signed with the debug key of the machine that built it. The plan it follows is `PLAN.md` for
version 0.1 (phases 1 to 9) and `PLAN-v2.md` for version 0.2 (phases 10 to 13); version 0.3 fixes
what runs with a real model got wrong and has no plan. Each phase's APK is kept in `dist/` and
installs over the one before.

This first part is for someone with the APK and a phone. The rest of the file, from "`:core`
(phase 3)" on, is the record of each phase.

## What's new in 0.3

Version 0.3 fixes what 21 runs of version 0.2 with a real model got wrong ("What runs with a real
model changed" has each run). Its APK is `dist/freefall-v3.apk` (not committed; built as under
Build). It installs over 0.2 and keeps its settings and saved key.

- **It notices that it is finished more often.** It compares the screen with the task before each
  step, judges a step only on a picture taken after it, and knows its own steps by name
  (`press #19 (button "OK")`, not only the number). "Set an alarm for 5 am" ended cleanly in
  7 of 7 runs; in 0.2 it was 1 of 10.
- **Whole phone has the list of buttons too.** Until 0.2 only This app had it. A window that is
  still opening is waited for, at most a second, and is no longer black in the picture.
- **A refused step gets another try.** The model is told why and looks again; the third refusal in
  a row ends the task. A "no" from you still ends it at once.
- **A scroll that moves nothing is told as that**, and the model is told which way is which.
- **Dry-run shows its marks with This app too.** It marks the steps on the screen you are on, once,
  and then says in words what would follow.
- **The bubble shows what the model says when it is done**, such as the answer to your question.
- **The question before a risky tap names what is tapped**: `click 129 308 left (button "8:30 AM")`.
- **A tap you allow happens.** When the question's own box covered the spot, the brain refused the
  allowed tap and asked again.

## What's new in 0.2

The APK of version 0.2 is `dist/freefall-v2.apk` (not committed; built as under Build). It
installs over 0.1 and keeps its settings and saved key.

- **Exact scrolling, pickers, longer tasks** (phase 10). Drive scrolls lists and wheels by as much
  as the model asks; a task may run 2, 5 or 15 minutes; the box's mode and scope are remembered,
  for spoken tasks too; "Last task" in the app shows what the last task did, with Copy.
- **Placing things exactly** (phase 11). In Drive the model can put a finger down, move it, look,
  and let go only then: a piece can be set down on the right cell.
- **Keep listening** (phase 12). With the switch on, say "freefall, …" to give a task, "freefall,
  …" while it runs to add to it, and "stop" to stop it; anything else does nothing. Freefall
  remembers the last 10 things you asked, in memory only, with Forget.
- **A new look** (phase 13). The drop shows the state by its colour; Stop is a red pill above it
  that stays where it is; the task box, the pill and the consent question are dark rounded panels;
  the app's screen has a "Set up" list and a card for each part; a launcher icon. Two things work
  differently since the review of phase 13: the task box opens at the top and the bubble is away
  while the box is open, and the keyboard's own key gives the task, as Go does.

## Build

Gradle commands run here, in `clients/android/`, with JetBrains Runtime 21 (the system JDK is too new):

```bash
export JAVA_HOME=~/.local/share/JetBrains/Toolbox/apps/android-studio/jbr
./gradlew clean :app:assembleRelease          # the APK that ships
./gradlew :core:test :app:assembleDebug :fixture:assembleDebug
```

`local.properties` (not committed) holds `sdk.dir`. The build needs the repository's `.venv` (see
`PLAN.md`, "This machine": Chaquopy uses it as its build Python), and the first build downloads the
Python wheels from PyPI and chaquo.com. The release APK is signed with this machine's debug key
("Where this machine differs from PLAN.md" says which file that is here).

A bare Python 3.12 `.venv` is enough for the APK. `:core:test` also starts the real brain, so it
needs the brain's packages in that `.venv`. In the repository's root:
`uv pip install --python .venv/bin/python -e ".[dev]"`

## Install

**Way 1, with a cable (the tested way).** Turn on USB debugging in the phone's developer options,
connect it, then from `clients/android/`:

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

`-r` keeps the app's settings and saved key when it replaces an older install. Android does not
mark an app installed this way as restricted, so its accessibility service can be switched on
straight away (seen on the emulator, in Android's own Settings screen: "Switching the service on
by hand" under "Hand-over (phase 9)" in Device facts).

**Way 2, from the file (*unverified* here; what is known comes from the user's own phone).** Copy
`app-release.apk` to the phone and open it in a file manager. Android asks whether that app may
install unknown apps: allow it, for this install. Then:

- Google Play stopped the first install from the file on the user's phone ("app not downloaded",
  told by the user); the user then got the app installed. Why it was stopped was not looked into
  here. The likely cause is Play Protect, which does not know an app that is not from Play.
  Install only an APK you built yourself or got from someone you trust, and allow only this one
  app; leave Play Protect on.
- An app installed from a file is restricted (Android 13 and later): its accessibility service
  is greyed out until you open Settings, Apps, Freefall, the three-dot menu at the top right, and
  choose **Allow restricted settings**. Freefall's screen says the same under "Accessibility
  service". The wording of that menu on a real phone was not seen here.
- When the service was switched on, Android warned that access to this permission "can put your
  financial info at risk" (told by the user). It is Android's warning for any accessibility
  service that can read and control the screen, which this one does while a task runs.

## Set-up

The app's screen starts with a "Set up" list: the service, a key, the microphone and Drive, each
with a check mark when it is done. A tap on a line goes to its card below, where it is done.

1. **The first screen.** Open Freefall. It says what the app does, what its accessibility service
   does (reads the screen and the text of apps; sends them to the provider you pick, and only
   while a task you gave runs; taps and types in Background and Drive), and what the microphone
   is used for. **Agree** opens the rest of the app; **Not now** closes it. Nothing else opens,
   and no bubble shows, until Agree.
2. **The service.** Under "Accessibility service", press **Open accessibility settings**, pick
   Freefall in the list, switch it on and confirm. (Installed from the file: allow restricted
   settings first, see Install.) Back in Freefall the status line says the service is on, and the
   bubble shows at the right edge of the screen.
3. **The provider and key.** Under "Models", pick the provider (OpenRouter, OpenAI, Anthropic,
   Gemini, DeepSeek or Vercel AI Gateway), paste its API key and save it. The key is stored
   encrypted with a key in the Android Keystore, is never shown again (Replace and Remove stay),
   and goes only to that provider, while a task runs. A model name is optional ("The provider's
   default model."), except for Vercel AI Gateway, which has no default.
4. **The task box's defaults.** Under "The task box", the mode and scope the box starts with:
   Dry-run and Whole phone unless you change them.
5. **Drive (optional).** Under "Drive", the switch **Let Drive touch the screen for me**, off by
   default. Without it a Drive task is refused.
6. **Voice (optional).** Under "Voice", **Allow the microphone**. The section says whether the
   phone has on-device speech recognition (without it voice is off). **Speak replies** is off by
   default; it turns itself back off when the phone has no installed voice that works offline.

## Giving a task

- **Where.** Go to the home screen or the app you want help with, then tap the bubble. Never give
  a task over Freefall's own screen: it is black and untouchable to the model, so the app refuses
  the task at once and says where to go ("The capture fix").
- **The box.** Write the task, pick a mode and a scope, press **Go**.
  - **Dry-run** (the default) marks where it would tap and does nothing. It sees only the screen
    you are on: it marks the steps there, once, and says in words what would follow.
  - **Guide** points and talks (a labelled dot for about 6 s) and does nothing.
  - **Background** acts inside one app through accessibility actions, without touching the screen.
    It always uses the This app scope.
  - **Drive** taps, swipes and types anywhere, as the model decides. It needs the Drive switch.
  - **Whole phone** (the default) lets the model see every app on screen; **This app** binds the
    task to the app in front when the task is given, and nothing else reaches the model. In both
    the model gets a picture and a numbered list of the buttons and texts in it.
  - **The pick is remembered.** Go stores the mode and the scope: the box opens on them next time,
    and a spoken task uses them. A new install starts in Dry-run and Whole phone, and Drive still
    needs the Drive switch.
- **Longest task.** In the app, under "The task box": 2, 5 (the default) or 15 minutes. A task
  ends when it runs that long or after a number of model turns: 40 for 5 minutes, 120 for 15. At
  2 minutes the brain keeps its own turn limits (10 in Drive, 6 otherwise). Longer tasks make
  more requests to your model provider, and each one is billed.
- **Placing things, and games** (Drive). The model can put a finger down, move it, look, move
  again and only then let go, so a piece can be set down exactly. Before such a task: set
  "Longest task" to 15 minutes; drag the bubble away from the part of the screen the task works
  in (a point under Freefall's own windows is refused, and the third refusal in a row ends the
  task); set the phone's screen timeout long, because Freefall does not keep the screen on; and
  do not touch the app while Freefall works in it (on Android 16 Freefall is not told about a
  touch). Each placed piece takes two model requests or more. Fast games, and boards that never
  stop moving, cannot be played ("Known limits (phase 11)").
- **Last task.** The app's screen shows what the last task did, under "Last task": the version,
  mode and scope, your request, each step with its result, what the model said, how it ended and
  how long it took. Typed text shows as its length only. **Copy** puts it on the clipboard so you
  can paste it when something went wrong; **Clear** removes it. It is kept in memory only: it is
  gone when Freefall's service stops, and it is never saved or sent anywhere.
- **Consent.** Before the first picture goes to a company, a question names it. **Allow** (a tap
  in its first half second is not counted), **Cancel**, Back, Stop, or no answer within 60 s is
  no. The answer is remembered; a company not named before is asked about again.
- **Stop.** While a task runs, a red **Stop** shows above the bubble, and stays at that spot
  whatever the bubble says. It, or **Volume Down twice** within a second, ends the task at once;
  it also answers an open question or pill with no.
- **The confirmation pill.** Before a step the brain counts as risky, a pill shows what it would do,
  a countdown, **Allow** and **Cancel**. No answer in time is Cancel; the model cannot press it. A
  tap by its place names what is there: `click 129 308 left (button "8:30 AM")`.
- **Voice.** Hold the bubble (about 0.4 s, or your own touch-and-hold delay when longer), say the
  task, let go. The words show in the bubble and start a task with the mode and scope last picked
  in the box. While a task runs, "stop" (or "cancel", "never mind") stops it, and anything else
  steers it: the task stops and starts again with both sentences. A hold does nothing while the
  box, the consent question or the pill is up.
- **Keep listening** (under Voice, off by default; it asks for a yes first). While the screen is on
  and unlocked and no call is on, Freefall listens without a hold. Start or end a sentence with
  your work word ("freefall, open the clock") to give a task, or while one runs to add to it
  ("freefall, make it 6 instead"); say your stop word ("stop") alone to stop it. Anything said
  without the word does nothing and is kept nowhere. Voice never answers a question. Both words
  can be changed, and "Try your words" shows what the phone hears. The task box has the same
  switch.
- **Freefall remembers** the last 10 things you asked it, typed or said, and sends them to your
  model provider with each new task, so "now the same for 6" works. They are kept in the phone's
  memory only; **Forget** clears them.
- **The bubble** shows the state (Idle, Listening, Thinking, Working, Paused, Done, Error), the step and the
  model's latest words; an error is shown whole, and so is what the model says when it is done, such
  as the answer to your question. With no task running it names the mode a spoken
  task will use ("Spoken tasks: Dry-run"). Drag it anywhere. The drop beside it says the state by
  its colour: orange idle and working (with a turning ring while a task runs), blue while it
  listens (a still blue ring while Keep listening is on), amber when it waits for you or is
  paused, red-pink with "!" on an error, green with a check when done.

## The user's test with a real model

The last row of `PLAN.md`'s "Verification": nothing here has run on a real phone. With your own key
(it costs a little money), the release build installed and set up as above, in this order:

1. **Dry-run.** From the home screen, with Dry-run and Whole phone, give "open Settings and turn on
   dark mode". The consent question comes first and names your provider alone ("The safety checker" says
   why no other company is named). Then a label under the status bar names the first step ("Dry-run:
   open Settings", about 1.2 s), and the task ends Done, with the steps that would follow in words
   in the bubble; nothing on the phone has changed. Given on the first page of Settings, a dashed
   circle with a label lies on the row it would tap. On the emulator with DeepSeek the first answer
   came after about 1 s.
2. **Guide (optional).** On the first page of Settings, with Guide: "Where do I change the
   wallpaper". A labelled dot lies on the right row for about 6 s.
3. **Drive.** Turn on the Drive switch. From the home screen, with Drive and Whole phone: "open
   Settings and turn on dark mode". It must complete: dark mode on, the task Done (about 27 s on
   the emulator).
4. **The confirmation pill.** Give a task whose last step cannot be taken back, in an app where
   nothing is lost if it happens, for example in a notes app with Background: "delete the first
   note". Before that step the pill shows the step, a countdown, Allow and Cancel. Press Cancel, or
   let it run out: the step is not taken. (On the emulator a pill came for `press return` in a
   Background search.)
5. **Stop.** Turn dark mode off by hand, give the Drive task of step 3 again, and press Stop after a
   few seconds: the bubble shows Paused and no step follows. Then the same with Volume Down pressed
   twice quickly (the phone's own keys were never tried; "Known limits").
6. **Voice.** Under Voice, press "Allow the microphone" and allow it: the line says "The
   microphone is allowed." and the button goes. Over another app, hold the bubble, say a short
   task, let go: `Listening` while held, then your words in the bubble, then the task in the box's
   default mode. Give a Background task and, while it runs, hold the bubble and say "stop": Paused,
   and no further step. Turn on "Speak replies" (if it turns itself off, note its sentence), give a
   task, and check that its lines are spoken and that Stop silences them at once. Turn on airplane
   mode and say a task again: the words must still come (on-device only; the task itself then
   fails for want of a network). Then Keep listening: the steps under "By the user, on their
   phone" in the phase 12 section.
7. **What to note.** For each step: what the bubble said, the phone, its Android version. If a
   task says "No picture of the screen: …", or a hold says "Listening failed (Android's speech
   error N)." or error 9 with the microphone allowed, note it whole; with a cable,
   `adb logcat -s Freefall` has every look's times (`look <ms> ms …`) and why a look gave no
   frame, and `adb shell dumpsys activity processes freefall.android` the line with `Capability`
   (the voice section's "Manual steps on a real phone" says why).

**What 0.2 adds, on the phone** (`PLAN-v2.md`, "Verification"; none of it was tried on a phone):

| Part | Steps |
|---|---|
| Install | `freefall-v3.apk` over the app: settings and key are kept |
| Exact scrolling (10) | In Drive: "set an alarm for 5 am" (with 0.3 it ended cleanly in 7 of 7 runs on the emulator). Pick Drive once in the task box, then hold the bubble and speak a task: it runs in Drive. If something fails: open Freefall, "Last task", Copy, and paste it where you report it |
| Placing (11) | "Longest task" 15 minutes, open the game, in Drive: "play this game". Watch whether it picks a piece up, pauses, and lets go on the right cells. If not, copy "Last task" |
| Keep listening (12) | The eight steps under "By the user, on their phone" in the phase 12 section |
| The look (13) | The steps under "By the user, on their phone" in the phase 13 section |

## The checks

**Version 0.3**, on its final sources (22 Dec 2026):

| Check | Command | Result |
|---|---|---|
| The APK | `./gradlew :app:assembleRelease`, copied to `dist/freefall-v3.apk`; `apksigner verify`, `aapt2 dump badging` (build-tools 36.1.0) | verifies (v2 scheme only, one signer); versionCode 14, versionName 0.3; only `INTERNET` and `RECORD_AUDIO`; not debuggable; `arm64-v8a` and `x86_64`; 56857855 bytes, SHA-256 `fbe7026cc9a2c11247479a50c25f9c77ae475c960b182578d35da746c94affc6`; the device suite below tested these same bytes |
| `:core` tests | `./gradlew :core:test` | 79 tests, 0 failures |
| Device suite, release | `./gradlew :app:connectedAndroidTest -PtestBuildType=release` | "Finished 179 tests on emulator-5584 - 16", BUILD SUCCESSFUL in 9m 59s; result XML 177 tests, 0 failures, 0 errors, 2 skipped (the same two as below); no screenshot answer lost |
| Brain checks | the commands of `./brain-checks.sh`, with pytest's files in ten parts at once | pytest 5269 passed, 49 skipped; cargo 188 passed, 0 failed, 1 ignored; the release test 2 passed |
| Install over 0.2 | `adb install -r` over a `dist/freefall-v2.apk` that was set up and in use | "Success"; versionCode 13, then 14; the service, the provider, the saved key and the Drive switch were kept, and the last three runs with a real model used them |
| Runs with a real model | "What runs with a real model changed", "The runs" | the table there |

The device suite needs an app without settings of its own. After runs by hand, uninstall it first:
a session log left switched on made two tests fail.

The rest of this section is the review of phase 13, which is version 0.2. It was
run in `clients/android/` with `JAVA_HOME` set and the test emulator up (`./emulator.sh`), on the
final state of that review (21 Dec 2026), one after another, after the last source
change and starting from a clean build. The device suite runs against the release build, as
`PLAN.md` asks; it installs both fixture apps first.

| Check | Command | Result |
|---|---|---|
| The APK | `./gradlew clean :app:assembleRelease`, copied to `dist/freefall-v2.apk`; `apksigner verify`, `aapt2 dump badging` (build-tools 36.1.0) | verifies (v2 scheme only, one signer); versionCode 13, versionName 0.2; only `INTERNET` and `RECORD_AUDIO`; not debuggable; `arm64-v8a` and `x86_64`; 56857859 bytes, SHA-256 `8e95112f9591fe2a7579c9367be9965eecfed0a7f4cdd61942750a5f34f7cf21`; the device suite below tested these same bytes |
| `:core` tests | `./gradlew :core:test --rerun-tasks` | BUILD SUCCESSFUL in 16s; 73 tests, 0 failures |
| Device suite, release, twice | `./gradlew :app:connectedAndroidTest -PtestBuildType=release` | first: "Finished 172 tests on emulator-5584 - 16", BUILD SUCCESSFUL in 8m 53s; result XML 170 tests, 0 failures, 0 errors, 2 skipped (`realTouchCancelsAGestureAndNacks`, `keylessHttpsReachesTheDefaultProvider`). Second: the same, "Finished 172 tests", BUILD SUCCESSFUL in 8m 59s; 170 tests, 0 failures, 0 errors, the same 2 skipped. The emulator lost 1 screenshot answer in the first run and 2 in the second ("Device facts", "Window pictures"); no test failed for it |
| The review's eight device tests, five times | the same, with the review's five new tests and the three it changed (below) as the class filter | 8 tests, 0 failures, each of five runs in a row |
| The step that was refused, 150 times | `OverlayTest.allowLetsTheBrainsStepAct` alone, in a fresh process each time | failed in 12 of 150 runs without the review's change to how a tree is read, in 0 of 150 with it. Run before the review's later changes, which do not touch the reading of trees |
| Brain checks | `TMPDIR=<a scratch folder> ./brain-checks.sh` | "brain checks passed", no second tries: pytest 5258 passed, 49 skipped in 431.35s; cargo 188 passed, 0 failed, 1 ignored; the release test 2 passed |
| Install over earlier versions, airplane mode | `adb install` of `dist/freefall-phase8.apk` (versionCode 1), then of `dist/freefall-phase12.apk` (12), each followed by `adb install -r dist/freefall-v2.apk` and `adb shell am start -W -n freefall.android/.MainActivity` | "Success" each time; versionCode 13; the app opened on `MainActivity`; then uninstalled, airplane mode off again |
| Real presses in the task box | a test of the review's that is not kept, on the release build of the same sources: the task typed with `input text`, then `input tap` on Gboard's own key (upright), `input tap` on the "GO" of Android's full-screen editor (turned), `input keyevent 66` (Enter) | 3 tests, 0 failures: each press closed the box and gave the typed task once (a Dry-run mark came, one message was remembered) |

Not run: anything on a real phone, with real speech or with a model; the look on a launcher that
themes icons.

**The review of phase 13** did not run the phase's checks again on its commit as it came. It
started from the failure the phase had reported (the first run of the device suite in the phase's
own table, below) and from the phase's pictures, which it took again, also on a display of a
phone's size (360 x 800 dp; the emulator's is 411 x 914 dp). It changed six things in the app,
added five device tests, changed three, and corrected this file where it differed. The brain's
sources did not change. The table above is from after that. A first complete run of the same
checks, before the last two changes (the bubble that makes way, the keyboard's key), had passed
as well: 169 tests in the device suite then, 0 failures in both runs.

- **A step was refused now and then although nothing on the screen had changed.** This is the
  failure the phase saw once in its device suite. When two readers ask an app for its tree at the
  same moment, Android can answer one of them with nothing for a node that is there ("Device
  facts", "Trees", two readers at once), and the app has several readers: the frame loop, a
  step's own look at its element, a Background step's walk to its node, and the check for
  password fields under a mark. The read then gave up and the step was answered `stale_target`; a
  Background step's walk left such a node out without a word. Both now ask once more for that one
  node (`child(n, i)` in `Seeing.kt`). The readers have been in the app since version 1; how often
  this happened before phase 13 was not measured. The new
  `SeeingTest.twoReadersAtOnceEachGetTheWholeTree` failed before ("TreeUnreadable: a node went
  away while it was read").
- **The bubble's drop was pushed off the screen when only the state word changed.** The title
  kept the width it was last measured with ("Device facts", "The look", a text that fills its
  parent), so "Thinking" in a window sized for "Idle" put most of the drop beyond the right edge.
  The label's three lines are now each as wide as their own words.
  `OverlayTest.theBubbleFitsItsTitleWhenOnlyTheTitleChanges` failed before ("timed out after 5000
  ms waiting for: Thinking alone in a capsule 230 px wide, with the whole drop at the screen's
  edge").
- **Allow could count on a panel that was still fading in** (rules 3 and 6). Allow counted half a
  second after its panel was added. With the system's animations slowed down the fade lasts
  longer than that, and a touch on a panel that had barely appeared was a yes. Allow now counts
  once the panel is whole and has been up for the settle time and the fade's own time
  (`settled()` in `Overlay.kt`), on the pill and on the consent question.
  `OverlayTest.anAllowOnAPanelThatStillFadesInIsNotCounted` was not run against the phase's code
  as it came: it was seen failing with the new condition on the panel being whole taken out again
  ("an Allow on a panel that was at most 0.12178773 visible was counted").
- **The task box cut through the bubble's label.** The box opened an eighth of the screen's
  height down and is the window on top: with the Keep listening row it covered 41 dp of the
  bubble's label on the emulator's display. It now opens at the top, under the status bar, and
  since on a display of a phone's size it still reached 43 dp into the label, the bubble is away
  while the box is open (the box's head carries the drop and the name) and comes back where it
  was when Close, Back or Go take the box down. A tap on the bubble therefore only opens the box;
  it used to close it too. `OverlayTest.theBubbleMakesWayForTheTaskBoxAndComesBack` failed before
  ("timed out after 5000 ms waiting for: the bubble away while the box is open"), and so did
  `rule5_ownWindowsAreBlackInFramesAndInNoTable` as changed ("the bubble is up with the box").
  `AppShellTest.theQuestionAndTheBoxFitATurnedScreen` with its new line failed while the box
  opened at the very top ("the box Rect(1394, 32 - 2400, 828) is on the status bar, 74 px high").
- **The keyboard could cover Go.** On a display of a phone's size with 200% text the keyboard
  covers the box's Close and Go, and the keyboard's own key only closed the keyboard. That key
  now gives the task, as Go does, and so does Enter on a real keyboard. The box is not made
  smaller ("Known limits (phase 13)"). `OverlayTest.theKeyboardsOwnKeyGivesTheTask` failed before
  ("timed out after 5000 ms waiting for: the box closed by the keyboard's key"). It calls the
  field's editor action itself; real presses are in the table above.
- **A line from the task before stayed under a typed task.** The bubble's caption (what was
  heard, or the last reply) was cleared for a spoken task only, so a typed task ran under an old
  line until its first reply; this was so since version 1. `Overlay.go()` clears it.
  `OverlayTest.rule1_theBoxDefaultsToDryRunAndWholePhone` with its new lines failed before
  ("expected:<...ard false, caption '[]'> but was:<...ard false, caption '[an older line]'>").
- **This file.** The phase's edit had rewritten the Brain-checks rows of four earlier records;
  they are as they were again. The entries of "Known limits (phase 13)" on the marks, the turned
  box and the Keep listening row are corrected. A comment in `MainActivity.kt` named a test class
  that does not exist.
- **The phase's two look tests were tried with a break each.** With the app's buttons made 40 dp
  high, `AppShellTest.everyTouchTargetIsAtLeast48dp` failed ("under 48 dp: [MaterialButton
  'Agree' 231x105, ..."); with the dark palette's `ink2` set to the light palette's value,
  `AppShellTest.everyTextColourKeepsItsContrast` failed ("under 4.5 to 1: [dark ink2 on surface
  2.60, dark ink2 on sunken 2.84]"). Both passed again with the breaks taken out.
- **`OverlayTest`'s set-up closes a task box that a failed test left open.** Otherwise the test
  after it failed too, for a reason of its own.
- **The pictures were taken again** on the review's final sources: 100 at 411 x 914 dp
  and 104 at 360 x 800 dp (light, dark, 200% text, turned, both marks while they are
  up). They are kept with the review's report, not in the repository. What they showed and was
  left as it is: "Known limits (phase 13)".
- **The rule tests were counted again** from the result files: 95 (`:core` 24, device 71), at
  least one for each rule from 1 to 14, all passed. None was added or taken out.
  `rule1_theBoxDefaultsToDryRunAndWholePhone` checks one thing more, and
  `rule5_ownWindowsAreBlackInFramesAndInNoTable` looks at the box and at the bubble one after the
  other, since they are no longer up together.

What phase 13 itself reported on its final state (21 Dec 2026, before the review) is kept for the
record; its APK was replaced by the review's build. It ran its checks one after another, and its
table says what ran before its last source change:

| Check | Command | Result |
|---|---|---|
| `:core` tests | `./gradlew :core:test --rerun-tasks` | BUILD SUCCESSFUL in 15s; 73 tests, 0 failures (run twice, the second after the last source change) |
| Device suite, release, after the last source change | `./gradlew :app:connectedAndroidTest -PtestBuildType=release` | three runs. The first: "Finished 167 tests on emulator-5584 - 16", BUILD FAILED in 9m 37s, 1 failure: `OverlayTest.allowLetsTheBrainsStepAct` timed out (60 s) waiting for "Results for Jev"; its log shows a "no frame: ... cannot be read (a node went away while it was read)" and then no more looks. Not seen before or since. The second and third: "Finished 167 tests", BUILD SUCCESSFUL in 8m 31s and 8m 35s; result XML 165 tests, 0 failures, 0 errors, 2 skipped (`realTouchCancelsAGestureAndNacks`, `keylessHttpsReachesTheDefaultProvider`). Two earlier runs, before the last change (the button gap), gave the same: 165, 0 failures, 2 skipped |
| `OverlayTest` five times, after that failure | the same, with `OverlayTest` as the class filter | 25 tests, 0 failures, each of five runs in a row (1m 16s to 1m 20s) |
| The two new tests, five times | the same, with the two as the filter | seen failing first (below), then 2 tests, 0 failures, each of five runs |
| Brain checks | `TMPDIR=<a scratch folder> ./brain-checks.sh` | "brain checks passed", run once, before the last source change (a gap in the app's screen, which the brain does not use); no second tries: pytest 5258 passed, 49 skipped in 435.53s; cargo 188 passed, 0 failed, 1 ignored; the release test 2 passed |
| The APK | `./gradlew clean :app:assembleRelease`, copied to `dist/freefall-v2.apk`; `apksigner verify`, `aapt2 dump badging` (build-tools 36.1.0) | verifies (v2 scheme); versionCode 13, versionName 0.2; only `INTERNET` and `RECORD_AUDIO`; not debuggable; `arm64-v8a` and `x86_64`; the drop as its icon; 56858035 bytes, SHA-256 `50520d029503013539afae2c8b1cdae5667698b9cd5a16e48c7d804be5d2e73c` |
| Install over earlier versions, airplane mode | `adb install` of `dist/freefall-phase8.apk` (versionCode 1), then of `dist/freefall-phase12.apk` (12), each followed by `adb install -r dist/freefall-v2.apk` | Success both times; versionCode 13; the app's screen opens (`MainActivity` resumed) |

Not run: anything on a real phone, with real speech or with a model; the look on a launcher that
themes icons.

Each of the phase's two new tests was seen failing first: `everyTextColourKeepsItsContrast` with the
dark `ink2` taken out of `values-night` ("dark ink2 on surface 2.60, dark ink2 on sunken 2.84"),
`everyTouchTargetIsAtLeast48dp` on the box's field as it was (121 px, a fault from before the
makeover, now fixed) and again with the set-up lines' least height taken out (912 x 79 px). Each
then passed five times in a row. The rule tests were counted again from the sources: 95, as
before; none was added, changed in what it proves or taken out. Five lines of existing tests
changed, because Stop is now a window of its own: `stopShown()` in `OverlayTest`, `AppShellTest`
and `VoiceTest` asks whether Stop's window is up (`ov.bubble.stop.isAttachedToWindow`) where it
asked about the bubble's; `OverlayTest.stopIsGivenBackWhenATaskIsCancelledAsItStarts` the same;
`OverlayTest.rule5_ownWindowsAreBlackInFramesAndInNoTable` checks Stop's window besides the
bubble's.

The checks of the review of phase 12 (21 Dec 2026) are kept for the record:

| Check | Command | Result |
|---|---|---|
| `:core` tests | `./gradlew :core:test --rerun-tasks` | BUILD SUCCESSFUL in 15s; 73 tests, 0 failures (`HeardTest` 21) |
| Device suite, release, twice | `./gradlew :app:connectedAndroidTest -PtestBuildType=release` | first: "Finished 165 tests on emulator-5584 - 16", BUILD SUCCESSFUL in 9m 2s; result XML 163 tests, 0 failures, 0 errors, 2 skipped (`realTouchCancelsAGestureAndNacks`, `keylessHttpsReachesTheDefaultProvider`). Second: the same, "Finished 165 tests", BUILD SUCCESSFUL in 8m 49s; 163 tests, 0 failures, 0 errors, the same 2 skipped |
| The review's four device tests, five times | the same, with the three new tests of `VoiceTest` and `rule13_aCallClosesTheMicrophone` as the class filter | 4 tests, 0 failures, each of five runs in a row |
| Brain checks | `TMPDIR=<a scratch folder> ./brain-checks.sh` | "brain checks passed", no second tries: pytest 5258 passed, 49 skipped in 436.85s; cargo 188 passed, 0 failed, 1 ignored; the release test 2 passed |
| The APK | `./gradlew :app:assembleRelease`, copied to `dist/freefall-phase12.apk`; `apksigner verify`, `aapt2 dump badging` (build-tools 36.1.0) | verifies (v2 scheme); versionCode 12, versionName 0.2; only `INTERNET` and `RECORD_AUDIO`; not debuggable; `arm64-v8a` and `x86_64`; 56819893 bytes, SHA-256 `1a5fe2452b0b4c2637cf053fb86f894ab133761fa96df1ee0292695028d907db` |
| Install over phase 11 | with the emulator in airplane mode: `adb install dist/freefall-phase11.apk`, `adb install -r` the new APK, `adb shell am start -n freefall.android/.MainActivity` | "Success" both times; versionCode 11, then 12; the app opened on `MainActivity`; then uninstalled, airplane mode off again |

Not run: anything with real speech, a real call's sound, or on a real phone; a model.

**The review of phase 12** first ran the phase's checks again on its commit as it came: `:core`
73 tests, 0 failures; the release device suite "Finished 162 tests", 160 in the result XML, 0
failures, the same 2 skipped; the brain checks passed (pytest 5258 passed, 49 skipped; cargo 188
passed, 0 failed, 1 ignored; the release test 2 passed). It then changed five things in the app,
added the test the phase had said was missing, and corrected this file where it differed. The
brain's sources did not change. The table above is from after that.

- **The stop word said twice did not stop.** "stop stop" and "Stop! Stop! Stop!" were taken for
  other speech: the stop word was compared with the whole sentence. `stopAlone` in `Heard.kt` now
  compares word by word, so the stop word alone, said once or several times, stops; "stopping",
  "stop sign" and "non stop" still do not. `HeardTest.working_theStopWordAloneStops` failed on its
  new lines before the change ("expected: <Stop> but was: <Other>").
- **A call did not close a hold on the bubble** (rule 13). A call closed the loop's session and
  refused a new hold, but a hold under way kept the microphone until the finger lifted.
  `Overlay.modeChanged` now cancels it too. `VoiceTest.rule13_aCallClosesTheMicrophone`, with a
  hold added, failed before ("timed out after 2000 ms waiting for: the hold's session closed").
- **With Freefall's own screen open, a spoken stop stopped nothing** (rule 7). While "Try your
  words" shows, what the loop hears is shown there and starts nothing; that held back the stop
  word as well, so a task that ran behind the app's screen could not be stopped by voice, nor a
  waiting confirmation answered no. A stop now acts there as everywhere; everything else still
  starts nothing, and the line under the fields says so. `VoiceTest.rule7_tryYourWordsActsOnNothingButAStop`
  failed before ("the stop word did not answer no expected:<false> but was:<null>").
- **Idle, a stop phrase became a task.** With nothing running, "freefall, cancel" started a task
  named "cancel" (upstream's stop phrases were asked about only while working), and a held "stop"
  started a task "stop". Now a stop word or stop phrase said to Freefall while idle does nothing,
  by the loop and by a hold. Upstream's `is_stop` is asked about every sentence said to Freefall,
  and still never about other speech (rule 12; `HeardTest.upstreamsStopIsAskedOnlyAboutSpeechSaidToFreefall`
  is unchanged). `HeardTest.theOpenChoices` failed before ("expected: <Drop> but was:
  <Task(text=stop)>"), and so did `VoiceTest.idleAStopPhraseStartsNoTask` ("a stop phrase became
  a task: Freefall 0.2, dry-run, Whole phone").
- **A stop word that could never be heard was accepted.** "hey", "ok", "okay" and "please" are
  skipped before the stop word is compared, so a stop word "ok", "please" or "please stop" could
  be saved and would never have stopped anything. "Save words" now refuses it and says why; a
  work word may be one of these. `HeardTest.wordsThatCannotBeUsedAreRefusedWithAReason` failed
  before ("ok ==> expected: <That stop word would never be heard: …> but was: <null>").
- **The steer's wait had no test** (the phase's "one break failed nothing").
  `VoiceTest.aSteerWaitsUntilTheTaskHasStopped` steers a scripted task that is in a `wait`. With
  the wait taken out of `FreefallService.steer` it failed ("steer() came back while the task
  still ran: [Listening, task:active, Thinking, Working]"). No app code changed for it.
- **One of the review's own tests had a bug.** In the second of five runs
  `aSteerWaitsUntilTheTaskHasStopped` failed with a `ConcurrentModificationException`: it counted
  the labels it had seen while the app added one. It now counts a copy. The app was not at
  fault; the five runs of the table are from after this.
- **Three of the phase's tests were broken again on purpose,** one line each. With the heard
  sentence written to the log, `VoiceTest.rule12_speechNotSaidToFreefallStartsNothingAndIsKeptNowhere`
  failed ("'quoyehkpz' is in logcat"). With the loop not looking at the screen,
  `VoiceTest.rule13_theLoopListensOnlyWhileTheScreenIsOnUnlockedAndTheBoxClosed` failed ("a
  session opened with the screen off expected:<3> but was:<8>"). With Forget not clearing,
  `AppShellTest.rule14_rememberedMessagesAreInMemoryOnlyAndForgetClearsThem` failed ("timed out
  after 5000 ms waiting for: forgotten"). Each line was put back (the two source files had the
  same checksums before and after) before the runs of the table.
- **Left as they are** and written under "Known limits (phase 12)": a recogniser that stays busy
  is tried again without end; the first sentence said to Freefall waits for Python; a steer in
  the first moment of a task may be refused.
- The list of rule tests was built again from the sources (95 tests; 94 before the review) and
  compared with the result files and with the table below: every one ran and passed, and the
  table names every one under its class.

What phase 12 itself reported on its final state (21 Dec 2026, before the review) is kept for
the record: `:core` 73 tests, 0 failures, six runs; the release device suite twice, "Finished 162
tests", 160 in the result XML, 0 failures, the same 2 skipped; its ten new device tests (8 of
`VoiceTest`, 2 of `AppShellTest`) five times in a row, 0 failures; the brain checks passed with
the numbers of the table; the brain's two Android test files (`tests/test_android_platform.py`,
`tests/test_android_brain.py`) five times, 51 passed each. Its APK was replaced by the review's
build.

The phase's first two whole runs had the same one failure, `AppShellTest.keepListeningNeedsTheYesAndTheWordsAreChecked`
("timed out after 5000 ms waiting for: the loop's microphone open"): in the whole suite
`AppShellTest` runs before `VoiceTest`, whose setup is what grants the microphone, so the loop
never opened. Alone, or after `VoiceTest`, it had passed. The test now fakes the permission with
its fake recogniser (and puts it back); it passed alone on a fresh install, and the phase then
ran all of its checks again.

Each of the phase's new tests was seen failing first, with the line it guards taken out: every one
of the 21 `HeardTest` tests (21 breaks of `Heard.kt` and `Session.kt`), the 10 device tests (12 breaks of
`Overlay.kt`, `FreefallService.kt` and `MainActivity.kt`) and the brain tests (3 breaks). One break
failed nothing: a steer that does not wait for the task to end ("Where phase 12 differs"; the
review added the test for it, above). Each line was put back, and the files' checksums compared
with those before.

The checks of the review of phase 11 (21 Dec 2026) are kept for the record:

| Check | Command | Result |
|---|---|---|
| `:core` tests | `./gradlew :core:test --rerun-tasks` | BUILD SUCCESSFUL in 15s; 52 tests, 0 failures |
| Device suite, release, twice | `./gradlew :app:connectedAndroidTest -PtestBuildType=release` | first: "Finished 152 tests on emulator-5584 - 16", BUILD SUCCESSFUL in 7m 38s; result XML 150 tests, 0 failures, 0 errors, 2 skipped (`realTouchCancelsAGestureAndNacks`, `keylessHttpsReachesTheDefaultProvider`). Second: the same, "Finished 152 tests", BUILD SUCCESSFUL in 7m 34s; 150 tests, 0 failures, 0 errors, the same 2 skipped |
| The held-finger tests, five times | the same, with the 12 held-finger tests of `ActingTest` as the class filter (phase 11's eleven and the review's one) | 12 tests, 0 failures, each of five runs in a row |
| Brain checks | `TMPDIR=<a scratch folder> ./brain-checks.sh` | "brain checks passed", no second tries: pytest 5252 passed, 49 skipped in 434.45s; cargo 188 passed, 0 failed, 1 ignored; the release test 2 passed |
| The APK | `./gradlew :app:assembleRelease`, copied to `dist/freefall-phase11.apk`; `apksigner verify`, `aapt2 dump badging` (build-tools 36.1.0) | verifies (v2 scheme); versionCode 11, versionName 0.2; only `INTERNET` and `RECORD_AUDIO`; not debuggable; `arm64-v8a` and `x86_64`; 56770741 bytes, SHA-256 `6225ebfd03c2e63ba5b6b70a8e3fa145b4aee25ad7e6c8f119671169260a8c15` |
| Install over phase 10 | with the emulator in airplane mode: `adb install dist/freefall-phase10.apk`, `adb install -r` the new APK, `adb shell am start -n freefall.android/.MainActivity` | "Success" both times; versionCode 10, then 11 (versionName 0.2); the app opened on `MainActivity`; then uninstalled, airplane mode off again |

**The review of phase 11** first ran the phase's checks again on its commit as it came: `:core`
50 tests, 0 failures; the release device suite "Finished 151 tests", 149 in the result XML, 0
failures, the same 2 skipped. It then changed one thing, settled one question the phase had left
open, and corrected this file where the answer differed. The table above is from after that.

- **A finger could stay down after the task had ended,** for up to `HELD_MAX_MS` (60 s): when the
  phone refused the brain's own move back, and when the brain's let-go was still in the client's
  queue as the task's last label came. `Session.handle` now lets a held finger go at that label
  ("The task's end" in the phase 11 section). `SessionTest.rule7_theTaskEndingLetsAHeldFingerGo`
  and `…_theTaskEndingMidLineLetsAHeldFingerGo` both failed before the change ("expected: <1>
  but was: <0>"), and `ActingTest.rule7_theTaskEndingLetsAHeldFingerGo` failed with the new line
  taken out ("expected:<board: [tray]> but was:<board: [over 2,2]>"). What the brain sends was
  read off three tests of the brain, written for the review and not kept: after a `click` or a
  `move` that the client refuses while the button is held, the brain sends the move back and
  `release mouse`; when the client refuses that move back, no release follows.
- **Does a touch by the user end a held finger?** The phase assumed the system would report it
  and had not tried. A temporary test with a touchscreen of its own (uinput) showed that Android
  16 reports nothing ("A real touch, the review's probe" under "Device facts"; "Where phase 11
  differs"; "Known limits (phase 11)"). No code changed. The test is not kept: it needs a second
  input device, and what it measured is in "Device facts".
- **Three of the phase's tests were broken again on purpose,** one line each, after the two
  whole runs. With `Session.stop` not letting go,
  `SessionTest.rule7_stopLetsAHeldFingerGoAndTellsTheBrain` failed ("expected: <1> but was:
  <0>"; two more Stop tests failed with it, because the same call stops the running line). With
  `Hands.letGo` dispatching although the screen is off,
  `ActingTest.rule11_screenOffWhileHeldDispatchesNothingAndCountsTheFingerUp` failed
  ("dispatched with the screen off expected:<2> but was:<3>"). With the guard on `hold mouse`
  taken out, `ActingTest.rule5_aHoldOnTheBubbleIsRefused` failed ("expected off_target_window");
  the emulator was in airplane mode for these two, since a hold that reaches the bubble could
  open the recogniser. Each line was put back (the changed source files had the same checksums
  before and after), and `:core:test` (52 tests) and the three device tests passed again before
  the APK was built.
- The list of rule tests was built again from the sources (87 tests; 84 before the review) and
  compared with the result files and with the table below: every one ran and passed, and the
  table names every one under its class.

Not run in the review: `tests/test_android_platform.py` five times on its own (it ran once,
inside the brain checks); a new test with the system's animations on; anything on a real phone,
with a real model or in a real game.

The checks of phase 11 as it came (21 Dec 2026, before the review; its APK was replaced by the
one above) are kept for the record:

| Check | Command | Result |
|---|---|---|
| `:core` tests | `./gradlew :core:test --rerun-tasks` | BUILD SUCCESSFUL in 14s; 50 tests, 0 failures (five runs in a row before it, the same) |
| Device suite, release, twice | `./gradlew :app:connectedAndroidTest -PtestBuildType=release` | first: "Finished 151 tests on emulator-5584 - 16", BUILD SUCCESSFUL in 7m 30s; result XML 149 tests, 0 failures, 0 errors, 2 skipped (`realTouchCancelsAGestureAndNacks`, `keylessHttpsReachesTheDefaultProvider`). Second: the same, "Finished 151 tests", BUILD SUCCESSFUL in 7m 31s; 149 tests, 0 failures, 0 errors, the same 2 skipped |
| The held-finger tests, five times | the same, with the 11 new tests of `ActingTest` as the class filter | 11 tests, 0 failures, each of five runs in a row |
| Brain checks | `TMPDIR=<a scratch folder> ./brain-checks.sh` | "brain checks passed", no second tries: pytest 5252 passed, 49 skipped in 434.51s; cargo 188 passed, 0 failed, 1 ignored; the release test 2 passed |
| `tests/test_android_platform.py`, five times | `.venv/bin/python -m pytest tests/test_android_platform.py` (repository root) | 36 passed, each of five runs in a row |
| The APK | `./gradlew :app:assembleRelease`, copied to `dist/freefall-phase11.apk`; `apksigner verify`, `aapt2 dump badging` (build-tools 36.1.0) | verifies (v2 scheme); versionCode 11, versionName 0.2; only `INTERNET` and `RECORD_AUDIO`; not debuggable; `arm64-v8a` and `x86_64`; 56770741 bytes, SHA-256 `6ea72c52de536d9ee6be600c920ae3e2275d1993ba6a3858ccc0334f74672605` |
| Install over phase 10 | with the emulator in airplane mode: `adb install -r dist/freefall-phase11.apk` over `dist/freefall-phase10.apk`, `adb shell am start -n freefall.android/.MainActivity` | "Success" both times; versionCode 10, then 11 (versionName 0.2); the app opened on `MainActivity`; then uninstalled, airplane mode off again |

Each new test was seen failing first, with the line it guards taken out (19 device and `:core`
tests, and the brain tests with five breaks; a sixth, `_held_at` not cleared by the let-go, did not fail
its test, because the release's own answer clears it too, and a break of `Session.label` clearing
`held` was used instead). Not run: a new test with the system's animations on (none of them
involves a moving window), and anything on a real phone. Failures seen while the phase was built,
all fixed before the runs above: the first run of the new tests had two (the test's own window
landed 136 px lower than asked, under the status bar; and a moment of screen-off did not cancel the
held touch, which led to the "stale" finger), and a broken bound in the never-answered test hung
its first version (the app was force-stopped after 213 s; the test now waits for Stop with its
own limit).

The checks of the review of phase 10 (21 Dec 2026, on its final state) are kept for the record:

| Check | Command | Result |
|---|---|---|
| `:core` tests | `./gradlew :core:test --rerun-tasks` | BUILD SUCCESSFUL in 14s; 42 tests, 0 failures |
| Device suite, release | `./gradlew :app:connectedAndroidTest -PtestBuildType=release` | "Finished 140 tests on emulator-5584 - 16", BUILD SUCCESSFUL in 6m 42s; result XML 138 tests, 0 failures, 0 errors, 2 skipped (`realTouchCancelsAGestureAndNacks`, `keylessHttpsReachesTheDefaultProvider`) |
| The scroll and finger tests, five times | the same, with 13 tests of `ActingTest` as the class filter: the scrolls, the gesture in parts, the lift | 13 tests, 0 failures, each of five runs in a row |
| The Stop tests, five times | the same, with `OverlayTest`'s `rule7_stopComesInAtOnceWithAnimationsOn`, `thePillDoesNotCoverStop` and `rule7_stopHoldsItsPlaceWhateverTheBubbleSays` and `VoiceTest.rule7_stopDuringListeningCancelsTheRecogniser` as the class filter | 4 tests, 0 failures, each of five runs in a row |
| Brain checks | `TMPDIR=<a scratch folder> ./brain-checks.sh` | "brain checks passed", no second tries: pytest 5241 passed, 49 skipped in 424.13s; cargo 188 passed, 0 failed, 1 ignored; the release test 2 passed |
| The APK | `./gradlew :app:assembleRelease`, copied to `dist/freefall-phase10.apk`; `apksigner verify`, `aapt2 dump badging` (build-tools 36.1.0) | verifies (v2 scheme); versionCode 10, versionName 0.2; only `INTERNET` and `RECORD_AUDIO`; not debuggable; `arm64-v8a` and `x86_64`; 56754357 bytes |
| Install over v1 | with the emulator in airplane mode: `adb install dist/freefall-phase8.apk`, `adb install -r dist/freefall-phase10.apk`, `adb shell am start -n freefall.android/.MainActivity` | "Success" both times; versionCode 1 and versionName 0.1, then 10 and 0.2; the app opened on `MainActivity`; then uninstalled |

**The review of phase 10** ran the checks again on the phase 10 fix and changed three things.
Each has its test, seen failing on the old behaviour first.

- The first whole run had one failure, `VoiceTest.rule7_stopDuringListeningCancelsTheRecogniser`:
  a real tap missed Stop, which had moved under a changed text. Stop is now above the text
  ("Stop holds its place" in the phase 10 section).
  `OverlayTest.rule7_stopHoldsItsPlaceWhateverTheBubbleSays` failed on the old layout, and the
  voice test then passed five times of five.
- The next whole run had one failure, `OverlayTest.thePillDoesNotCoverStop`, which then failed
  alone four times of four: its swipe, sent as Stop came in, went to the launcher under the
  bubble. Freefall's windows no longer slide ("Device facts": a window that moves and changes
  size at once); `OverlayTest.rule7_stopComesInAtOnceWithAnimationsOn` failed with that line
  taken out. The pill test now waits 300 ms before it touches the bubble ("Known limits (phase
  10)": the first moments after Stop comes or goes).
- A finger whose part was answered late was taken as lifted, and stayed down. The lift is now
  sent all the same. `ActingTest.rule7_aLateAnswerStillLiftsTheFinger` and
  `…_aGestureTheSystemNeverAnswersDoesNotHoldUpStop`, which now counts the dispatcher's calls,
  both failed against the old lift and passed five times each with the new one.

The list of rule tests was built again from the sources (74 names) and compared with the result
files and with the table below: every one ran and passed, and the table names every one.

The review of phase 9, below, had 119 device tests and pytest 5230 passed; it is kept for the record.

**The review of phase 9** ran the checks again, on the same commit and the same APK file (the
device suite did not rebuild it: same SHA-256 before and after). `:core:test --rerun-tasks`: 42
tests, 0 failures. The release device suite: "Finished 121 tests", BUILD SUCCESSFUL in 5m 40s;
result XML 119 tests, 0 failures, 0 errors, the same 2 skipped. The brain checks: "brain checks
passed", no second tries; pytest 5230 passed, 49 skipped in 428.09s; cargo 188 passed, 0 failed,
1 ignored; the release test 2 passed. `apksigner` and `aapt2` gave the facts listed under
"Hand-over (phase 9)", and `keytool` showed the signing certificate to be the one in
`~/.config/.android/debug.keystore`. The list of rule tests was built again from the sources (67
names) and compared with the result files and with the table below: every one ran and passed,
and the table names every one. A second break of the on-disk test, in the app this time:
with `Screen.encode` writing each frame to `files/last-frame.jpg`, the test failed on that file;
put back, it passed.

**Rules → named tests.** Each of the eleven rules under "Rules that must hold" in `PLAN.md`, and
each rule `PLAN-v2.md` adds or extends (rule 1's addition and rule 14, phase 10; rule 7's
held finger, phase 11; rules 12 and 13 and rule 14's last 10 messages, phase 12), has tests named
after it (`ruleN_…`), and each of them ran and passed in the runs of version 0.3 at the top of
this section. The sources have 96 such tests (95 before 0.3, unchanged by phase 13; 94 before the
review of phase 12, 87 before phase 12, 84 before the review of phase 11, 74 before phase 11).

| Rule | Tests |
|---|---|
| 1 Dry-run is the default | `SessionTest.rule1_dryRunIsTheDefaultAndPostsNothing`, `OverlayTest.rule1_theBoxDefaultsToDryRunAndWholePhone`, `AppShellTest.rule1_theBoxStartsWithTheStoredDefaults`, `VoiceTest.rule1_aSpokenTaskUsesTheStoredDefaultDryRun`; addition (`PLAN-v2.md`): `VoiceTest.rule1_dryRunUntilTheUserPicksAndThePickIsRemembered` |
| 2 Guide never acts | `SessionTest.rule2_guideNeverActsButShows` |
| 3 Nothing captured or sent before consent | `SessionTest.rule3_aThrowingConsentQuestionIsNo`, `…_consentNamesEveryServiceTheBrainReports`, `…_noFrameWhileAskedAndANewNameIsMarkedNew`, `…_nothingIsCapturedBeforeConsent`, `…_recipientNamesFollowTheReference`; `AppShellTest.rule3_anAllowAsTheQuestionAppearsIsNotCounted`, `…_aTaskAsksOnceAndRemembers`, `…_cancelBackNoAnswerAndStopAreNo`, `…_theQuestionNamesEveryCompanyAndNothingGoesBeforeAYes`, `…_theQuestionNamesOnlyTheChosenProvider`; `SeeingTest.rule3_noScreenshotUnlessAsked`; `VoiceTest.rule3_aSpokenTaskAsksBeforeAnyFrame`, `…rule6_rule3_speechAnswersNoQuestion` |
| 4 Password fields never shown | `SeeingTest.rule4_aBusyMainThreadDoesNotLeaveOldMasks`, `…_aMovingPasswordFieldNeverShows`, `…_anUnreadableTreeGivesNoFrame`, `…_aPictureGoesWhereItsWindowIsOrNowhere`, `…_aPictureIsTakenOnlyAfterTheScreenHadTimeToDraw`, `…_aSlowLookDoesNotShowAFieldThatLeftAndCameBack`, `…_aSlowLookGivesAFrameOnlyWithNoPasswordFieldOnScreen`, `…_aWindowThatSlidesUpForTheKeyboardKeepsItsMask`, `…_passwordFieldsAreMaskedAndNotListed`, `…_theKeyboardIsLeftOutWhileAPasswordFieldIsOnScreen`, `…_thePasswordFieldOfAMovingWindowNeverShows`; `OverlayTest.rule4_noMarkOverAPasswordField` |
| 5 The app's own controls are off limits | `SeeingTest.rule5_anOwnWindowThatTakesNoTouchesIsNotInFrames`, `…_ownWindowsAndRectsAreBlackAndNeverTheTarget`, `…_scopeCutsOwnWindowsAndExtraRects`; `OverlayTest.rule5_aWindowAwayFromItsPlaceIsOwnAndPutBack`, `…_ownWindowsAreBlackInFramesAndInNoTable`; `ActingTest.rule5_tapOnOwnWindowIsRefused`, `…_textIsNotTypedIntoOwnEditor`, `…_aHoldOnTheBubbleIsRefused` (phase 11), `…_wholePhoneActsOnElementsButNotOnOwnOnes` (0.3); `VoiceTest.rule5_listeningOpensNoWindowAndTheBubbleStaysOwn`; `AppShellTest.rule5_theAppsScreenIsNeverSeenOrTouched` |
| 6 Every confirmation gets an answer the user could see | `SessionTest.rule6_aQuestionThatCannotBeShownIsNo`, `…_noAnswerInTimeIsNo`, `…_noGestureRunsWhileAConfirmationIsUp`, `…_stopAnswersAnOpenQuestionWithNo`; `OverlayTest.rule6_aPillThatCannotShowIsNo`; `VoiceTest.rule6_rule3_speechAnswersNoQuestion` |
| 7 Stop always works | `SessionTest.rule7_aFrameBeingReadWhenStopComesIsNotSent`, `…_stopInterruptsAWaitAndRefusesWhatFollows`; `OverlayTest.rule7_actingModesAreRefusedWhenStopCannotShow`, `…_stopCannotBeDraggedOffTheScreen`, `…_stopStaysOnScreenWhenTheDisplayTurns`, `…_stopKeepsItsSizeUnderALongError` (phase 10), `…_stopHoldsItsPlaceWhateverTheBubbleSays` and `…_stopComesInAtOnceWithAnimationsOn` (review of phase 10); `ActingTest.rule7_aGestureTheSystemNeverAnswersDoesNotHoldUpStop` (phase 10 fix), `…_aLateAnswerStillLiftsTheFinger` (review of phase 10); a finger that Freefall holds down is lifted where it went down, dropping nothing, when the task stops or ends (phase 11): `SessionTest.rule7_stopLetsAHeldFingerGoAndTellsTheBrain`, `…_closingLetsAHeldFingerGo`, `…_theBrainClosingLetsAHeldFingerGo`, `…_aFingerHeldWithNoLineIsLetGoAfterHeldMax`, `…_theTaskEndingLetsAHeldFingerGo` and `…_theTaskEndingMidLineLetsAHeldFingerGo` (review of phase 11), `ActingTest.rule7_stopLetsAHeldFingerGoWhereItWentDown`, `…_aHeldFingerWithNoLineIsLetGoAfterHeldMax`, `…_closingTheSessionLetsAHeldFingerGo`, `…_aHeldFingerTheSystemNeverAnswersDoesNotHoldUpStop`, `…_theTaskEndingLetsAHeldFingerGo` (review of phase 11); `AppShellTest.rule7_aStopBeforeTheQuestionIsNo`, `…_theStopButtonAnswersTheQuestionNo`, `…_volumeDownTwiceAnswersTheQuestionNo`; `VoiceTest.rule7_stopDuringListeningCancelsTheRecogniser`, `…_tryYourWordsActsOnNothingButAStop` (review of phase 12) |
| 8 Only the brain it started, on loopback | `SessionTest.rule8_aBrainWithoutTheProofGetsNothing`, `…_theSocketIsLoopbackOnly`; `RealBrainTest.rule8_aWrongTokenIsClosedByTheBrain` |
| 9 API keys | `AppShellTest.rule9_aKeyGivenToTheBrainLandsNowhereElse`, `…_aKeyIsStoredEncryptedAndReadBack`, `…_nothingIsBackedUp`, `…_theAppsScreenSavesAndRemovesAKey` |
| 10 This app scope | `ActingTest.rule10_keysAndTextGoOnlyToTheTargetsEditor`, `…_tapOnCoverIsRefusedInThisAppScope`; `SeeingTest.rule10_onlyTheTargetsPixelsAndElements` |
| 11 Nothing while locked or screen off | `ActingTest.rule11_lockedGivesNoFrameAndNoAction`, `…_screenOffGivesNoFrameAndNoAction`, `…_screenOffWhileHeldDispatchesNothingAndCountsTheFingerUp` (phase 11); `VoiceTest.rule11_noListeningWhileLocked`, `…_noListeningWithTheScreenOff` |
| 12 Speech not said to Freefall starts nothing and is kept nowhere (`PLAN-v2.md`, phase 12) | `HeardTest.rule12_speechNotSaidToFreefallSendsNothing`; `VoiceTest.rule12_speechNotSaidToFreefallStartsNothingAndIsKeptNowhere` |
| 13 Voice can stop and never approve; no microphone with the screen off, locked or in a call (`PLAN-v2.md`, phase 12) | `VoiceTest.rule13_theLoopListensOnlyWhileTheScreenIsOnUnlockedAndTheBoxClosed`, `…_aCallClosesTheMicrophone` (a hold under way too: review of phase 12), `…_withThePillUpVoiceCanStopAndNeverApprove` |
| 14 What Freefall remembers stays in memory and can be cleared (`PLAN-v2.md`; phase 10: the last-task record; phase 12: the last 10 messages) | `AppShellTest.rule14_theLastTaskIsInMemoryOnlyAndCanBeCleared`, `…_rememberedMessagesAreInMemoryOnlyAndForgetClearsThem` (phase 12); `HeardTest.rule14_forgetReachesAnOpenSessionAtOnce` (phase 12) |

`SessionTest`, `HeardTest` and `RealBrainTest` are `:core` tests; the rest are device tests and passed in the
release run above. The first column shortens `PLAN.md`'s wording.

## Known limits

The first four are about runs with a real model: 21 of version 0.2 and 19 of 0.3, all with one
model (DeepSeek) on the emulator, on 22 Dec 2026. The four faults of 0.2 that stood here are fixed
("What runs with a real model changed").

- **Only the model says when it is finished.** Nothing checks it ("Hand-over (phase 9)"). In 0.2 it
  often did the job again or undid it. In 0.3 it did the job once and ended by itself in 12 of 15
  Drive runs; the other three, all deletes, stopped at a question that nobody answered. That is few
  runs of a handful of short tasks. Watch it, and press Stop when the job is done.
- **A Dry-run sees one screen.** It marks the steps on the screen it starts on. What it says would
  follow is a guess, made without having seen those screens.
- **It can still pick the wrong step or scroll the wrong way.** One run of 0.3 scrolled the wrong
  way twice before it turned round. It is told when a scroll moved nothing; a wrong tap it has to
  see for itself.
- **A task that says "delete", "send" or "pay" asks before nearly every step.** Only an OpenAI key
  brings a checker that looks at the screen. With any other key the app goes by words, and the
  task's own words count too: "Delete the 8:30 alarm" asked before it opened the alarm, and before
  it pressed Cancel.
- **Signing.** The APK is signed with the building machine's debug key: another machine's build
  cannot update it, and it is not for giving to other people ("Decisions" and "Not in this plan"
  in `PLAN.md`; `app/build.gradle.kts`).
- **Nothing but what the user reported has been seen on a real phone** (see the next section).
- **Capture timings were tuned on the emulator** (`Tuning.kt`): a phone that reads the screen
  slowly sends few frames or none, and says so ("Known limits" under "Seeing" in "Device facts";
  "The capture fix").
- **Real speech has never been heard by the app**: the emulator runs without audio ("Known limits
  (phase 8)").
- **Freefall's windows over other apps are always dark**, whatever the phone's setting; the app's
  own screen follows it ("The makeover (phase 13)").
- **16 KB memory pages.** `libfreetype.so` in the arm64 wheels is aligned to 4 KB pages; on a phone
  with 16 KB pages it would not load. The brain does not use it ("Native library page alignment").
- **Python wheels are pinned by version, not by hash** (`app/build.gradle.kts`, `pip { install("…==…") }`):
  a rebuilt wheel at the same version on PyPI or chaquo.com would be taken as it is.
- **The Gradle task that copies the brain** (`syncBrain`) is hooked to Chaquopy's tasks by their
  names (`merge…PythonSources`, `app/build.gradle.kts`): a Chaquopy release that renames them
  would package an empty or stale brain.
- **Two upstream tests measure wall-clock time** and can fail on a busy machine; the brain-check
  script gives them a second try ("Upstream baseline").
- **Effects that only draw are not followed** (*not checked*): the black mask over a password
  field is drawn at the bounds its node reports. An effect that moves pixels and not the node,
  such as the stretch of a list pulled past its end, could leave a strip of the field outside
  the mask while it lasts ("Seeing (phase 4 …)" in "Device facts", where it says how a password
  field is known).
- **A progress bar is listed as a `slider`**: any node with a range is one (`Seeing.kt`,
  `rangeInfo`), so the model may be offered a control that takes no action.
- **A command whose `mode` this client does not know is dropped whole**: the message does not
  decode (`Protocol.kt`; `Session.readLoop` skips it), nothing acts and no result goes back. The
  protocol has the client's four modes today; it would take a later brain with a fifth.
- **A very long Drive scroll moves less than asked** (phase 10): a scroll that does not fit in the
  room in front of the model's point is done in strokes from that point, at most five; more than
  five strokes' worth moves five strokes' worth. A scroll asked at a point with almost no room in
  front (at the edge of what may be touched) moves little: five strokes of 20 px. A long scroll on a
  wheel can end one value off ("Known limits (phase 10)").
- **The screen's edge** (*not verified*): a scroll or drag that the model itself starts at the
  very edge of the screen may be taken by Android's gesture navigation (home, recents, back). The
  client never moves a start there by itself; the prompt asks for the middle of the list.
- The per-phase limits are listed in each phase's "Known limits": stored consent cannot be seen or
  withdrawn yet, a key or model is not checked until a task runs (phase 7); the pill's two places
  and the turned display (phase 6); a window that cannot be read stops every frame, and a task
  that goes on is not told why it stopped seeing ("The capture fix").

## Never verified on a real phone

Everything above ran on the emulator (`emulator-5584`, Android 16, x86_64). Told by the user from
their own phone, not seen here: the install from the file and Google Play stopping the first try,
the accessibility warning, and the first task's answer quoted under "The capture fix" (whose
cause there is not confirmed). That answer is the embedded brain's own sentence
(`src/freefall/server/session.py`), so the brain started and answered on that phone; the phone's
model and processor are not known here. Not verified at all:

- the restricted-settings step and its wording (way 2 of Install);
- the screen's timings on a phone (looks, frames, the 400 ms and 2500 ms limits);
- the phone's own volume keys for Stop (tested with a virtual keyboard);
- a touch by the user during a Drive gesture: on Android 16 the client is not told (measured on
  the emulator, "A finger held down" in "Device facts"); the nack path is for Android 15 and
  older and was never run;
- the microphone, on-device recognition and spoken replies with real sound;
- the arm64 build itself: every automated run used the x86_64 libraries;
- the look of phase 13 on a real screen, and the themed (monochrome) launcher icon;
- the manual steps above on a real phone. (On the emulator steps 1 to 5 were run by hand with a
  real model, DeepSeek, with Stop by its button: "A real model" in "Device facts". Step 6 needs
  sound, which the emulator does not have.)

The rest of this file is the record of each phase, in order: what was built, how it works, where it
differs from `PLAN.md`, its known limits, and the breaks that showed its tests catch a fault.

## `:core` (phase 3)

Plain Kotlin, no Android: the protocol and the session logic. `./gradlew :core:test` runs on the PC
in about 15 s (42 tests). It needs the repo venv (`.venv/bin/python` at the repo root; Gradle passes
it as `FREEFALL_PYTHON`); without it the tests fail, they never skip.

- `Protocol.kt`: wire types, envelope, `>BdI` media header, owner proof (HMAC-SHA256).
- `Lines.kt`: the line parser (lines.rs plus the show lines `point`, `circle`, `arrow`, `highlight`, `clear`).
  `LinesTest` reads all 20,609 lines of the brain's own parser fixture
  (`clients/brain/lines/tests/fixtures/lines_cases.json`): each is read as the brain reads it, or
  refused. A line the brain accepts in an odd spelling and the phone refuses ends that task with
  `bad_command`; the phone never reads a line differently from the brain.
- `Elements.kt`: frame-to-screen mapping, element table and its privacy rules.
- `Consent.kt`: the consent gate and the names it shows: the planner, the safety check and the
  speech-to-text service as `session.created` reports them (speech-to-text not when `voice_local`
  is true). A job the brain does not report is named "an unknown service". A self-hosted server is
  left out only when its address is `localhost`, `127.x.y.z` or `::1`, read from the text: a name
  is never looked up.
- `Device.kt`: the three device interfaces (`Capture`, `Accessibility`, `Input`), `Hooks` for the UI, and the loopback `Transport`.
- `Session.kt`: one single-use session: create, proof both ways, consent, frames, tables, commands, confirmations, Stop, mode checks.

`RealBrainTest` starts `clients/scripts/fake_brain.py` (the real brain, scripted fake model, no
network beyond 127.0.0.1) once per test, with a random token, an empty environment, and a new
`HOME` and `--data-dir` under `core/build/test-tmp/`. Every outgoing message, fake or real brain,
is checked against `protocol/freefall-protocol.v1.json` (draft 2020-12). Timers are tested in
virtual time.

Pinned versions: OkHttp 5.3.2 (also `:app`'s androidTest), kotlinx.serialization plugin 2.3.20 and
json 1.9.0, kotlinx.coroutines 1.10.2. Tests only: kotlinx-coroutines-test 1.10.2,
com.networknt json-schema-validator 1.5.8 (absent from `:app:dependencies --configuration
releaseRuntimeClasspath`).

Notes for later phases:
- `:app` implements `Capture`, `Accessibility`, `Input` and `Hooks`, builds a `Session` with a
  `LoopbackTransport(port)` and the token the embedded brain started with, calls `start()`, then
  `captureOnce()` on screen changes and a heartbeat while a task runs, `sendText()`, `stop()` and `close()`.
- Coordinates handed to `:core` (node rects, frame region) are screen pixels; `:core` converts.
- A gesture the user interrupts throws `UserInterrupted`; a device refusal throws `DeviceError(code)`.
- Call `captureOnce()` from one loop: two captures at once could send their frames out of order.
  It stamps `captured` before it asks for the picture, and a command's `at` after the gesture has
  ended. The brain needs that order to tell whether a frame shows the result of an input.
- `Input.perform` and `Hooks.confirm` are cancelled by Stop and by the end of the session.
  Cancelling must stop the gesture and take the pill down. The second argument of `confirm` is the
  time the user really has (the brain's countdown, 10 s at most).
- Stop answers every question still up with no, reports the dropped commands, and sends no frame
  until the next `sendText`. Before the brain has proved the token, Stop tells it nothing.
- The embedded brain always runs with speech-to-text off: `android_brain.start` sets `stt: "off"`
  whatever its overrides say (`tests/test_android_brain.py` checks it). The phone turns speech into
  text itself and sends no audio, so `session.created` names no speech service and the consent
  lists none. Keep it that way when phase 7 adds the settings.
- Before an element action (`press #3`, `type #2 "..."`) the session reads the tree again. A tree
  that cannot be read then is answered with `stale_target`, the same as an element that moved: the
  brain looks again and does not end the task.
- Rule tests are named `rule1_`, `rule2_`, `rule3_`, `rule6_`, `rule7_` and `rule8_` in
  `SessionTest` and `RealBrainTest`, and `rule3_`, `rule4_`, `rule5_` and `rule10_` in `SeeingTest`
  (phase 4). Rules 9 and 11 get theirs in later phases.

## Seeing (phase 4)

- `FreefallService.kt`: the accessibility service. It takes no screenshot by itself. `runCaptures`
  calls a capture at the right moments, `ownRects` holds the places of this app's widgets, and
  `screenshots` counts every screenshot asked for.
- `Seeing.kt`:
  - `visibleScope(windows, display, own, target, extra)` decides what the model may see and, from
    phase 5, touch. It works on a window list alone, so tests call it without a device.
  - `readWindows()` gives the window list, top first, read with an empty accessibility cache.
  - `frontTarget()` gives the app in front, for This app scope.
  - `readTree(root, target, passwords)` reads one window's tree and collects its password fields.
  - `place(...)` says where a window's picture goes in a frame, or that it cannot be placed.
  - `Screen(service, target)` implements `Capture` and `Accessibility`; `target` null is Whole
    phone scope. Its other two parameters, `walk` and `shootWindow`, exist for tests (a tree that
    cannot be read or is read slowly, a screenshot answered late or never). A trailing lambda is
    `shootWindow`.
- `Tuning.kt`: every size and timing.
- `:fixture` has a `cover` build type (`freefall.fixture.cover`, label "Cover"): the same activity
  as a floating 480x700 window, another package and uid, for covering the fixture. The connected
  test tasks install both builds first. Boolean extras (`--ez <name> true`) change the activity:
  `secure` (FLAG_SECURE), `no_password`, `hidden_password` (a second password field, marked not
  important for accessibility), `revealed_password` (one that shows its text, `hunter2`),
  `yellow_password` (paints the password field, so a test can count its pixels),
  `moving_password` (the field slides 900 px down), `pan` (keyboard up, content slid up for it)
  and, for the cover, `moving_window` (the window slides up). Movement is computed from
  `SystemClock.uptimeMillis() % 1200`, 600 ms of sliding and 600 ms at rest, not by an animator:
  the tests run with animations off, and a test can aim at one moment of the movement.

### How a frame is made

`Screen.grab()` takes one look at the screen, and a second one if the first ran out of time. A
look does the same in both scopes:

1. It waits until 350 ms (`Tuning.SCREENSHOT_SPACING_MS`) have passed since a screenshot was last
   asked for: the platform refuses a window's screenshot sooner than about 333 ms after its last.
2. It reads the window list and works out the visible scope. An empty scope gives no frame.
3. It reads the tree of every window it will draw, to learn where the window is and where its
   password fields are.
4. It waits `Tuning.SETTLE_MS` (100 ms), so that each app has drawn what its tree already reports.
5. It asks each window for a picture of itself (`takeScreenshotOfWindow`), lowest window first,
   each once. A window whose picture is refused stays black, a protected one at once. One that
   Android has no picture of, most often because it is opening or closing, first gets a second
   (`Tuning.OPENING_MS`): until then the look gives no frame, since a black hole there hid what the
   last step had opened (seen with a real model, which then tapped beside the dialog).
6. It reads the window list and the trees again. If a window or a password field has moved, come
   or gone, there is no frame.
7. If too long has passed since step 2, the look ran out of time and gives no frame. The limit is
   `Tuning.LOOK_MAX_MS` (400 ms) while a password field is on screen, and
   `Tuning.LOOK_MAX_PLAIN_MS` (2500 ms) while none is at either read. Two reads that agree say
   where a password field was at each of them, not in between: a field that left its place and
   came back between two reads far apart was in a picture under no mask (that happened; see
   "Device facts"). The longer limit is for phones that read the screen slowly ("The capture
   fix"); what it gives up is under "Known limits" in "Device facts".
8. It draws the pictures onto a black bitmap, each cut to the scope (one that cannot be placed gets
   the same second as in step 5 and is then painted black), paints every password field black,
   scales the bitmap and encodes it.

A look also runs out of time when a picture's answer has not come by the limit or within
`Tuning.PICTURE_WAIT_MS` (1 s), whichever is sooner, or comes as "too soon". Nothing large is
allocated between the first request for a picture and the last answer: a garbage collection in
that time can lose an answer (see "Device facts").

A look that gives no frame leaves the reason in `Screen.why`, in plain words: the user reads it
when a task gets no picture ("The capture fix"). `grab()` writes it to the log once each time it
changes (`no frame: <reason>`, tag `Freefall`), and each look that came through its second read
in time logs its times (`look <ms> ms: <n> windows, read <a>, wait and pictures <b>, read <c>`).
A window is named there by its kind, its app's package and its place; by its title only when it
has no package.

No picture of the whole display is ever taken. The window list and the positions of nodes can be
half a second old while a window opens, closes or moves, and a picture of the display is not: in
one, a password field can be far from its mask (that happened; see "Device facts"). A window's
picture is placed with the same late position as its masks, so the two stay together.

A frame leaves out, on purpose:

- every window of this app, and the rectangles in `service.ownRects` (rule 5);
- password fields (rule 4): a field marked `isPassword`, or one with a password input type, so a
  field stays masked when a "show password" switch makes its text readable;
- every keyboard, while a drawn window has a password field, because the pop-up of each pressed
  key would spell the password out. The part of the keyboard that takes touches is black;
- a window whose screenshot is refused (`FLAG_SECURE`), and one whose picture cannot be placed for
  longer than a second (it is shown at another size than its own, as under magnification);
- in This app scope, everything but the target app's windows, and the parts of those that another
  window covers (rule 10);
- in Whole phone scope, everything that is not a listed window: the wallpaper, the dimming behind
  a dialog, toasts, the gesture handle, other apps' overlays that take no touches. The home screen
  is icons on black.

### Notes for phases 5 to 7

- Reach the service as `FreefallService.connected.value` (null until the system has connected it).
- `service.runCaptures { session.captureOnce() }` from one coroutine while a task runs; cancel it
  when the task ends. It calls at once, after events (debounced), at least once a second, and after
  a look that gave no frame as soon as the gap allows (five times in a row at most), never two
  starts closer than 400 ms. A second concurrent caller gets `IllegalStateException`, and an
  exception from the capture ends the loop. Nothing else takes screenshots. Since phase 5
  `service.task()` is its one caller (see "Service API"): later phases call `task()`, not this.
- `Screen.grab()` null means "no frame this time" and is normal now and then: the loop calls
  again. The causes: the scope is empty (in This app scope no window of the target is on screen,
  the case to tell the user to open the app); the window list, or the tree of a window to draw,
  could not be read; something moved, came or went while the frame was made; both looks ran out
  of time (a screenshot not answered or "too soon", a slow read). In a device test take frames with
  `Device.grabFrame(screen)`, which tries until one comes.
- A window left black adds no elements to the table: `tree()` walks only the windows that the last
  frame drew. In This app scope the frame's `windows` counts the drawn ones.
- Since 0.3 a Whole phone frame has its table too: the controls of every app but this one, each only
  where no window above covers it. Two things are never in it: a keyboard's keys (they spell what is
  typed) and the status bar. Android 14, and 15 as first released, describe each notification icon
  there with the notification's title, which the picture does not show (read in AOSP's sources,
  `contentDescForNotification`; on Android 16 it is the app's name only). If a tree cannot be read
  for the table, the frame goes without it; This app sends neither.
- Since 0.3 a control without a name of its own goes by the words in it, in both scopes
  (`elementTable()` in `Elements.kt`): Settings' rows, cards and Compose's buttons are clickable
  views whose words are separate texts, so the model read "#9 button" and once took the row next to
  the right one, and the safety gate, which reads names, saw none. The words of another control or
  of a password field in it are left out, and a control that fills more than half of the frame stays
  without a name. So a row whose words hold a risky word ("delete", "send", "payment") now asks
  first. A step on such a row is `stale_target` when any word or digit in it changed since the
  table was sent: its words are all that says which row it is. So a row that counts seconds cannot
  be pressed by its number, only by its place.
- `grab()` must keep returning pixels newer than the moment it was called. `:core` stamps
  `captured` before it calls, and the brain uses the stamp to tell whether a frame shows the
  result of an input.
- What a frame costs is under "Device facts". The settling wait (step 4) and the limit on a look
  (step 7) are safety measures: do not shorten or skip the wait to make frames come faster, do
  not raise the limit without reading its comment in `Tuning.kt`, and put no wait and no slow
  work between the two reads. A grab begins by waiting until 350 ms have passed since a
  screenshot was last asked for, so a test that times a grab, or aims one at a moment of the
  fixture's movement, first lets that run out (`SystemClock.sleep(Tuning.SCREENSHOT_SPACING_MS)`).
- Threads. An accessibility read blocks its thread until the app that owns the window answers,
  for up to 5 s if that app hangs. Run the session, and with it `grab()` and `tree()`, off the
  main thread and one call at a time (`Dispatchers.Default.limitedParallelism(1)` gives both), and
  touch views with `withContext(Dispatchers.Main)`. Keep the main thread free while a task runs,
  and never make it wait for the session: a read of one of this app's own windows from another
  thread is answered by the main thread. While that is blocked the read waits 5 s, and the window
  then counts as another app's, which in Whole phone scope means no frame.
- Nodes. Take nodes only from `readWindows()` and `readTree`, or with `child(n, i)` in
  `Seeing.kt`: a `getChild` with `FLAG_PREFETCH_UNINTERRUPTIBLE`, asked once more without a batch
  when it comes back null ("Device facts", "Trees", two readers at once). `refresh()` is safe too.
  Never use `rootInActiveWindow`, `findFocus`, plain `getChild` or `getParent`: they answer from a
  cache that lags the screen.
- The touch guard of phase 5 takes its region from `visibleScope(...)` with a window list read at
  that moment (`service.readWindows()`), not from the last frame. In Whole phone scope the region
  includes what frames show black for privacy (a keyboard beside a password field, a secure
  window): the model may touch there, it only cannot see there. `ownRects` is exact, because this
  app sets it; the rest of the window list can be half a second old while windows move, so a
  decision about other apps' windows is only as fresh as that.
- The target: call `service.frontTarget()` when the task is given (this app's own windows are
  skipped) and keep it for the task. Its label is the package name when the app is not a launcher
  app: the manifest's `<queries>` lets this app see launcher apps only.
- Phase 5 fills in `Screen.act()`, which throws `DeviceError` now, and adds rule 11: nothing is
  captured and nothing acts while the screen is off or the phone is locked.
- Phase 6. Set `service.ownRects` (screen pixels) before a widget's window shows and whenever it
  moves. Take the rectangle from the view (`getLocationOnScreen`): an overlay asked for at y lands
  136 px lower on this emulator, below the status bar. Give every own window
  `FLAG_NOT_TOUCH_MODAL`: the scope cuts an own window by its bounds and by where it takes touches,
  and a touch-modal window takes them everywhere (*not checked*), so no frame would come while it
  is up. The ink layer takes no touches, so it is not in the window list and is in no frame of
  either scope: PLAN.md's known limit about marks in Whole phone frames no longer applies.
- Phase 7. While one of this app's own screens is up, its window is black in frames but the
  keyboard is not, and a keyboard shows each key as it is pressed. So, with the API key field:
  leave keyboards out of frames while an application window of this app is on screen (one more
  condition where `Screen.grab()` sets `secrets`), make the key field a password field, and add a
  test that types into it during a Whole phone capture.

### Where phase 4 differs from PLAN.md

Each difference is stricter than the plan, for rule 4, 5 or 10.

- Whole phone frames are put together from window pictures, as This app frames are. The plan asked
  for one display screenshot; "How a frame is made" says why not, and what such frames leave out.
- Password fields are also found by their input type, and keyboards are left out while one is on
  screen.
- The service also sets `flagIncludeNotImportantViews`: a password field that an app marks "not
  important for accessibility" is found only with it. Such nodes get no role, so the element
  table lists what TalkBack would.
- Every window of this app's package is outside the scope, not only the bubble, the pill and Stop.
- No frame is made while a window or a password field moves.
- A window shown at another size than its own stays black (since 0.3 after a second without a frame).

### Do the tests notice a break?

`Seeing.kt` was broken on purpose in 32 ways, one at a time (a mask not painted, the second read
removed, the display screenshot put back, the cache not cleared, and so on), and the tests meant
to notice each break were run. 31 breaks made a test fail. The one that did not is the package
check in `Screen.tree()`: `tree()` walks only windows that the frame drew, which are the target's
already, so that check is a second lock on the same door. Four breaks of `FreefallService.kt` (a
screenshot on every event, no gap between captures, two callers at once, no heartbeat) were
noticed the same way.

## Acting (phase 5)

Files: `app/.../Acting.kt` (the executor `Hands`, element lines `FreefallService.act`, rule 11
`screenUsable()`), `Seeing.kt` (`act` and the rule 11 checks in `grab`/`tree`), `Tuning.kt` (the
acting timings), `FreefallService.kt` (the brain and the session), `fixture/.../FixtureActivity.kt`
(the `second` and `play` screens; the default layout is unchanged), `core/.../Session.kt` (scroll
amounts scaled from frame to screen pixels), `app/src/androidTest/.../ActingTest.kt`.

### How a command is carried out and guarded

`:core` checks the mode, the element table and the stale target first, then calls
`Hands.perform` (pointer and key lines) or `Screen.act` (element lines). Every call starts with
rule 11: while the screen is off or the keyguard is locked, `grab()` gives null, `tree()` throws,
and every action gives `bad_command`.

- **Drive** touches through `dispatchGesture`, one stroke of at most 1 s. Every point, and every
  8 px along a drag or swipe path, must lie in `visibleScope(...)` built from a window list read at
  that moment, else `off_target_window`. A long press lasts the long-press timeout plus 200 ms; a
  scroll is a swipe opposite to the amount, centred on the point, shortened until it fits the
  scope. If the system cancels a stroke (a real touch), the command fails with `UserInterrupted`,
  and `:core` sends the nack. No touch is ever injected to cancel one. (Android 16 does not
  cancel it for a touch: "A finger held down" in "Device facts".)
- **Background** touches nothing. A click or scroll goes to the deepest node of the target's top
  window under the point, or its nearest ancestor that takes the action. Only a node that the
  target app itself reports counts: a widget host shows other apps' nodes inside its own window.
  That node must be visible and enabled (`off_target_element`, `element_disabled`). A scroll is
  one page in the direction.
- **Keys and text** go to the editor that has the input connection (polled on the main thread for
  up to 1.2 s), but never to an editor of this app, and in This app scope only to the target's
  (`off_target_window`). The fallback with no connection is SET_TEXT on the focused editable node,
  under the same rule. Return runs the editor action, or else sends Enter. Back is refused when the
  focused window is this app's or, in This app scope, is not the target's. Home is refused while a
  target is bound (`off_target_app`). Password text is never read.
- **open** in Whole phone scope compares the name exactly, ignoring case, with the labels of the
  launcher activities, but not with this app's own (`open_not_found`); the first match wins. In
  This app scope the name must be the session's target name (`off_target_app` otherwise, and for
  any link), and the app is then found by its package, whatever its launcher entry is called.
  Links must be http or https. The activity is started with the launcher's own intent, so an app
  that is already running comes to the front as it is. The wait ends when a window of the app
  shows up, and the answer is `workspace`.
- Element lines: the handle must refresh, and the node must be the target's, or in Whole phone scope
  (since 0.3) any app's but this one's. Press clicks it or its
  nearest clickable ancestor (`ax-press`), Focus gives `ax-focus`, Insert sets the text of an
  enabled, editable node (`ax-value`).

### Service API (for phases 6 and 7)

- `service.hooks`, `service.consentStore` and `service.brainConfig` (JSON overrides for
  `android_brain.start`). The defaults say no to consent and to every confirmation.
- `suspend fun task(text, mode = DryRun, thisApp = false, driveConsent = false)`. The scope is
  Whole phone unless `thisApp`, which binds `frontTarget()`. The open session is used again unless
  the mode, target, Drive consent or brain changed, or it has ended; otherwise the old session is
  closed and a new one made, and `start()` asks for consent. A first frame is sent (the wait for
  it is at most 3 s), then the text. The call returns once the text is sent; follow progress
  through `hooks`.
- What `task()` throws: `SessionRefused` (consent was no, or the brain did not prove the token);
  `IllegalStateException` (This app with no app in front; the service is off; the session closed
  meanwhile); a `PyException` when the brain does not start. A call that is cancelled, also while
  the consent question is open, leaves no session open.
- What it does not throw: a text that the brain refuses comes back through `hooks.error`. A text
  given while a task runs is refused ("busy, stop the active task first") and changes nothing:
  the running task and its frames go on. A missing key and an empty text come back the same way.
- Frames. Each text starts one capture loop, and the loop of the text before it is ended first.
  The loop runs while the brain is busy (label `Thinking` or `Working`, or a task `active` or
  `queued`). It ends 1.5 s after the brain turns idle (`Listening`, `Paused`, or an error with no
  task started), 10 s after a text that the brain never reacts to, or when the session ends.
  Nothing is captured between tasks.
- `stop()` is the user's Stop: no later command acts until the next text. No frame is sent while
  stopped, so after a Stop the first frame of the next task goes out up to about 1 s after its
  text, and the brain waits for it. To stop during set-up (the consent question, the first frame),
  cancel the coroutine that called `task()`, then call `stop()`.
- `shutdown()` closes the session and stops the brain, for the whole process.
- The brain belongs to the process, not to a service instance: one Python and one `android_brain`
  per process (`Python.start` once, a new 64-hex token for each start of the brain). It starts at
  the first task, starts anew at the next task after `brainConfig` changed, and goes on serving
  after the system has made a new service instance. Stopping the old brain closes its session.
- A session belongs to its service instance. When the service is switched off (`onDestroy`), its
  frames and commands end at once and its socket is closed; `task()` on that instance then throws.
  Take the instance from `FreefallService.connected` every time.
- Hooks are read from `service.hooks` at the moment of each call. `closed(reason)` comes for every
  end of a session, on the hooks set at that moment: when consent was no ("no consent"), when a
  new session replaces the old one ("closed by the client"), when the brain went first ("the brain
  closed the session"), and after `onDestroy`. So `closed` does not mean that the task box should
  close.
- Never call `task()` or `stop()` from inside a hook: `consent` runs inside `task()`, which holds
  the service's lock. A hook that waits for the user (`consent`, `confirm`) must give up when its
  coroutine is cancelled, and the UI must cancel its own scope and every pending `task()` call
  when the service is destroyed: the close of the socket waits for a `task()` call that still
  holds the lock.
- The brain answers some texts itself, without a model ("scroll down", "back"). It sends a label
  only when the label changes: within one task `Thinking` once, `Working` once, then nothing
  until `Listening`. A task that failed sends an `error` first and is then reported `done` like
  any other, so `done` alone does not mean success.
- Phase 6: call `task` and `stop` off the main thread; set `ownRects` before the widget shows. The
  hooks are called off the main thread, so post UI work to the main thread.
- Phase 7: write `brainConfig` from settings and give a real `consentStore`.

### Where phase 5 differs from PLAN.md

- The session key also holds the brain's token, so a restarted brain gives a new session.
- The brain is kept by the process, not by `FreefallService`: Chaquopy has one Python per process,
  and the system makes a new service instance whenever the service is switched on.
- `open` in This app scope finds the app by its package, not by a launcher label.
- `open` checks This app scope in `:app` as well as in `:core`.
- Return by Enter key and Delete answer `pid-events`; Back answers `pid-events`.
- `SWIPE_PER_PX` is 1.0: 400 px asked scrolled 429 px.
- A look at the screen has a time limit, and one that took longer gives no frame: 400 ms
  (`Tuning.LOOK_MAX_MS`) while a password field is on screen and, since the capture fix, 2500 ms
  (`Tuning.LOOK_MAX_PLAIN_MS`) while none is. Stricter than the plan, for rule 4: see "How a
  frame is made". A phone whose looks often take longer sends few frames or none.
- The real-touch test is gated (`-Pandroid.testInstrumentationRunnerArguments.realtouch=true`) and
  did not pass here: see Device facts.

### Breaks (phase 5)

Each guard was broken in turn, the tests listed were run, then it was restored. Every break made
a listed test fail.

| Break | Failing tests |
|---|---|
| touch point check | rule5_tapOnOwnWindowIsRefused, rule10_tapOnCoverIsRefusedInThisAppScope |
| stroke path sampling | rule5_tapOnOwnWindowIsRefused, rule10_tapOnCoverIsRefusedInThisAppScope |
| Background point in scope | rule10_tapOnCoverIsRefusedInThisAppScope |
| no own editor | rule5_textIsNotTypedIntoOwnEditor |
| target's editor only | rule10_keysAndTextGoOnlyToTheTargetsEditor |
| back: focused window | rule10_tapOnCoverIsRefusedInThisAppScope, rule5_textIsNotTypedIntoOwnEditor |
| home with a target | touchesOutsideTheScopeAndOddValuesAreRefused |
| element line: target's node | rule10_tapOnCoverIsRefusedInThisAppScope |
| rule 11 in the executor / grab / tree | rule11_screenOffGivesNoFrameAndNoAction (each) |
| open: never own, open: target only | openBringsTheAppToTheFront (each) |
| link scheme | openLinksAreHttpOnly |
| rule 11: the screen-off half of `screenUsable()` | rule11_screenOffGivesNoFrameAndNoAction |
| rule 11: the keyguard half of `screenUsable()` | rule11_lockedGivesNoFrameAndNoAction |
| open in This app scope: found by label, not by package | openBringsTheAppToTheFront |
| a cancelled `task()` does not close its session | cancellingATaskWhileConsentIsAskedClosesTheSession |
| `onDestroy` does not close the socket | taskAfterTheServiceWasOffAndOn |
| the brain kept by the service instance, not the process | taskAfterTheServiceWasOffAndOn |
| the capture loop of the text before is not ended | aRefusedTextDoesNotKeepFramesComing |
| a replaced session is not closed | aNewSessionWhileATaskRunsGetsFrames |
| a refused text is waited for like an accepted one | aRefusedTextDoesNotKeepFramesComing |
| a look with no time limit (`LOOK_MAX_MS` at 5 s) | rule4_aSlowLookDoesNotShowAFieldThatLeftAndCameBack (7,671 password pixels in a frame, by a late picture) |
| the limit only on the wait for a picture, not on the whole look | rule4_aSlowLookDoesNotShowAFieldThatLeftAndCameBack (the same, by a slow read) |
| a look that ran out of time is not made again | aLostScreenshotAnswerIsAskedForAgain |
| no settling wait | rule4_aPictureIsTakenOnlyAfterTheScreenHadTimeToDraw |
| a window list that changed between the two reads still gives a frame | aScreenThatChangesWhileItIsReadGivesNoFrame |
| a password field that moved between the two reads still gives a frame | rule4_aMovingPasswordFieldNeverShows (7,683 password pixels in a frame) |
| password fields not painted black | rule4_passwordFieldsAreMaskedAndNotListed |

The last sixteen rows are from the review of phase 5. Its last seven are in `Seeing.kt`, whose
timing the review changed: four new breaks, then three of phase 4's repeated on the new code. The
review also repeated three of the rows above its own (touch point check, no own editor, home with
a target) with the same result. It did not repeat "link scheme": with that check broken a test
could open a link on the emulator.

`aScreenThatChangesWhileItIsReadGivesNoFrame` was changed with the code. It used to open another
app's window during the first read, which takes longer than a look may take now; it opens one of
this app's own.

No test covers these:

- **Frames on the lock screen.** On this emulator `grab()` gives null on the lock screen in both
  scopes even with the keyguard half of `screenUsable()` taken out (the cause was not looked for).
  So the two frame assertions of `rule11_lockedGivesNoFrameAndNoAction` cannot fail there; its
  action assertions did (the tap was performed).
- **The second rule 11 check in `grab()`**, for a phone that locks while the pictures are taken.
- **The package of a Background `click X Y` node.** The fixture shows no other app's nodes in its
  window.
- **A real touch that cancels a gesture** (`onCancelled`, then the nack): see "Device facts".
  Phase 11's review found that Android 16 never does this.

## Overlay and control (phase 6)

Files: `app/.../Overlay.kt` (every window of this phase, and the hooks), `FreefallService.kt` (the
overlay's start and end, the Stop claim in `task()`, Volume Down, `driveConsent`), `Tuning.kt`
(sizes and timings), `app/build.gradle.kts` (kotlinx-serialization-json, to read `ink.draw`'s
JSON), `app/src/androidTest/.../OverlayTest.kt`, and `FakeBrain.kt` (the test brain, moved out of
`ActingTest` so both classes share it).

### How it works

- **Windows.** All are `TYPE_ACCESSIBILITY_OVERLAY`, added by the service: no "display over other
  apps" permission, and the manifest still asks only for `INTERNET` (phase 8 adds `RECORD_AUDIO`). Every one has
  `FLAG_NOT_TOUCH_MODAL`. Plain framework views, sizes in dp, text in sp, touch targets at least
  48 dp, a content description on everything that takes a tap.
- **Bubble.** One window holds the bubble (state, step label, latest `say`) and, above it while a
  task runs, the Stop button (below it until the review of phase 10: "Stop holds its place").
  It starts at the right edge, mid height, and can be dragged. A tap opens the task box.
  The hooks only post to the main thread; nothing on the main thread waits for the session.
- **Task box.** A text field, the mode (Dry-run checked, rule 1), the scope (Whole phone checked),
  Go and Close. Picking Background checks This app and greys out Whole phone (the brain allows
  Background only with a target app); `give()` also forces This app for Background. Back closes
  the box. The box is the only focusable window, so it
  takes the keyboard while it is open and never otherwise; the keyboard is asked for once the
  window has the focus, and asked again while it is not up (see "Device facts"). Go closes the
  box, waits (at most 1 s) for the keyboard's window to go, then calls `service.task(text, mode, thisApp, service.driveConsent)` off the main thread. A
  refusal shows as the Error state with its message. `driveConsent` is false until phase 7 sets
  it, and `consent` is still the default no (`Hooks`), so a task from the box is refused for now
  unless a test sets the hooks.
- **Stop.** `task()` takes a claim on Stop whoever calls it (the box or the API), in every mode, and
  the task's frame loop gives it back when it ends. Stop shows while any claim is held, even with
  the bubble hidden. When the claim fails (the window cannot be added), Background and Drive are
  refused with `IllegalStateException` (rule 7); Dry-run and Guide go on. Stop cancels the
  `task()` calls still being set up, then calls `service.stop()`. While Stop shows, the task box
  does not open, so nothing of ours covers Stop; the pill goes to the bottom of the screen when the
  bubble is at the top. Stop does not use `service.hooks`. A `task()` that is cancelled while it
  takes the claim still gets it, and gives it back (`claimStop()`; see "Device facts").
- **Volume Down twice** within 1 s calls the same Stop while a task's frames run. `onKeyEvent`
  always returns false, so the system gets the keys too and the volume changes. Real key presses
  arrive there; injected ones never do (see "Device facts").
- **Pill.** The summary, a countdown, Allow and Cancel. One at a time. An Allow in its first 500 ms
  is not counted (the Mac's `approveSettle`). The countdown ending is Cancel; `:core` also gives up
  after the shorter of `countdown_s` and 10 s and cancels the call, and the pill comes down in
  `finally`. A pill that cannot be shown throws, which is no (rule 6). Since 0.3 a yes goes out
  behind the first picture looked at after the answer, or after 3 s without one (`Session.confirm`,
  `AFTER_QUESTION_MS`). The pill is a black hole in the pictures taken while it is up, and the
  brain compares the spot of a tap by its place with the newest picture: it refused every allowed
  tap under the pill as `stale_target`, and asked again.
- **Ink layer.** One full-screen window, `FLAG_NOT_TOUCHABLE` and `FLAG_NOT_FOCUSABLE`. It draws the
  Dry-run plan (`Ink.Planned`, 1.2 s), `ink.draw` (rect or circle, text, the brain's time to live)
  and the show lines (6 s; `clear` removes them). Rule 4: before a mark is drawn, every other
  app's password fields are read off the main thread; a mark that would touch one, or any mark
  when a tree cannot be read, is not drawn. Every 250 ms while marks are up the check is made
  again and marks over a field are taken down. A label that would fall below the display goes
  above its mark. `draw` and `draw.visible` are not announced.
- **Rule 5.** Every window that takes touches is in `service.ownRects` before it is added, and when
  it moves both places are until the move is done. Own windows are cut out of frames by
  `visibleScope` (phase 4), and the tree reads only the target's windows, so none of them is in a
  frame, an element table, or a touch or typing target.
- **Places.** A window is placed and clamped with the distance the system adds to its params
  (`offset()`: as measured for that window, before that `insets()`), so a drag cannot take Stop off
  the screen. When the display turns, `FreefallService.onConfigurationChanged` calls
  `Overlay.refit()`: marks go, every window is fitted to the new display (one at the right edge
  stays there), the pill is placed again by its own rule, and `Tuning.REFIT_SETTLE_MS` later the
  real places are measured again. A measured place that the params and `insets()` cannot explain is
  not believed ("Device facts": a turn of the display): both places are own, and the window is laid
  out again, at most `Tuning.REMEASURE_TRIES` times in a row.
- **State.** The brain's idle label `Listening` shows as Idle, and leaves Done and Error showing;
  the bubble's Listening state is kept for phase 8's recogniser. A new task clears Done and Error.

### Notes for phases 7 and 8

- Phase 7: give `service.hooks` a `consent` that asks the user (it runs inside `task()`, which
  holds the lock: show the question, never call `task()` or `stop()` from it); set
  `service.driveConsent` from the user's Drive consent; `brainConfig` and `consentStore` as
  before. The overlay is `service.overlay`; wrap it (`object : Hooks by overlay`) rather than
  replacing it, or the bubble stops showing the state.
- Phase 7: `Overlay.showBubble(false)` hides the bubble (Stop still shows while a task runs).
- Phase 8 (voice): the box is the one place that takes text; a spoken task can call
  `Overlay.give(text, mode, thisApp)`, which does the same as Go.
- On a real phone, check the double Volume Down by hand as well: here it is tested with a virtual
  keyboard, not with a phone's own keys.
- A new window that takes touches goes through `show()`, so it is own before it shows and is
  clamped to the display. Back reaches it only through an `OnBackInvokedCallback`.
- A result from the main thread for a caller that may be cancelled: `withContext(NonCancellable) {
  withContext(Dispatchers.Main) { … } }`, in two steps ("Device facts").
- Phase 7: the task box is taller than a turned screen; make it scroll. Apply the default mode and
  scope from the settings to the box.

### Where phase 6 differs from PLAN.md

- PLAN's *verify* that own overlays show in `takeScreenshot`: they do (Stop's red is in the display
  screenshot), but no frame uses the display screenshot any more (phase 4 builds frames from
  window pictures), so this is not why they are left out of frames: `visibleScope` leaves them
  out, and they are black there.
- PLAN's known limit that marks can show in Whole phone frames does not hold: the ink layer takes
  no touches, so it is in no window list and in no frame (checked in `guidePointsAndClears`). No
  `ponytail:` comment for it.
- Stop is in the bubble's window, not a window of its own.
- The pill ignores an Allow in its first 500 ms, as the Mac app does.
- While Stop shows, the task box does not open, and the pill avoids the bubble: PLAN does not say
  what may cover Stop.
- Volume Down twice is tested twice: by handing the events to `onKeyEvent`
  (`volumeDownTwiceStops`), and with real key presses from a virtual keyboard
  (`volumeDownTwiceOnARealKeyStops`).
- The windows are fitted again when the display turns; PLAN says only that frames need nothing
  special for rotation.
- Whole phone cannot be picked with Background in the box.

### Known limits (phase 6)

- Between a turn of the display and `onConfigurationChanged`, the own rectangles are those of the
  old display. A mark worked out during a turn can sit at a stale place for up to 6 s.
- A command that names a frame taken just before a turn is mapped with that frame's size. A
  session keeps the display size it was created with.
- The pill has two places: the top, or the bottom when the bubble is at the top.
- The task box is taller than a turned screen (it scrolls since phase 7).
- Back in the task box was run on Android 16 only. The double Volume Down was run with a virtual
  keyboard on the emulator, not with a phone's own keys.
- After `Tuning.REMEASURE_TRIES` tries in a row, a window whose measured place still does not fit
  its params keeps both places own until it is moved or the display turns.

### Breaks (phase 6)

| Break | Failing tests |
|---|---|
| rule 1: Drive checked by default in the box | rule1_theBoxDefaultsToDryRunAndWholePhone |
| rule 4: no password fields read (`passwords()` gives an empty list) | rule4_noMarkOverAPasswordField (`[secret, below]`) |
| rule 5: `Screen.grab` given another package and no own rects | rule5_ownWindowsAreBlackInFramesAndInNoTable (the bubble not black in a Whole phone frame) |
| rule 6: a pill that cannot be shown is not an error | rule6_aPillThatCannotShowIsNo (no reply within 3 s) |
| rule 7: no Stop check in `task()` | rule7_actingModesAreRefusedWhenStopCannotShow (Background went on to consent) |
| rule 7: `refit()` not called when the display turns | rule7_stopStaysOnScreenWhenTheDisplayTurns (Stop at 932, 1279 on a 2400x1080 display) |
| rule 7: `place()` clamps without the system's offset | rule7_stopCannotBeDraggedOffTheScreen (Stop at y 2378 to 2504 of 2400) |
| rule 7: `claimStop()` without `NonCancellable` | stopIsGivenBackWhenATaskIsCancelledAsItStarts (Stop stays up) |
| rule 7: no `flagRequestFilterKeyEvents` | volumeDownTwiceOnARealKeyStops (no `Paused`); volumeDownTwiceStops still passes |
| rule 5: `exact()` believes every measured place | rule5_aWindowAwayFromItsPlaceIsOwnAndPutBack (the bubble stays where the test moved it) |
| rule 1: Whole phone stays enabled with Background | rule1_theBoxDefaultsToDryRunAndWholePhone |
| a label below the display is not moved above its mark | rule4_noMarkOverAPasswordField (the label ends at y 2486 of 2400) |
| the idle label `Listening` taken as the Listening state | theBrainsIdleLabelIsNotShownAsListening |
| no back callback on the task box | backClosesTheBox |

## App shell (phase 7)

Files: `app/.../MainActivity.kt` (the app's screen), `Settings.kt` (`Settings`: the choices, in
the shared preferences file `settings`; `Keys`: the API key store), `FreefallService.kt` (the hooks
with consent, the consent store, Drive consent, the brain's provider and keys, `forgetKeys()`),
`Overlay.kt` (the consent question, the task box's scroll and defaults, the Drive refusal),
`Seeing.kt` (the keyboard black while the app's screen is up), `Tuning.kt` (`CONSENT_WAIT_MS`),
`python/android_brain.py` (keys, `app_provider`, the safety checker),
`res/xml/data_extraction_rules.xml`. Tests: `AppShellTest.kt` (21),
`SessionTest.rule3_noFrameWhileAskedAndANewNameIsMarkedNew` in `:core`, and on the PC
`test_keys_live_in_the_environment_only_while_the_brain_runs` and
`test_a_safety_checker_without_its_key_is_the_offline_one` in `tests/test_android_brain.py`.

### How it works

- **First run.** The screen says what Freefall does, then what the accessibility service does: it
  reads the screen and the text of apps; while a task runs it sends them to the provider picked
  below; in Background and Drive it taps and types. Agree (nothing is ticked beforehand) or Not
  now (closes the app). Until Agree nothing else of the app opens, and the service keeps the
  bubble hidden (`showBubble(settings.disclosureAccepted)` when it connects), even when it is
  already on. Agree shows the bubble at once.
- **Accessibility service.** A status line that follows `FreefallService.connected` (when the
  service is on it also says where to give tasks: over any other screen, not this one), a button that
  opens the system's accessibility settings, and one line for phones that grey the switch out as
  a restricted setting (App info, the menu, Allow restricted settings): *unverified*, the emulator
  does not restrict an app installed by adb.
- **Models.** The provider (OpenRouter, OpenAI, Anthropic, Gemini, DeepSeek, Vercel AI Gateway:
  the six of the brain's `KEY_ENV_FOR`, the providers that take a pasted key; not `local`, `demo`,
  or the signed-in command-line vendors), its API key, and an optional model. A model is a name
  (`gpt-5`). The picked provider's own name in front (`openai:gpt-5`) is dropped; another offered
  provider's is refused with a sentence that says which to pick. Any other colon belongs to the
  name (`…:free` on OpenRouter, `ft:…` on OpenAI): the spec handed to the brain always starts
  with the picked provider and the brain splits it at the first colon (`split_spec`), so the
  company that gets the screen is the one picked. Empty means the brain's default for that
  provider; Vercel AI Gateway has none, so the screen asks for a model as soon as it is picked.
- **Key store (rule 9).** `Keys`: AES-256-GCM, the key in the Android Keystore under
  `freefall-api-keys` (not exportable, no user authentication: the service uses it with the phone
  in a pocket), only `KeyStore`, `KeyGenerator` and `Cipher`. One file per key in
  `no_backup/keys/<ENV NAME>`: the 12-byte IV, then the ciphertext; the env name is the
  associated data. Written to a `.tmp` file and renamed. A file that does not open is no key: the
  screen says the saved key cannot be read and offers Replace and Remove, the log names only the
  exception class, and a task gets the brain's missing-key message. A saved key is never shown
  again: the field goes, "A key for X is saved." stays, with Replace and Remove. The field is a
  password field with autofill and saved state off, and is emptied when Save is pressed.
- **Backup.** `allowBackup="false"`, and `data_extraction_rules.xml` excludes every domain from
  cloud backup and from device transfer, the `device_*` ones included (Direct Boot storage is not
  used today; the rules hold if it ever is).
- **The task box.** Its default mode and scope come from the app's screen (Dry-run and Whole
  phone when nothing is set, rule 1); Background still forces This app. The box scrolls when
  the display is too low for it (`Scroller`, a ScrollView capped at the room left).
- **Drive.** A sentence and a switch ("Let Drive touch the screen for me"), off by default. It
  sets `service.driveConsent`, also when the service connects. Without it Drive from the box is
  refused with "Drive is off. Turn it on in the Freefall app, under Drive."
- **Consent (rule 3).** `service.hooks` is `asking(overlay)`: the overlay with `consent` replaced
  (`object : Hooks by overlay`). The question is an overlay window shown through `show()` (own
  before it shows, clamped), placed beside, above or below the bubble so it never covers Stop. It
  names every company, marks the new ones `(new)`, says what is sent and that nothing goes before
  a yes, and has Allow and Cancel. An Allow in its first half second is not counted
  (`Tuning.CONFIRM_SETTLE_MS`, as on the pill): the question opens a moment after the tap on Go,
  and a second tap landing on it must not be the yes. Its words scroll when the room is low; the
  buttons always show.
  Back is Cancel. No answer in `Tuning.CONSENT_WAIT_MS` (60 s) is no. Stop, the button or Volume
  Down twice, answers no at once: `stopNow()` completes the question's answer before anything
  else, and a Stop that came before the question opens makes it no without showing it
  (`rule7_aStopBeforeTheQuestionIsNo`). The hook
  calls neither `task()` nor `stop()`. The accepted names are in the `settings` preferences
  (`consentGiven`, `consent`), written with `commit()`. A local model ("fake") is shown as "To no
  company: this model runs on the phone."
- **The brain's configuration.** As the Mac app's `serve --app-provider`:
  `android_brain.start(token, overrides, "vendor:model", keys)` sets the chosen provider's key in
  the Python process's environment under its env name, `FREEFALL_APP_KEYS` to that name, and calls
  `load_config(overrides, app_provider=…)` with `stt` off. Only the chosen provider's key is
  handed over, as a JSON argument; it is in no file, no `brainConfig`, no log. `stop()` and a
  failed start (the configuration or the hub cannot be made) take every `*_API_KEY` and
  `FREEFALL_APP_KEYS` out again. Remove on the screen
  calls `FreefallService.forgetKeys()`, which stops the brain. A change of provider, model or key
  restarts the brain at the next task (`Keys.version` and the spec are part of what the running
  brain is compared with). A start that fails shows the brain's own sentence in the bubble
  ("This provider has no default model. Enter one in Settings > Models."), without the Python
  class name that Chaquopy puts in front (`aProviderWithoutADefaultModelIsRefusedInPlainWords`).
- **The safety checker.** As the Mac app's brain does when it starts (`cli.serve_notes`):
  `android_brain.start` replaces a checker whose company has no key from the app by the brain's
  offline one (`local`). So the checker is upstream's default, OpenAI's, only when OpenAI is the
  chosen provider and its key is saved. With any other provider the commands are checked on the
  phone, and the consent question names the chosen provider alone. The gate and the
  confirmation pill are the same either way. Before this the question named OpenAI beside
  every other provider: nothing could have gone there (without its key that checker fails
  before any request), but the question was wrong and the checker one that could only fail.
  Tests: `test_a_safety_checker_without_its_key_is_the_offline_one` on the PC,
  `rule3_theQuestionNamesOnlyTheChosenProvider` on the device. Every other device test names a
  fake checker (`"decider": "fake"` in the test's `brainConfig`), so two more name none:
  that one, and `aTaskRunsUnderTheBrainsOwnChecker`, where a scripted task runs on the phone
  under the offline checker and ends with the result on screen.
- **A missing key.** The brain's own words, "No key for OpenRouter. Paste it in Settings > Models.",
  come as the task's `missing_key` error before any request, and show in the bubble. The screen's
  section is called "Models" so the words lead there. A task the brain answers without a model
  (upstream's instant commands, such as "scroll down") needs no key and gets no such message.
- **`open "Freefall"`** still gives `open_not_found` (`openBringsTheAppToTheFront`): the app's
  screen is black and untouchable to the model (rules 5 and 9), so opening it serves no task.

### Rules 5 and 9 on the app's own screen

With `MainActivity` in front and a Whole phone Drive session running
(`rule5_theAppsScreenIsNeverSeenOrTouched`): the activity's window covers the whole display, so
`visibleScope` leaves nothing and no frame goes out at all; a tap on it is refused
(`off_target_window`); with the key field focused and the keyboard up, `type` is refused and the
field stays empty, and still no frame goes out (the app's window covers the keyboard's area too).
With the window made the top half (as in split screen), frames go out, and the app and the
keyboard are black in them: `Screen.grab` counts the keyboard as secret while any window of this
app is listed, since the key field is in a window no frame shows. No word of the screen is in an
element table or anything sent to the brain.

A task given while the app's screen fills the display is refused at once, with what to do
instead (`aTaskFromTheAppsOwnScreenSaysWhereToGo`; see "The capture fix").

### Notes for phases 8 and 9

- Phase 8: `RECORD_AUDIO` would be asked from `MainActivity`; the disclosure would then have to
  name the microphone. `stt` stays off in `android_brain.start`.
- Phase 9: `adb install` does not mark the app restricted; installed from a file, the user must
  allow restricted settings first (the screen's help line). Check the line's wording on a phone.
- Phase 9: what the brain keeps in its data directory: the key is in none of the app's files
  after a task (`rule9_aKeyGivenToTheBrainLandsNowhereElse` walks the whole data directory).

### Where phase 7 differs from PLAN.md

- PLAN's check "restarts the app": the test makes a new `Keys` object (nothing cached; the
  Keystore key is looked up again) and recreates the activity, in the same process. The app
  process is not killed: the instrumentation runs in it.
- The disclosure also says that Background and Drive tap and type, and that Not now is possible.
- Consent waits 60 s for an answer; PLAN gives no time. An Allow in the question's first half
  second is not counted.
- A model name may hold a colon; PLAN writes the model as `vendor:model`.
- Only the chosen provider's key goes to the brain, though `Keys` can hold one per provider.
- PLAN says the configuration is loaded "so the safety decider follows the vendor whose key was
  entered". Upstream does not make the checker follow the provider: it keeps its default,
  OpenAI's, when there is an OpenAI key, and checks offline otherwise. The phone does what
  upstream does ("The safety checker" above).

### Known limits (phase 7)

- The consent question is placed when it opens and when the display turns; a bubble dragged under
  it meanwhile is covered.
- Stored consent cannot be seen or withdrawn yet. A key and a model name are not checked against
  the provider: a wrong one shows as the provider's error when a task runs.
- With a provider other than OpenAI the safety checker is the brain's offline one, as on the Mac
  without an OpenAI key.
- `android_brain.py` imports `_vendor_has_key` from `freefall.cli`, a private name there (as
  upstream's own `session.py` imports `_key_vendor`). If upstream renames it the import fails,
  and the brain tests and every device test with it.
- Seen by hand on the release build: the bubble, and an error's words in it, lie over the app's
  own screen until the bubble is dragged away; the task box's first mode line ("Dry-run: shows
  the steps, does nothing") runs up to the box's right edge on a 411 dp wide screen.
- The key leaves the Keystore as a Java `String` and lives as one in the Python process while the
  brain runs; neither can be wiped.
- The restricted-settings line is *unverified* (no phone that restricts adb installs here).

### Breaks (phase 7)

Each break was made by hand in the source, the named tests run, and the file put back
(the named `AppShellTest` tests for the device rows, `:core:test --tests freefall.core.SessionTest` for `:core`).

| Break | Failing tests |
|---|---|
| rule 1: the box ignores the stored mode | rule1_theBoxStartsWithTheStoredDefaults (`Guide and This app`) |
| rule 3: the hook says yes without asking | rule3_theQuestionNamesEveryCompanyAndNothingGoesBeforeAYes, rule3_aTaskAsksOnceAndRemembers (no question within 10 s) |
| rule 3: no answer in time is yes | rule3_cancelBackNoAnswerAndStopAreNo |
| rule 3: no back callback on the question | rule3_cancelBackNoAnswerAndStopAreNo (no answer within 10 s) |
| rule 3: new names not marked `(new)` | rule3_theQuestionNamesEveryCompanyAndNothingGoesBeforeAYes |
| rule 3: `remember` writes nothing | rule3_aTaskAsksOnceAndRemembers (a new store has `null`, not `[]`) |
| rule 3 (`:core`): `captureOnce` without the consent check | rule3_noFrameWhileAskedAndANewNameIsMarkedNew, rule3_nothingIsCapturedBeforeConsent |
| rule 3 (`:core`): a known store never finds a new name | rule3_noFrameWhileAskedAndANewNameIsMarkedNew, rule3_consentNamesEveryServiceTheBrainReports |
| rule 7: Stop leaves the question open | rule7_theStopButtonAnswersTheQuestionNo, rule7_volumeDownTwiceAnswersTheQuestionNo (no answer within 5 s) |
| rule 9: the key stored without encryption | rule9_aKeyIsStoredEncryptedAndReadBack (`the stored bytes hold the key`) |
| rule 9: the key field keeps saved state | rule9_theAppsScreenSavesAndRemovesAKey |
| rule 9: `_forget_keys` leaves the keys | rule9_aKeyGivenToTheBrainLandsNowhereElse (the key still in the brain's environment) |
| rule 9: `device_sharedpref` not excluded from cloud backup | rule9_nothingIsBackedUp |
| rules 5 and 9: the keyboard not secret while the app's screen is up | rule5_theAppsScreenIsNeverSeenOrTouched (`the keyboard … is not black`) |

The review made its own breaks the same way, one at a time, each run against the tests named:

| Break (review) | Failing tests |
|---|---|
| rule 1: the stored default mode falls back to Drive | rule1_theBoxStartsWithTheStoredDefaults (`expected:<DryRun> but was:<Drive>`) |
| rule 3: the hook answers yes without asking | rule3_theQuestionNamesEveryCompanyAndNothingGoesBeforeAYes, rule3_aTaskAsksOnceAndRemembers |
| rule 3: no answer in time is yes | rule3_cancelBackNoAnswerAndStopAreNo |
| rule 3: an Allow in the question's first half second counts | rule3_anAllowAsTheQuestionAppearsIsNotCounted |
| rule 3: a safety checker without its key is kept (`android_brain.py`) | rule3_theQuestionNamesOnlyTheChosenProvider (the question names OpenAI too); on the PC `test_a_safety_checker_without_its_key_is_the_offline_one` (`'openai:gpt-6-luna' == 'local'`) |
| rule 7: Stop does not answer the question | rule7_theStopButtonAnswersTheQuestionNo, rule7_volumeDownTwiceAnswersTheQuestionNo |
| rule 7: a Stop before the question is forgotten | rule7_aStopBeforeTheQuestionIsNo |
| first run: the bubble shows before Agree | firstRunShowsTheDisclosureAndHidesTheBubbleUntilAgree |
| rule 9: the key stored without encryption | rule9_aKeyIsStoredEncryptedAndReadBack |
| rule 9: the key written to the log when it is saved | rule9_aKeyIsStoredEncryptedAndReadBack, rule9_theAppsScreenSavesAndRemovesAKey, rule9_aKeyGivenToTheBrainLandsNowhereElse |
| rule 9: `_forget_keys` leaves the keys | rule9_aKeyGivenToTheBrainLandsNowhereElse |
| rule 9: `sharedpref` not excluded from cloud backup | rule9_nothingIsBackedUp |
| rules 5 and 9: the keyboard not secret while the app's screen is up | rule5_theAppsScreenIsNeverSeenOrTouched |
| Drive from the box is let through without the switch | driveIsRefusedWithoutConsent |
| the offline checker cannot be made (`src/freefall/decide/local.py`, put back afterwards) | aTaskRunsUnderTheBrainsOwnChecker (no `Results for Jev` within 30 s) |

## Voice (phase 8)

Files: `app/.../Voice.kt` (`AndroidRecogniser`, `AndroidSpeaker`, `offlineVoice`), `Overlay.kt`
(hold to talk, `listen()`, spoken replies in `say()`, the screen-off receiver), `FreefallService.kt`
(`toRunningTask`, `spoken` through `task()`), `MainActivity.kt` (the disclosure's Voice part, the
Voice section), `Settings.kt` (`speakReplies`), `Tuning.kt` (`HOLD_MS`, `LISTEN_MAX_MS`,
`RESULT_WAIT_MS`), `AndroidManifest.xml` (`RECORD_AUDIO`, the two `<queries>` intents), and in
`:core` `Device.kt` (`Recogniser`, `VoiceOff`). Tests: `VoiceTest.kt` (16) on the device,
`RealBrainTest.spokenTextReachesTheBrainAndASpokenStopStops` and `FakeRecogniser` (`Support.kt`)
in `:core`. No Python file changed.

### How it works

- **Hold to talk.** A touch held still on the bubble for `HOLD_MS` (400 ms), or for the user's own
  "touch and hold delay" from Android's accessibility settings when that is longer, opens the
  recogniser; letting go ends listening (`stopListening`) and the text is used. From then the
  recogniser has `RESULT_WAIT_MS` (3 s) to give its text; after that nothing was heard. A shorter touch is still a
  click (the box), a touch that moves past the slop is still a drag; once the hold has started,
  letting go is never a click. The long-click accessibility action listens too, until the end of
  speech or `LISTEN_MAX_MS` (15 s); the bubble's description ends "Tap to give a task, hold to
  talk". The bubble's title is `Listening` only while the recogniser is open, then the caption
  is what was heard, or "Nothing heard.".
- **Only the on-device recogniser.** `AndroidRecogniser` calls
  `SpeechRecognizer.createOnDeviceSpeechRecognizer` and nothing else (no `createSpeechRecognizer`,
  no `triggerModelDownload`), on the main thread; one recogniser per hold, destroyed when the
  result or error comes or listening is cancelled. Without one
  (`isOnDeviceRecognitionAvailable` false) the bubble says "Voice is off: this phone has no
  on-device speech recognition."; errors 12 and 13 say the language is not installed, 9 says the
  microphone is not allowed, 7 (no match) and 6 (timeout) are "Nothing heard.", any other
  "Listening failed (Android's speech error N).".
- **Where the text goes.** With a task running (captures going, not ended, not stopped) the text
  goes to that session with `spoken: true` (`toRunningTask`), whatever the defaults: a spoken
  "stop" is stopped by the brain (`is_stop`), which answers Paused. Otherwise it starts a task with
  the stored default mode and scope through the box's own path (`give`, so Drive consent,
  Background binding the app in front, the consent question before any frame), sent with
  `spoken: true`. No audio leaves the recogniser: the app gets text only, sends no `input.audio`,
  announces no new capability, and `stt` stays off in the brain.
- **Speech answers no question (rules 6 and 3).** While the pill, the consent question or the
  task box is up, a hold does nothing: no recogniser opens. The pill and the question are
  answered only by their buttons, Back, Stop or their time running out, as before.
- **The microphone.** `RECORD_AUDIO` is asked only from the app's Voice section ("Allow the
  microphone"). A hold without it opens nothing, and the bubble says "Voice is off: the microphone
  is not allowed. Allow it in the Freefall app, under Voice.". The section also says whether the
  microphone is allowed and whether the phone has on-device recognition. After a request that
  ended without the permission the line also says where to allow it in Android's settings (Apps,
  Freefall, Permissions): Android stops asking after two refusals, and the button then brings no
  question. The first-run page says
  that holding the bubble uses the microphone, that Android's on-device recognition makes the
  text on the phone, and that Freefall sends no audio anywhere.
- **Spoken replies.** "Speak replies" is off by default. On, each `say` line (since 0.3 also what
  the model says in its `done` line) is spoken with
  Android's text-to-speech as it arrives (queued) and shown as the caption either way. Stop (the
  button or Volume Down twice) silences it at once, and nothing is spoken until the next task
  claims Stop; a new hold silences it too. Only an installed voice for the phone's language with
  `isNetworkConnectionRequired()` false is used (`offlineVoice`), and only once the engine has
  taken it (`setVoice` succeeds: the engine's own default voice may be a network one, so with a
  failed `setVoice` nothing is spoken); turning the switch on asks the
  engine, and with no such voice the switch goes back off and the section says so (rule 3). The
  engine is started only when the switch is turned on and when a line is to be spoken.
- **Rule 5.** Listening opens no window: the bubble's title changes, nothing else is added.
- **Rule 7.** Stop stays shown and own during a hold; Stop cancels listening (the recogniser is
  destroyed, what it held goes nowhere) before it stops the session.
- **Rule 11.** No listening while the phone is locked or the screen is off (`screenUsable()`), and
  `ACTION_SCREEN_OFF` (a receiver registered `RECEIVER_NOT_EXPORTED`, which system broadcasts
  still reach) cancels listening under way.

### Where phase 8 differs from PLAN.md

- PLAN: "`MainActivity` asks for `RECORD_AUDIO` the first time voice is used." The brief: a
  button in the Voice section asks; a hold without the permission opens nothing and the bubble
  says where to allow it. The service cannot show the system's question itself.
- PLAN: `say` lines are spoken. The brief: only with "Speak replies" on (off by default), only with
  an installed voice that needs no network, silenced by Stop and by a new hold.
- PLAN's check makes speech a manual step only. The brief adds device tests with a fake
  recogniser and a fake speaker (no real audio in any automated test), and the real recogniser
  was tried once on the emulator (Device facts).
- Not in PLAN, decided here: a hold while the pill, the question or the box is up is ignored;
  text spoken after Stop while the stopped session is still open starts a new task (as text typed
  then does); the long-click action listens until the end of speech or 15 s.
- PLAN's fallback, a transparent activity to listen from, was not built: the recogniser listened
  when started from the overlay with another app in front (Device facts).

### Known limits (phase 8)

- After Stop, while the stopped session is still open, a spoken "stop" is sent as a new task's
  text (the brain treats it as a stop word again); nothing acts.
- The no-permission test sets the overlay's permission check to "no" instead of revoking:
  `pm revoke` kills the app's process, which is also the test's.
- A line given to the speaker before its engine is ready waits; only the latest such line is kept.
- The device suite sees the `spoken` flag only through what the brain does with it: a "stop"
  sent to a running task without it is not a stop word (`:core`'s `RealBrainTest` checks the
  flag on the wire).
- In one of the first runs of `VoiceTest` alone, `noRecogniserMeansVoiceIsOff` got no caption:
  the held touch most likely came before the bubble was laid out (it passed in the run before).
  The test's `hold()` now waits for the bubble and 300 ms more; not seen since.
- Speech on a real phone (hold, say a task, say "stop", Speak replies) is *not verified*: the
  emulator runs with `-no-audio`. See the manual steps below.
- A tap that lasts longer than the hold delay (400 ms, or the user's own touch-and-hold delay
  when longer) listens and does not open the box. `HOLD_MS` in `Tuning.kt` is the knob.
- The choice of an offline voice trusts what the text-to-speech engine says about its voices
  (`isNetworkConnectionRequired`, "not installed"): an engine that misreports them could still
  use the network for a spoken reply. "Speak replies" is off unless the user turns it on.
- On a real phone, letting go very soon after `Listening` appears may end in a recogniser error
  and not in "Nothing heard." (*not verified*; on the emulator a 0.6 s hold and a 3 s hold both
  end in "Nothing heard.").
- The line that says where to allow the microphone after a refusal has no automated test (the
  system's permission dialog cannot be answered from the test without `uiautomator`); it was
  checked by hand (Device facts).

### Manual steps on a real phone

In this order, with the release build installed, the service on and a provider with a key set
(or the brain's `fake:demo` provider for a run without a model):

1. Open Freefall. Under Voice, press "Allow the microphone" and allow it. The line must change to
   "The microphone is allowed." and the button go. Note what the recognition line says.
2. Open another app, hold the bubble, say a short task, let go. Note: `Listening` while held, then the words in the bubble, then the consent
   question (first time) and the task in the stored default mode (Dry-run unless changed).
3. Give a Background task, and while it runs hold the bubble and say "stop". Note: Paused, and no
   further step.
4. Turn on "Speak replies". If it turns itself off, note the sentence. Otherwise give a task and
   note whether its lines are spoken, and that Stop silences the voice at once.
5. Turn on airplane mode and repeat step 2: it must still work (on-device only).
6. If a hold shows "Listening failed (Android's speech error N)." or error 9 though the microphone
   is allowed, note N, the phone, its Android version, and the line from
   `adb shell dumpsys activity processes freefall.android` that has `Capability`: that is the sign
   that listening from the overlay is refused there, and the transparent-activity fallback is
   needed.

### Breaks (phase 8)

Each break was made in the source by a script kept outside the repository (it replaces one
line, runs the named tests on debug, and puts the file back byte for byte).

| Break | Failing tests |
|---|---|
| rules 6 and 3: a hold not ignored while the pill, question or box is up | rule6_rule3_speechAnswersNoQuestion |
| rule 11: no `screenUsable()` check | rule11_noListeningWithTheScreenOff (`listening with the screen off`), rule11_noListeningWhileLocked (`listening while locked`) |
| rule 11: the screen-off receiver does nothing | rule11_noListeningWithTheScreenOff (no cancel within 5 s) |
| rule 7: Stop does not cancel listening | rule7_stopDuringListeningCancelsTheRecogniser (no cancel within 5 s) |
| no microphone check | noPermissionMeansNothingListens (the fake heard "search for Jev") |
| no recogniser check | noRecogniserMeansVoiceIsOff |
| spoken replies while stopped | spokenRepliesAreOffByDefaultAndStopSilencesThem (`spoken after Stop … [two, three]`) |
| "Speak replies" on by default | spokenRepliesAreOffByDefaultAndStopSilencesThem |
| a network voice accepted | theVoiceChoiceRefusesANetworkVoice |
| rule 1: a spoken task in Drive, not the stored default | rule1_aSpokenTaskUsesTheStoredDefaultDryRun (no Dry-run mark: Drive refused without its switch) |
| text not sent to the running task | aSpokenStopStopsTheRunningTask (`… started a new task …` 1 but was 2) |
| text sent to the running task without `spoken` | aSpokenStopStopsTheRunningTask (no Paused within 10 s) |
| `:core`: `spoken` left out of `input.text.append` | RealBrainTest.spokenTextReachesTheBrainAndASpokenStopStops (the typed "stop" is a new task: no Paused within 20 s) |

The first try of the text-routing break was not caught: a spoken "stop" sent as a new task still
ends in Paused. The test now also counts consent asks (one session, one ask).

The review made its own breaks the same way (its own script, kept outside the repository), each
run against the tests named, on debug:

| Break (review) | Failing tests |
|---|---|
| rules 6 and 3: a hold not ignored while the pill, question or box is up | rule6_rule3_speechAnswersNoQuestion |
| rule 11: no `screenUsable()` check | rule11_noListeningWithTheScreenOff (`listening with the screen off`), rule11_noListeningWhileLocked (`listening while locked`) |
| rule 11: the screen-off receiver does nothing | rule11_noListeningWithTheScreenOff (`the recogniser cancelled` not within 5 s) |
| rule 7: Stop does not cancel listening | rule7_stopDuringListeningCancelsTheRecogniser |
| no microphone check | noPermissionMeansNothingListens (the task went on to "No key for OpenRouter…") |
| no recogniser check | noRecogniserMeansVoiceIsOff (the caption was "search for Jev") |
| spoken replies while stopped | spokenRepliesAreOffByDefaultAndStopSilencesThem (`spoken after Stop … [two, three]`) |
| "Speak replies" on by default | spokenRepliesAreOffByDefaultAndStopSilencesThem |
| a network voice accepted | theVoiceChoiceRefusesANetworkVoice |
| rule 1: a spoken task in Drive, not the stored default | rule1_aSpokenTaskUsesTheStoredDefaultDryRun (no Dry-run mark within 30 s) |
| text not sent to the running task | aSpokenStopStopsTheRunningTask (`… started a new task …` 1 but was 2) |
| text sent to the running task without `spoken` | aSpokenStopStopsTheRunningTask (no Paused within 10 s) |
| the hold starts after `HOLD_MS` whatever the user's touch-and-hold delay | aHoldWaitsForTheUsersTouchAndHoldDelay (no box: the 1 s touch listened) |
| `:core`: `spoken` left out of `input.text.append` | RealBrainTest.spokenTextReachesTheBrainAndASpokenStopStops (no Paused within 20 s) |

One row held at first only when its tests ran one at a time. With the `screenUsable()` check
removed and both rule-11 tests in one run, the screen-off test failed and left the fake
recogniser open, so the locked test's hold was refused for that alone and the test passed.
`VoiceTest`'s teardown now stops and waits until listening has closed (and puts the rest of the
state back even when that wait fails); with it both tests fail under the break.

## The capture fix (found with the phase 7 APK)

The phase 7 APK was installed on a real phone from the file, with DeepSeek as the provider. Its
first task was answered "No screen frame yet: Freefall needs Screen Recording to act." That is
the brain's answer to a text that no frame came before, worded for the Mac.

**The cause that was reproduced**, on the emulator with that same APK: a task given while
Freefall's own screen is in front gets that answer word for word, and the same task given from
the home screen ends "Done". `MainActivity`'s window fills the display and no frame shows a
window of this app (rule 5), so there is nothing to make a frame of. A new user gives their
first task right there: the bubble comes up over the app's own screen when the service goes on.
Whether that was the case on the phone is not confirmed: nothing was read from it.

What changed (made and tested on the phase 7 state, then moved onto phase 8):

- **A task given over the app's own screen is refused at once**, in both scopes, before the brain
  starts and before consent is asked (`FreefallService.begin`): "Freefall does not look at its
  own screen. Go to the home screen or the app you want help with, then give the task again."
  (`FreefallService.OWN_SCREEN`). While the service is on, the status line of the app's screen
  says where to give tasks (`MainActivity.SERVICE_ON`).
- **A task that gets no first frame is refused with the reason.** `begin` waits
  `Tuning.FIRST_FRAME_WAIT_MS` (6 s; it was 3 s) for one. With none, the text is not sent and the
  bubble says "No picture of the screen: <reason>." The reason is `Screen.why`: the phone
  locked, no window list, the target not on screen, a window that cannot be read, the screen
  changing while it was read, or a look's times when it ran out of time.
- **The look-time limit is 400 ms only while a password field is on screen**, and 2500 ms
  otherwise ("How a frame is made", step 7). Nothing was measured on a phone: every look's times
  are in the log, and both limits are in `Tuning.kt`.
- **A picture's answer is waited for at most `Tuning.PICTURE_WAIT_MS`** (1 s), so a lost answer
  does not use up a long look.
- **A window that cannot be read is named** in the reason. It still stops every frame (rule 4).
- **An error is shown whole:** up to 8 lines of caption in the Error state, 3 otherwise.

For the hand-over's manual steps: the first task is given from the home screen or from another
app, not from Freefall's own screen.

### Known limits (capture fix)

- Not confirmed on a real phone: neither the cause above, nor that the new limits are enough
  there.
- On a phone whose looks of a screen with a password field take longer than 400 ms, a task given
  over such a screen is refused ("No picture of the screen: reading the screen took ..."). That
  is the price of rule 4 there; raise `LOOK_MAX_MS` knowingly.
- A window that gives Android nothing to read still stops every frame, in Whole phone scope too.
  Leaving such a window black instead would change rule 4 as PLAN.md words it ("If the client
  cannot read the tree, it sends no frame"): not done without the user's word.
- Once a task has its first frame, later looks that fail are in the log only: the user is not
  told why a task that goes on has stopped seeing.
- The own-screen check reads the window list once, when the task is given. With the app's screen
  as one half of a split screen the task goes on, and the app is black in its frames.

### Breaks (capture fix)

Each break was made by hand in the source, the named tests run on the emulator, and the files
put back.

| Break | Failing tests |
|---|---|
| three made together: the look-time limit always the short one; a task with no first frame sends its text all the same; an error's caption kept at 3 lines | rule4_aSlowLookGivesAFrameOnlyWithNoPasswordFieldOnScreen, aTaskWithNoPictureIsRefusedWithTheReason, anErrorIsShownWhole |
| the look-time limit always the long one | rule4_aSlowLookDoesNotShowAFieldThatLeftAndCameBack (7,681 password pixels in a frame), rule4_aSlowLookGivesAFrameOnlyWithNoPasswordFieldOnScreen |
| no own-screen check in `begin` | aTaskFromTheAppsOwnScreenSaysWhereToGo (no refusal within 5 s) |

## Exact scrolling, pickers, longer tasks (phase 10)

Version 0.2 begins here; the plan is `PLAN-v2.md`. Files: `app/build.gradle.kts` (version 0.2,
code 10), `core/.../Protocol.kt` (`freefall-android/0.2`), `app/.../Acting.kt` (the scroll and the
gesture in parts, `Finger`), `Tuning.kt`, `Settings.kt` (`longestTask`), `FreefallService.kt`
(the limits, the last-task record), `Overlay.kt` (the remembered mode, the bubble's hint),
`MainActivity.kt` ("Longest task", "Last task"), `core/.../Device.kt` and `Session.kt` (the
`ran` hook), `app/src/main/python/android_brain.py`, `fixture/.../FixtureActivity.kt` (the
`wheel` screen), in the brain `src/freefall/brain/prompt.py`, `loop.py` and `commands.py`, and the
tests in `ActingTest`, `AppShellTest`, `VoiceTest` and `tests/test_android_platform.py`.

### How it works

- **A gesture in parts** (`Acting.kt`, `Finger`). A finger goes down where it is made; each
  `to(x, y, ms)` sends one part with `dispatchGesture` and waits for it to finish. The first part
  is a new stroke that will continue, each next one is `continueStroke` from where the last one
  ended. Points are whole pixels. All parts and the lift stay within `GESTURE_MAX_MS` (1 s);
  rule 11 is checked again before every part after the first. A part the system cancels (the
  screen going off; a real touch on Android 15 and older) ends the gesture as `UserInterrupted`. `use { … }` always lifts the
  finger at the end, also when the work was cancelled: the lift is a short still part that
  does not continue, sent after the part in flight ends (bounded, below). Phase 11 can call `to` from several commands and `lift` later.
- **A part that stays still** moves 1 px back along the way the finger came, and returns: a pixel
  of the path the guard checked. Measured on the emulator: a part whose path has one point (or
  ends where it began) sends no touch events and finishes at once, so the lift came right after
  the move and lists were flung; and a part that continues after such a part was cancelled by the
  system at once. A finger whose first part is still has no such way and is an error; phase 11's
  `hold mouse` must give it a checked neighbouring pixel.
- **No wait without end for Stop** (rule 7). Stop waits for the lift, which runs in
  `NonCancellable`. The lift waits for the part on its way no longer than that part's own time
  plus `GESTURE_CALLBACK_MARGIN_MS` (500 ms), then sends the lift whether or not the answer came,
  and waits for the lift's own answer as long at most (200 + 500 ms). A part without an answer is
  not taken as lifted (review of phase 10): the answer can be late with the finger still down,
  and with no lift sent that finger stayed on the screen ("Device facts"). The lift continues
  the part, so the system plays it after the part, or cancels the touch when it cannot. A part
  that is not cancelled waits for its answer as long as it takes, and Stop ends that wait: the
  answer comes on the app's main thread, which in a full device run was busy for 4.4 s while the
  fixture started, and with every part bounded a late answer failed one scroll in each of three
  full runs. `Finger` takes its dispatch call as a parameter (the service's `dispatchGesture` by
  default), so a test can give one that never answers, or one that keeps an answer back.
- **Drive scroll.** The finger goes down at the model's point and moves `amount × SWIPE_PER_PX`
  plus the touch slop against the scroll, stays still for `SWIPE_STILL_MS` (200 ms) and lifts.
  Nothing is flung: a list moves by the amount and a wheel stops on a value. The move takes 2 ms
  per pixel (`SWIPE_MS_PER_PX`), at least `SWIPE_FAST_MS` (100 ms), at most `SWIPE_MS` (700 ms):
  a short stroke at 700 ms would cross the touch slop only near the long-press time, and a stock
  `NumberPicker` then steps a value every 300 ms (upper and lower third) or opens its keyboard and
  ignores the move (middle third). A scroll under `SWIPE_MIN_PX` (20 px) is raised to it; `scroll
  … 0 0` is refused.
- **Strokes.** When the amount plus the slop does not fit in the room in front of the point (inside
  the scope, on the scroll's line), the scroll is done in strokes, one right after another, each
  going down at the same point: `n = ceil(left / (room − slop))` strokes of `left / n` each,
  recomputed before each stroke, at most `SWIPE_STROKES_MAX` (5); then the command returns `ok`
  with what moved. Before every stroke after the first, rule 11 is checked and the scope is read
  again; the point and the path are checked against it as for the first, and a refusal ends the
  command. Stop between strokes sends no further stroke. The finger never goes down away from the
  model's point, with one exception: when the room in front is less than the smallest stroke
  (slop + 20 px), the start slides back by just the missing part, so at most slop + 20 px from the
  point, and the scroll goes on in smallest strokes; "no room" is refused only when even that does
  not fit. Taps, long presses, double taps and drags are one stroke, as before.
- **Background scroll** is unchanged: one scroll action, which moves a picker by one value.
- **The prompt** (`_ANDROID_PROMPT`) says X Y is the middle of the list, page or wheel to move
  (a scroll started at the screen's edge can be taken by Android's edge gestures), the content
  moves by DY (DX) and nothing keeps rolling, and has a paragraph on wheels and pickers (one pitch is one value, at most three per scroll,
  tap the neighbour, type when a field is offered, read the value and AM/PM before saving).
- **Scroll amounts on the 0–1000 grid.** In Android sessions DX converts like X and DY like Y,
  and the grid note and the `Screenshot:` line say so (`GRID_AMOUNTS_NOTE`, `build_context(…,
  grid_amounts=True)`, `LineParser.grid_amounts`, `grid_to_frame(…, amounts=True)`). Desktop
  sessions and the parity fixtures are as before.
- **Longest task** (`Settings.longestTask`: 2, 5 or 15; 5 by default). `startedBrain` adds
  `max_seconds = minutes × 60` and `max_turns = minutes × 8` for 5 and 15 and nothing for 2
  (`FreefallService.withLimits`); a value already in a test's `brainConfig` wins. A change gives
  new overrides, and so a new brain.
- **The remembered mode.** `Overlay.go()` stores the mode (and, but for Background, the scope)
  before it gives the task. With no task running, the bubble's step line says "Spoken tasks:
  <mode>"; the line is drawn only, `Overlay.step` stays empty.
- **Last task** (`FreefallService.LastTask`, `lastTask`). Made when a task is given: "Freefall
  <version>, <mode>, This app|Whole phone", "Request: …", then one line per command with `ok` or the
  error (lines dropped by Stop show "interrupted by the user"), each `say`, and "Ended: <how>, after
  N s". `type` lines show `type "…" (N chars)`. The record lives in the service object; it is
  not saved, not logged and not sent. `MainActivity` shows it under "Last task" with Copy and
  Clear; it is read again when the screen comes back.
- **Stop keeps its whole height** (a v1 fault found in this phase, rule 7). The bubble's window
  was sized from a measure at the screen's width, but its text wraps at the bubble's narrower
  width, where it is taller; Stop got what was left: 103 px of its 126 always, and 0 under a long
  error while a task still held Stop. `Overlay.size` now measures a second time at the final
  width. `OverlayTest.rule7_stopKeepsItsSizeUnderALongError` checks it (and failed, 0 px, with the
  second measure taken out).
- **Stop holds its place** (a v1 fault found in the review of phase 10, rule 7). Stop was the
  last thing in the bubble's window, under the text, and the window keeps its top, so every
  change of the text moved Stop: 23 px up when a task began (the "Spoken tasks" line goes), 135 px
  down under three lines of caption. In one whole run a test's real tap on Stop missed it that
  way, and the task ran on (`VoiceTest.rule7_stopDuringListeningCancelsTheRecogniser`). Stop is
  now the first thing in the window, above the text. While it shows it alone sets the window's
  width (a `LinearLayout` that wraps its content takes its width from the children that do not
  fill it), and the window keeps its top, so Stop's place does not depend on the text. When Stop
  comes in, the window goes up by Stop's height and gap (142 px on the emulator) and comes down
  as far when it goes (`Overlay.raised`), so the bubble itself stays where it was.
  `OverlayTest.rule7_stopHoldsItsPlaceWhateverTheBubbleSays` checks Stop's place at the right
  edge and dragged away from it, and the bubble's place at the right edge (it failed on the old
  layout). The window goes to its new place in one step: `Overlay.params` turns Android's move
  animation off for every window of Freefall's ("Device facts": a window that moves and changes
  size at once), and `OverlayTest.rule7_stopComesInAtOnceWithAnimationsOn` checks that with
  animations on (it failed with that line taken out). What is left is under "Known limits": the
  first moments after Stop comes or goes.
- **The fixture's `wheel` screen:** two stock `NumberPicker`s (hours 0–23 at 12, minutes 0–59 at
  30) and the read-out "wheel H M".

### Where phase 10 differs from PLAN-v2.md

- A part that stays still is not a path with one point: it moves 1 px back along its way and
  returns (measured, above). The plan's reason ("a pointer that has not moved for 40 ms is stopped") still holds for
  the result: the lift has no speed.
- `SWIPE_MAX_PX` is gone. The plan's step 3 says to slide a stroke that would leave the scope back
  along its line. That put the finger down away from the model's point: off a wheel near the top
  of the screen (a positive DY of twice its height left it unchanged), and with a large amount at
  the far edge of the scope, such as the bottom of the display, where a swipe up is Android's own
  home or recents gesture. Instead (the phase 10 fix) the finger goes down at the model's point
  and a scroll that does not fit is done in up to five strokes from there; only when the room in
  front is less than the smallest stroke does the start slide back, by at most slop + 20 px.
- The plan has one `SWIPE_MS` for every stroke; the move's time now follows its length (2 ms per
  px, 100 to 700 ms), so a short stroke crosses the touch slop long before the long-press time.
  `SWIPE_STILL_MS` is 200, not 150: margin for a phone whose events arrive late.
- The desktop prompts (`_TEMPLATE`) are as before phase 10: the phase first reworded their scroll
  line too, and the fix put it back; `test_desktop_scroll_line_is_as_it_was` checks it.
- `GRID_NOTE` itself is unchanged; Android sessions use `GRID_AMOUNTS_NOTE`, which is `GRID_NOTE`
  with the scroll amounts added, so desktop prompts stay byte for byte the same.
- Only Drive scroll uses parts. Tap, long press, double tap and drag are one stroke as in v1;
  phase 11 moves what it needs onto `Finger`.
- The bubble names the mode in the Done and Error states too, not only Idle (no task runs there
  either), and keeps the line while the user holds it to speak: that is when the mode matters,
  and the bubble does not change size under the finger.
- `EmbeddedBrainTest` expects `freefall-android/0.2`; `Overlay.closeBox` is `internal` for a test.
- "A spoken task runs in Drive" is shown by the task record's head ("Freefall 0.2, drive, This
  app") and by the brain's answer: it refuses a scripted model in Drive (`Session.scripted_ok`,
  a safety check left as it is), where a Dry-run task would have run. A scripted task cannot be
  run in Drive end to end.

### Known limits (phase 10)

- **More than five strokes' worth moves less than asked.** A scroll is at most five strokes from
  the model's point; what is left after them is not done, and the command still answers `ok`.
- **Almost no room in front moves little.** At a point closer than slop + 20 px to the edge of
  what may be touched, the way the finger heads, each stroke is the smallest one: the scroll moves
  at most 5 × 20 px (measured: 100 px of 300 asked).
- **A long scroll on a wheel can end one value off.** Between strokes the wheel starts settling
  to the nearest value (an 800 ms animation that the next touch stops where it is). It was exact
  in every run here ("Device facts"), but the test allows one value. Scrolls of up to three
  values, as the prompt asks, are one stroke and exact.
- **The screen's edge** (*not verified*): a scroll or drag the model itself starts at the very
  edge of the screen may be taken by Android's gesture navigation. The client never chooses such a
  start. The test emulator uses gesture navigation, but no edge swipe was tried.
- **Fast strokes.** A stroke takes at most 700 ms however long it is, so a long one is fast. On
  the fixture's list one stroke of 1421 px (2.0 px/ms) still moved it exactly ("Device facts");
  a stroke the whole height of a screen, and a real phone, were not tried.
- **Stop near the screen's bottom edge.** Stop holds its place while the window has room below.
  With the bubble dragged to the bottom edge, a taller text pushes the window up, and Stop with
  it. A bubble first shown with Stop already in it, and a bubble being dragged at the moment Stop
  comes in, end up to Stop's height and gap off their old place.
- **The first moments after Stop comes or goes** (until phase 13). Stop and the bubble shared one
  window, which moved and changed size when Stop came in above the text. For about 50 ms after
  that (39 to 47 ms measured on the emulator) the system still took touches at the window's old
  place: a quick tap on the text could stop the task that had just begun, and when Stop went
  (38 to 57 ms) a tap on Stop's old place could open the task box. **Done in phase 13:** Stop has
  a window of its own and the bubble's window does not move as it comes and goes. Stop is
  touchable 40 to 71 ms after the task claims it and not at all 27 to 44 ms after it is given
  back; the bubble's touch region never changed meanwhile ("The look (phase 13)" in "Device
  facts").
- **Rows scrolled out of view** are in the tree with a place under the list's end ("Device
  facts"). A scroll aimed there puts the finger down beside the list and moves nothing; the
  client cannot tell, and reports the scroll as done; since 0.3 the brain tells the model that
  nothing moved, when no picture changed or when the named rows are where they were (at the end of
  a list the picture changes a little: its edge stretches, and rows gave way by 2 to 5 px). Element
  lines act on the node itself and are not affected.
- Nothing was tried on a real phone, nor on MagicOS's own wheels.
- The last-task record is lost when the service stops (the plan's "memory only").

## Placing things exactly (phase 11)

`move X Y`, `hold mouse` and `release mouse` work in Drive: a finger goes down, stays down across
lines and turns, and is moved and lifted by later lines. Files: `app/build.gradle.kts` (code 11),
`core/.../Device.kt` (`Gesture.Hold`, `Move`, `Release`; `Input.held` and `Input.letGo`),
`core/.../Session.kt` (the table below, the remembered point, the let-go on Stop, close and the
brain's close, the `HELD_MAX_MS` watchdog), `app/.../Acting.kt` (`Hands.held`, `letGo`, `goBack`;
`Finger` takes a checked neighbour and its own limit), `Tuning.kt` (`HELD_MAX_MS`),
`FreefallService.kt`, `fixture/.../FixtureActivity.kt` (the `board` screen), in the brain only
`src/freefall/brain/prompt.py` (`_ANDROID_PROMPT`), and the tests in `SessionTest`, `ActingTest`
and `tests/test_android_platform.py`.

### How it works

- **The lines, in Drive** (`Session.run`, then `Hands.held`):

  | Line | No finger down | Finger down |
  |---|---|---|
  | `move X Y` | `noop`; the point is remembered | one part in a straight line in `DRAG_MS` (600 ms), the finger stays down |
  | `hold mouse` | the finger goes down at the remembered point (the last `move` or tap); with none, `bad_command: hold mouse needs a move or a tap first` | `bad_command: a finger is down, release mouse first` |
  | `release mouse` | `noop` | still for `SWIPE_STILL_MS` (200 ms), then lifted |
  | `wait` | as before | as before |
  | any other acting line | as before | `bad_command: a finger is down, release mouse first` |

  `hold mouse right`, `hold KEY` and `release KEY` stay `bad_command` ("only hold mouse and release
  mouse are on Android"). Background refuses `hold mouse` and `release mouse` ("hold and release
  need Drive mode"), Guide refuses them as every acting line, Dry-run plans them (`hold 499 1412`).
  A `move` with no finger down touches nothing in any mode.
- **One part per line.** `hold mouse` makes a `Finger` with no total limit and sends its first part:
  still for `TAP_MS`, 1 px to a neighbouring pixel and back, a stroke that continues. Each `move` is
  one `continueStroke` part, and `release mouse` the part that does not continue. Android allows one
  part 60 s; the finger stays down between parts for as long as lines come (65 s measured).
- **The guard.** `hold mouse` checks its point and the neighbour against the scope as it is then
  (rule 5, rule 10); each `move` checks its whole path every 8 px. A refused line sends nothing, and
  the finger stays where it was.
- **The trace.** A model writes `move 10 72`, `hold mouse`, `move 70 74` and ends its turn. The
  client: `noop` (remembered), the finger goes down at 10 72, moves to 70 74 in 600 ms and stays
  down; `hold mouse` and the second `move` answer `ok` with `via hid-events`. The next turn's screenshot shows the piece under or above
  the finger; `move 75 74` moves it again; `release mouse` lifts it there. A run that ends with the
  finger down (done, the turn limit, an error, a refusal, Stop) ends with the brain's own let-go,
  `move 10 72` then `release mouse`, which the client carries out like any other line: the finger
  goes back and lifts where it went down. Any other acting line while the finger is down (`click
  74 267`) is refused with `a finger is down, release mouse first`, which in Drive stops the
  brain's run; the run's end then sends that let-go.
- **The task's end** (rule 7, `Session.handle`; added by the review). When the brain's label goes
  to "Paused" or "Listening" the task is over, and the client lets a finger that is still down go
  as in the next point, silently: no nack, since the brain has already forgotten the button. The
  finger is still down then in two cases. The client refused the brain's move back (the bubble
  now covers the down point, the scope changed): the brain then sends no `release mouse` (seen in
  a brain test). Or the brain's let-go is still in the queue when the label comes (the brain
  waits 3 s for it) and is dropped with the queue. Before the review the finger then stayed down
  for up to `HELD_MAX_MS` with the task already shown as ended. Upstream's rule for clients is the
  same: "Listening tells clients to drop pending commands and release held input"
  (`src/freefall/server/session.py`).
- **Letting go without a line** (rule 7, `Session.letGo`, `Hands.letGo`). On Stop, at the task's
  end (above), on the session's close by either side, and when no line came for `HELD_MAX_MS`
  (60 s) after the last one, the client stops the running line, moves the finger back to where it went down in
  `DRAG_MS`, keeps it still and lifts it. It runs although Stop refuses every line, is never
  cancelled, and is bounded: the move back waits at most `DRAG_MS` + 500 ms, then the phase 10
  lift (at most the part in flight's time + 500 ms, then 200 + 500 ms). A part the system cancels
  counts as done. Stop's nack, and the watchdog's (scope `user-input`), carry `released:
  ["mouse_left"]`; so does the nack of a part the system reports cancelled (a touch by the user
  on Android 15 and older; Android 16 reports none, see "Where phase 11 differs").
- **The screen off** (rule 11). With the screen off or the phone locked no line and no let-go
  dispatches anything, and the finger counts as up (`held` is empty, `released` names it). Android
  cancels the touch when the screen stays off a while (1 s did); after only a moment it did not,
  and the piece was still held when the screen came on. So the finger is kept as "stale" and,
  once the screen is usable, the next line or let-go sends it back to where it went down and lifts
  it, before anything else.
- **The brain** is unchanged: it already lets `hold mouse` through after a `move`, ends a run held
  with the move back and the release, and forgets the button when the client's nack stops the job
  (the session's `held` is cleared when it pauses). `tests/test_android_platform.py` checks all
  three for an Android session.
- **The prompt** (`_ANDROID_PROMPT` only) has the three lines, worded for touch, and two
  paragraphs: "Placing something exactly" (move to it, hold mouse, move, end the turn with the finger
  down; find the thing itself in the next screenshot; move again by the difference; release; `wait
  600` after `hold mouse` for a long press; `drag` for a quick swipe) and "Games" (one move per
  turn, `wait` while things move, a `note` for what is learnt, say so and stop when the game is
  too fast). Every desktop prompt is byte for byte as before (all 30 desktop variants compared
  before and after; `test_desktop_prompts_have_no_phone_placing`).
- **The fixture's `board` screen:** a 5 × 5 board of 180 px cells over a 600 px tray with an orange
  piece. The piece follows a touch that went down on it, drawn 200 px above the finger (as games
  draw it), with its cell marked; the read-out says `board: tray`, `held`, `over R,C` or `in R,C`. A
  cancelled touch puts it back in the tray.

### Where phase 11 differs from PLAN-v2.md

- **The watchdog's nack has scope `user-input`.** The protocol has no scope for "no line came";
  a new one would need the brain and the schema. The brain stops the job for any nack, which is
  what the plan asks.
- **On Android 16 a touch by the user is not seen at all.** The plan counts the finger as up "when
  its next part comes back cancelled, which is reported as interrupted by the user, as today".
  On Android 16 no part comes back cancelled: the system no longer cancels a service's gesture
  when the user touches the screen (`MotionEventInjector.onMotionEvent`, behind its flag
  `motionEventInjectorCancelFix`), so `onCancelled` never comes, neither between lines nor during
  one. Measured in the review with a second touchscreen (uinput), "A finger held down" under
  "Device facts": a tap in the window under the finger cancels the touch for that app (the piece
  goes back to the tray, nothing is dropped) and every part is still answered "completed"; a tap
  in another window (the status bar) leaves the held finger alone, and it goes on moving and
  drops the piece as told. The model sees in its next screenshot that the piece is not held. On
  Android 15 and older the same source cancels the gesture and the client reports
  `UserInterrupted` with `released` (version 1's path; never run, no such device here). This
  holds for every Drive gesture, not only a held finger: on Android 16 touching the screen does
  not pause a task. Stop does.
- **The move back is not checked against the scope.** The touch stays with the window it went
  down in, and a refused move back would leave the finger down. A `ponytail:` in `goBack` says
  when to change it.
- **A `move` in Background is still a `noop`** (as on the desktop, a move only aims); only `hold
  mouse` and `release mouse` are refused there.
- **`hold mouse`'s first part is still,** stepping 1 px to a neighbour the guard checked and back
  (phase 10: a part with one point sends no touch). A point with no neighbour inside the scope is
  refused.
- **The screen off.** The plan says to count the finger up and dispatch nothing; the client does
  both, and also keeps the finger to send it back once the screen is usable, because a moment off
  does not end the touch (measured). Phase 10's scroll fingers keep their own behaviour: the
  screen going off between two parts of a scroll still lifts that finger.
- **The prompt adds one sentence:** "While the finger is down, write only move, wait and release
  mouse." The client refuses anything else, and a refusal in Drive ends the run.
- **The fixture** has a `held` read-out and a tray 600 px tall, so the tests can tell a lift at the
  down point (back in the tray) from a drop on the board.
- `Hands.dispatcher` is a test hook for the held finger, as `Finger`'s dispatch parameter is for
  phase 10's.

### Known limits (phase 11)

- **Each placed piece takes two model requests or more,** and several seconds: one to pick it up
  and move it, one to look and let go (more when it must be moved again).
- **Quick-reaction games, and boards that never stop moving,** cannot be played: the screenshot is
  old by the time the model answers, and the brain refuses a target that moved (`stale_target`).
- **A drop the gate wants confirmed loses its finger on Android 15 and older** when the user
  touches Allow: there any touch cancels the service's gesture (by the source; not run). On
  Android 16 a touch in another window left the held finger alone (measured with the status bar,
  not with the pill itself).
- **How well it plays depends on the model:** reading where a piece is drawn and moving by the
  difference is the model's work.
- **Do not touch the app Freefall is working in.** On Android 16 Freefall is not told about a
  touch (above). A touch in the window under a held finger cancels it cleanly, but the client
  still counts the finger as down: the next `move` and `release mouse` are answered `ok` and reach
  no app, and a new `hold mouse` is refused ("a finger is down, release mouse first"), which ends
  a Drive task. The task's end then clears the client's state. Stop works throughout.
  ponytail: no touch watcher. Upgrade: a window that hears touches outside itself
  (`FLAG_WATCH_OUTSIDE_TOUCH`), if it can tell the user's finger from Freefall's own.
- **The bubble over a board.** A point under Freefall's own windows is refused (rule 5), and the
  third refusal in a row ends the task (before 0.3 the first one did): drag the bubble off the part
  of the screen the task works in.
- **The screen timing out.** Freefall does not keep the screen on. If the phone's screen timeout
  passes while the model is thinking, the screen goes off: the task keeps running, but no frame
  is taken and no gesture is sent (rule 11). (This said
  "rule 11 stops everything" until phase 12 measured it: "Keep listening (phase 12 …)" in
  "Device facts".) Set the phone's screen timeout long for a long task.
- **After a brief screen-off** the finger may still be down until the next line or let-go sends it
  back; with the screen off nothing is sent, as rule 11 asks. A session that closes in that
  moment forgets the finger (`Hands` lives as long as its session); the system cancels the touch
  once the screen has been off a while (1 s did).
- **Letting go at the down point** puts back what was picked up in this fixture and in apps that
  drop where the finger lifts; an app that drops where the piece was drawn when it was picked up
  may still place it there.
- **Nothing was tried on a real phone, nor in a real game.** Every number is from the emulator and
  the fixture's board.

## Keep listening, the two words, steering, memory (phase 12)

A switch, "Keep listening", keeps the microphone open while the screen is on and unlocked. A
sentence that starts or ends with the work word ("freefall") is a task, or while a task runs a
steer; the stop word ("stop") alone stops the running task; anything else does nothing. The last
10 messages given to Freefall go to the brain with each new task. Files: `core/.../Heard.kt` (new:
the table below as `route`, `addressed`, `steered`, `Remembered`), `core/.../Protocol.kt`
(`MemorySet`), `core/.../Session.kt` (`sendText`'s `memory`, `setMemory`), `core/.../Device.kt`
(`VoiceOff.retry`), `app/.../Overlay.kt` (the loop, the screen and call watchers, `act`), `Voice.kt`
(three errors that may be tried again; `Speaker.lastSpoke`), `FreefallService.kt` (`memory`,
`steer`, `forget`, `isStop`; `toRunningTask` is gone), `Settings.kt`, `Tuning.kt`,
`MainActivity.kt` (the switch and its yes, the two words, "Try your words", "Freefall
remembers"), `app/build.gradle.kts` (code 12), `app/src/main/python/android_brain.py` (`is_stop`),
in the brain only `src/freefall/server/session.py` (`memory_hint`), and the tests in `HeardTest`
(21, new), `VoiceTest` (8 new, and 3 more in the review), `AppShellTest` (2 new),
`tests/test_android_platform.py` and `tests/test_android_brain.py`.

### How it works

- **What a sentence does** (`route`, rows of `PLAN-v2.md` step 1). The work word counts at the
  start or the end of the sentence only, after any "hey", "ok" or "okay", whatever its case,
  punctuation, and spaces inside it ("Free fall, open the clock" is "open the clock"). Inside the
  sentence, or as part of a longer word ("freefallish"), it is not the word.

  | Freefall is | Heard | Result |
  |---|---|---|
  | Idle | "freefall, open the clock" | a spoken task "open the clock", in the stored mode and scope |
  | Idle | "freefall" alone | the sentence heard in the 20 s before (`BEFORE_WORD_MS`) is the task; with none, the bubble says "Say your word and then the task, such as: freefall, open the clock." |
  | Idle | "stop", "freefall stop", "freefall, cancel" | nothing (no task named "stop") |
  | Working | the stop word alone, also said several times ("stop", "stop, stop", "freefall stop", "please stop") | the client's own Stop |
  | Working | "freefall, cancel", another of upstream's stop phrases | Stop |
  | Working | "freefall, make it 6 instead" | a steer |
  | Working | "freefall" alone | nothing |
  | Either | anything else | nothing; kept 20 s in memory as "the sentence before", then dropped |
  | Either, a hold on the bubble | any sentence (no word needed) | the stop word or a stop phrase: working it stops, idle nothing happens; anything else: idle a task, working a steer |

  "Working" is a task running or the confirmation pill up. Upstream's stop phrases come from the
  brain's `freefall.audio.utterance.is_stop`, through `is_stop` in `android_brain.py`, and are
  asked only about a sentence said to Freefall, idle or working: Python is never asked about other
  speech (`HeardTest.upstreamsStopIsAskedOnly…`). The stop word itself needs no Python. The first
  sentence said to Freefall after the app's process started waits for Python to start: 0.3 to
  0.4 s on the emulator ("Device facts").
- **A heard sentence's way** (`Overlay.listenLoop`, then `heard`, then `act`). The loop opens one
  on-device session (`recogniser.listen`, at most `LISTEN_MAX_MS`), takes its text, closes it and
  waits until it has closed, then opens the next. The text goes to `route` on a worker thread with
  the state as it is then. `Other` keeps the text in a field of `Overlay` for 20 s (the sentence
  before), and every other result drops it. `Task` goes to `give` as a typed task does, with
  `spoken = true`; `Stop` is the Stop button's own `stopNow`; `Steer` is below; `Ask` shows the
  sentence above. Nothing of other speech is shown, logged, written or sent: it lives in that one
  field and in the recogniser's own result. The only place it shows is "Try your words", while
  the app's own screen is up (below), and then nothing acts but a stop.
- **When the microphone is open** (`mayListen`). Keep listening on and its text accepted; the
  screen on and unlocked (`screenUsable`, as rule 11); no call (`AudioManager.getMode()` is
  `MODE_NORMAL`); the microphone allowed; a recogniser; no hold under way; the task box and the
  consent question closed. `SCREEN_OFF` and a call (the audio mode leaving `MODE_NORMAL`) cancel
  the open session at once, the loop's and a hold's; the box and the question opening cancel the
  loop's. `SCREEN_ON`, `USER_PRESENT`, the mode changing back, the switch,
  the box or question closing and a hold ending wake the loop at once, which looks again every
  `LOOP_CHECK_MS` (2 s) besides (`ponytail:`). The bubble's title says "Idle · listening" (or
  "Working · listening") while the loop's microphone is open. The pill does not close it: voice
  may stop a pill, and that answers it no (rule 13).
- **Freefall's own voice.** A sentence whose session opened while Freefall spoke, or within
  `SPEAK_GUARD_MS` (700 ms) after, can only stop a running task (`guarded`), and is not kept as the
  sentence before. `AndroidSpeaker.lastSpoke` is now while it speaks, else when it last ended (an
  `UtteranceProgressListener`).
- **A hold** cancels the loop's session, waits until it has closed, listens as in phase 8 and
  wakes the loop when it ends. Phase 8 sent a sentence held while working to the running task;
  now no text goes to a busy brain: the stop word or a stop phrase stops, anything else steers.
  Idle, a held stop word or stop phrase starts nothing.
- **Errors.** Nothing heard (error 7): the next session at once. Busy, too many requests, the
  service disconnected (`VoiceOff.retry`): wait `LISTEN_RETRY_MS` (1 s) and try again. No
  microphone, no language, no recogniser, or `LISTEN_ERRORS_MAX` (5) other errors in a row: the
  switch goes off and the bubble says why. A session that ends under `LISTEN_MIN_SESSION_MS`
  (500 ms) is followed by a 1 s wait, so a recogniser that fails at once does not spin. Nothing
  starts a download (`createOnDeviceSpeechRecognizer` only, as in phase 8).
- **Steering** (`FreefallService.steer`). The bubble shows the addition, `stopNow` stops the task
  (and answers a pill or a question no), then the service waits up to `STEER_WAIT_MS` (10 s) for
  the brain to say Paused, and gives one new task in the stopped task's mode and scope: its text
  is the first request, "The user added while this was running:", and every addition since,
  newest last (`steered`). A Stop while it waits drops the steer. A task that does not stop in
  time drops it too, and the bubble says "The task did not stop in time, so what you added was
  not given. Say it again." `ponytail:` the model starts again from the screen as it is now;
  upstream's `add_utterance` would steer inside the brain.
- **Memory** (`Remembered`, rule 14). The service keeps the last 10 messages given (typed tasks,
  spoken tasks, each steer's addition) in a list in memory. Before each task's text, `Session`
  sends them as `memory.set`: "What the user asked Freefall before, oldest first:" and one "- "
  line each; the oldest go first when the text would pass the brain's 2000 characters, and the
  newest alone is cut from its start. A message is added once its task went to the brain, so a
  task's memory holds the ones before it. The brain's memory hint says "from the user's phone" in
  an Android session and "Mac" in every other, word for word as before. **Forget** clears the
  list and sends an empty `memory.set` to an open session at once.
- **In the app** (`MainActivity`, Voice). "Keep listening", off by default. The first time it is
  turned on, the plan's text shows (with one sentence added: "Typed tasks are remembered too.")
  with **Yes, keep listening** and **No**; the yes is stored and the switch stays off without it.
  The work word and the stop word, with **Save words**: a word needs a letter, and the two must
  differ after `norm` ("Free fall" and "freefall" are one word). "Try your words": while this
  screen shows, the loop's sentences are shown here with what they would do ("Heard: “…”. That
  starts the task “…”.") and start nothing and add to nothing; a stop still stops a running task,
  and answers the pill no (rule 7). A stop word that could never be heard is refused ("hey", "ok",
  "okay" and "please" are skipped before the stop word is compared, so "ok" or "please stop" would
  never match). "Freefall remembers": the list and **Forget**. The
  task box has its own "Keep listening" switch once the yes was given.

### Where phase 12 differs from PLAN-v2.md

- **The open cells of step 1's table**, read as the supervisor asked: idle, the stop word or a stop
  phrase does nothing; working, the work word alone does nothing; the work word inside the
  sentence or inside a longer word is not the word; "freefall, stop that and open the clock" while
  working is a steer (only the stop word alone, or an exact stop phrase, stops).
- **A steer while the pill is up** answers the pill no and then starts the new task.
- **"Try your words" shows what a sentence would do**, not only the sentence, and starts nothing
  while it shows: picking words should not start tasks. A stop said then still stops (rule 7).
- **The consent text has one more sentence**, "Typed tasks are remembered too.", since the plan's
  text names only what is said and step 4 remembers typed tasks.
- **The loop also wakes on `SCREEN_ON`**: with no lock screen, `USER_PRESENT` comes 12 ms after it
  anyway (measured), and with a lock `mayListen` waits for the unlock.
- **The consent question closes the loop's microphone; the pill does not.** The question is
  answered by touch alone and no stop is meant there; the pill must be stoppable by voice.
- **A session that ends under 500 ms waits 1 s** before the next one, and the loop looks again
  every 2 s while it may not listen: the plan's "try again at once" with a floor.
- **The test that a steer waits for the task to end** checks the order (Stop, then one new task
  with both texts) but not the wait itself: with the wait taken out the test still passed, because
  the fake brain is idle by the time the new task is given. The review added
  `VoiceTest.aSteerWaitsUntilTheTaskHasStopped`, which steers a scripted task that is still waiting
  and fails with the wait taken out.

### Known limits (phase 12)

- **Words said between two sessions are lost** (a few milliseconds on the emulator; on a phone,
  unknown). `ponytail:` upgrade: one long session with `RecognizerIntent.EXTRA_SEGMENTED_SESSION`.
- **Each new session may make a sound** on some phones. Not measurable here (the emulator has no
  sound); step 6 below asks the user.
- **Anyone near the phone can give a task** with the work word. Risky steps still ask on the screen,
  by touch, and voice can never answer yes.
- **A steer starts over.** The model sees the screen as it is after the stop, with the first
  request and the addition, and may repeat steps already done.
- **The phone's recogniser decides how the words are written**: "free fall", "Freefall", "3fall".
  The first two are the word; anything else is not. "Try your words" shows what the phone hears.
- **The screen timing out still ends listening**, and a task keeps running with the screen off
  (measured, "Device facts"; this corrects phase 11's "rule 11 stops everything"). Freefall does not
  keep the screen on.
- **Battery.** The microphone and the recogniser run the whole time the screen is on. Not measured.
- **Memory is per process.** When Android stops Freefall's service, the list is gone, as rule 14
  asks.
- **A recogniser that stays busy is tried again every second, with no end.** Busy, too many
  requests and a disconnected service do not count towards the five errors that switch listening
  off, and the bubble goes on saying "· listening" meanwhile, although nothing is heard.
- **The first sentence said to Freefall waits for Python** when nothing started it yet in this
  process: 0.3 to 0.4 s on the emulator ("Device facts"), with the loop's microphone closed
  meanwhile. `ponytail:` upgrade: start Python when the loop starts.
- **A steer in the first moment of a task may be refused.** Between a task's text going to the
  brain and the brain's first answer to it (a few tens of milliseconds), a steer does not wait
  for the stop, and the brain may refuse the new task ("busy, stop the active task first" on the
  bubble). The first task is stopped either way: say the whole task again. A steer said while
  the first task is still being handed over is fine: the hand-over is cancelled and one task
  with both texts is given.
- **Nothing was tried with real speech or on a real phone.** Every test uses a fake recogniser; the
  real one ran on the emulator in airplane mode, where it hears silence.

### By the user, on their phone

1. Under Voice, turn "Keep listening" on and press **Yes, keep listening**. Android's microphone dot
   shows, and the bubble says "Idle · listening".
2. Over the home screen say "freefall, open the clock": the bubble shows "open the clock" and the
   task runs (in the mode last picked in the box).
3. While it works, say "stop": Paused, and no further step.
4. Start it again, and while it works say "freefall, make it 6 instead": the task stops and starts
   again with both sentences.
5. Say something without the word: nothing happens. Then say "freefall" alone: the sentence before
   becomes the task.
6. Lock the phone and unlock it: the microphone dot goes, and comes back after the unlock.
7. **Note whether the phone makes a sound each time listening restarts** (every few seconds while
   it is quiet). If it does, say so: the long session above is the first thing to try.
8. **On an Honor** (advice to check on the phone, not verified): Settings, Apps, App launch,
   Freefall, manage manually, with everything allowed, or the system may switch the service off.
   What to look for: the bubble gone after a while with the screen off, or "Freefall's service is
   off" in the app. The "Try your words" line in the app shows what the phone heard.

## The makeover (phase 13)

Freefall's own look, after upstream's Mac app (`Theme.swift`, `BuddyViews.swift`, `docs/favicon.svg`
and the pictures in `assets/`): the orange drop, a colour for each state, dark rounded panels and
pill buttons. Nothing the app does changed, and no text the tests or the rules pin. Files:
`res/values/colors.xml` and `res/values-night/colors.xml` (new: the palette), `res/values/themes.xml`
(new: `Theme.Freefall`, Material 3 DayNight), `res/drawable/drop.xml` and the three
`ic_launcher_*.xml`, `res/mipmap-anydpi/ic_launcher.xml` (new: the drop and the adaptive icon),
`Drop.kt` (new: `DropView`, the drop with its glyph and ring; `CountdownView`, the pill's ring),
`Overlay.kt` (every window restyled; Stop in a window of its own), `MainActivity.kt` (cards, chips,
the set-up list), `Tuning.kt` (the look's sizes and times), `AndroidManifest.xml` (icon and theme),
`app/build.gradle.kts` (code 13), and the tests: `AppShellTest` (2 new), and one line each in
`OverlayTest` (3) and `VoiceTest` (1) and `AppShellTest` (1) that found Stop through the bubble's
window.

### How it looks

- **The palette** is upstream's (`Theme.swift`, lines 16 to 33), in `colors.xml` for light and dark:
  `canopy` orange, `sky` blue, `hold` amber, `cutaway` red-pink, `landed` green, the inks and the
  surfaces. Stop stays `0xFFD93025` and the Dry-run mark `0xFF00C853` (constants in `Overlay.kt`,
  not palette colours). The font is the system's.
- **Freefall's windows over other apps are always dark** (the overlay's `look` is the service's
  context with night mode on, wrapped in `Theme.Freefall`), as upstream's floating windows are, so
  they read the same over a light or a dark app. The app's own screen follows the phone's light or
  dark setting.
- **The bubble** is a capsule label (state, step, the model's words) with the drop beside it on
  its right. The drop is `docs/favicon.svg`'s path as a vector, filled with a gradient whose colour
  follows the state:

  | State | Drop | Glyph | Ring |
  |---|---|---|---|
  | Idle | `canopy` orange | none | none |
  | Idle, Keep listening's microphone open | orange | none | `sky`, still |
  | Listening (a hold) | `sky` blue | none | `sky`, still |
  | Thinking, Working | orange | none | orange, turning once every 1.1 s (`SPIN_MS`) |
  | Waiting for the user (the pill or the consent question up), Paused | `hold` amber | pause | none |
  | Error | `cutaway` | `!` | none |
  | Done | `landed` green | check | none |

  The glyph is in the dark ink (`onCanopy`). The ring turns only while a task runs and the
  system's animations are on; with them off it stands still.
- **Stop** is a red pill, 56 dp high (`STOP_DP`), in a window of its own right above the bubble,
  right sides lined up, 8 dp between (`STOP_GAP_DP`). It moves with a drag of the bubble and when
  the display turns, and at no other time; the bubble does not move when Stop comes or goes (a
  bubble too near the top goes down first, then Stop comes). Phase 10's upgrade, done: see "Device
  facts", "The look (phase 13)", for the times.
- **The task box**: a dark rounded panel (16 dp, `PANEL_RADIUS_DP`) with the drop and "Freefall" at
  the top, the field, the four modes as Material filter chips with the chosen mode's line under
  them ("Dry-run: shows the steps, does nothing", "Guide: points, does nothing", "Background: acts
  inside this app", "Drive: touches the screen"), the scope chips, the Keep listening switch, and
  Close and Go as pill buttons (Go filled orange with dark text). It opens at the right edge, at
  the top, under the status bar. The bubble is away while it is open (the box's head carries the
  drop and the name) and comes back where it was when Close, Back or Go take the box down. The
  keyboard's own key gives the task, as Go does (both from the review of phase 13).
- **The pill and the consent question**: the same panel. Allow and Cancel are pill buttons; the
  pill's countdown is a ring (amber on a hairline track) with the seconds left inside it.
- **The marks** of Dry-run and Guide are as before.
- **The app's screen**: a header with the drop, "Freefall" and the version; a "Set up" list at the
  top (the service on, a key saved, the microphone, Drive; each line with a check mark and "Done"
  or what is missing, and a tap on it scrolls to its card); each section a card (12 dp corners)
  with a status chip; the provider, mode and scope as radio rows; Last task in its own card.
- **The launcher icon** is adaptive: the drop on the brand gradient, with a monochrome layer for
  themed icons.
- **Motion.** The box, the pill and the question fade in over 180 ms (`FADE_MS`, upstream's
  `fast`) and go at once; the ring turns while a task runs. Nothing else moves: Stop, the bubble
  and the marks come and go in one frame. With the system's animator scale at 0 there is no fade
  and no turning.

**Contrast** (WCAG ratio, measured by `AppShellTest.everyTextColourKeepsItsContrast` from the
colours the app uses; at least 4.5 is asked):

| Text on | Light | Dark |
|---|---|---|
| `ink` on `surface` | 17.93 | 14.96 |
| `ink2` (secondary) on `surface` | 6.32 | 6.99 |
| `ink` on `surfaceSunken` (fields) | 16.15 | 16.30 |
| `ink2` on `surfaceSunken` | 5.69 | 7.62 |
| `ink` on a plain button, on `surface` | 12.71 | 9.00 |
| the same, on `surfaceSunken` | 11.51 | 10.05 |
| `onCanopy` (dark ink) on `canopy` (Go, the drop's glyph) | 6.02 | 6.61 |
| `onCanopy` on `landed` | 5.95 | 8.45 |
| white on Stop red | 4.77 | 4.77 |

Not used for text, because they fail: white on `canopy` (2.98, as the plan says), `ink3` on the
surfaces (3.16 and 3.46; only hairlines and tracks use it), and the light ink on `canopyDeep`
(4.49) or `cutaway` (4.22): the glyph on the drop is always the dark ink.

### Where phase 13 differs from PLAN-v2.md

- **Stop got a window of its own** (the plan names only its look). Phase 10's known limit said the
  makeover was the place for it: a window that moves as Stop comes in took touches at its old place
  for about 50 ms. Now neither window moves.
- **The overlay is always dark**, not light and dark with the phone. Upstream's floating windows
  are dark; one look over every app is easier to read than one that changes with a setting the user
  set for a different reason. The app's screen is light and dark.
- **Fades only, no scale changes.** A window that changes size or place is exactly what phase 10
  found Android takes touches at the old place for; a fade changes neither. Stop never fades (rule 7).
- **The whole drop takes the state's colour**, where upstream keeps an orange drop with a glyph and
  puts a coloured dot before the state word. On a phone the drop is the only thing always in sight,
  and the plan's table colours it.
- **The modes' one line** shows under the chips for the chosen mode only, not under each chip, so
  the box stays the same height at 200% text.
- **The mark beside each line of the set-up list** is sized in dp, not sp: it sits in a 24 dp
  circle, and "Done" beside it says the same in text that does grow.

### Known limits (phase 13)

- **The box's fade is mostly unseen.** The main thread is busy for some 150 ms while the keyboard
  comes up, so of the 180 ms only the last 40 ms or so show (measured). The pill and the question
  show 150 and 166 ms of it.
- **The first Stop of a process can show for one frame at the screen's top left** before its
  place: its touch region was read there on the first Stop of each of the two probe runs (one or
  two readings, about 15 ms), never on a later one ("Device facts"). Whether anything was drawn
  there was not seen. A tap there in that moment would stop the task.
- **A mark under the bubble's label does not show**: the bubble's window is above the marks'
  layer. (The phase wrote here that the marks were not in its screenshots because the screen over
  the launcher could not be read. On the final build it is read there, and the review's pictures
  show both marks; their look did not change.)
- **Turned, the box's field opens Android's full-screen editor**, at normal text size too: the
  system's own, not changed. It covers the box while the task is typed. Its button reads "GO" and
  gives the task, as Go does, in the mode and scope the box stands on, which are not in sight
  then: the ones last used, unless a chip was touched first.
- **The box is not made smaller for the keyboard.** On a display of a phone's size (360 x 800 dp)
  the box with the Keep listening row ends about 35 dp above the keyboard. With 200% text there
  the keyboard covers Close and Go: half of them at the least, all of them with Drive picked or
  with the row. The keyboard's own key gives the task, and closing the keyboard shows the rest.
  Upgrade: a box that scrolls in the room above the keyboard.
- **Turned, the box with the Keep listening row starts in the status bar's zone**: 2 dp into it
  on the emulator's display. On a display of a phone's size it starts at the very top and is as
  high as the display lets it be; what does not fit scrolls inside the box. The box is drawn
  above the bar.
- **A display that turns while the box is open** brings the bubble back at its old place in
  pixels, only kept on the screen.
- **A change of the text size while the service runs** does not reach the bubble's text until the
  service starts again. The box, the pill and the question are built anew each time.
- **The title while a question waits.** While the pill waits, the title says "Working", with the
  amber drop; while the consent question waits over a finished task, it still says "Done".
- **In the app's screen**, a status line with nothing to say leaves a blank gap in the Voice card,
  and "Last task" names the mode as the brain does (`dry_run`).
- **A bubble put up again while Stop shows would come above Stop's window**: a window added later
  is on top. The review found nothing in the app that does that: the bubble is down only until
  the disclosure is agreed to and while the task box is open, and Stop shows in neither.
- **The themed (monochrome) icon** was built and is in the APK; it was not looked at on a launcher
  that themes icons.
- Nothing was looked at on a real phone.

### By the user, on their phone

Install `freefall-v3.apk` over the app (settings and key are kept; the look is that of 0.2). Look at the bubble idle, with a
task running (the turning ring and Stop above), Paused, Done and Error; the task box; the pill; the
consent question; the app's screen in light and dark; and the icon in the app drawer and on the
home screen. Tap the bubble: the box opens at the top, and the bubble is away until Close, Back
or Go take the box down. Type a task and press the keyboard's own key (where Enter is; it shows an
arrow or "Go") in place of Go. If the phone is set to large text, see whether the keyboard covers
the box's buttons. If something is hard to read or to touch, say which, and in which state.

## What runs with a real model changed (version 0.3)

20 runs of version 0.2 with DeepSeek on the emulator (22 Dec 2026) showed four faults, and one more
was made to read its log. Version 0.3 is what they led to, and 19 runs with the same model checked
it. It has no plan of its own. The brain's part is for Android sessions only: the prompt, the
messages and the rules of every other platform are word for word as they were
(`tests/test_android_platform.py` checks that where the code is shared).

### The runs

"Clean" means: done exactly once, left as asked, and ended by itself as Done. The seconds run from Go
until Stop left the screen, for both versions. "Clock" is Google's Clock on its alarm page; "home" is
the home screen.

| Task | Start, mode, scope | 0.2 | 0.3 |
|---|---|---|---|
| "Set an alarm for 5 am" | Clock, Drive, This app | 7 runs: 5:00 was set in each, 1 was clean (7 s); the others set it up to four times or ended in an error (8 to 25 s) | 3 runs, all clean: 14 s with the question about sending the screen in it, 8 and 8 s |
| the same | home, Drive, Whole phone | 3 runs, none right (77 to 86 s): twice no alarm, once 4:00 instead | 4 runs, all clean: 12, 13, 20 and 14 s |
| "Turn on Do Not Disturb" | home, Drive, Whole phone | on, then off again; stopped as stuck after 65 s | clean, 10 s |
| "How much storage is left on this phone" | home, Drive, Whole phone | scrolled the wrong way until it was stopped by hand after 203 s | 2 runs, both right: 19 s, with two scrolls the wrong way first, and 10 s |
| "Open Settings and turn on dark mode" | home, Drive, Whole phone | clean, 10 s | clean, 12 s |
| the same | home, Dry-run, Whole phone | marked "open Settings" over and over, stopped as stuck | marked it once and said what would follow, 4 s |
| "Turn on dark mode" | Settings, Dry-run, This app | on the page with the switch: ended as Done without a mark | from the first page of Settings: 2 runs went round until stuck, and led to the fix below; then marked "Display & touch" and said what would follow, 5 s |
| "Delete the 8:30 alarm" | Clock, Drive, This app | 3 runs: nobody answered the question, nothing deleted; deleted after one Allow, 8 s; deleted, then "Undo" pressed too, the alarm was back, 40 turns | 4 runs: nobody answered the question, nothing deleted; two taps that were allowed were refused, nothing deleted (it led to the fix below); with the fix both went through, nobody answered the third question, nothing deleted; deleted after one Allow with "Undo" on the screen, and ended by itself, 11 s |
| "Where do I change the wallpaper?" | Settings, Guide, This app | right, 3 s | not tried |

Of the 21 runs of 0.2 two are not in the table: a Dry-run with Whole phone, which marked the right
switch, and a run to press Stop in. The first 16 of the 19 runs of 0.3 were on the debug build,
before the last fixes of the review; the last three (the delete that was carried out, the fourth
alarm from the home screen, dark mode) were on the final code, two of them on the release build
itself. These are few runs. They show that the faults seen in 0.2 are gone where they were seen,
not how often a task succeeds.

### What was wrong, and what is different

- **It did a finished job again.** On Android nothing but the model says when a task is done: the
  offline checker always answers 0.5 ("Hand-over (phase 9)"), so its `done` is taken and it is
  never told to stop. Three things kept it from noticing.
  - It read its own steps back as `press #19 (ok)`, and the numbers change every turn. They now say
    what the number stood for: `press #19 (button "OK")` (`Brain._as_shown`). The gate does not
    read these names: it looks for risky words in the list of steps, and one button named Delete
    would make every later tap ask.
  - It planned on a picture from before its own step. A turn now waits for a picture whose look
    began after the step (`Brain._newer_picture`); when none comes in 1.5 s it is told so, and a
    `done` is not taken. The app sent such pictures with a wrong time as well: `grab()` made a
    second look after a late one and kept the first one's time. It makes one look now.
  - The prompt (`_ANDROID_START` in `prompt.py`) now starts with comparing the picture with the
    task and says that a step which says ok did happen, and the turn's text ends with the same
    question.
- **Whole phone had the picture only.** The list of buttons went out for This app alone. Now both
  have it ("Notes for phases 5 to 7" says what is left out of it), and a window that is still
  opening is waited for, at most a second, instead of being black in the picture ("How a frame is
  made").
- **One refused step ended a Drive task.** The model is now told why and looks again; the third
  refusal in a row ends the task (`ANDROID_HINTS` in `dispatch.py`). A "no" to a question still
  ends it at once.
- **A scroll the wrong way.** The prompt said both "DY > 0 shows what is further down" and "the
  content moves by DY", which is the other way round; only the first is left, with an example each
  way. A scroll that moved nothing is told as that, also when the picture changed a little
  (`Brain._scrolled_nowhere`: the named rows are where they were).
- **Dry-run with This app showed no marks.** A step chosen from the list gets its mark now
  (`Session.runElement`).

The runs of 0.3 showed five more things, which are fixed as well:

- **A Dry-run went round when a task needed a second screen**: 21 and 23 turns with the same first
  step, then "stuck". It was told that the next picture shows the result, and also that the screen
  never changes. It is now told to write the steps of this screen once and to say in its `done` line
  what would follow, and a turn without a new step ends the run (`_ANDROID_DRY_START`,
  `Brain._planned`). 0.2 has the fault too: its Dry-run from the home screen marked "open Settings"
  over and over until it was stopped as stuck.
- **What the model said at the end was not shown.** The brain sends the text of the `done` line with
  the finished task, and the app dropped it: after "How much storage is left on this phone" the
  bubble said Done and nothing else. The bubble shows it now and "Speak replies" speaks it
  (`TaskUpdated.closing`), but not over an answer the model has just given with `say`.
- **Rows had no names**, and a Dry-run marked "Modes" for "Display & touch": "Notes for phases 5 to
  7".
- **A question about a tap by its place said only numbers**, "click 129 308 left". It now adds what
  the list has at that place (`WireGate.ask`).
- **A tap you allowed was refused when the question covered its spot**, and asked again without end.
  The question's box is cut out of every picture, so the brain, which compares the spot with its
  newest picture before it sends a tap, saw it "changed". Its check is as it was; a yes now goes
  out behind the first picture from after the question (`Session.confirm`, `AFTER_QUESTION_MS`).
  Version 0.2 has the fault too. Steps by number (`press #N`) never had it.

The review of these changes and the device tests found more, before anything was committed. Each is
fixed; the second was in 0.2 too:

- A row without a name was compared without its digits, so a "yes" to the row "8:30 AM" could have
  pressed the row "9:00 AM". A step now reaches only the very row that was asked about
  (`SessionTest.aRowIsCalledByTheWordsInIt`).
- The app kept its last 16 pictures and 8 lists, fewer than go out while a question waits its 10 s,
  so a step allowed late was refused. It keeps 128 and 64 (`SessionTest.aStepStaysGoodWhileTheScreenTicks`).
- "Nothing moved" was also said of a scroll down and back up in one turn. Only a turn with one
  scroll is judged now.
- A Dry-run counted a step the app had refused, so it could end before anything was marked, and it
  told two steps apart by their numbers, which change.
- The text of the `done` line took the place of an answer the model had just given
  (`OverlayTest.theLastWordsDoNotReplaceTheAnswer`), and two notes the brain writes for itself
  ("answered", "verified complete by …") were shown as if the model had said them.
- A window that closed and came back with the same number, such as the notification shade, got no
  moment to draw itself.
- "Last task" had the `done` line twice.

## Test emulator

`./emulator.sh` starts the `freefall_test` AVD headless on port 5584, detached, and returns once
`sys.boot_completed` is 1. It does nothing if `emulator-5584` is already up. Address it only as
`emulator-5584` (`ANDROID_SERIAL=emulator-5584` or `adb -s emulator-5584`).

## Brain checks

`./brain-checks.sh` runs the three commands under "The brain checks" in `PLAN.md` (about 13 minutes)
and prints their totals. `./brain-checks.sh run <command>` runs one command the same way, from the
repo root, for a quick look at part of a suite:

```bash
./brain-checks.sh run .venv/bin/python -m pytest -p no:cacheprovider tests/test_keys.py
./brain-checks.sh run cargo test --locked --manifest-path clients/Cargo.toml -p freefall-lines
```

Always go through the script. Run bare, upstream's tests leave `~/.freefall/acting.lock` in the real
home folder and start the `claude`, `codex` and `agy` command-line programs they find, to ask whether
they are signed in. The script gives them an empty environment, a throw-away home and a short `PATH`,
so neither happens. Do not add `-q` to pytest: upstream's settings already pass it, and a second one
hides the totals line.

## Where this machine differs from PLAN.md

- **Signing key.** The release build signs with `~/.config/.android/debug.keystore`, not
  `~/.android/debug.keystore`: `XDG_CONFIG_HOME` is set here, and the Android Gradle plugin then keeps
  its files under it. Certificate SHA-256
  `2566eb9b5e08d143d997a894f9b966cf1133d7eb6873e9d2444e968e01368a24`. Neither file is created,
  changed or copied by this project.
- **AVD folder.** For the same reason `avdmanager` writes new AVDs to `~/.config/.android/avd`, while
  the emulator reads `~/.android/avd`. `freefall_test` lives in the second, and `emulator.sh` sets
  `ANDROID_AVD_HOME` to it. Every other AVD in either folder belongs to another project.
- **Brain checks** go through `./brain-checks.sh`, not the bare commands (see above).

## Upstream baseline

Upstream commit `67d3757`, Linux, `.venv` on Python 3.12.13, cargo 1.93.1, run 20 Dec 2026 at the repo root:

| Command | Passed | Failed | Skipped / ignored |
|---|---|---|---|
| `.venv/bin/python -m pytest -p no:cacheprovider` | 5207 | 0 | 49 skipped |
| `FREEFALL_PYTHON=... cargo test --locked ... -p freefall-protocol -p freefall-client-core -p freefall-gate -p freefall-pycompat -p freefall-lines` | 188 | 0 | 1 ignored |
| `cargo test --locked --release ... -p freefall-gate --test backtracking` | 2 | 0 | 0 |

The 49 pytest skips are all platform or tree conditions: Windows-only (tests and installer, PowerShell,
cmd.exe, file sharing), macOS-only (`hdiutil`, `say`/`afconvert`, Freefall.app), files not in this
tree (translated docs, `docs/PROTOCOL.md`, migration script, rendered copy), `shellcheck` not
installed, and one argv-locale case. The ignored cargo test is
`every_deny_pattern_stays_linear_on_adversarial_repeats`, which runs only with `--release` and
passes in the third command. Later phases must add no failures.

`./brain-checks.sh` gives the same numbers. With the Android platform tests of phase 1 the Python
suite stands at 5221 passed, 49 skipped; the two cargo lines are unchanged. Phase 2 adds the 6
tests of `tests/test_android_brain.py`, which run `android_brain.py` on the PC, and phase 3 a
seventh (speech-to-text is off): 5228 passed, 49 skipped. Phase 7 adds an eighth (the keys in the
brain's environment) and its review a ninth (the safety checker): 5230 passed, 49 skipped, and the
two cargo lines as in the table.

Two tests measure wall-clock time: that release test and its Python twin,
`tests/test_gate_backtracking.py`. Each failed once here while other programs kept the machine busy
(`half cap to cap 0.95 -> 3.33 ms`; at a load average of 26, `x 40 to x 80 1.56 -> 6.26 ms`) and
passed when repeated on its own. So when one of them is the only failure, the script gives it one
more try and says so in its summary. A failure on both tries is a real one.

## Device facts

### Embedded brain (phase 2)

- **Setup.** Chaquopy 17.2.0, Python 3.12, build Python `../../.venv/bin/python`. A `syncBrain` task
  copies `src/freefall` (without `__pycache__`) to `app/build/brain/`, which is the Python source
  directory, so the editable install's `freefall.egg-info` is not packaged. pip installs only
  websockets 15.0.1, httpx 0.29.0 with its dependencies at upstream's pins (anyio 4.16.0, certifi
  2026.11.20, h11 0.16.0, httpcore 1.0.9, idna 3.20, typing-extensions 4.16.0), and Pillow 11.0.0
  from Chaquopy's index (with its chaquopy-libjpeg 1.5.3 and chaquopy-freetype 2.9.1).
- **No `extractPackages`.** Of the data files next to the brain's modules, `model_picks.json`
  (`first_model.py`), `tested_models.json` (`catalog.py`) and `update_keys.json` (`update.py`) are
  reached only from `cli.py`, which the app never imports.
- **`android_brain.py`.** `start(owner_token, overrides_json="{}")` serves on `127.0.0.1`, a free
  port, on its own event-loop thread, and returns the port; `stop()` closes the server, its
  sessions and the pooled HTTP clients. Start and stop again work in the same process (the
  interpreter itself cannot restart). The two are not locked against each other: call them from
  one place.
- **Keyless HTTPS.** `GET https://openrouter.ai/api/v1/auth/key` without a key from the emulator:
  status 401. Name lookup, TLS and the certificate check work. httpx checks against the pinned
  certifi's file; the `cacert.pem` Chaquopy ships serves only Python's default SSL context. The
  test that does this is the only one that sends anything off the machine, so it is skipped unless
  asked for (see "Commands").
- **Pillow 11.** The brain's Python suite with Pillow 11.0.0 in place of 13.0.0: 5221 passed,
  49 skipped, the same as with 13.
- **Merged manifest.** Its only permission was `android.permission.INTERNET`; phase 8 adds
  `android.permission.RECORD_AUDIO`, and no library adds any (checked in phase 9 with `aapt2`). androidx.core adds a
  `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` pair, which it uses on Android 12 and older only; the
  manifest removes it. Two AndroidX components stay: `androidx.startup.InitializationProvider`
  (not exported) and `androidx.profileinstaller.ProfileInstallReceiver` (exported, open only to
  holders of `android.permission.DUMP`, which is the shell).
- **APK sizes** (20 Dec 2026): debug 56,824,389 bytes, release 54,486,407 bytes (both ABIs).

### Native library page alignment (*verify*, phase 2)

`readelf -lW`, `LOAD` segments, release APK: 152 libraries.

| Where | Libraries | Alignment |
|---|---|---|
| `lib/arm64-v8a`, `lib/x86_64` | 9 each (libpython, libchaquopy_java, ssl, crypto, sqlite) | 16 KB |
| `assets/chaquopy/bootstrap-native/<abi>` | 12 each | 16 KB |
| `stdlib-<abi>.imy` | 48 each | 16 KB |
| `requirements-arm64-v8a.imy` | Pillow's 5 modules 16 KB; `libjpeg_chaquopy.so` 64 KB; **`libfreetype.so` 4 KB** | mixed |
| `requirements-x86_64.imy` | Pillow's 5 modules 16 KB; **`libfreetype.so`, `libjpeg_chaquopy.so` 4 KB** | mixed |

`lib/` passes `zipalign -c -P 16`. The one 4 KB library on arm64 is `libfreetype.so`, needed only by
`PIL._imagingft` (`ImageFont`), which the brain does not use (`ImageDraw` loads it lazily). On a
16 KB-page phone, text rendering through Pillow would fail to load; nothing on the brain's path does.
On x86_64 `libjpeg_chaquopy.so` is 4 KB too, and `PIL._imaging` needs it, so the brain would not
start on an emulator image with 16 KB pages; phones are arm64. Wheels were not rebuilt.

### Seeing (phase 4, emulator-5584, Android 16)

Measured on the emulator, except what is marked *source* (read in the Android 16 platform source)
or *not checked* (remembered or reasoned, not tested here). No real phone was used.

**The window list** (`getWindows()`)

- Listed: application windows, the status bar (`com.android.systemui`, type 3, 0,0-1080,136), the
  keyboard (type 2) and overlays that take touches. With the notification shade open, the shade
  is the only window listed.
- Not listed: windows that take no touches (toasts, the gesture handle, this app's own overlay
  with `FLAG_NOT_TOUCHABLE`). Under gesture navigation there is no navigation bar window. A
  touch-modal window of another app removes the windows below it from the list, which is why the
  cover fixture is not touch-modal.
- The list is late while things move. While the cover slid 900 px in 600 ms, its listed bounds and
  the positions of its nodes stayed where the slide began, about half a second behind the
  display. A display screenshot is not late: with one, the old code showed a password in 1 of 14
  trials of opening an app and going home with animations on, and a deliberate break that put the
  display screenshot back showed 2,811 password pixels in one frame of the sliding cover. With
  window pictures, 24 such trials showed none, and neither did the sliding cover in either scope.
- A window's listed bounds are where it takes touches, not where it is. The keyboard is listed as
  0,1517-1080,2400; its picture is 1080x2264 and belongs at y=136. A window's own corner on screen
  is its root node's `boundsInScreen` moved back by the root's `boundsInWindow` corner.
- A window that slides its content up for the keyboard (`adjustPan`) reports its root 658 px
  higher, in screen and in window coordinates, and its surface stays where it was.

**Window pictures** (`takeScreenshotOfWindow`)

- A picture holds that window's own pixels and nothing else, with transparency: the status bar and
  the launcher are mostly transparent. It works on another app's window and never contains this
  app's overlay (*verify* item of the plan).
- `FLAG_SECURE` (*verify*): refused with `ERROR_TAKE_SCREENSHOT_SECURE_WINDOW` (6), also for a
  secure floating window over another app. The frame is black over it, and the app below shows
  around it. No secure pixels showed.
- A floating window's picture includes its shadow margin: 648x868 for a 480x700 window, 84 px on
  every side.
- A window in the middle of an open or close animation is reported at another size than its own
  (824x1828 for a 1080x2400 window) while its picture is full size. Such a picture is not placed.
- Rate limit (333 ms in the platform, *source*), per display and per window, not per service. Two
  display screenshots failed with `ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT` (3) at 0, 200 and
  300 ms apart and succeeded at 340 and 400 ms. One window asked twice at the same moment fails
  the second time; two different windows at the same moment both succeed. `Screen` begins a look
  only when 350 ms have passed since it last asked for any screenshot.
- The answer is sometimes lost. Logcat then shows `E ScreenCapture: ScreenCaptureListenerWrapper
  consumer not alive.`, and the callback gets nothing until the platform's own 5 s timeout
  reports an internal error (1). Cause (*source*, `AccessibilityInteractionClient
  .takeScreenshotOfWindow` and `ScreenCapture.ScreenCaptureListener`; the native side *not
  checked*): the platform keeps the listener for the answer in a local variable only, so a
  garbage collection in this process while the answer is on its way drops it. `grab()` used to
  allocate a frame-sized bitmap between two requests, and a test that needs quick frames
  (`rule4_aBusyMainThreadDoesNotLeaveOldMasks`) lost 2 to 5 answers in a run. Since the review of
  phase 5 it asks for every picture before it allocates anything large. Answers are still lost,
  none to four in a run of the whole suite, most of them in tests that decode every frame between
  two grabs. A lost answer costs the rest of its look and a second look; it never gives a frame
  with a window missing.
- The picture is made by the UI thread of the app that owns the window (*source*) and reaches this
  app on a background thread: frames still came while this app's main thread was blocked.

**Trees**

- The service keeps the nodes it has handed out and repairs them from events, and events about
  changed content come 100 ms and more after the change (*source*). A tree read from that cache
  put the mask where the password field had been: about 7,700 password pixels in a frame when
  `clearCache()` was taken out. So `readWindows()` empties the cache, a window's root is always
  fetched fresh (*source*), and children are fetched with `FLAG_PREFETCH_UNINTERRUPTIBLE`; without
  that flag a batch of descendants arrives later and can be stale by then.
- **Two readers at once** (review of phase 13; *source*, the Android 16 sources, and measured).
  While a fetch of ours for a node waits in the app's queue and another reader's fetch brings the
  same node in its batch, the app answers ours out of that batch, as one node
  (`AccessibilityInteractionController.getSatisfiedRequestInPrefetch`, `:1199-1240`). A fetch
  with `FLAG_PREFETCH_UNINTERRUPTIBLE` takes only a list
  (`AccessibilityInteractionClient.java:677-711`), so `getChild` gives null for a node that is
  there. The other reader can be another accessibility service or a second thread of this app,
  and this app has several that can read at the same moment: the frame loop's look, a step's own
  look at its element, a Background step's walk to its node, and, while a mark is up, the
  overlay's check for password fields under it every 250 ms (`recheck()`). `readTree` then threw
  "a node went away while it was read", and a step that named an element was answered
  `stale_target`: 12 times in 150 runs of `OverlayTest.allowLetsTheBrainsStepAct`, each in a
  fresh process. The walk in `Acting.kt` left such a child out without a word. `child(n, i)` in
  `Seeing.kt`, which both use now,
  asks once more without a batch (`getChild(i, 0)`): that fetch takes the one node, from the app
  or from what the other reader's batch put in the cache after this look emptied it, so it is no
  older than the look. A node that is gone is null both times. 0 of 150 after;
  `SeeingTest.twoReadersAtOnceEachGetTheWholeTree` reads one tree from two threads 200 times.
- A node's bounds follow its view at once (`translationY` moves them). The pixels are what the app
  drew last, a display frame or more behind. That is what the wait in step 4 of "How a frame is
  made" is for. With the wait removed, the two movement tests showed no password pixel in three
  runs on this emulator, so the wait is tested directly, not by its effect
  (`rule4_aPictureIsTakenOnlyAfterTheScreenHadTimeToDraw`).
- Two reads that agree do not show that nothing moved between them. In one run of the suite, a
  frame of `rule4_aMovingPasswordFieldNeverShows` had 7,687 password pixels: the field jumped
  right after the first read, the app's picture was taken, the answer for the next window was
  lost and asked for again 500 ms later, and at the second read, 600 ms after the first, the
  field was back at rest. So a look has a time limit (step 7 of "How a frame is made") and no
  longer waits for a lost answer. `rule4_aSlowLookDoesNotShowAFieldThatLeftAndCameBack` makes the
  same happen on purpose, by a late picture and by a slow read; without the limit it shows 7,671
  password pixels.
- A field that shows its password (`transformationMethod = null`) has `isPassword` false and
  keeps its password input type. Both are checked.
- A read of one of this app's own windows from a thread that is not the main thread is passed to
  the main thread, and the caller waits up to 5 s (*source*).
- Sizes: the fixture has 8 nodes, the first Settings screen 143 (5 and 73 without
  `flagIncludeNotImportantViews`).

**What a frame costs**

- 131-140 ms on the fixture and 150-172 ms on Settings (one grab of twelve there took 271 ms), in
  either scope, once the spacing wait before the look is over: 100 ms of settling, one picture
  per window (16-23 ms for a full-screen window, 2-3 ms for the status bar) and two tree reads.
  A grab that loses a screenshot answer waits out its look (400 ms) and takes a second one:
  about 600 ms (*not measured*, the sum of its parts).
- JPEG at 576x1280, quality 70: fixture 11.3 KB (This app) and 11.8 KB (Whole phone); Settings
  49.2 KB and 49.3 KB.

**This app's own overlay** (*verify*)

- A `TYPE_ACCESSIBILITY_OVERLAY` window that takes touches is listed (type 4, this app's package).
  Asked for at y, it lands 136 px lower, below the status bar; tests use the listed bounds.
- One with `FLAG_NOT_TOUCHABLE` is on the display and not in the list. It is in no frame.

**Known limits**

- Whole phone frames show listed windows only (see "How a frame is made"). A toast is not seen;
  with the notification shade open only the shade is.
- A password field is known by `isPassword` or by its input type. Not caught: a field with the
  "visible password" input type, which apps also give to ordinary fields; and a field without an
  input type (Compose, a web page) once the app shows its text. *Not checked*: web pages, whose
  tree may lag their pixels by more than the wait; the old view `Animation`s, which move
  pixels without moving the node; and other effects that only draw, such as the stretch of a
  list pulled past its end (Android 12 and later), which would do the same: a strip of a
  password field could then lie outside its black mask for as long as the effect lasts.
- An app that takes longer than the wait (100 ms) to draw its next screen can show, for one frame,
  a field that its tree no longer has.
- A password field that leaves its place and is back within one look (110 to 250 ms as a rule, at
  most 400 ms) is found at rest by both reads and can be in the frame under no mask. Seen only
  with looks made slow, before the limit existed. Closing it would take one more condition: no
  frame when a window sent a change event between the two reads.
- Since the capture fix a look may take up to `Tuning.LOOK_MAX_PLAIN_MS` (2500 ms) while no
  password field is on screen at either read. A password field that comes and goes again between
  those two reads, in a window that was there at both, can then be in the frame under no mask.
  Not seen. It takes a look that slow, so a phone as fast as the emulator is as before; the same
  condition would close it.
- A phone on which a look of a screen with a password field often takes longer than
  `Tuning.LOOK_MAX_MS` (400 ms) sends few frames of such a screen or none, and one on which any
  look takes longer than `Tuning.LOOK_MAX_PLAIN_MS` sends none at all. A task then says so, with
  the look's times. No real phone was measured.
- One window whose tree cannot be read stops every frame, in Whole phone scope too.
- Frames stop while a window or a password field moves, and for a second when a window is shown at
  another size than its own (an animation, magnification); after that it is black.
- In This app scope the element table lists the target's elements also where another app's window
  covers them; the frame is black there. Upstream's clients do the same. The Whole phone table
  leaves covered ones out.
- `dialog` is never set in the element table.

### Acting (phase 5, emulator-5584, Android 16)

- **Input connection with the keyboard hidden.** It exists: typing went through `commitText`
  (`ax-insert`) while `mInputShown` was false.
- **Real touch versus a dispatched gesture.** *Not verified.* `adb shell input tap/swipe` does not
  cancel a gesture (96 strokes completed). Emulator console touch events show up in `getevent` but
  press nothing. So no real touch could be made here, and the `onCancelled` path is untested on a
  device. Do not try them: Gboard takes them for a stylus and then shows its stylus toolbar and
  tutorial instead of the keyboard, which breaks the keyboard tests in `SeeingTest`. Clearing
  Gboard's data (`pm clear com.google.android.inputmethod.latin`) and rebooting the emulator put it
  right. Settled in phase 11's review with a uinput touchscreen, which makes real touches from a
  test: on Android 16 a real touch does not cancel a dispatched gesture for the service at all
  ("A finger held down", below), so the `onCancelled` path can only run on Android 15 and older.
- **Starting an activity from the service in the background.** It works: `open "fixture"` from the
  home screen brought it to the front.
- **Back with the keyboard up.** It only hides the keyboard; the screen stays. That holds once the
  keyboard's window is shown: the keyboard takes Back at the end of
  `InputMethodService.showWindow()` (*source*), and a Back pressed before that goes to the app
  and leaves the screen (seen once in a run of the suite). `mInputShown=true` in
  `dumpsys input_method` is there from the moment showing was asked for, so a test waits for the
  keyboard's window in the window list as well.
- **Home.** `input keyevent KEYCODE_HOME` returns before the home screen is in front; a test that
  goes home waits for the window list to show it.
- **The service switched off and on.** The system makes a new `FreefallService` in the same
  process. Python and the brain stay (Chaquopy cannot start Python twice), and the next task
  gets a new session.
- **The lock screen.** The AVD's lock screen is disabled. `rule11_lockedGivesNoFrameAndNoAction`
  switches it on, locks the phone, and switches it off again in a `finally`. What it found about
  frames there is under "Breaks (phase 5)".
- **Scroll swipe.** A 400 px scroll (screen pixels) moved the list 429 px.
- `SeeingTest.rule4_aBusyMainThreadDoesNotLeaveOldMasks` (phase 4) sometimes failed after
  `ActingTest` in the same run ("frames come while the main thread is busy (scope null)"). It
  needs a Whole phone frame to finish in the field's 550 ms rest. The cause was not memory, as
  this note first said: screenshot answers were lost (see "Window pictures" above), and each lost
  answer made a grab half a second longer. With that fixed in `Seeing.kt` it passed in every run
  since.
- An exiting window's tree can briefly fail to read ("a node went away"); the next frame is fine.
  Until the review of phase 13 a second reader gave the same message for a node that was there
  ("Seeing", "Trees", two readers at once).

### Overlay and control (phase 6, emulator-5584, Android 16)

- **No overlay permission.** The service adds `TYPE_ACCESSIBILITY_OVERLAY` windows with
  `Settings.canDrawOverlays` false (*verify*, `theBubbleShowsWithoutTheOverlayPermission`).
- **Own overlays in the display screenshot.** They are there: Stop's red read back as `ffd93025`
  from `takeScreenshot` (*verify*). In frames they are black.
- **Marks.** On the display, in no frame of either scope (*verify*).
- **Volume keys reach `onKeyEvent`; injected keys do not** (*verify*). With the service on
  (`canRequestFilterKeyEvents`, `flagRequestFilterKeyEvents`), a key pressed on a hardware
  keyboard is handed to `onKeyEvent` before the system acts on it. A key injected with
  `input keyevent` skips accessibility key filters by design, so it proves nothing either way: an
  earlier negative finding here came from injected keys (a console
  `event send EV_KEY:KEY_VOLUMEDOWN` did not arrive either; that was not looked into). Tests get
  real keys from a virtual keyboard: `/system/bin/uinput -`, started through
  `UiAutomation.executeShellCommandRw` (`Keys` in `OverlayTest`). In
  `volumeDownTwiceOnARealKeyStops` two presses stop a running task and the system still shows its
  volume panel; without `flagRequestFilterKeyEvents` that test fails. A phone's own keys were not
  tried: no phone was attached.
- **The keyboard for an overlay.** `showSoftInput` before the window has the focus is ignored
  ("not served"). Asked for when the box's window gets the focus (by `showSoftInput` or by the
  insets controller's `show(ime())`), it comes up as a rule, but in about one full run of two the
  system dropped the request (`onFailed at PHASE_SERVER_UPDATE_CLIENT_VISIBILITY`, right after the
  fixture had come to the front). The window still counted the keyboard as asked for, so a later
  tap on the field was dropped too (`onCancelled at PHASE_CLIENT_REPORT_REQUESTED_VISIBLE_TYPES`)
  and no keyboard came at all. The box now checks every 500 ms, up to four tries, and while no
  keyboard window is listed it hides the keyboard and asks again.
- **UiAutomation.** `getInstrumentation().uiAutomation` without
  `FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES` switches this app's service off; tests use
  `Device.automation`.
- **Where an overlay lands.** At its params plus the display cutout's inset: (0, 136) upright and
  (136, 0) turned left (rotation 90) on this emulator; the status bar (74 px high when turned) adds
  nothing. `insets()` in `Overlay.kt` (status bars and cutout: (0, 136) and (136, 74)) is at least
  that, and stands in until a window is measured. With `FLAG_LAYOUT_NO_LIMITS` the system does not
  keep a window on the display: `place()` does. *Source* (review of phase 13): `WindowLayout.java:108-163`
  in the Android 16 sources lays a window without `FLAG_LAYOUT_IN_SCREEN` and
  `FLAG_LAYOUT_INSET_DECOR` out in what the display cutout leaves of the screen, and the system
  bars take nothing from that. So a window asked at y 0 is on the status bar wherever the bar is
  higher than the cutout (turned: all 74 px of it); `underBar()` is that difference, and the task
  box opens that much lower.
- **A turn of the display.** The service hears of it in `onConfigurationChanged`, when
  `maximumWindowMetrics` already has the turned display. The system first lays our windows out
  with their old params on the new display and tells each view its place; `refit()` then moves
  them. That first report can reach a view after the move's own answer: the view then says it is
  at the old params' place (`getLocationOnScreen` gave the bubble at 900, 1105 when its params
  were 1948, 497), while the system's window list (`AccessibilityService.getWindows()`) has it at
  the new place, and this lasts until the window is laid out again. On the test emulator it showed in 7 of 17 runs of the turn test. `exact()` does
  not believe such a place, and `rule7_stopStaysOnScreenWhenTheDisplayTurns` also asks the
  system's window list.
- **Back in an overlay window.** A window added by the service gets Back only through
  `findOnBackInvokedDispatcher().registerOnBackInvokedCallback`, with
  `android:enableOnBackInvokedCallback="true"` on the application (`backClosesTheBox`). Run on
  Android 16 only.
- **A result for a cancelled caller.** `withContext(NonCancellable + Dispatchers.Main) { … }` loses
  its result when the caller was cancelled meanwhile; `withContext(NonCancellable) {
  withContext(Dispatchers.Main) { … } }` returns it
  (`stopIsGivenBackWhenATaskIsCancelledAsItStarts`).

### App shell (phase 7, emulator-5584, Android 16)

- **The app's window covers the display.** `MainActivity` (edge to edge, the default for target
  SDK 35+) is listed at (0, 0, 1080, 2400), under the status bar's window. A Whole phone frame
  then has nothing to show and none is made; with the keyboard up still none, as the app's window
  covers the keyboard's area too. `Window.setLayout` on the activity makes its window smaller
  (the test's stand-in for split screen), and then frames go out with the app and keyboard black.
- **A key file that does not open** (40 random bytes) gives `AEADBadTagException` from
  `Cipher.doFinal`; it is logged by class name only (`aMissingKeyIsShownInTheBubble`).
- **The missing-key error** comes from the brain at the task's text (`session.start` checks the
  planner's key before any request) as `error` `missing_key`, then `done`; no request is made.
- **Overlay layout.** In a wrap-content vertical `LinearLayout`, a child measured to fill the room
  left nothing for the button row after it: the row was laid out 0 high and its taps went nowhere.
  The question gives the row its measured height outright and the scroller the weight.
- **Back on a focusable overlay** reaches its `OnBackInvokedCallback` (the question, as the task
  box in phase 6), sent with `input keyevent KEYCODE_BACK`.
- **A tap on a new activity too early** is dropped: "Not sending touch gesture to …
  ActivityRecordInputSink … NO_INPUT_CHANNEL", though the activity was already RESUMED. The test
  waits for `hasWindowFocus()` before `input tap`.
- **logcat outlives the app.** A failing test's message goes to logcat (`TestRunner`) and stays
  there after the app is uninstalled: one break run's `assertNull(key)` printed the made-up key,
  and the next full runs found it. The tests' messages now never hold the key, and the logcat
  check looks for this run's key (a random part), not for the shared marker.
- **Status-bar icons.** With `Theme.Material3.DayNight` on a plain `Activity` the status bar's
  icons stay white on the light page. `MainActivity` asks for dark ones
  (`APPEARANCE_LIGHT_STATUS_BARS`) when the phone is not in night mode.
  `Window.getInsetsController()` throws a `NullPointerException` before the window has its
  decor view, so the call comes after the page is set. Made before it, the app died at start:
  the review's own slip, found by hand on the release build before any test was run on it.
- **Chaquopy's exception text.** `PyException.message` is "`<Python class>: <text>`"
  ("ValueError: This provider has no default model. …"). `startedBrain()` shows what follows
  the first ": ".
- **A second `MainActivity`.** Started by hand with another intent than the launcher's
  (`am start -n …`), the task holds two instances of it. The app itself starts it one way only.
- **By hand on the release build** (airplane mode, no key saved, so nothing left the emulator):
  the first-run page, and no bubble before Agree; the note under Models when Vercel AI Gateway
  is picked; the task box with Dry-run ticked; the consent question naming OpenRouter alone,
  with Stop showing beside it; after Allow, "No key for OpenRouter. Paste it in Settings >
  Models." in the bubble; Drive from the box without the switch refused with the Drive
  sentence; the settings kept across `adb install -r`.

### Voice (phase 8, emulator-5584, Android 16)

Tried once with the real recogniser, from a temporary test (not kept) in the app's process,
airplane mode on, `RECORD_AUDIO` granted, the fixture in front, through the overlay's own
`listen()` and `AndroidRecogniser`:

- **`isOnDeviceRecognitionAvailable`** is true (Google's `AiAiSpeechRecognitionService`, "SODA").
- **`checkRecognitionSupport`** answers at once: installed `[en-US]`, pending `[]`, online `[]`,
  and 30 more languages supported on the device but not installed (de-DE, fr-FR, ja-JP, …).
  Nothing was downloaded.
- **`startListening` from the overlay with another app in front** is not refused: the service logs
  `onStartListening … callingApp: freefall.android, locale: en-US`, "Offline recognizer - start
  listening" and `onMicrophoneOpened`. With `-no-audio` it hears silence; about 5 s later it ends
  with "NO_SPEECH_DETECTED" and the app gets `onError(7)` (no match), shown as "Nothing heard.".
  No error 9 (refusal), no 12 or 13 (language). The fallback activity was not built.
- **The process's capability** while listening in that test was `curCapability=LCMNFUAT`
  (`procState 4`), but the test's own instrumentation runs in the same process, so it says
  nothing about the app alone.
- **By hand on the release build** (airplane mode, no instrumentation): the permission dialog
  offers "While using the app", "Only this time", "Don't allow"; "While using the app" was
  chosen. With only the accessibility service bound and the fixture in front for a minute,
  `dumpsys activity processes freefall.android` gives `curProcState=5` and
  `curCapability=LCMNFUAT` (M is the microphone): a bound accessibility service counts as in
  use. A held touch (3 s) on the bubble showed `Listening` and the system's green microphone
  indicator; letting go gave `onStopListening`, then `onError(7)` and "Nothing heard." in the
  bubble. The real phone's microphone is still *not verified*.
- **Text-to-speech.** The emulator's Google engine (`com.google.android.tts`) has an installed
  en-US voice that needs no network: "Speak replies" stayed on when turned on in airplane mode,
  though the engine's default voice is a `-server` one. No line was spoken by hand.
- **A screen-off broadcast** reaches a receiver registered `RECEIVER_NOT_EXPORTED` (the rule-11 test
  sees listening cancelled, and fails when the receiver does nothing).
- **`pm revoke … RECORD_AUDIO`** kills the app's process (the test's too); `pm grant` does not.
- **The review, by hand on the release build** (airplane mode, no instrumentation):
  - The first-run page has its Voice part above Agree. The Voice section starts with "The
    microphone is not allowed, so holding the bubble does nothing." and the button.
  - "Allow the microphone", then "Don't allow": the line gains "If the button below brings no
    question from Android, allow the microphone in Android's settings: Apps, Freefall,
    Permissions.". Android asked a second time; after the second "Don't allow" a third press
    brought no question at all (the focus stayed on Freefall's screen) and the line stayed.
  - After `pm grant` (as allowing it in Android's settings does) and coming back to the screen:
    "The microphone is allowed." and no button.
  - A 3 s touch on the bubble over the fixture: `Listening`; the recogniser's
    `onStartListening` came about 0.4 s after the touch began and `onStopListening` at the
    let-go; 10 ms later `onError(7)`, and the bubble said "Idle / Nothing heard." within a second.
  - A 0.6 s touch (let go 0.2 s after listening began) ended the same way, with error 7 and
    "Nothing heard.", not with another error.

### A real model (capture fix, emulator-5584, Android 16)

By hand through the bubble, with DeepSeek (the brain's default model for it, `deepseek-flash`)
and a key the user gave for this test; the key was taken off the emulator afterwards. These were
the first runs with a real model: every task before ran with a scripted one.

- **Consent** names DeepSeek alone.
- **Dry-run**, Whole phone, the fixture in front: the first answer came after about 1 s, the
  marks were where the model's lines pointed, the task ended Done and the fixture was unchanged.
  Two marks were not drawn: one whose label would have lain on the password field, one because
  the screen could not be read at that instant. A mark stays 1.2 s (`INK_TTL_MS`).
- **Guide**, Whole phone, the main page of Settings, "Where do I change the wallpaper": a `say`
  and `point 218 1190 "Wallpaper & style"`, answered `overlay`. The labelled dot lay on that row
  and was gone about 6 s later (`GUIDE_MARK_MS`). Done in about 2 s.
- **Background**, This app, the fixture: the model typed "Jev" and pressed Search, and "Results
  for Jev" came. Then it went on: one run ended "Stopped after 6 turns without finishing" (the
  brain's turn limit), one with a `confirm.request` for `press return` that was left unanswered
  (answered no after 10 s; the task ended `stopped`).
- **Drive**, Whole phone, from the home screen, "Open Settings and turn on dark mode": done in
  about 27 s, and `cmd uimode night` went from `no` to `yes`. The model tapped the switch three
  times.
- **Stop**, about 7 s into the same Drive task: `open "Settings"` and two taps had run. Then the
  nack (`scope: "escape"`), the label Paused and the task `stopped`; no command came after it
  and night mode stayed off.
- **A task given over the app's own screen.** Phase 7 APK: "Error: No screen frame yet: Freefall
  needs Screen Recording to act." after a few seconds. With the fix: the own-screen sentence
  within 2 s, and no message to the brain.
- Looks took 110 to 216 ms.
- The key was in no logcat line and, in plain, in no file of the app's data directory.

**From the real phone** (told by the user, not seen here): Google Play stopped the install of
the APK file at first ("app not downloaded"); Android warned "access to this permission can put your
financial info at risk"; the first task got the answer quoted under "The capture fix", in the
bubble, so the service was on.

### Hand-over (phase 9, emulator-5584, Android 16)

**What the brain leaves on disk.** The brain's home is the app's files folder, so its
`~/.freefall` is `files/.freefall` in the app's data directory. Read in `src/freefall`, the brain
can write there: session logs (`runs/*.jsonl`, with typed text, only when `log_sessions` is on,
which it is not by default), the acting lock (`acting.lock`, empty), per-app notes
(`app-notes.json`, written only by the `freefall notes` command, which the app never runs; the
brain only reads them), the model catalogue (`catalog/`, only from `cli.py`), downloaded speech
models (`models/`, only with local speech-to-text, which `android_brain.start` turns off) and the
MCP control file (`control-*.json`, only from `freefall.server.serve`, which the app does not use:
`android_brain` opens no control socket), and `chatgpt-workdir/` (only for the `chatgpt:`
provider, which the app does not offer). The task list (`TaskStore`) of a served session is
in memory. The brain also reads a config file (`~/.config/freefall/config.toml`, or
`freefall.toml` in its working folder) and `FREEFALL_*` variables. The app writes no such file.
The only variables it sets, in its own process and for as long as the brain runs, are the user's
API keys (`…_API_KEY`) and `FREEFALL_APP_KEYS`, which names them; none of them is a setting. So
`log_sessions` keeps its default, off, and `android_brain.py` overrides nothing but `stt`.

`AppShellTest.theBrainKeepsNoScreenOrTextOnDisk` runs a scripted Background task end to end with
the app's own configuration (no `data_dir`), stops the brain, then walks the whole data directory
from inside the app's process. It fails if a file written since the task began holds a JPEG or
PNG signature (raw or base64), the task's text or the typed text, and it logs every file written
since the task began, path and size, with the tag `Freefall`. It makes a test of PLAN.md's
`run-as` look, and it runs on the release build too (the look by hand is below). Run alone (debug
build) it listed:

```
/data/user/0/freefall.android/shared_prefs/settings.xml 146 bytes
/data/user/0/freefall.android/files/.freefall/acting.lock 0 bytes
```

In the full suite, release and debug, it listed `settings.xml` (146 bytes) alone: `acting.lock`
was already there from an earlier test and its time did not change. `settings.xml` is the app's
own preferences (its choices and the remembered consent); `acting.lock` is the brain's empty lock
file for Background and Drive. Nothing was switched off: nothing that records screens
or text is on. As a check of the check, `log_sessions` turned on in the test's configuration
made it fail on `files/.freefall/runs/s_….jsonl` (876 bytes); the test was then put back.

**The same look by hand, with `run-as`** (the review of phase 9, as `PLAN.md` asks: the debug
build, airplane mode on). A Dry-run task typed in the box over the fixture, with no key saved:
the consent question named "OpenRouter (Anthropic model)", three looks were taken after Allow,
and the brain answered "No key for OpenRouter. Paste it in Settings > Models." Then
`adb shell run-as freefall.android` listed the data directory: 56 files. 53 are Chaquopy's
unpacked Python runtime under `files/chaquopy/`, all from the APK (its bootstrap and standard
library, native libraries, the certificate bundle, parts of the installed packages, and the
brain's three JSON data files). The other three are `files/profileInstalled` (24 bytes, androidx's
marker), `shared_prefs/chaquopy.xml` (2157 bytes, Chaquopy's list of what it unpacked) and
`shared_prefs/settings.xml` (256 bytes: the first-start answer and the remembered consent name).
`cache/`, `code_cache/` and `no_backup/` held no file, and there was no `files/.freefall`
(Dry-run takes no acting lock). No file held the task's made-up word ("Zimbravex") or the
made-up word that stood on the fixture's screen ("Qorvexal"), none began with a JPEG or PNG
signature, and none was newer than `settings.xml`, which is written when the consent answer is
stored, as the task starts.

**The APK** (21 Dec 2026, after `./gradlew clean :app:assembleRelease`; unchanged after both
device runs), read with build-tools 36.1.0:

- `app/build/outputs/apk/release/app-release.apk`, 56,737,973 bytes, SHA-256
  `ad7bc73376530d3c870c336d930f6ad6d37eafec16e430e64ee5149197b1c221`.
- `apksigner verify --print-certs -v`: verifies, scheme v2 only (v1, v3, v3.1, v4 false), one
  signer, RSA 2048, certificate SHA-256
  `2566eb9b5e08d143d997a894f9b966cf1133d7eb6873e9d2444e968e01368a24`: the debug key in
  `~/.config/.android/debug.keystore` (this machine sets `XDG_CONFIG_HOME`), not the one in
  `~/.android/`.
- `aapt2 dump badging`: package `freefall.android`, versionCode 1, versionName 0.1, minSdk 34,
  targetSdk 36, compileSdk 36, native code `arm64-v8a` and `x86_64`, no `application-debuggable`
  line, one accessibility service, implied feature `android.hardware.microphone`.
- Permissions: `android.permission.INTERNET` and `android.permission.RECORD_AUDIO`, nothing else.

**Switching the service on by hand** (the review of phase 9: the release APK installed with
`adb install`, the emulator in airplane mode, every step a tap on the screen). After Agree,
**Open accessibility settings** opened Android's Accessibility page. Freefall stood there under
"Downloaded apps" as "Off / Reads the screen and acts for you while a task you gave runs", not
greyed out. Its page has the switch "Use Freefall"; switching it on brought Android's question
"Allow Freefall to have full control of your device?" (Allow / Deny / Uninstall). After Allow,
`enabled_accessibility_services` held `freefall.android/freefall.android.FreefallService`. Back
in Freefall the line read "Freefall's service is on. To give a task, go to the home screen or the
app you want help with, then tap the Freefall bubble." and the bubble showed "Idle" at the right
edge. So an app installed by `adb` is not held back as a restricted setting on this emulator.
Android's question here did not have the "financial info" warning the user saw on their phone.

### Exact scrolling (phase 10, emulator-5584, Android 16)

Every number below is from the device tests (`verify:` lines, tag `ActingTest` or `OverlayTest`)
or from a probe test run during the phase and deleted afterwards.

- **A part that does not move sends nothing.** A part whose path is one point, or a 0.01 px line
  (the framework rounds points to whole pixels), sent no touch events and was reported done at
  once. With such a part between the move and the lift, the lift came right after the move and
  the list was flung: 400 px asked scrolled 439 and 443 px, 800 px scrolled 807 and 932 px. A
  part that continued after such a part was cancelled by the system at once. A still part made
  as 1 px aside and back works: a 300 ms one took about 240 ms, and scrolls of 100, 200, 400 and
  800 px then moved the list exactly 100, 200, 400 and 800 px.
- **One unbroken touch:** three parts (down 200 px, still 200 ms, right 200 px) read on the
  fixture's pad as `pad: stroke 200 200`, one stroke.
- **The screen going off between two parts** ends the gesture with `bad_command: the screen is
  off or the phone is locked`; the finger is lifted, and the next tap reads `pad: tap`.
- **The list:** a Drive scroll of 400 px moved it 400 px, and it was still at 400 px one second
  later (the check allows N ± 8).
- **The wheel:** the fixture's hours `NumberPicker` is 473 px tall and shows three values, 157 px
  apart. Drive scrolls of 1, 2 and 3 pitches moved it exactly 1, 2 and 3 values, both ways (12 →
  13 → 12 → 14 → 12 → 15 → 12; each read again 0.5 s later), and it was still at 12 one second
  after the last. A tap 157 px below or above
  its centre moved it one value. A positive DY moves it to the value shown below the middle.
- **A scroll longer than the wheel:** −946 px (twice its height) asked at its centre moved it 12 →
  6 in one stroke (the screen has room below).

The phase 10 fix (strokes from the model's point, the move's time following its length, the still
part 200 ms; `ActingTest`, tag `ActingTest`, six runs: one debug, five release, the same numbers
in each unless a range is given):

- **Strokes on the wheel.** +946 px (six values, the finger moving up) at the hours wheel's
  centre: 4 strokes of about 717 ms each (a move of about 517 ms and the 200 ms still part), 1 to
  18 ms between one stroke's end and the next one's start; 12 → 18 in all six runs. −946 px with
  the edge of the scope put 150 px under the wheel (an own rect, so that the scroll needs strokes):
  3 strokes of about 875 ms, 4 to 18 ms apart; 12 → 6 in all six runs. Before the fix +946 px left
  the wheel unchanged. The test allows one value off (the wheel settles between strokes).
- **Strokes on the list.** 2000 px at row 4: 2 strokes of about 902 ms (1021 px moves in 700 ms,
  1.46 px/ms), 1 or 2 ms apart; the list moved exactly 2000 px and was there 1 s later.
- **One long stroke on the list** (review of phase 10, a probe): 1300, 1400 and 1300 px asked at
  row 9: one stroke of about 902 ms each (1321 and 1421 px moves in 700 ms, 1.9 and 2.0 px/ms);
  the list moved exactly 1300, 1400 and 1300 px and was there 1 s later.
- **Rows out of view** (the same probe): the tree read from the fixture's list (y 931 to 1931)
  also held a row at y 2031 to 2131, under the list's end. A Drive scroll of 1200 and of 1500 px
  aimed at that row's centre was one completed stroke each and moved the list 0 px.
- **Almost no room in front.** With the scope's edge 10 px below the point and the finger heading
  down (−300 px, the list at 400): 5 strokes of about 302 ms (the smallest, 41 px each; the room
  ahead is counted in 8 px steps, 8 px here, so each started 33 px above the point), 1 or 2 ms apart; the list moved 100 px. Every stroke ends inside
  the scope and is 41 px long, so it went down within slop + 20 px of the point.
- **A tiny scroll.** 5 px is raised to 20 px: the list moved exactly 20 px (a 41 px stroke in
  100 ms). `scroll … 0 0` is `bad_command`.
- **No stepping wheel.** A 5 px scroll in the hours wheel's lower third and in its upper third: a
  move of 100 to 112 ms, the wheel stayed at 12, no keyboard (the fixture's wheels block focus,
  so their keyboard cannot show anyway). The same with the old fixed 700 ms move: unchanged at
  this emulator's density (slop 21 px: the slop is crossed after about 375 ms, before the 400 ms
  long-press time); at `wm density 560` (slop 28 px, as on denser phones; put back afterwards) the
  wheel stepped 12 → 13, and with the fix it stayed at 12. One pitch at the centre still moves
  exactly one value, and 1, 2 and 3 pitches both ways are still exact; the list still moves
  exactly 20, 400 and 2000 px.
- **A gesture the system never answers** (a test dispatcher that takes it and never calls back):
  Stop during the first part (300 ms) returned after 1400 to 1402 ms (the part's time plus the
  500 ms margin, less the 100 ms already gone, then the lift's 200 ms and its margin); not
  cancelled, the part was still waiting 1300 ms after it began, and Stop then returned after 700
  or 701 ms (the lift). The dispatcher was called twice each time: the part and its lift. Before
  the review of phase 10 the lift was not sent (701 ms, one call).
- **A late answer still lifts the finger** (review of phase 10). A test dispatcher passed each
  gesture on to the system and kept the first part's answer from the finger. Stop 100 ms into a
  300 ms part over the fixture's pad returned after 901 to 903 ms; the system answered
  "completed" for the part and for the lift, and the pad saw the finger come up (`pad: stroke`).
  With the old lift (no answer in time: the finger taken as up) the system answered once, the pad
  never saw the finger come up, and the finger stayed down.
- **A late answer.** In three full release runs with every part's wait bounded (500 ms past its
  time, then 2000 ms twice) one tiny scroll each failed with `bad_command: the system did not finish
  the gesture`. A logged run showed why: the first part was sent while the app's main thread was
  busy, its answer came 4341 ms after it was sent, together with the input-method calls queued on
  that thread. So only the lift's waits are bounded now.
- **Background:** the scroll action on the wheel moved it by one (12 → 13).
- **Stop's height** in the bubble: 126 px. Before the phase 10 fix it was laid out at 103 px, and
  at 0 px under an 8-line error while Stop was held; now 126 px in both cases.
- **Stop's place** (review of phase 10). Under the text, with the bubble at the right edge: (796,
  1438 – 1048, 1564) while idle with the "Spoken tasks" line, 1415 at the top when a task began,
  1438 with the step `scroll 540 1200 0 300`, 1573 with three lines of caption added, 1530 with
  the step `tap 3` and the caption, 1415 without the caption; never sideways. Above the text:
  (796, 1131 – 1048, 1257) in all of these, and (296, 1131 – 548, 1257) in all of them with the
  bubble dragged 500 px left.
- **A window that moves and changes size at once** (review of phase 10). When Stop comes in, the
  bubble's window goes 97 px right and 142 px up, and from 413 × 190 to 316 × 355 px. Android
  slides such a window to its new place when animations are on, as on a phone; a move alone, as
  in a drag, is not animated. Where the system takes touches for the window (`touchableRegion`
  in `dumpsys input`, read every 8 ms or so), with animations on: the new size at the old place
  43 ms after Stop came in, then 17 more places, the last at 327 ms. Touches follow the sliding
  window: a tap on the bubble's text sent up to 80 ms after Stop came in went down on Stop, and
  one on Stop's place reached neither Stop nor the text (it goes to whatever is under the
  bubble: with animations off, a test's swipe sent in such a moment opened the launcher's app
  list); sent 120 ms after, both went where they were aimed. With `setCanPlayMoveAnimation(false)` on the window (`Overlay.params`,
  so on every window of Freefall's) it is one step, 39 to 47 ms after Stop came in and 38 to
  57 ms after it went, with animations on or off; a tap on the text sent in the first 20 ms
  still went down on Stop, and one on Stop's place sent in the first 30 ms still reached
  neither. A drag by a real finger (400 px in 600 ms) is followed about 50 ms behind (33 px),
  with or without the flag. The device tests run with animations off (`animationsDisabled =
  true` in `app/build.gradle.kts`), so they could not see the slide;
  `OverlayTest.rule7_stopComesInAtOnceWithAnimationsOn` turns them on for itself and counts the
  places: 18 without the flag (it failed), 2 with it. Version 1's window also moved and changed
  size at once, whenever its width changed at the right edge, so it must have slid in the same
  way; that was not measured.

### A finger held down (phase 11, emulator-5584, Android 16)

The spike (21 Dec 2026, a probe test on the fixture's board, deleted afterwards; the plan's stop
condition was not met) and the device tests (`verify:` lines, tag `ActingTest`: the last of five
runs in a row and the two whole-suite runs under "The checks"; a range covers every run whose
logcat was kept):

- **Held for a minute.** A finger put down with a continuing part and continued 65,209 ms later
  stayed down the whole time; the board read `over 1,1` throughout. A later continuation moved it
  (`over 2,3`) and the lift dropped it (`in 2,3`): one unbroken touch.
- **A screenshot while held.** `takeScreenshot` took 47 ms; the piece's colour (`ffffa000`) was at
  the cell under it. In the test, a 576 × 1280 frame through the session showed the piece's colour
  at the cell.
- **A real touch** (a uinput tap at 540, 2250) while the finger was held: the app got a cancel
  (`tray`, never `in`). The next continuation was answered "completed" and reached no app; a new
  gesture afterwards worked.
- **A real touch, the review's probe** (21 Dec 2026; a temporary test with a uinput touchscreen
  named "Freefall test touch", deleted afterwards). No touch gave the service `onCancelled`:
  - a tap in the board's window (540, 2250) 500 ms into a plain 2 s stroke from the piece to a
    cell: the stroke was answered "completed" after 2001 ms; the board read `tray` and never
    `in`; a new stroke afterwards worked (`in 3,3`);
  - the same tap 500 ms into a 2 s part of a held finger: "completed" after 2001 ms, `tray`; the
    lift was answered "completed" too and reached no app;
  - a tap in another window (the status bar, 540, 30), between two parts and during a 2 s part:
    the held finger was not disturbed (`over 1,1`, `over 2,3`, `over 3,1`, and `in 3,1` on the
    lift).

  The reason is in Android 16's source (`MotionEventInjector.onMotionEvent`, branch
  `android16-release`): a real event is passed on and, with the flag
  `motionEventInjectorCancelFix`, `cancelAnyPendingInjectedEvents()` is no longer called; without
  the flag (Android 15 and older) it is, and the service gets `onCancelled`. Two devices in one
  window are settled by the input dispatcher ("Canceling pointers for device … in <window>" in
  logcat). So on Android 16 the client is never told about a touch, and the skipped test
  `realTouchCancelsAGestureAndNacks` cannot pass there.
- **The screen off.** Off for 1 s: the touch was cancelled (`tray` after waking), and the tree
  could not be read while off. Off for only a moment (sleep, then wake at once): not cancelled, the
  board still read `over 1,2` when the screen came on; the client's let-go then sent it back
  (`tray`).
- **A still first part** (1 px to a neighbour and back) puts the finger down.
- **Stop while held** returned after 802 to 804 ms (the move back in 600 ms, then the 200 ms
  still lift); the piece went back to the tray.
- **No line for `HELD_MAX_MS`** (3000 ms in the test): let go 3706 or 3707 ms after the last line ended;
  `tray`.
- **The session closed while held:** `tray`.
- **A held finger the system never answers** (a test dispatcher that answers the first two parts
  at once and then never): Stop returned after 1802 ms (bound 2300 ms: the move back's
  600 + 500 ms, the lift's 200 + 500 ms and 500 ms slack), with 5 parts sent (hold, move, move
  back, the still part and its lift).
- **The modes:** Background `bad_command: hold and release need Drive mode`; Guide `bad_command:
  guide mode never acts`; Dry-run planned `hold 499 1412` and touched nothing.

### Keep listening (phase 12, emulator-5584, Android 16)

Temporary probe tests (21 Dec 2026, deleted afterwards) and a run by hand of the release build.
The real recogniser was opened only in airplane mode; it hears silence there (the emulator has no
sound), so every session ended with error 7 (nothing heard). For the screen-timeout probes the
emulator's "stay awake while charging" was set to 0 and the screen timeout to 15 s, and both were
put back afterwards (1, and 2147483647).

- **Sessions back to back.** With the real recogniser each session lasted 5.0 to 5.15 s and the
  next one opened 1 to 4 ms after the last closed (`dumpsys audio`: `rec stop`, then `rec start`
  or `rec update` 2 to 4 ms later, source `VOICE_RECOGNITION`, package `com.google.android.as`).
  In the run by hand, 2 minutes over the fixture: 20 sessions, one `recogniser error 7` line each
  in logcat (tag `Freefall`) and nothing else; no heard text is logged.
- **The screen timeout is not held off.** With the loop's sessions open (fake and real) the screen
  went off 15,022 ms and 14,120 ms after the last wake. With a Background task running as well
  (scripted, waits of 5 s) it went off after 15,019 ms.
- **A task goes on with the screen off.** That task was still Working, with Stop shown, 3 s after
  the screen came back. Rule 11 stops gestures and frames, not the task. (Phase 11's known limit
  said "rule 11 stops everything"; that was not measured, and it does not.)
- **The screen going off** closed the session 34 ms after the system reported it (real
  recogniser); `SCREEN_OFF` came 85 ms after `isInteractive` turned false. No session opened while
  off (3 s and 5 s watched). In the run by hand, `KEYCODE_SLEEP` closed it within 1.1 s of the
  command on the host (adb's own time included) and no session opened in the 14.5 s off.
- **Waking.** With no lock screen, `SCREEN_ON` came and the session reopened in the same
  millisecond; `USER_PRESENT` came 12 ms later. With a lock screen, `KEYCODE_WAKEUP` gave
  `SCREEN_ON` only and no session opened while locked (3 s); after `wm dismiss-keyguard`,
  `USER_PRESENT` came twice (154 and 201 ms) and the first session 991 ms after the dismiss. In
  the run by hand the session reopened 0.6 s after the wake command.
- **A call** (`emu gsm call`, airplane mode off, a fake recogniser): the audio mode went to 1
  (ringtone) and the session closed 1 ms after the mode change; `emu gsm accept` gave mode 2 (in
  call); `emu gsm cancel` gave mode 0 and a session opened 3 ms later.
- **A session opened 4 ms after a cancelled one** gave error 11 (server disconnected) once; the
  loop waited 1 s and the next session opened.
- **Stop with the real loop on:** Paused 100 ms after the tap returned; the loop went on.
- **Turning the switch off** in the app closed the session 0.3 s after the tap command; no
  recording was active afterwards.
- **The steer's wait** (`STEER_WAIT_MS`, 10 s) was set from these numbers: Paused 100 ms after a
  Stop (above), and phase 11's Stop with a finger held, 0.8 s (2.3 s at most, when the system
  never answers). The review of phase 12 measured it on a steer: the stop and the wait together
  took 1 to 3 ms in eleven runs, for a scripted Background task that was in a `wait`, with no
  finger held (`VoiceTest.aSteerWaitsUntilTheTaskHasStopped`).
- **The first sentence said to Freefall** (review of phase 12; `VoiceTest.idleAStopPhraseStartsNoTask`,
  a fake recogniser, the time from the end of its session to the loop's next one, read every
  100 ms): 0.3 to 0.4 s when it is the first use of Python in the process, on a fresh install
  (Python starts, `android_brain` is imported, `is_stop` answers), one run; at most 0.1 s, the
  first reading, once Python runs (eleven runs).
- **Not measurable here:** whether a session start makes a sound, real words, a real call's
  audio, and the battery.

### The look (phase 13, emulator-5584, Android 16)

Temporary probe tests (21 Dec 2026, deleted afterwards), screen recordings (`adb shell
screenrecord`) and screenshots, with the system's animations on for the probes of motion.

- **Material widgets in an overlay window** (*verify* of `PLAN-v2.md` step 1): `MaterialButton`,
  `Chip`, `ChipGroup` and `MaterialSwitch` in `TYPE_ACCESSIBILITY_OVERLAY` windows, through a
  `ContextThemeWrapper` of `Theme.Freefall`, work: they draw in the theme's colours (screenshots)
  and take taps (the device suite taps the chips, Go, Allow, Cancel and Stop). Nothing is drawn
  outside the windows: the buttons have `elevation` 0 and no state-list animator, so no shadow,
  and Material 3's filter chips have none; `OverlayTest.rule5_ownWindowsAreBlackInFramesAndInNoTable`
  now checks Stop's window too.
- **Stop's own window** (8 runs in one process over the fixture, the bubble up at the right edge,
  mid height, the window animation scale at 1; the touchable regions of the app's windows read from
  `dumpsys input`, what the system routes touches by, every 5 to 10 ms). `claimStop` returned in
  1 to 2 ms. Stop's window was listed with an empty region first, and its region came 40 to 71 ms
  after the claim, at [828,1099][1080,1246], 8 dp above the bubble. After the task gave it back,
  the region was gone in 27 to 44 ms. The bubble's region, [530,1267][1080,1405], did not change
  in any of 1475 readings. A first probe of 6 runs without the bubble up gave 44 to 54 ms in and
  29 to 46 ms out. On the first Stop of each probe's process only, one or two readings (about
  15 ms) showed Stop's region at [0,0][252,147], the screen's top left, before its place (Known
  limits (phase 13)).
- **Motion** (screen recordings, frame by frame). Stop comes and goes in one frame. The ring turns
  without a stop while Thinking. The pill's countdown changes every 250 ms. After Stop went, no
  frame changed in the 2 s recorded: nothing moves without end while idle.
- **The fades** (the window's alpha read on each frame). A fade started as the window was added
  was over but for some 50 ms before the window first showed: a new window shows some 100 ms after
  its first draw. Started at the first committed frame (`registerFrameCommitCallback`), the pill
  shows 150 ms of the 180 (11 frames) and the question 166 ms. The task box shows about 40 ms of
  it: the alpha read 0.02 at 69 ms, 0.08 at 221 ms and 0.99 at 241 ms, the main thread being busy
  with the keyboard in between.
- **Touch targets** (`AppShellTest.everyTouchTargetIsAtLeast48dp`, the box, the pill, the question,
  Stop, the bubble and the app's screen): 53 targets looked at, none under 48 dp. It found one
  that was there before the makeover: the box's field was 121 px high (46 dp), since
  `isSingleLine` set after `minHeight` set a smaller least height; the order is now the other way.
- **Contrast**: the table in "The makeover (phase 13)", from
  `AppShellTest.everyTextColourKeepsItsContrast`. It failed with the dark `ink2` taken out of
  `values-night` (2.60 and 2.84).
- **200% text** (`font_scale` 2.0): every window and the app's screen were looked at in
  screenshots. Two things were fixed: "Yes, keep listening" and "No" squeezed "No" to "⋮" (a row of
  buttons now stacks when it does not fit), and "Microphone allowed" ran into "Done" (a gap). The
  bubble's label wraps; Stop keeps its size; the question scrolls and its buttons stay whole.
  At normal size the screenshot of the install showed "Agree" and "Not now" touching: the 8 dp
  between buttons in a row was set while measuring and never resolved to a side. It is resolved
  now (`resolveLayoutDirection`), and the final APK shows the gap.
- **Turned** (`user_rotation` 1): Stop stays above the bubble on screen; the box and the question
  fit; the box's field opens Android's full-screen editor, at normal text size as well (review of
  phase 13; the phase wrote "with 200% text"). Since the review the editor's button reads "GO".
- **A text that fills its parent keeps its last measure** (review of phase 13; *source*,
  `TextView.checkForRelayout()`, `widget/TextView.java:11697-11749` in the Android 16 sources):
  with a width other than `WRAP_CONTENT`, new words that fit the old height ask for no new
  layout. The bubble's title kept the width of the word before, and the window was sized by it:
  "Thinking" in a window sized for "Idle" put most of the drop beyond the screen's edge. The
  label's three lines are `WRAP_CONTENT` now.
- **The task box and the keyboard** (review of phase 13, the final build, in px, upright unless
  said; Gboard, whose key for `IME_ACTION_GO` shows an arrow). At 411 x 914 dp (density 420): the
  box at (74, 168) to (1080, 964), with the Keep listening row to y 1106; the keyboard's own
  background starts at y 1517; with 200% text the box ends at y 1288, with the row at 1430. At
  360 x 800 dp (`wm density 480`): the box at (130, 172) to (1080, 1225), its chips on two rows,
  with the row to y 1387; the keyboard's background starts at y 1491; with 200% text the box ends
  at y 1592, with the row at 1754, both under the keyboard's top. The keyboard is in the same
  place at both text sizes. Turned, the box with the row starts at y 68, where the status bar
  ends at 74, at 411 x 914 dp; at 360 x 800 dp it is at y 0 to 996 of 1080, the most its scrolling
  root takes.
- **Marks over the launcher** (review of phase 13): both are drawn there on the final build. A
  mark under the bubble's label does not show: the marks' layer is added first, so the bubble's
  window is above it.
- **Screenshots of the design review**: 94 pictures (each bubble state, the box, the pill, the
  question, the app's screen; light, dark and 200% text; turned) and the launcher icon, kept with
  the phase's report, not in the repository. The review took them again on its final sources, with
  both marks while they are up: 100 at 411 x 914 dp and 104 at 360 x 800 dp.

### Commands

```bash
export JAVA_HOME=~/.local/share/JetBrains/Toolbox/apps/android-studio/jbr ANDROID_SERIAL=emulator-5584
./gradlew :app:connectedDebugAndroidTest
./gradlew :app:connectedAndroidTest -PtestBuildType=release   # the build that ships
# with the keyless HTTPS test: one GET to openrouter.ai, no key
./gradlew :app:connectedAndroidTest -PtestBuildType=release -Pandroid.testInstrumentationRunnerArguments.network=true
```

The suite is 177 tests (version 0.3; 170 at the review of phase 13): `ActingTest` 53,
`AppShellTest` 29, `EmbeddedBrainTest` 4, `OverlayTest` 31, `SeeingTest` 31, `VoiceTest` 29.
(Gradle's own last line says 179: it counts the two skipped tests twice.) Freefall's accessibility
service must be off before a run. It runs with the system's animations off
(`animationsDisabled = true` in `app/build.gradle.kts`), and a phone has them on: a test of
anything an animation could change turns them on for itself, as
`OverlayTest.rule7_stopComesInAtOnceWithAnimationsOn` does. `:core:test` is 79 tests. A test that needs the microphone permission and does not run in
`VoiceTest` (which grants it in its setup) fakes `Overlay.micAllowed` with its fake recogniser: the
classes run in name order on a fresh install, so `AppShellTest` comes first. Two skip themselves unless asked for: the real-touch test and the keyless HTTPS
test. Run it more than once before trusting it: the failures the review of phase 5 found showed
in one run of five, the one the review of phase 6 found in one run of three. In phase 7,
`SeeingTest.rule4_theKeyboardIsLeftOutWhileAPasswordFieldIsOnScreen` failed in three of
ten full runs, twice of them in a row: the fixture's keyboard did not come up, so the test
never got to a frame. The system's own `ImeTracker` timed out (at
`PHASE_WM_GET_CONTROL_WITH_LEASH` once, at `PHASE_WM_NOTIFY_IME_VISIBILITY_CHANGED_FROM_CLIENT`
twice) on a show asked for under a second after the previous fixture's keyboard was taken away
with its process. The test now taps once more when the keyboard is not up after 10 s; what it
checks in the frame is unchanged. It logs that second tap (`keyboard: not up after the first tap`,
tag `FFTEST`). In the six full runs of the review that could log it (three on debug, three on
release) the second tap was never needed, so how often the keyboard stays down is not known.

`SeeingTest` (about 2 minutes) turns the service on in its setup through the
instrumentation shell and puts both settings back afterwards. Its `measure` test logs what a grab
costs on the fixture and on Settings with the tag `FFTEST`; each test's logcat is kept in
`app/build/outputs/androidTest-results/connected/<build type>/emulator-5584 - 16/`, where this
app's own warnings (a window left black, a refused screenshot) have the tag `Freefall`. One class
or one test: `-Pandroid.testInstrumentationRunnerArguments.class=freefall.android.SeeingTest#measure`.
The connected tasks uninstall the app afterwards. `EmbeddedBrainTest` takes about 1 s on the
emulator once installed; the first build downloads the wheels (about a minute).
