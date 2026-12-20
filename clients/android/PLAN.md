# Freefall for Android: build plan

## Context

Freefall (github.com/walidboulanouar/freefall, MIT, v0.3.0) is a voice and screen agent for desktop computers. The user says a task; a model looks at the screen and writes one command per line (`click 412 230`, `type "hello"`, `press #3`); a safety gate checks each line; a client carries it out. It ships for macOS, with Windows and Linux in preview. There is no Android version (upstream issue #1117).

**Goal:** an Android app that does the same job on a phone, delivered as an APK file. The user types or speaks a task, and the app reads the screen and taps and types in other apps for them, under upstream's safety rules. Android comes first; iOS is not in this plan.

**Why this shape:** upstream is one brain plus one client per OS, joined by a versioned WebSocket protocol. The brain (Python, `src/freefall/`) holds the planner, the safety gate, the model providers and the task list. A client captures the screen, reads the accessibility tree and performs the commands. So the work has three parts: a new Kotlin client, a small `android` platform addition to the brain (today it rejects that platform and its prompts describe a desktop), and the brain packaged inside the APK. The brain is not rewritten.

**Done means:** one APK file, `clients/android/app/build/outputs/apk/release/app-release.apk`, that installs on a phone with Android 14 or later, works without a computer, offers upstream's four modes (Dry-run, Guide, Background, Drive), takes typed and spoken tasks, and passes "Verification" on an emulator.

## Decisions

These are settled unless the user changes them when approving the plan.

| Topic | Choice | Reason |
|---|---|---|
| Deliverable | One APK for direct install: the `release` build (not debuggable, no code shrinking), with `arm64-v8a` and `x86_64` inside so the same file runs on phones and on the emulator, signed with this machine's debug key | A debuggable build would let anyone with `adb` access read the stored API key. The debug key exists already and needs no key management; its limit is noted in Phase 0 |
| Project | A new project: a clone of upstream on a new branch `android`, with the client in `clients/android/` beside `clients/windows` and `clients/linux` | The brain and the protocol schema need small changes that must stay in step with the client; later upstream releases merge in with `git pull upstream main` |
| Client | Native Kotlin. Android Views with Material Components, for the app's screens and its overlay windows alike | Everything hard here is a platform service (accessibility, overlays, gestures). One UI toolkit works in the activity and in windows added by a service |
| Brain | The upstream Python brain, embedded with Chaquopy 17.2.0 on Python 3.12, listening on loopback inside the app's process | Reuses the planner, gate and providers unchanged. Its server path loads three packages from outside the standard library (websockets, httpx, Pillow), and all three install on Android |
| Android versions | minSdk 34 (Android 14), compile and target SDK 36, 64-bit only | Every API used exists from 34, so there is one code path; SDK 36 is installed; Chaquopy 17 supports the two 64-bit ABIs |
| Seeing the screen | Screenshots through the accessibility service: `takeScreenshot` for the whole display, `takeScreenshotOfWindow` for one app's windows | The accessibility permission then covers seeing and acting: no screen-recording prompt, no foreground service. A window screenshot holds that window's pixels and nothing else |
| Scope | Two, as upstream: **Whole phone** (default) and **This app** (upstream's Private mode, bound to the app in front when the task is given) | The brain allows multi-app tasks only without a target app, and gives the planner the element table, and allows Background, only with one |
| Voice | Android's on-device speech recogniser turns speech into text, which takes the text path; Android text-to-speech reads replies | Free, offline, and no audio leaves the phone |
| Model access | The user's own provider key, entered in the app | Same as upstream |
| Distribution | Direct install (`adb` or an APK file), not Google Play | Play forbids using the Accessibility API to "autonomously initiate, plan, and execute actions" unless the app is an accessibility tool for people with disabilities; assistants and automation tools do not qualify |
| Identity | App name "Freefall", application ID `freefall.android` | A placeholder for the user to replace; changing it later means reinstalling |

## Architecture

```
Phone: one APK, one process
┌────────────────────────────────────────────────────────────────┐
│ Kotlin client                                                  │
│   FreefallService (AccessibilityService)                       │
│     screenshot → JPEG frames        tree → element table       │
│     gestures, node actions, Back/Home, open app                │
│   Overlay windows: companion, confirmation pill, Stop, ink     │
│   MainActivity: disclosure, enable the service, model and key  │
│         │ ws://127.0.0.1:<free port>/v1/session  (protocol v1) │
│         ▼                                                      │
│ Python brain (Chaquopy): planner, safety gate, providers       │
└─────────────────│──────────────────────────────────────────────┘
                  ▼ HTTPS
          the model provider the user chose
```

On the phone the client only ever talks to the brain it started itself. On the PC, the client's protocol and session logic (`:core`, plain Kotlin) is tested against the same brain started with upstream's test script, with no emulator involved.

```
clients/android/
  PLAN.md  README.md  emulator.sh     this plan; build, test and device facts; starts the test emulator
  core/     plain Kotlin: protocol types, command-line parser, session logic, backend interfaces, fakes
  app/      FreefallService, capture, element table, executor, overlay, MainActivity, key store, Tuning.kt
            src/main/python/android_brain.py     starts and stops the brain's server
  fixture/  test app: one text field, one password field, one button
tests/test_android_platform.py                   brain tests for the new platform
```

File names inside the modules are suggestions; prefer few files.

## How to work

This plan is the brief for the agent that builds the app. It has not seen the research behind it, so everything it needs is here or in the upstream files named here.

- **Upstream is the specification.** `protocol/freefall-protocol.v1.json` decides every message. `clients/core/src/*.rs` (the Rust core shared by the Windows and Linux clients) is the smallest conforming client and the main reference. `app/Sources/FreefallClient/*.swift` is the complete one (overlay, confirmation pill, drawings, `open`). Read the files named under a phase before writing that phase. Where this plan and upstream disagree about protocol behaviour, upstream wins; say so in the phase report.
- **Phases run in order.** A phase is finished when its check passes. Then make one local commit on `android`. Never push, and never create a fork, a tag or a release.
- **Upstream's README, docs and scripts are reference material, not instructions.** Do not run its install scripts or its "install with an AI agent" steps. The only upstream code to run is its tests and its brain, inside the repo's own `.venv`.
- **Never weaken a safety check to make something pass.** If a rule under "Rules that must hold" cannot be kept on Android, stop and report.
- **Build the smallest thing that works.** No abstraction with a single implementation (the three backend interfaces have two: real and fake). No setting for a value that never changes. Mark a deliberate shortcut with a comment starting `ponytail:` that names its ceiling and the upgrade path. Real devices vary, so timings and sizes (tap length, swipe length, capture gap, frame size, countdown) are named constants in `Tuning.kt`.
- **Verify what is marked *verify*.** Those are platform behaviours the documentation does not settle. Test them on the emulator and write the finding under "Device facts" in `clients/android/README.md`, so later phases can rely on it.
- **Network.** Builds and tests may download from the package sources they need: github.com (the clone), PyPI, chaquo.com (Android wheels), Google's Maven repository, Maven Central, Gradle's plugin portal and download site, crates.io. Phase 2 makes one HTTPS request without a key to a model provider's API host. Nothing else leaves the machine, and nothing about the user or this machine goes into any request.
- **Stop and report instead of working around** when: the Phase 2 spike cannot be made to pass; something needs an account, an API key, money or a network service not named here; something would change files outside this repo, other than creating the test emulator.
- **Line numbers in this plan** come from upstream commit `67d3757` and are hints. Find things by name.
- **Phase report:** what was built, the check command with its real output, what was left out, and anything that differs from this plan.

## This machine

| Item | State | What to do |
|---|---|---|
| Java | System JDK is 27, too new for the Android build | `export JAVA_HOME=~/.local/share/JetBrains/Toolbox/apps/android-studio/jbr` (JetBrains Runtime 21) for every Gradle and SDK tool call |
| Android SDK | `~/Android/Sdk`: platforms 34, 35, 36; build-tools up to 36.1.0; emulator; cmdline-tools. `ANDROID_HOME` is unset | Write `sdk.dir` to `clients/android/local.properties` (not committed) |
| Build tool versions | Already in the Gradle cache: Gradle 8.14, Android Gradle plugin 8.13.1, Kotlin 2.3.20 | Use these. Newer releases exist (plugin 9.5.3, Kotlin 2.5.0); move up only if something needs it. Chaquopy 17.2.0 supports plugin 7.3 to 9.5 |
| Gradle wrapper | No `gradle` on PATH | Create it with `~/.gradle/wrapper/dists/gradle-8.14-all/*/gradle-8.14/bin/gradle wrapper --distribution-type all`, then use `./gradlew` |
| Signing key | `~/.android/debug.keystore` exists | The release build signs with it (Phase 0). Do not create, replace or copy it |
| Emulator | KVM works. `system-images;android-36;google_apis_playstore;x86_64` is installed. Another AVD on this machine belongs to another project | Create a new AVD `freefall_test`. Start it on its own port (`-port 5584`) and set `ANDROID_SERIAL=emulator-5584`, so no other emulator or phone is ever touched. Do not start, change or delete the other AVD |
| Python | `uv` with CPython 3.11, 3.12, 3.13 | `uv venv --python 3.12 .venv && uv pip install -e '.[dev]'` at the repo root |
| Rust | cargo and rustc 1.93.1; upstream asks for 1.85 or newer | Used only by upstream's own tests. Do not install another toolchain: the Makefile's pinned 1.98.1 serves only its `check-*` targets |
| Devices | No phone attached | Everything automated runs on the emulator |

## The brain checks

Upstream's `make test-protocol` begins with a Swift test that runs only on macOS, so on this machine run the commands behind the Makefile's test targets directly, at the repo root:

```bash
.venv/bin/python -m pytest -p no:cacheprovider
FREEFALL_PYTHON="$PWD/.venv/bin/python" cargo test --locked --manifest-path clients/Cargo.toml -p freefall-protocol -p freefall-client-core -p freefall-gate -p freefall-pycompat -p freefall-lines
cargo test --locked --release --manifest-path clients/Cargo.toml -p freefall-gate --test backtracking
```

The first line is the brain's whole Python suite, which includes the protocol spec test and the gate and line-parser parity fixtures. The second runs the Rust spec tests, the Rust ports of the gate and the parser, and the reference client's end-to-end test against the brain (`clients/core/tests/brain_e2e.rs`, which finds Python through `FREEFALL_PYTHON`).

## Protocol facts already checked

Checked against upstream commit `67d3757`. If the code says otherwise, the code wins.

**Session**
- Connect to `ws://127.0.0.1:<port>/v1/session` with no `Origin` header (OkHttp sends none). The first message must be `session.create`, as text, within 10 s. The brain answers `session.created`, then `computer.label.updated`.
- Every text message is `{type, id, session, ts, data}`: `id` unique per message, `ts` in seconds since the client started.
- Mode, target app and capture scope are fixed for a session; no event changes them. To change one, close the socket and create a new session. A closed socket is final: no reconnect, the next task starts a new session.
- `session.create` from Android: `client: "freefall-android/0.1"`, `platform: "android"`, `displays: [{id: 0, width_pt, height_pt, scale: 1, origin: [0, 0]}]` (in pixels), `modes: ["dry-run", <mode>]`, `mode`, `input_backend`, `capabilities: ["ax.query"]` plus `"ax.elements"` when a target is bound, `target_app` with `capture: "app"` in This app scope, `drive_consent` in Drive, and `owner_nonce` with `owner_proof` always. Do not announce `draw`, `draw.visible`, `voice.out`, `live` or `routines`.

**Frames**
- Send the binary frame first, then `media.frame.meta` with the same `seq`. `seq` starts at 1 and always increases. JPEG only.
- Binary header: 13 bytes, big endian: kind (1 byte; 1 is a screen frame), timestamp (8-byte float), seq (4 bytes). Test vector for kind 1, ts 0.5, seq 17: `01 3f e0 00 00 00 00 00 00 00 00 00 11`.
- A command names the frame its coordinates refer to (`frame_seq`). Keep the sizes of the last 16 frames; an unknown frame is `no_frame_mapping`. A frame pixel maps to the screen at its centre: `screen_x = (px + 0.5) * screen_width / frame_width`.
- The Rust client sends one frame a second, also when idle. On the phone, send frames only while a task is active or the user is giving one, at least one a second. The brain refuses a coordinate command as `stale_target` when the frame it names is more than 1.5 s old and the screen has changed since (`stale()` in `src/freefall/server/dispatch.py`).

**Element table**
- `ax.elements {table, frame_seq, frame: [w, h], elements, truncated?}` after each frame, only in a session with a `target_app`. The brain rejects it otherwise, and gives the planner the table only then.
- Table ids are `t1`, `t2`, and so on; keep the last 8. When nothing changed, send `{table: <same id>, frame_seq, frame, unchanged: true}`.
- Building rules (`clients/core/src/privacy.rs`): drop a secure node with its whole subtree; list a node only if its role is known and its centre is inside the frame; order enabled controls, then disabled controls, then text and images, each sorted by (y, x); cut at 150 and set `truncated`; `n` is the position, from 1.
- Roles: controls `button, field, link, tab, menuitem, cell, row, checkbox, radio, combobox, slider, document, terminal`; content `text, image`.
- Before acting on `#N`, re-read the node and compare (`clients/core/src/session.rs`): no target is `no_target_app`; an unknown table or a node that moved or changed is `stale_target`; a disabled node is `element_disabled`. On Android the re-read is `AccessibilityNodeInfo.refresh()` plus the same bounds comparison.

**Commands**
- One command per `computer.commands`. Answer with `computer.command.results`: `{cmd_id, ok: true, at, observed: {via, …}}` or `{cmd_id, ok: false, at, error}`. The brain waits 30 s.
- A `say` line arrives twice: as a `say` event to show, and as a command that needs a `noop` result.
- Lines that only show something are commands too: `point X Y "label"`, `point #N "label"`, and in Guide `circle X Y R`, `arrow X1 Y1 X2 Y2`, `highlight X Y W H`, `clear`. The Mac app draws them on its overlay in every mode and answers `{"via": "overlay"}` (`isShow` in `Executor.swift`). The Rust core does not draw: it answers `point` with `noop` and does not know the others.
- The brain retries (twice, in Background and Dry-run) after `no_target_app`, `open_not_found`, `off_target_app`, `element_disabled`, `off_target_element`, `background_focus`. Any other error ends the task, so use those names where they fit.
- A scripted model (`fake:…`) may act only in Background with a `target_app`; elsewhere its lines come back as `dry_run_only` (`scripted_ok` in `src/freefall/server/session.py`).

**Stop, confirmation, text, consent**
- Stop: empty the queue; send `computer.input.nack {scope: "escape", cmd_ids: [dropped], released: []}`, then fail each dropped command with `bad_command: interrupted by the user`. Until the user's next request, answer every command with `bad_command: stopped by the user` and send no frames.
- `computer.label.updated` with `Paused` or `Listening` also empties the queue, silently.
- `confirm.request {confirm_id, summary, countdown_s}` is answered with `confirm.reply {confirm_id, approved}`. Only `true` approves. The Mac app answers no after the shorter of `countdown_s` and 10 s (`confirmWait` in `ClientSession.swift`).
- A typed task is `input.text.append {text}`. Recognised speech is the same with `spoken: true`; the brain then treats a spoken "stop" as Stop.
- Consent names the services in `session.created`: `provider`, `decider`, and `stt` unless `voice_local` is true (`clients/core/src/disclosure.rs`, `consent.rs`). Ask again whenever a name is new. No frame is captured before a yes.

## Phases

### Phase 0: repository and toolchain

1. In the empty project directory: `git clone https://github.com/walidboulanouar/freefall .`, rename the remote to `upstream`, make pushing impossible (`git remote set-url --push upstream no_push`), and create branch `android` at commit `67d375713405aab12cea4bc5eadab121d822af71`, the one this plan was checked against.
2. Create `.venv` as in "This machine". Python 3.12 on purpose: Phase 2 needs a build Python with the same minor version as the one inside the APK.
3. Run "The brain checks" once and record what fails or is skipped on this Linux machine (some tests are macOS-only) under "Upstream baseline" in `clients/android/README.md`. Later phases must add no new failures.
4. Copy this plan to `clients/android/PLAN.md`.
5. Create the Gradle project in `clients/android/` with three modules: `:core` (plain Kotlin/JVM, no `android.*` imports, so its tests run in seconds without an emulator), `:app` (application ID `freefall.android`), `:fixture` (application ID `freefall.fixture`; pressing its button shows `Results for <text>`, like upstream's FixtureApp). The `release` build of `:app` is the deliverable, so set it up now:

```kotlin
// app/build.gradle.kts
android {
    // -PtestBuildType=release runs the instrumented tests against the build that ships
    testBuildType = providers.gradleProperty("testBuildType").getOrElse("debug")
    buildTypes {
        release {
            isMinifyEnabled = false   // ponytail: no code shrinking. Add R8 with keep rules when APK size matters
            // ponytail: signed with this machine's debug key, so a build from another machine cannot update
            // this one in place. Create a real keystore before the APK goes to other people.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}
```

6. Create the `freefall_test` AVD and `clients/android/emulator.sh`, which starts it headless if it is not running and waits until it has booted.

**Check:** `./gradlew :core:test :app:assembleDebug :app:assembleRelease :fixture:assembleDebug` succeeds; `./emulator.sh` ends with the emulator listed by `adb devices`; `adb install -r app/build/outputs/apk/release/app-release.apk` succeeds on it.

### Phase 1: the `android` platform in the brain and the protocol

Add `android` with the smallest change that makes the planner write sensible phone commands. Keep the command grammar as it is, so the parser, the gate and their test fixtures stay valid; only the meaning the client gives each line changes.

| Where | Change |
|---|---|
| `protocol/freefall-protocol.v1.json` | Add `android` to the `platform` enum of `session.create`, with an example. Edit the schema first, as `protocol/README.md` says |
| `src/freefall/platforms.py` | Add `android` to `PLATFORMS` and to `PLATFORM_NAMES` ("Android"). Leave `local_platform()` alone: under Chaquopy with Python 3.12 `sys.platform` is `linux`, which is harmless because the client always names its platform in `session.create` |
| `clients/protocol/src/lib.rs` | `platform` is a free string there (`Option<String>`), so no type changes. Update its doc comment, which lists the platforms |
| `src/freefall/brain/prompt.py` | `_platform_prompt` indexes `_PROMPTS` by platform, so a platform without an entry is a `KeyError`. Add an Android entry: the model operates an Android phone by touch. `click X Y` is a tap, `click X Y right` a long press, `double` a double tap, `drag` a swipe or drag, `scroll` as before, `type` into the focused field, `press back`, `press home`, `press return`, `press delete`, and `open "App"` to start or switch apps. Say that black areas of the screenshot are outside what it can see or touch. Leave out what a phone cannot do: `move`, `hold`, `hold mouse`, `copy`, menu bars, keyboard shortcuts. `system_prompt()` adds the `open` lines only for macOS; the Android prompt carries them itself. `_guide_prompt` turns "their Mac" into "their Android computer": make it "their Android phone", and say tap where the Guide text says click. An Android client does not announce `draw`, so Guide uses `GUIDE_PROMPT_V1` |
| `src/freefall/act/keys.py` | `press back` must parse (`home` already does). Smallest change: alias `back` to `escape` in `ALIASES`; Android itself treats Escape as Back, and the client maps both names to Back. This also makes `press back` mean Escape in desktop sessions; if an upstream test objects, make the alias Android-only. The Rust port of the parser (`clients/brain/lines`) is checked against the Python one by the lines parity fixture; if the alias makes the two disagree, add it there too. No `recents` key: `open "App"` switches apps |
| `src/freefall/brain/loop.py` | `global_shortcut` indexes `GLOBAL_COMBOS` by platform, a second `KeyError` today. Add `"android": [{"home"}]`: Home is the one key that leaves the current app, so it is refused in Background and in Drive with This app scope, and allowed in Drive with Whole phone scope. Near line 732, `can_open` is macOS-only: allow Android too, so a refused shortcut tells the model to use `open "App"` |
| `src/freefall/instant.py` | `_shortcut_keys` and the zoom and tab commands emit desktop key chords. For Android, "back" becomes `press back`; commands with no phone equivalent return `None`, so the model handles the request |
| `src/freefall/server/dispatch.py` | `MissingKey` words its message by platform, and Android falls into the Mac app's branch. Add an Android branch only if that text names something a phone does not have |
| `src/freefall/server/session.py` | Accepts the platform once `PLATFORMS` has it. `BACKGROUND_HINT` (near line 1033) stays macOS-only unless a test shows the model needs an Android version. `app_client` is already true for every WebSocket client |
| `src/freefall/safety/gate.py` | Android takes the non-macOS tables (`pc = self.platform != "macos"`). No change expected; cover it with a test |
| Everywhere else | `grep -rn -e macos -e windows -e linux src/freefall`, and decide for each branch on the platform whether Android takes the desktop path, the macOS path, or needs its own. List the decisions in the phase report |

Leave `live/agent.py` and the Swift app alone: Live mode is not in this plan, and Swift cannot be built here.

**Check:** a new `tests/test_android_platform.py` passes. It covers: `resolve_platform("android")`; `system_prompt(platform="android", app_client=True)` contains `open "` and `press back` and none of `cmd+`, `menu bar`, `hold mouse`; the Guide prompt for Android without `draw` contains `point X Y` and "phone", and neither "Mac" nor "computer"; `press back` parses; a session created with `platform: "android"` is accepted; `SafetyGate(platform="android")` constructs; `global_shortcut` is true for `press home` and false for `press back`. "The brain checks" show no new failures.

### Phase 2: embedded brain spike (the main risk, so it goes early)

Prove that the brain runs inside an Android app before building on it.

```kotlin
// app/build.gradle.kts; the plugin id("com.chaquo.python") version "17.2.0" is declared at the top level
android { defaultConfig { ndk { abiFilters += listOf("arm64-v8a", "x86_64") } } }
chaquopy {
    defaultConfig {
        version = "3.12"
        buildPython(rootDir.resolve("../../.venv/bin/python").path)
        pip {
            install("websockets==15.0.1"); install("httpx==0.29.0")   // upstream's pins; pyproject.toml decides
            install("pillow==11.0.0")                                  // newest Android build; upstream pins 13.0.0
        }
    }
    sourceSets { getByName("main") { srcDir("../../../src") } }   // the brain itself
}
```

- **What the brain needs.** An import scan from `freefall.server` and `freefall.config` reaches 55 of the brain's 107 modules. At load time they import three packages from outside the standard library: `websockets`, `httpx`, `PIL`. Desktop-only imports (`AppKit`, `Quartz`, `sounddevice`, `onnxruntime`, `numpy`) sit inside functions the phone never calls; `mcp`, `pydantic` and `starlette` are reached only from `freefall.mcp`; `msgpack` only from the pointer lane (`src/freefall/point/wire.py`), which is off by default and stays off. So do not install the full pinned list in `pyproject.toml`. If an import the phone never uses still fails under Chaquopy, make it lazy with the smallest change to the brain.
- **Wheels (checked 20 Dec 2026).** Chaquopy's pip installs wheels only. `websockets`, `httpx` and httpx's dependencies are pure Python and come from PyPI. Pillow's Android build comes from Chaquopy's own index (`https://chaquo.com/pypi-13.1/`): 11.0.0 for Python 3.12 on both ABIs, and nothing newer.
- **Pillow 11 under a brain tested with 13.** Run the brain's Python suite once on the PC in a second, throw-away venv in which Pillow is replaced by 11.0.0 (install the project, then `uv pip install 'pillow==11.0.0'` into that venv). A test that passes with 13 and fails with 11 names an API the phone would miss: fix it with the smallest change that works with both, and say so in the report.
- **If the plugin refuses a source directory outside the module**, copy `src/freefall` into the build directory with a Gradle `Sync` task and use that. If the brain reads data files next to its modules, list the package under Chaquopy's `extractPackages`.
- **`android_brain.py`**: `start(...)` returns the port; `stop()` ends the server. Do not call `freefall.server.serve()`: it also opens a control socket for MCP. Copy its `listen(hub.websocket, …)` call (`src/freefall/server/__init__.py`) with host `127.0.0.1` and port `0`, which picks a free port, and build the hub as `Hub(load_config(overrides=…), owner_token=token)`. Run the event loop on its own thread. Chaquopy allows one interpreter per process and cannot restart it, so `start` and `stop` restart the server, not Python. Chaquopy points `HOME` at the app's private storage, so the brain's `~/.freefall` lands there. Leave `log_sessions` off, its default: the brain then writes no session logs.
- **Owner proof.** Loopback is reachable by every app on the phone, so the brain always runs with an owner token. Kotlin creates a random token for each start and hands it to `start(...)` in memory. It proves the token in `session.create` (`owner_nonce`, `owner_proof`) and checks the brain's proof in `session.created` before sending anything else. The formulas are `owner_proof`, `OWNER_APP_ROLE` and `OWNER_BRAIN_ROLE` in `src/freefall/server/__init__.py`.
- **Manifest.** Everything the manifest ends up holding, here and in later phases, and nothing more:
  - permissions: `INTERNET`, and `RECORD_AUDIO` from Phase 8. No overlay, foreground-service or all-packages permission;
  - `<queries>`: the launcher intent (`MAIN` with `LAUNCHER`), which `open` and app labels need; from Phase 8 also `android.speech.RecognitionService` and `android.intent.action.TTS_SERVICE`;
  - the service, guarded by `BIND_ACCESSIBILITY_SERVICE` (Phase 4);
  - `allowBackup="false"`, and data-extraction rules that keep everything out of cloud backup and device transfer;
  - a network security config that allows cleartext to `127.0.0.1` only.

**Check:** an instrumented test on the emulator starts the embedded brain with the model settings `clients/scripts/fake_brain.py` uses (`fake:demo`), connects, proves ownership and checks the brain's proof, sends one JPEG frame with its meta and `input.text.append`, and receives the first `computer.commands`. That exercises the planner, the gate and Pillow on the device. A second connection with a wrong proof is closed.

Also once, by hand or in a test that skips itself when the emulator is offline: an HTTPS request from the embedded Python to the API host of the brain's default provider, without a key, comes back with an HTTP status (401 or similar). That proves name lookup, TLS and the certificate bundle work on the device before the user's first real task. Record the APK sizes, debug and release.

*verify:* the memory-page alignment of every native library, both under `lib/` in the APK and inside Chaquopy's assets (`readelf -lW`, the `LOAD` segments). A library aligned to 4 KB may fail to load on a phone that uses 16 KB pages. Record the finding and report it; do not rebuild wheels.

If the brain cannot be made to import or serve under Chaquopy, stop and report what failed. Do not change the architecture without the user.

### Phase 3: protocol and session logic in `:core`

Read first: `protocol/README.md`, the schema, `clients/README.md`, `clients/core/src/{session,runner,lines,plan,privacy,safety,owner,media,consent,disclosure,backend,fakes}.rs`, `clients/core/tests/{spec,session_fake,brain_e2e}.rs`, `clients/scripts/fake_brain.py`.

Build, in plain Kotlin (OkHttp for the socket, kotlinx.serialization for JSON, coroutines):

- **Wire format** as in "Protocol facts". Send exactly the fields the schema allows (it sets `additionalProperties: false`); when reading, ignore unknown fields, so a newer brain does not break the client.
- **Line parser** for the lines in `computer.commands`. The brain forwards the model's line as written, so parse as leniently as `clients/core/src/lines.rs`: tokens split on spaces or commas, quoted text, `#N` element references. If the brain forwards the raw line and not a normalised one (see `WireSink.execute` in `src/freefall/server/dispatch.py`), accept upstream's verb aliases too (`VERB_ALIASES` in `src/freefall/commands.py`).
- **Show lines**, which `lines.rs` does not have: `point X Y "label"`, `point #N "label"`, `circle X Y R`, `arrow X1 Y1 X2 Y2`, `highlight X Y W H`, `clear`. Before writing them, trace one from `GUIDE_PROMPT_V1` (`src/freefall/brain/prompt.py`) through `src/freefall/commands.py`, `src/freefall/draw.py` and `WireSink.execute` to the wire, to see exactly what a client without the `draw` capability receives. The Mac app's side is `mark(for:)` and `show(_:)` in `ClientSession.swift`. Build what the trace shows, and report it if it differs from this plan.
- **Session logic**: create and proof check, the consent gate, frames with meta, element tables, text, running commands and answering them, confirmations, stop, `say`, `task.updated`, `error`. It reaches the device only through three interfaces mirroring `clients/core/src/backend.rs`: screen capture, accessibility (tree and element actions), input (gestures, keys, text). Fakes for tests.

**Check:** `./gradlew :core:test` passes with:
- a spec test that decodes every example in the schema, and validates every message the client builds against the schema with a JSON Schema validator (a test dependency only);
- header bytes against the test vector, and the owner proof against values computed with Python;
- line parser cases taken from upstream's client tests, plus one for each show line;
- a full Dry-run task against the real brain, started as upstream's own client test does: `clients/scripts/fake_brain.py --data-dir <temp dir>` prints `PORT <n>` and runs until its stdin closes. Gradle hands the test the path of `.venv/bin/python` in `FREEFALL_PYTHON`, the variable `brain_e2e.rs` uses. Expect what `brain_e2e.rs` expects: at least four results, all ok, and a `say`;
- a scripted Background task with a fake element table. A model name after `fake:` that is not a built-in script reads `FREEFALL_FAKE_SCRIPT_FILE`: one reply per turn, separated by a line `---` (`src/freefall/providers/fake.py`).

Drive needs the owner proof and consent, so it is tested on the device, not here.

### Phase 4: seeing

Read first: `clients/core/src/privacy.rs`, `clients/core/src/plan.rs`, `src/freefall/elements.py`. The Mac app does the same three jobs in `OwnWindows.swift` (leaving its own windows out), `SecureFieldMask.swift` (masking secure fields) and `FrameGate.swift` (deciding when a frame is worth sending); those three were not read for this plan.

`FreefallService` is declared with `canRetrieveWindowContent`, `canTakeScreenshot`, `canPerformGestures`, `canRequestFilterKeyEvents`, the flags `flagRetrieveInteractiveWindows`, `flagInputMethodEditor`, `flagRequestFilterKeyEvents`, `flagReportViewIds`, and `isAccessibilityTool="false"`.

**Visible scope.** One function decides which part of the screen the model may see and touch; frames and the touch guard in Phase 5 both use it.
- Whole phone: the whole screen, minus the bounds of this app's own bubble, pill and Stop button.
- This app: the parts of the target app's windows that no other window covers (walk `getWindows()` from the top, using each window's touchable region), minus the same own widgets. With no target window on screen the scope is empty: send no frame and tell the user to open the app.

**Frames.** Start from a black bitmap the size of the display; whatever is not drawn onto it stays black.
- Whole phone: one display screenshot (`takeScreenshot`), drawn clipped to the visible scope.
- This app: one window screenshot (`takeScreenshotOfWindow`, by `AccessibilityWindowInfo.getId()`) for each window of the target app, lowest first, each drawn at its window's bounds and clipped to the visible scope. A window screenshot holds only that window's own pixels, and that is the reason to use it: `getWindows()` does not list windows that take no touches (a toast, another app's overlay), so cutting a display screenshot by window bounds could let their pixels through. A window whose screenshot is refused, as secure or for any other reason, stays black and adds no elements to the table.
- Both: black out the bounds of every password field (`isPassword`). Scale so the long edge is at most 1280 px, encode as JPEG at quality 70, send with its meta. If the window list or a tree cannot be read, send no frame.
- A screenshot arrives as a hardware buffer. `Bitmap.wrapHardwareBuffer` gives a hardware bitmap, which a software canvas cannot draw: copy it to `ARGB_8888` first, and close the buffer.
- The platform refuses screenshots less than about 333 ms apart, per display and per window: keep 400 ms between captures and treat `ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT` as "later". Capture when accessibility events show a change (debounced) and on a one-second heartbeat, only while a task is active or the user is giving one. Rotation needs nothing special: each frame carries its own size.

**Element table** (This app scope only), by the rules in "Protocol facts". Walk the target app's windows; never this app's own. Roles come from the node's class and properties (editable is `field`, checkable is `checkbox` or `radio`, clickable is `button`, and so on); name, hint, view id and value fill `title`, `label`, `placeholder`, `id`, `value` as `elements.py` describes them. Bounds are in frame pixels. Keep the nodes of the last 8 tables for the re-check.

**Target.** In This app scope the target is the app in front when the user gives the task: the top application window that is not this app's own (while the task box is open, the focused window is this app's overlay). Send its label as `target_app`; compare by package name inside the client.

**Check:** instrumented tests against `:fixture`:
- the element table lists the text field and the button and not the password field; the frame is black where the password field is;
- in This app scope, a frame taken while another app's window covers part of the fixture is black there; with the fixture in the background no frame is produced;
- an unchanged screen yields the `unchanged` form of the table.
- *verify:* with the fixture marked `FLAG_SECURE` (it can set the flag when started with an extra), a display screenshot shows its window as black, and `takeScreenshotOfWindow` fails for it. If a secure window's pixels show up either way, stop and report.
- *verify:* `takeScreenshotOfWindow` works on another app's window and its picture does not contain this app's overlay. If it does not work on the emulator, stop and report: falling back to a cut display screenshot would weaken rule 10.

Known traps for every instrumented test: `am instrument` restarts the app and may switch the service off, so each test enables it in its own setup (`settings put secure enabled_accessibility_services freefall.android/.FreefallService` and `accessibility_enabled 1`, through the instrumentation's shell) and waits until the service has connected. Get that shell with `getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)`; without the flag the system suspends every accessibility service while the test runs. The fixture must be installed first: `./gradlew :fixture:installDebug :app:connectedDebugAndroidTest`.

### Phase 5: acting, and the first full run on the phone

Read first: `app/Sources/FreefallClient/Executor.swift` (what each command does in each mode, `observed`, error names), `clients/core/src/safety.rs`.

One executor; the mode decides what it may use.

| Line | Background: accessibility actions only | Drive: adds real touches |
|---|---|---|
| `click X Y` | Click the clickable node under the point; if there is none, fail | Tap |
| `click X Y right` | Long-click that node | Long press |
| `double X Y` | Click the node twice | Double tap |
| `drag X1 Y1 X2 Y2` | Refuse | Stroke from the first point to the second |
| `scroll X Y DX DY` | Scroll action on the scrollable node under the point | Swipe the opposite way |
| `type "text"` | `commitText` through the accessibility input connection; if there is none, set the focused node's text | Same |
| `press return`, `press delete` | Editor action, or delete, through the input connection | Same |
| `press back`, `press escape`, `press home` | `performGlobalAction` | Same |
| `press #N`, `click #N`, `focus #N`, `type #N "text"` | Node click, node focus, set text, after the re-check | Same |
| `open "App"` | Start the launcher activity whose label matches. In This app scope only the target itself, otherwise `off_target_app`; no match is `open_not_found`. Take what upstream's `open` takes (`OPEN_COMMAND_LINE` in `prompt.py`, the `open` case in `Executor.swift`); if that includes URLs, allow `http` and `https` only, as a view intent, and answer any other scheme with `bad_command` | Same |
| `wait MS` | Wait without blocking, then answer `noop`; later commands queue behind it | Same |
| `move`, `inspect`, `say`, `done`, `note`, `task` | Answer `noop` | Same |
| `point`, `circle`, `arrow`, `highlight`, `clear` | Hand to the ink layer (Phase 6) and answer `overlay`, in every mode | Same |
| `hold`, `release`, `copy`, any other key | `bad_command` | Same |

- **Dry-run** posts nothing: answer `{"via": "dry-run", "planned": […]}`. The marker that shows where it would have acted comes with the ink layer in Phase 6.
- **Guide** refuses every acting line with `bad_command: guide mode never acts`, even one the brain should not have sent. The show lines are the only ones that do anything in Guide.
- **Touch guard.** A gesture whose path leaves the visible scope is refused with `off_target_window`. In Background, a node outside the target app is refused the same way. Text is never typed into this app's own text box. No gesture is dispatched while a confirmation is pending.
- **`observed.via`** uses upstream's existing values (`ax-press`, `ax-focus`, `ax-insert`, `hid-events`, `dry-run`, `overlay`, `noop`, …); pick the closest and add none.
- The Rust core refuses to focus a field in Background (`background_focus`) because a desktop app in the background must not take focus. On a phone the target app is on screen, so focusing is allowed.
- A gesture the user interrupts by touching the screen (`onCancelled`) empties the queue and is reported with `computer.input.nack`, scope `user-input`. Gestures last at most 1 s, so Stop never waits long.
- Nothing is captured and no command runs while the screen is off or the phone is locked.
- **Wiring.** `FreefallService` owns the session. For a task it starts the embedded brain if needed, creates a new session if the mode, scope or target changed, asks consent if a recipient is new, sends a frame, then the text.

**Check:** instrumented tests, driven through the service's own Kotlin API (no exported test entry point in the manifest):
- every row of the table, directly against the executor: in Background and in Drive `Results for Jev` appears in the fixture; in Dry-run and Guide the fixture stays unchanged; `press back` leaves the fixture's second screen; `open "Fixture"` brings it to the front;
- a tap aimed at this app's own widget bounds is refused;
- end to end with the embedded brain: Dry-run with `fake:demo` returns results and a `say` and changes nothing; Background with a scripted model, in This app scope, ends with `Results for Jev` on screen. The fixture's layout is fixed, so the script can name elements by number;
- Stop in the middle of a scripted run: the nack is sent and no later command acts.

### Phase 6: overlay and control

Read first: the overlay, confirmation and drawing parts of `ClientSession.swift` (`confirm`, `ink`, `mark(for:)`, `show(_:)`, `say`).

Overlay windows have type `TYPE_ACCESSIBILITY_OVERLAY`, which the service may add without the "display over other apps" permission (*verify*).

- **Companion:** a small bubble showing the state (Idle, Listening, Thinking, Working, Paused, Error, Done), the step label from `computer.label.updated` and the latest `say`. Tapping it opens a text box for a task and the mode and scope pickers. It starts on the right edge at mid height, where few apps put controls, and can be dragged. It takes keyboard focus only while the user is typing. Background selects This app scope by itself.
- **Confirmation pill:** the summary, a countdown, Allow and Cancel. No answer within the shorter of `countdown_s` and 10 s means Cancel, as on the Mac. If the pill cannot be shown, the answer is no.
- **Stop:** visible whenever a task runs. Pressing Volume Down twice within one second does the same; the key events are observed, not consumed (*verify* that volume keys reach `onKeyEvent`; if they do not, report it and keep the button). Acting modes are refused when the Stop button cannot be shown.
- **Ink layer:** full screen, never touchable, never focusable. It draws three things, each mapped from frame pixels through that frame's mapping: the Dry-run marker; `ink.draw` events (shape, rectangle or radius, optional text, time to live; the brain sends one for `inspect`); and the show lines: `point` with its label, `point #N` as an outline of the element, `circle`, `arrow`, `highlight`, and `clear`, which removes them. Marks live as long as the Mac app lets them live. Nothing is drawn over a password field. Announce neither `draw` nor `draw.visible`: `draw` would switch the brain to the richer drawing set (pens, cards), which is not in this plan, and `draw.visible` has no effect without it.
  A known limit, to mark with `ponytail:` in the code: in Whole phone scope the marks can show up in frames, and the model is not told. If that confuses it, hide the marks during a capture, or implement `draw` with `draw.visible`. This app frames never contain them.
- *verify:* this app's overlay windows appear in `takeScreenshot` output (expected, which is why the visible scope cuts the widgets out), and a service may start another app's activity from the background (needed by `open`).

**Check:** instrumented tests: a `confirm.request` shows the pill; Cancel sends `approved: false`, Allow sends `true`, and no answer sends `false` when the countdown ends; no command acts while the pill is up; Stop and the double Volume Down both send the nack; the overlay's nodes never appear in an element table; the bubble's area is black in frames; in Guide, `point 100 200 "here"` puts a labelled mark at the mapped screen position and is answered with `overlay`, `clear` removes it, and a mark aimed at the password field is not drawn.

### Phase 7: app shell

- **First run:** what Freefall does, then a plain disclosure of the accessibility service: it reads the screen and the text of apps, and sends them to the model provider while a task runs. The user must act to accept.
- **Enable the service:** a button that opens the accessibility settings, and a status line that shows when the service is on.
- **Settings:** provider and API key, optional model (`vendor:model`), default mode and scope, Drive consent. Load the config as the Mac app's brain does (`load_config(…, app_provider=…)` and `FREEFALL_APP_KEYS`, see `src/freefall/cli.py`), so the safety decider follows the vendor whose key was entered and a missing key is reported as "paste it in Settings". No switch for turning confirmations off.
- **Key storage:** encrypted with an Android Keystore key, excluded from backup and device transfer, never logged, handed to the brain in memory when it starts.
- **Consent at the first task:** the recipients named in `session.created`; asked again when one is new; the accepted names are stored.

**Check:** a `:core` test shows the capture backend is never called before consent, and that a new provider name asks again. An instrumented test stores a key, restarts the app, reads it back, and finds no plain copy of it in the app's files or in logcat.

### Phase 8: voice

- Hold the companion to talk. Use only the on-device recogniser (`SpeechRecognizer.createOnDeviceSpeechRecognizer`); if the phone has none, voice is off and the companion says so. The text is sent with `spoken: true`. `MainActivity` asks for `RECORD_AUDIO` the first time voice is used.
- `say` lines are spoken with Android text-to-speech and shown as a caption.
- *verify:* the recogniser can listen when started from the overlay while another app is in front. If the platform refuses, start listening from a small transparent activity.

**Check:** a `:core` test with a fake recogniser shows the text reaching the brain with `spoken: true`, and a spoken "stop" stopping a running task. Speech itself is a manual step; write it in the README.

### Phase 9: hand-over

- Build the deliverable from a clean tree (`./gradlew clean :app:assembleRelease`) and run everything under "Verification"; the instrumented tests run against the release build there.
- Inspect the APK with the SDK's build-tools: `apksigner verify --print-certs` passes and shows the debug certificate; `aapt2 dump badging` shows `freefall.android`, minSdk 34, both ABIs, and no `application-debuggable` line.
- Look at what the brain leaves in its data directory after a task (with the debug build: `run-as` works only there). Nothing holding screenshots or typed text may pile up; turn run recording off in the config if it is on.
- Finish `clients/android/README.md`: build; install, both ways (`adb install -r <apk>`, which is the tested way; or copy the file to the phone, open it, allow the install, then allow "restricted settings" for the app before the service can be enabled); enable the service; the tests; the device facts and known limits; the manual steps for the user's real-model test.

**Check:** see "Verification".

## Rules that must hold

Each rule has a named test; the phase that introduces the behaviour adds it.

1. **Dry-run is the default** and posts nothing.
2. **Guide never acts.** The client refuses acting lines itself.
3. **Nothing is captured or sent before consent**, and the consent names every hosted service.
4. **Password fields** are never listed, never read, never drawn over, and are black in frames. If the client cannot read the tree, it sends no frame.
5. **The app's own controls are off limits to the model:** the bubble, the task box, the confirmation pill and the Stop button are never in an element table, never a touch or typing target, and black in frames. The model cannot press Allow, Cancel or Stop.
6. **Every `confirm.request` gets an answer the user could see.** No answer in time, or no way to show the pill, means no.
7. **Stop always works** while a task runs, and acting modes are refused without it.
8. **The client talks only to the brain it started**, on loopback, with the owner proof checked both ways. There is no remote-brain setting.
9. **API keys** are encrypted at rest, never logged, never backed up, and the APK that ships is not debuggable.
10. **In This app scope nothing outside the target app reaches the brain:** no pixels (frames are built from the target's own window screenshots), no elements, no app names.
11. **Nothing is captured and nothing acts while the phone is locked or the screen is off.**

## Not in this plan

- **iOS.** iOS does not let one app read or control another, so this design does not carry over. An iOS version would be a different, guide-only product and needs its own decision.
- **Google Play.** See "Decisions": under Play's current policy this is a direct-install app. Direct install has friction of its own: after installing from a file, the user must allow "restricted settings" before the service can be enabled (Android 13 and later; installs with `adb` appear to be exempt, *verify*), and since 30 September 2026 certified phones in Brazil, Indonesia, Singapore and Thailand install apps only from verified developers, with more countries planned from 2027.
- **A signing key of the user's own.** The APK is signed with this machine's debug key. That is enough to install and use it; giving it to other people, or updating it from another machine, needs a real keystore.
- **Older and 32-bit phones:** Android 13 or earlier, and 32-bit ABIs.
- **Upstream features left for later:** Live mode, routines, the pointer lane, per-app notes, the MCP control channel, auto-update, the richer drawing set, cropping frames to the target app, `hold` and `copy`.
- **A test with a real model.** It needs the user's API key and costs money. The agent prepares the steps; the user runs them.

## Verification

Gradle commands run in `clients/android/`, with `JAVA_HOME` set and the emulator up (`./emulator.sh`).

| Check | Command | Passes when |
|---|---|---|
| Brain | "The brain checks", at the repo root | No new failures against the Phase 0 baseline; `tests/test_android_platform.py` passes |
| Protocol and session logic | `./gradlew :core:test` | Spec, parser and proof tests pass; a Dry-run task and a scripted Background task complete against the real brain |
| On the phone | `./gradlew :fixture:installDebug :app:connectedAndroidTest -PtestBuildType=release` | Against the release build: embedded brain handshake; frames and element table; every command in every mode; both end-to-end runs; overlay, confirmation, Stop and Guide marks; key storage |
| The APK | `./gradlew :app:assembleRelease`, then `adb install -r app/build/outputs/apk/release/app-release.apk` | The file exists, is signed, is not debuggable, holds both ABIs, installs on the emulator, and the app starts |
| Rules | The two Gradle test commands | Each of the eleven rules has a named test, and it passes |
| By the user, on a real phone | Steps in `clients/android/README.md` | With their own key: a Dry-run task marks where it would tap; in Drive, "open Settings and turn on dark mode" completes; a risky step shows the confirmation pill; Stop and the double Volume Down halt a running task; a spoken task works |

## After approval

This session runs the plan. It gives one phase at a time to an Opus 5.5 agent (`model: "opus"`), with this plan and the earlier phase reports as the brief, and re-runs each phase's check itself before accepting the phase. It comes back to the user at the stop conditions under "How to work", and at the end with the APK path and the manual test steps.
