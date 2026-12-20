# Freefall for Android

The Android client. The plan it follows is `PLAN.md`.

## Build

Gradle commands run here, in `clients/android/`, with JetBrains Runtime 21 (the system JDK is too new):

```bash
export JAVA_HOME=~/.local/share/JetBrains/Toolbox/apps/android-studio/jbr
./gradlew :core:test :app:assembleDebug :app:assembleRelease :fixture:assembleDebug
```

`local.properties` (not committed) holds `sdk.dir`. The release APK is
`app/build/outputs/apk/release/app-release.apk`, signed with this machine's debug key.

## `:core` (phase 3)

Plain Kotlin, no Android: the protocol and the session logic. `./gradlew :core:test` runs on the PC
in about 10 s (39 tests). It needs the repo venv (`.venv/bin/python` at the repo root; Gradle passes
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
- Rule tests so far are named `rule1_`, `rule2_`, `rule3_`, `rule6_`, `rule7_` and `rule8_` in
  `SessionTest` and `RealBrainTest`. Rules 4, 5, 9, 10 and 11 get theirs in the device phases (phase 4: `rule3_`, `rule4_`, `rule5_`, `rule10_` in `SeeingTest`).

## Seeing (phase 4)

- `FreefallService.kt`: the accessibility service. It does nothing by itself; `screenshots` counts every screenshot it asks for.
- `Seeing.kt`: `visibleScope` (what the model may see and, in phase 5, touch), `frontTarget`,
  `readTree`, and `Screen(service, target)`, which implements `Capture` and `Accessibility`
  (`target` null is Whole phone scope).
- `Tuning.kt`: every size and timing.
- `:fixture` has a `cover` build type (`freefall.fixture.cover`, label "Cover"): the same activity
  as a floating 480x700 window, another package and uid, for covering the fixture. Extras: `secure`
  (FLAG_SECURE) and `hidden_password` (a password field marked not important for accessibility).
  The connected test tasks install both fixture builds first.

Notes for phases 5 and 6:
- Reach the service as `FreefallService.connected.value` (null until the system has connected it).
- `service.runCaptures { session.captureOnce() }` from one coroutine while a task runs; cancel it
  when the task ends. It calls at once, after events (debounced), and at least once a second, never
  two starts closer than 400 ms. A second concurrent caller gets `IllegalStateException`. Nothing
  else takes screenshots.
- Own widgets (bubble, pill, Stop): set `service.ownRects` (screen pixels) as they appear and move,
  before their windows show; windows of this app's package are cut out anyway.
- `Screen.grab()` null means: no frame this time. The scope is empty (no target window on screen,
  the case to tell the user to open the app), the window list or a tree could not be read, the
  screen changed while it was read, a screenshot timed out, or the platform still said "too soon".
  A target window whose screenshot is refused for another reason (secure) stays black, and the frame
  says so in `windows`.
- `grab()` and `tree()` are called from the session's dispatcher only, never at the same time.
  `tree()` walks the windows the last frame drew. `act()` throws `DeviceError` until phase 5.
- The target: call `service.frontTarget()` when the task is given (the overlay is this app's and
  is skipped) and keep it for the task.

## Test emulator

`./emulator.sh` starts the `freefall_test` AVD headless on port 5584, detached, and returns once
`sys.boot_completed` is 1. It does nothing if `emulator-5584` is already up. Address it only as
`emulator-5584` (`ANDROID_SERIAL=emulator-5584` or `adb -s emulator-5584`).

## Brain checks

`./brain-checks.sh` runs the three commands under "The brain checks" in `PLAN.md` (about 12 minutes)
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
seventh (speech-to-text is off): 5228 passed, 49 skipped.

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
- **Merged manifest.** Its only permission is `android.permission.INTERNET`. androidx.core adds a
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

- **Window list.** With the fixture in front: the status bar (`com.android.systemui`, type 3,
  0,0-1080,136) and the fixture. No navigation bar window is listed (gesture navigation: its handle
  is drawn but not listed). Every root was readable. A touch-modal dialog of another app removes
  the window below it from the list: the cover is not touch-modal for that reason.
- **Screenshot rate limit** (*measured*, not one per service): per display and per window. Two
  display shots fail with `ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT` (3) at 0, 200 and 300 ms
  apart and succeed at 340 and 400 ms. The same window twice at once fails; two different windows,
  or a window and the display, at once both succeed. A two-window frame costs no extra wait.
  `Screen` spaces calls per display and per window by 350 ms and tries "too soon" once more.
- **Screenshot cost.** Display 15-94 ms, a full-screen window 16-23 ms, the status bar 2-3 ms.
- **grab()**: about 30 ms in either scope (fixture). JPEG at 576x1280, quality 70: fixture 11.3 KB
  (This app) and 12.3 KB (Whole phone); Settings 49.2 KB and 49.6 KB.
- **Tree walk.** Fixture 8 nodes, under 1 ms; Settings 143 nodes, 1-2 ms (14-17 ms the first time).
  Without `flagIncludeNotImportantViews` 5 and 73 nodes, about as fast. The flag stays on: a
  password field marked not important for accessibility is found only with it. Not-important nodes
  get no role, so the table lists what TalkBack would.
- **Floating windows.** `takeScreenshotOfWindow` of a dialog includes its surface insets (shadow):
  648x868 for a 480x700 window, the same on each side. The picture is placed by that margin; any
  other size mismatch leaves the window black.
- **FLAG_SECURE** (*verify*): `takeScreenshotOfWindow` fails with `ERROR_TAKE_SCREENSHOT_SECURE_WINDOW`
  (6). The display screenshot is black where the secure window is; the status bar and gesture
  handle are drawn on top of it as usual. No secure pixels showed either way.
- **Overlay** (*verify*): `takeScreenshotOfWindow` works on another app's window, and its picture
  does not contain this app's `TYPE_ACCESSIBILITY_OVERLAY` window. The display screenshot does
  contain the overlay. The overlay is listed (type 4, this app's package). A window placed at y lands
  136 px lower (below the status bar); tests use the listed bounds.
- **Known limits.** Windows that take no touches (toasts, other apps' overlays) are not listed: in
  Whole phone scope their pixels are in the display shot; in This app scope they are not drawn.
  A password field the app does not mark `isPassword` is not masked. `dialog` is not detected
  (always absent). A target window that moves between the two window reads gives no frame that time.

### Commands

```bash
export JAVA_HOME=~/.local/share/JetBrains/Toolbox/apps/android-studio/jbr ANDROID_SERIAL=emulator-5584
./gradlew :app:connectedDebugAndroidTest
./gradlew :app:connectedAndroidTest -PtestBuildType=release   # the build that ships
# with the keyless HTTPS test: one GET to openrouter.ai, no key
./gradlew :app:connectedAndroidTest -PtestBuildType=release -Pandroid.testInstrumentationRunnerArguments.network=true
```

`SeeingTest` (14 tests, about 30 s) turns the service on in its setup through the instrumentation
shell and puts both settings back afterwards. Its `measure` test logs the grab timings with the
tag `FFTEST`. The connected tasks uninstall the app afterwards. `EmbeddedBrainTest` takes about 1 s on the
emulator once installed; the first build downloads the wheels (about a minute).
