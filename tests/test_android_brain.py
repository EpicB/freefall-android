"""`android_brain.py` starts and stops the brain inside the Android app
(clients/android). Here it runs on the PC, so its rules are checked without
an emulator; the app's own tests run it on the phone."""

import asyncio
import json
import socket
import sys
from pathlib import Path

import pytest

from freefall.providers import _http

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "clients/android/app/src/main/python"))
import android_brain  # noqa: E402


@pytest.fixture
def overrides(tmp_path):
    yield json.dumps(
        {"provider": "fake:demo", "decider": "fake", "stt": "fake:search", "data_dir": str(tmp_path)}
    )
    android_brain.stop()  # nothing keeps running when an assertion fails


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
