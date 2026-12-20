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

## Test emulator

`./emulator.sh` starts the `freefall_test` AVD headless on port 5584, detached, and returns once
`sys.boot_completed` is 1. It does nothing if `emulator-5584` is already up. Address it only as
`emulator-5584` (`ANDROID_SERIAL=emulator-5584` or `adb -s emulator-5584`).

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

## Device facts

(Filled in by later phases.)
