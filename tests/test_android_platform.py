"""`platform: "android"` in session.create: a phone client (clients/android).

Same command grammar as the desktop; the prompt describes touch, Back and
Home, the gate takes the non-macOS tables, and Home is the one system-wide key.
"""

import asyncio

import pytest

from brain_host import as_brain_host

from freefall import instant
from freefall.brain.loop import global_shortcut, private_drive_shortcut
from freefall.brain.prompt import system_prompt
from freefall.commands import parse_line
from freefall.config import Config
from freefall.platforms import PLATFORM_NAMES, resolve_platform
from freefall.safety.gate import SafetyGate
from freefall.server.dispatch import MissingKey, WireGate
from freefall.server.session import Session


def test_resolve_platform():
    assert resolve_platform("android") == "android"
    assert PLATFORM_NAMES["android"] == "Android"


@pytest.mark.parametrize("space", ["pixels", "norm1000"])
def test_planner_prompt_is_for_a_phone(space):
    p = system_prompt(space, platform="android", app_client=True)
    assert "operates an Android phone" in p
    for want in ('open "', "press back", "press home", "click X Y right", "Black areas"):
        assert want in p, want
    for desktop in ("cmd+", "ctrl+", "menu bar", "hold mouse", "move X Y", "copy X Y", "Spotlight"):
        assert desktop not in p, desktop
    # Without the app client flag the prompt is the same: it carries open itself.
    assert system_prompt(space, platform="android") == p
    if space == "norm1000":
        assert "0-1000 grid" in p


@pytest.mark.parametrize("draw", [True, False])
def test_planner_prompt_never_draws_a_signature_without_confirmation(draw):
    # A drag draws on a phone too, and this sentence is the rule's only home (no gate check).
    # Same assertions as test_drive_signature_and_stroke_limit.py makes for the desktop prompts.
    p = system_prompt(platform="android", app_client=True, draw=draw)
    assert "Never draw a signature or initials" in p
    assert "that signs for the user" in p
    assert "only after the user explicitly confirms" in p


def test_element_lines_are_added():
    assert "press #N" in system_prompt(platform="android", elements=True)


@pytest.mark.parametrize("elements", [False, True])
def test_guide_prompt_for_a_phone_without_draw(elements):
    g = system_prompt(platform="android", guide=True, draw=False, elements=elements)
    assert "point X Y" in g and "phone" in g
    assert "Mac" not in g and "computer" not in g
    assert "the user does the tapping and typing. Tap," in g


def test_press_back_parses():
    cmd = parse_line("press back")
    assert cmd is not None and cmd.verb == "press"
    assert cmd.args["keys"] == ["escape"]
    assert parse_line("press home").args["keys"] == ["home"]


def test_session_create_accepts_android(monkeypatch):
    as_brain_host(monkeypatch, "linux")

    async def create():
        s = Session(Config(provider="fake", decider="fake"))
        try:
            await s.create({"mode": "dry-run", "modes": ["dry-run"], "platform": "android"})
            return s.platform, s.brain().cfg.platform, WireGate(s, None).platform
        finally:
            s.tasks.close()

    assert asyncio.run(create()) == ("android", "android", "android")


def test_gate_takes_the_non_macos_tables(monkeypatch):
    as_brain_host(monkeypatch, "linux")
    gate = SafetyGate(platform="android")
    assert gate.platform == "android"
    assert gate.rule_check(parse_line("press shift+del")).action == "confirm"
    assert gate.system_combos == []


def test_home_is_the_one_global_shortcut():
    assert global_shortcut(parse_line("press home"), "android")
    assert not global_shortcut(parse_line("press back"), "android")
    assert not global_shortcut(parse_line("press return"), "android")
    assert not global_shortcut(parse_line("click 10 10"), "android")
    assert private_drive_shortcut(parse_line("press home"), "android")
    assert not private_drive_shortcut(parse_line("press back"), "android")


def test_instant_commands_on_a_phone():
    assert instant.match("go back", platform="android").keys == ("back",)
    assert instant.match("atrás", platform="android", app="Settings").keys == ("back",)
    assert instant.plan(instant.match("back", platform="android"), 100, 100) == ["press back"]
    for text in ("zoom in", "next tab", "reload", "new tab", "find", "undo", "go forward"):
        assert instant.match(text, platform="android", app="Chrome") is None, text
    # Desktop platforms are unchanged.
    assert instant.match("go back", platform="windows", app="chrome").keys == ("alt", "left")


def test_missing_key_names_no_terminal(monkeypatch):
    monkeypatch.delenv("FREEFALL_APP_KEYS", raising=False)
    msg = str(MissingKey("anthropic", "ANTHROPIC_API_KEY", "android"))
    assert msg.startswith("No key for") and "Settings" in msg and "export" not in msg
