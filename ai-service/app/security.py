"""Internal trust boundary and bounded ASGI requests.

Only the trusted backend may call /ai. Authentication must be enforced at this
boundary AND by the backend; an internal credential is not a user identity.
"""
import asyncio
import threading
import time
from collections import deque
from secrets import compare_digest

from fastapi import Header, HTTPException
from starlette.responses import JSONResponse

from app.config import settings


def token_configured() -> bool:
    token = settings.ops_token
    return len(token) >= 32 and token.isascii() and not any(c.isspace() for c in token)


def valid_token(supplied: str | None) -> bool:
    return bool(token_configured() and supplied and compare_digest(
        settings.ops_token.encode("utf-8"), supplied.encode("utf-8")))


def require_internal(x_ops_token: str | None = Header(None, alias="X-Ops-Token")):
    if not valid_token(x_ops_token):
        raise HTTPException(status_code=401, detail="Internal authentication required")


def require_operator(x_operator: str | None = Header(None, alias="X-Operator")) -> str:
    # Java sets this from the authenticated administrator, never from client request headers.
    if not x_operator or not x_operator.isascii() or not x_operator.isdigit() or not 0 < len(x_operator) <= 20 or int(x_operator) < 1:
        raise HTTPException(status_code=400, detail="Trusted administrator identity required")
    return x_operator


class InternalBoundary:
    def __init__(self, app):
        self.app = app
        self._lock = threading.Lock()
        self._starts = deque()
        self._active = 0

    def _admit(self) -> bool:
        now = time.monotonic()
        with self._lock:
            while self._starts and now - self._starts[0] >= 60:
                self._starts.popleft()
            if self._active >= settings.ai_max_concurrent or len(self._starts) >= settings.ai_max_requests_per_minute:
                return False
            self._active += 1
            self._starts.append(now)
            return True

    def _release(self):
        with self._lock:
            self._active -= 1

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http" or not (scope["path"] == "/ai" or scope["path"].startswith("/ai/")):
            return await self.app(scope, receive, send)

        async def reject(code, message, headers=None):
            await JSONResponse({"detail": message}, status_code=code, headers=headers)(scope, receive, send)

        headers = {}
        for name, value in scope["headers"]:
            if name.lower() in (b"x-ops-token", b"content-length") and name.lower() in headers:
                return await reject(400, "Duplicate security header")
            headers[name.lower()] = value.decode("latin-1")
        if not valid_token(headers.get(b"x-ops-token")):
            return await reject(401, "Internal authentication required")
        # Health check must remain inexpensive and independent of business request quota.
        if scope["path"] == "/ai/health" and scope["method"] == "GET":
            return await self.app(scope, receive, send)
        try:
            length = int(headers.get(b"content-length", "0"))
        except ValueError:
            return await reject(400, "Invalid content length")
        if length < 0:
            return await reject(400, "Invalid content length")
        if length > settings.ai_max_body_bytes:
            return await reject(413, "Payload too large")
        if not self._admit():
            return await reject(429, "AI service busy; retry later", {"Retry-After": "60"})
        try:
            # Content-Length alone is untrusted; count received bytes, including chunked bodies,
            # before Starlette/FastAPI deserializes JSON or allocates large Pydantic fields.
            chunks = bytearray()
            deadline = time.monotonic() + 20
            while True:
                try:
                    message = await asyncio.wait_for(receive(), timeout=max(0.01, deadline - time.monotonic()))
                except asyncio.TimeoutError:
                    return await reject(408, "Request timed out")
                if message["type"] == "http.disconnect":
                    return
                if message["type"] != "http.request":
                    continue
                body = message.get("body", b"")
                if len(chunks) + len(body) > settings.ai_max_body_bytes:
                    return await reject(413, "Payload too large")
                chunks.extend(body)
                if not message.get("more_body", False):
                    break
            consumed = False
            async def replay():
                nonlocal consumed
                if not consumed:
                    consumed = True
                    return {"type": "http.request", "body": bytes(chunks), "more_body": False}
                return await receive()
            await self.app(scope, replay, send)
        finally:
            self._release()
