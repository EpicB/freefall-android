"""Starts and stops the embedded brain's WebSocket server inside the app.

Chaquopy gives one interpreter per process and cannot restart it, so start()
and stop() restart the server, not Python. The event loop runs on its own
thread. Unlike `freefall.server.serve`, no MCP control socket is opened.
"""

import asyncio
import json
import threading

from freefall.config import load_config
from freefall.providers._http import aclose_all
from freefall.server import Hub, ws_logger
from websockets.asyncio.server import serve as listen

_loop = None
_server = None
_thread = None


def start(owner_token, overrides_json="{}"):
    """Serves on a free loopback port and returns it. `owner_token` is the app's
    random token for this start (at least 32 characters): only a session that
    proves it is served. `overrides_json`: a JSON object for load_config; its
    `stt` is ignored."""
    global _loop, _server, _thread
    if _server is not None:
        raise RuntimeError("the brain is already running")
    if not isinstance(owner_token, str) or len(owner_token) < 32:
        raise ValueError("owner token must be at least 32 characters")
    # The phone turns speech into text itself and sends no audio, so speech-to-text is off
    # whatever the settings say: session.created names no speech service, the app's consent
    # screen lists none, and audio sent anyway is refused before it goes anywhere.
    config = load_config(overrides={**json.loads(overrides_json), "stt": "off"})
    hub = Hub(config, owner_token=owner_token)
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
        raise
    _loop, _server, _thread = loop, server, thread
    return server.sockets[0].getsockname()[1]


def stop():
    """Closes the server and its sessions and ends the loop's thread. Does
    nothing when the brain is not running."""
    global _loop, _server, _thread
    if _server is None:
        return
    loop, server, thread = _loop, _server, _thread
    _loop = _server = _thread = None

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
