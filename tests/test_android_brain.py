"""`android_brain.py` starts and stops the brain inside the Android app
(clients/android). Here it runs on the PC, so its rules are checked without
an emulator; the app's own tests run it on the phone."""

import asyncio
import json
import socket
import sys
from pathlib import Path

import pytest
from websockets.asyncio.client import connect
from ws_test_server import owner_fields

from freefall.providers import _http

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "clients/android/app/src/main/python"))
import android_brain  # noqa: E402


@pytest.fixture
def overrides(tmp_path):
    yield json.dumps({"provider": "fake:demo", "decider": "fake", "data_dir": str(tmp_path)})
    android_brain.stop()  # nothing keeps running when an assertion fails


def created(port, token):
    """The brain's answer to a new session."""

    async def create():
        async with connect(f"ws://127.0.0.1:{port}/v1/session", open_timeout=5) as ws:
            data = {"modes": ["dry-run"], "platform": "android", **owner_fields(token)}
            await ws.send(json.dumps({"type": "session.create", "data": data}))
            async with asyncio.timeout(5):
                return json.loads(await ws.recv())

    return asyncio.run(create())


def test_stop_closes_the_server_and_its_pooled_http_clients(overrides):
    port = android_brain.start("a" * 32, overrides)
    socket.create_connection(("127.0.0.1", port), timeout=5).close()

    async def pooled():
        return _http.client("https://example.invalid")  # opens no connection

    client = asyncio.run_coroutine_threadsafe(pooled(), android_brain._loop).result(5)
    assert not client.is_closed
    android_brain.stop()
    assert client.is_closed
    with pytest.raises(OSError):
        socket.create_connection(("127.0.0.1", port), timeout=5).close()
    android_brain.stop()  # a second stop does nothing
    assert android_brain.start("b" * 32, overrides) > 0  # and the brain starts again


def test_a_second_start_is_refused(overrides):
    android_brain.start("a" * 32, overrides)
    with pytest.raises(RuntimeError):
        android_brain.start("b" * 32, overrides)


@pytest.mark.parametrize("token", ["a" * 31, "", None, 5])
def test_start_refuses_a_short_or_missing_owner_token(overrides, token):
    # Loopback is open to every app on the phone: no token would mean no owner check at all.
    with pytest.raises(ValueError):
        android_brain.start(token, overrides)


def test_speech_to_text_is_off_whatever_the_settings_ask_for(overrides):
    # The phone turns speech into text itself and sends no audio. The app's consent names the
    # services in session.created, so a speech service the brain never uses must not be there.
    token = "a" * 32
    asked = {**json.loads(overrides), "stt": "openai:gpt-4o-mini-transcribe"}
    port = android_brain.start(token, json.dumps(asked))
    answer = created(port, token)
    assert answer["type"] == "session.created"
    assert answer["data"]["stt"] == "off"
    assert answer["data"]["provider"] == "fake:demo"  # the other settings are kept


def test_a_safety_checker_without_its_key_is_the_offline_one(tmp_path):
    # As the Mac app's brain (cli.serve_notes). The app's consent question names the services in
    # session.created, so a checker that has no key, and so is sent nothing, must not be there.
    token = "a" * 32

    def checker(app_provider, keys):
        port = android_brain.start(token, json.dumps({"data_dir": str(tmp_path)}), app_provider, json.dumps(keys))
        try:
            return created(port, token)["data"]["decider"]
        finally:
            android_brain.stop()

    assert checker("openrouter:", {}) == "local"  # no key at all
    assert checker("openrouter:", {"OPENROUTER_API_KEY": "made-up-test-key"}) == "local"  # another company's
    assert checker("openai:", {"OPENAI_API_KEY": "made-up-test-key"}) == "openai:gpt-6-luna"  # its own


def test_keys_live_in_the_environment_only_while_the_brain_runs(tmp_path):
    # As the Mac app: the chosen provider as app_provider, its key under its env name, and
    # FREEFALL_APP_KEYS naming the keys the app gave. Anything else handed in is dropped.
    import os

    overrides = json.dumps({"decider": "fake", "data_dir": str(tmp_path)})
    keys = json.dumps({"OPENROUTER_API_KEY": "made-up-test-key", "SOMETHING_ELSE": "x"})
    try:
        android_brain.start("a" * 32, overrides, "openrouter:", keys)
        assert os.environ["OPENROUTER_API_KEY"] == "made-up-test-key"
        assert os.environ["FREEFALL_APP_KEYS"] == "OPENROUTER_API_KEY"
        assert "SOMETHING_ELSE" not in os.environ
    finally:
        android_brain.stop()
    assert "OPENROUTER_API_KEY" not in os.environ and "FREEFALL_APP_KEYS" not in os.environ
    # A provider the app does not offer is refused, and no key is left behind.
    with pytest.raises(ValueError):
        android_brain.start("a" * 32, overrides, "local:", keys)
    assert "OPENROUTER_API_KEY" not in os.environ


def test_is_stop_through_the_bridge():
    """Phase 12: the app asks upstream's stop phrases through android_brain, with no brain running."""
    for text in ("stop", "Cancel.", "never mind", "stop stop", "arrête", "freefall stop"):
        assert android_brain.is_stop(text) is True, text
    for text in ("stop that and open the clock", "make it 6 instead", "", "open the clock"):
        assert android_brain.is_stop(text) is False, text
