#!/usr/bin/env bash
# Runs "The brain checks" from PLAN.md (upstream's Python suite, then its Rust protocol, gate and
# parser tests) fenced off from the machine. Use this, never the bare commands: run bare, upstream's
# tests
#   - leave ~/.freefall/acting.lock in the real home folder (src/freefall/safety/acting.py fixes the
#     lock under Path.home(), and a brain started as a child process does not move it), and
#   - start the claude, codex and agy command-line programs they find under ~ or on PATH, to ask
#     whether they are signed in (src/freefall/accounts.py).
# The fence: an empty environment, a throw-away HOME, and a PATH holding only cargo and system tools.
#
# Usage: ./brain-checks.sh [python]       all three checks; default python: the repo's .venv/bin/python
#        ./brain-checks.sh run <command>  one command inside the same fence, started at the repo root:
#            ./brain-checks.sh run .venv/bin/python -m pytest -p no:cacheprovider tests/test_keys.py
set -uo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
python="$root/.venv/bin/python"
case "${1:-}" in
    run) shift ;;
    ?*) python="$(realpath -s "$1")"; set -- ;;   # -s: a venv's python is a symlink, keep it
esac
cargo_home="${CARGO_HOME:-$HOME/.cargo}"
work="$(mktemp -d "${TMPDIR:-/tmp}/freefall-brain-checks.XXXXXX")" || exit 1
mkdir "$work/home"

fenced() {
    env -i -C "$root" HOME="$work/home" PATH="$cargo_home/bin:/usr/bin:/bin" \
        CARGO_HOME="$cargo_home" RUSTUP_HOME="${RUSTUP_HOME:-$HOME/.rustup}" \
        LANG="${LANG:-C.UTF-8}" TMPDIR="${TMPDIR:-/tmp}" FREEFALL_PYTHON="$python" "$@"
}
if [ $# -gt 0 ]; then
    fenced "$@"; rc=$?
    rm -rf "$work"; exit "$rc"
fi

cargo_sum() { awk '/^test result:/ {p += $4; f += $6; i += $8}
    END {printf "%d passed, %d failed, %d ignored", p, f, i}' "$1"; }
timing_test() { fenced cargo test --locked --release --manifest-path clients/Cargo.toml \
    -p freefall-gate --test backtracking >"$work/cargo-release.log" 2>&1; }

# Two tests measure wall-clock time: the one named here and its Rust twin, the release test. Other
# work on the machine can fail them; a real regression fails them every time. So when one of them
# is the only failure, it gets one more try on its own, and the summary says so.
timing_py=tests/test_gate_backtracking.py::test_every_deny_pattern_stays_linear_on_adversarial_repeats

rc=0
py_try=
if ! fenced "$python" -m pytest -p no:cacheprovider >"$work/pytest.log" 2>&1; then
    if [ "$(awk '/^(FAILED|ERROR) / {print $2}' "$work/pytest.log")" = "$timing_py" ]; then
        fenced "$python" -m pytest -p no:cacheprovider "$timing_py" >"$work/pytest-try2.log" 2>&1 || rc=1
        py_try="; that one failure is the timing test, second try: $(tail -n 1 "$work/pytest-try2.log")"
    else
        rc=1
    fi
fi
fenced cargo test --locked --manifest-path clients/Cargo.toml -p freefall-protocol \
    -p freefall-client-core -p freefall-gate -p freefall-pycompat -p freefall-lines \
    >"$work/cargo.log" 2>&1 || rc=1
second_try=
if ! timing_test; then
    mv "$work/cargo-release.log" "$work/cargo-release-try1.log"
    second_try=" (second try; the first failed, see cargo-release-try1.log)"
    timing_test || rc=1
fi

echo "pytest:        $(tail -n 1 "$work/pytest.log")$py_try"
echo "cargo:         $(cargo_sum "$work/cargo.log")"
echo "cargo release: $(cargo_sum "$work/cargo-release.log")$second_try"
echo "logs:          $work"
[ "$rc" = 0 ] && echo "brain checks passed" || echo "brain checks FAILED, read the logs"
exit "$rc"
