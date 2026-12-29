import logging
import os
from contextlib import asynccontextmanager, ExitStack

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

from app.config import settings
from app.deps import knowledge
from app.security import InternalBoundary, token_configured
from app.routers import assist, chat, chat_stream, embed, health, index, moderate, ops, search, vision
from app.process_lock import ProcessLock

logger = logging.getLogger(__name__)


@asynccontextmanager
async def lifespan(_: FastAPI):
    # In-memory vectors/KB have one owning process. A file lock on the persistent
    # index volume makes a second worker fail instead of silently serving stale data.
    if not token_configured():
        raise RuntimeError("OPS_TOKEN must be an explicitly configured strong ASCII token of at least 32 characters")
    with ExitStack() as locks:
        for directory in sorted({os.path.realpath(settings.index_dir), os.path.realpath(settings.knowledge_dir)}):
            locks.enter_context(ProcessLock(directory))
        knowledge.load()
        yield


# Internal API only; no browser CORS and no public interactive documentation.
app = FastAPI(title="校园二手交易平台 AI 服务", version="0.2.0", lifespan=lifespan,
              docs_url=None, redoc_url=None, openapi_url=None)
app.add_middleware(InternalBoundary)


@app.exception_handler(RequestValidationError)
async def validation_error(_: Request, exc: RequestValidationError):
    # Pydantic v2 error details include raw input, potentially a photo or personal records.
    return JSONResponse({"detail": "Invalid AI request"}, status_code=422)


@app.exception_handler(Exception)
async def unexpected_error(_: Request, exc: Exception):
    logger.error("AI request failed: %s", type(exc).__name__)
    return JSONResponse({"detail": "AI service temporarily unavailable"}, status_code=503)


for module in (health, embed, index, search, chat, chat_stream, assist, moderate, vision, ops):
    app.include_router(module.router)
