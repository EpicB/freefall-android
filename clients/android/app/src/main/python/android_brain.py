"""Starts and stops the embedded brain's WebSocket server inside the app.

Chaquopy gives one interpreter per process and cannot restart it, so start()
and stop() restart the server, not Python. The event loop runs on its own
thread. Unlike `freefall.server.serve`, no MCP control socket is opened.
"""

import asyncio
import json
import os
import threading

from freefall.audio import utterance
from freefall.cli import APP_KEYS_ENV, KEY_ENV_FOR, _vendor_has_key
from freefall.config import load_config
from freefall.first_model import default_model
from freefall.providers._http import aclose_all
from freefall.server import Hub, ws_logger
from websockets.asyncio.server import serve as listen

_loop = None
_server = None
_thread = None
_config = None  # the running brain's Config (the app's tests read its limits)


def _forget_keys():
    """Takes every API key and the key names out of this process's environment."""
    for name in [n for n in os.environ if n.upper().endswith("_API_KEY")] + [APP_KEYS_ENV]:
        os.environ.pop(name, None)


def _app_spec(app_provider):
    """ "openai:" -> "openai:<the brain's default for openai>". A vendor with no default needs a model."""
    vendor, _, model = app_provider.partition(":")
    if vendor not in KEY_ENV_FOR:
        raise ValueError(f"not a provider the app offers: {vendor}")
    model = model.strip() or default_model(vendor)
    if not model:
        raise ValueError("This provider has no default model. Enter one in Settings > Models.")
    return f"{vendor}:{model}"


def start(owner_token, overrides_json="{}", app_provider=None, keys_json="{}"):
    """Serves on a free loopback port and returns it. `owner_token` is the app's
    random token for this start (at least 32 characters): only a session that
    proves it is served. `overrides_json`: a JSON object for load_config; its
    `stt` is ignored. `app_provider`: the planner the user chose in the app,
    "vendor:model" (model empty for the default), as the Mac app's
    `serve --app-provider`. `keys_json`: {env name: key} of the keys saved in the
    app, set in this process's environment only (as the Mac app sets them in its
    brain's), with FREEFALL_APP_KEYS naming them; never logged or written."""
    global _loop, _server, _thread, _config
    if _server is not None:
        raise RuntimeError("the brain is already running")
    if not isinstance(owner_token, str) or len(owner_token) < 32:
        raise ValueError("owner token must be at least 32 characters")
    keys = {k: v for k, v in json.loads(keys_json).items() if k in KEY_ENV_FOR.values() and v}
    # Only the keys the app gave: none inherited, none left from an earlier start.
    _forget_keys()
    os.environ.update(keys)
    os.environ[APP_KEYS_ENV] = ",".join(sorted(keys))
    # The phone turns speech into text itself and sends no audio, so speech-to-text is off
    # whatever the settings say: session.created names no speech service, the app's consent
    # screen lists none, and audio sent anyway is refused before it goes anywhere.
    try:
        config = load_config(
            overrides={**json.loads(overrides_json), "stt": "off"},
            app_provider=_app_spec(app_provider) if app_provider else None,
        )
        # As the Mac app's brain (cli.serve_notes): a safety checker whose company has no key from
        # the app is replaced by the offline one. It could reach nobody without the key, and so
        # session.created, which the app's consent question reads, names only who gets the screen.
        if not _vendor_has_key(config, config.decider):
            config.decider = "local"
        hub = Hub(config, owner_token=owner_token)
    except BaseException:
        _forget_keys()
        raise
    loop = asyncio.new_event_loop()

    def run():
        asyncio.set_event_loop(loop)
        loop.run_forever()

    thread = threading.Thread(target=run, name="freefall-brain", daemon=True)
    thread.start()

    async def open_server():
        # The listen(...) call of freefall.server.serve, on 127.0.0.1 and a free port.
        return await listen(
            hub.websocket, "127.0.0.1", 0, max_size=8 << 20, origins=[None], logger=ws_logger()
        )

    try:
        server = asyncio.run_coroutine_threadsafe(open_server(), loop).result(30)
    except BaseException:
        loop.call_soon_threadsafe(loop.stop)
        thread.join(10)
        loop.close()
        _forget_keys()
        raise
    _loop, _server, _thread, _config = loop, server, thread, config
    return server.sockets[0].getsockname()[1]


def stop():
    """Closes the server and its sessions and ends the loop's thread, and takes
    the keys out of the environment. Does nothing more when the brain is not running."""
    global _loop, _server, _thread, _config
    _forget_keys()
    if _server is None:
        return
    loop, server, thread = _loop, _server, _thread
    _loop = _server = _thread = _config = None

    async def close():
        server.close()
        await server.wait_closed()
        # The pooled HTTP clients belong to this loop. The CLI closes them when a run ends;
        # here the process lives on, so they are closed with the loop.
        await aclose_all()

    try:
        asyncio.run_coroutine_threadsafe(close(), loop).result(30)
    finally:
        loop.call_soon_threadsafe(loop.stop)
        thread.join(30)
        loop.close()


def is_stop(text):
    """Phase 12: upstream's stop phrases ("stop", "cancel", "never mind", ...), for the app's
    listening loop. Asked only about a sentence said to Freefall; the text is neither kept nor logged."""
    return bool(utterance.is_stop(text))
