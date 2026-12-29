import json
import os
import threading
from collections import deque

_LOCK = threading.Lock()
MAX_LOG_BYTES = 4 * 1024 * 1024


def append(path, record, *, sync=False):
    data = (json.dumps(record, ensure_ascii=False, allow_nan=False) + "\n").encode("utf-8")
    if len(data) > 16384:
        raise ValueError("Log event too large")
    with _LOCK:
        os.makedirs(os.path.dirname(path), exist_ok=True)
        if os.path.exists(path) and os.path.getsize(path) + len(data) > MAX_LOG_BYTES:
            os.replace(path, path + ".1")
        with open(path, "ab") as f:
            f.write(data)
            f.flush()
            if sync:
                os.fsync(f.fileno())


def latest(path, limit):
    """Read a bounded tail, including the last rotated file if necessary."""
    limit = min(max(1, limit), 500)
    result = deque(maxlen=limit)
    with _LOCK:
        for name in (path + ".1", path):
            if not os.path.exists(name):
                continue
            with open(name, "rb") as f:
                f.seek(0, os.SEEK_END)
                size = f.tell()
                f.seek(max(size - MAX_LOG_BYTES, 0))
                if size > MAX_LOG_BYTES:
                    f.readline(16385)  # skip partial boundary
                # Bound even a malformed legacy giant line.
                for line in f.read(MAX_LOG_BYTES).splitlines():
                    if len(line) > 16384:
                        continue
                    try:
                        item = json.loads(line)
                        if isinstance(item, dict):
                            result.append(item)
                    except (UnicodeDecodeError, json.JSONDecodeError):
                        pass
    return list(reversed(result))
