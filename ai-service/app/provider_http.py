"""Finite HTTP response consumption for configured model endpoints."""
import json
import time

import httpx


def post_json(url, payload, token, timeout, *, max_bytes=1024 * 1024):
    deadline = time.monotonic() + timeout
    data = bytearray()
    with httpx.Client(timeout=timeout) as client:
        with client.stream("POST", url, json=payload,
                           headers={"Authorization": "Bearer " + token, "Accept-Encoding": "identity"}) as response:
            response.raise_for_status()
            for chunk in response.iter_bytes():
                if time.monotonic() > deadline:
                    raise TimeoutError("Provider response deadline exceeded")
                if len(data) + len(chunk) > max_bytes:
                    raise ValueError("Provider response exceeds limit")
                data.extend(chunk)
    return json.loads(data)


def bounded_lines(response, deadline, *, max_line=65536):
    """Preserve actual network arrival chunks rather than waiting for an unbounded line."""
    pending = bytearray()
    for chunk in response.iter_bytes():
        if time.monotonic() > deadline:
            raise TimeoutError("Provider stream deadline exceeded")
        # Avoid appending a huge provider chunk to pending; consume one line at a time.
        start = 0
        while start < len(chunk):
            end = chunk.find(b"\n", start)
            stop = len(chunk) if end < 0 else end
            if len(pending) + stop - start > max_line:
                raise ValueError("Provider stream line exceeds limit")
            pending.extend(chunk[start:stop])
            if end < 0:
                break
            yield pending.rstrip(b"\r").decode("utf8")
            pending.clear()
            start = end + 1
    if pending:
        # SSE requires a blank-event delimiter. The caller verifies normal completion.
        yield pending.rstrip(b"\r").decode("utf8")
