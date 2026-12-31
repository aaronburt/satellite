"""Runs slow work off the main thread and brings the result back to it."""

import logging
from concurrent.futures import ThreadPoolExecutor

from gi.repository import GLib

_pool = ThreadPoolExecutor(max_workers=4, thread_name_prefix="satellite")
_log = logging.getLogger(__name__)


def run(work, done, failed):
    """Calls done(result) or failed(error) on the main thread after work()."""

    def job():
        try:
            result = work()
        except Exception as error:  # noqa: BLE001 (every failure is shown)
            if not hasattr(error, "status"):
                _log.debug("background work failed", exc_info=True)
            GLib.idle_add(_once, failed, error)
        else:
            GLib.idle_add(_once, done, result)

    _pool.submit(job)


def after(milliseconds, callback):
    GLib.timeout_add(milliseconds, _once, callback)


def _once(callback, *args):
    callback(*args)
    return GLib.SOURCE_REMOVE
