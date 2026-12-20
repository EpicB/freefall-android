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
suite stands at 5221 passed, 49 skipped; the two cargo lines are unchanged.

Two tests measure wall-clock time: that release test and its Python twin,
`tests/test_gate_backtracking.py`. Each failed once here while other programs kept the machine busy
(`half cap to cap 0.95 -> 3.33 ms`; at a load average of 26, `x 40 to x 80 1.56 -> 6.26 ms`) and
passed when repeated on its own. So when one of them is the only failure, the script gives it one
more try and says so in its summary. A failure on both tries is a real one.

## Device facts

(Filled in by later phases.)
