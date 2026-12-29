"""Bounded, privacy-preserving service telemetry.

No question text, user identifiers, personal data, or provider error payloads
are persisted. Statistics group requests by an allowlisted business topic;
counts refer to this process's service lifetime/last 30 days, not all history.
"""
import logging
import os
import threading
import time
import uuid
from collections import Counter, defaultdict, deque
from contextlib import contextmanager
from datetime import date, datetime, timedelta

from app.config import settings
from app.jsonl import append

logger = logging.getLogger("rag.trace")
METRICS_DIR = settings.metrics_dir
EVENT_FILE = os.path.join(METRICS_DIR, "events.jsonl")
_lock = threading.Lock()
_state = {"total": 0, "answered": 0, "refused": 0,
          "by_day": defaultdict(lambda: {"total": 0, "answered": 0, "refused": 0}),
          "modes": Counter(), "questions": Counter(), "misses": deque(maxlen=200)}
_TOPICS = ("退款", "订单", "实名认证", "登录", "发布", "求购", "搜索", "交易", "举报", "纠纷", "面交", "估价", "教材", "付款", "评价")


class Trace:
    def __init__(self, name):
        self.name, self.trace_id, self.started = name, uuid.uuid4().hex[:12], time.perf_counter()

    def update(self, fields=None, **kwargs):
        # Deliberately do not store arbitrary input/derived query text.
        return None

    def finish(self):
        logger.info("trace=%s op=%s cost=%dms", self.trace_id, self.name,
                    round((time.perf_counter() - self.started) * 1000))


@contextmanager
def trace_span(name):
    trace = Trace(name)
    try:
        yield trace
    finally:
        trace.finish()


def _topic(question):
    return next((topic for topic in _TOPICS if topic in question), "其他问题")


def record_event(kind, question, refused, hits, mode):
    today = date.today().isoformat()
    topic = _topic(question)
    confidence = hits[0].confidence if hits else 0.0
    now = datetime.now().isoformat(timespec="seconds")
    with _lock:
        _state["total"] += 1
        _state["by_day"][today]["total"] += 1
        cutoff = (date.today() - timedelta(days=30)).isoformat()
        for day in list(_state["by_day"]):
            if day < cutoff:
                del _state["by_day"][day]
        if refused:
            _state["refused"] += 1
            _state["by_day"][today]["refused"] += 1
            _state["misses"].append({"question": topic, "at": now, "confidence": confidence})
        else:
            _state["answered"] += 1
            _state["by_day"][today]["answered"] += 1
        _state["modes"][mode] += 1
        _state["questions"][topic] += 1
    try:
        append(EVENT_FILE, {"kind": kind, "question": topic, "refused": refused,
                            "mode": mode, "confidence": confidence, "at": now})
    except OSError:
        logger.warning("Unable to persist telemetry event")


def summary(days=7):
    with _lock:
        total, answered = _state["total"], _state["answered"]
        return {"total": total, "answered": answered, "refused": _state["refused"],
                "successRate": round(answered / total, 4) if total else 0.0,
                "refuseRate": round(_state["refused"] / total, 4) if total else 0.0,
                "modes": dict(_state["modes"]), "scope": "current-process",
                "byDay": {day: dict(values) for day, values in sorted(_state["by_day"].items())[-days:]}}


def top_questions(limit=10):
    with _lock:
        counter = _state["questions"].copy()
    total = sum(counter.values()) or 1
    return [{"question": q, "count": c, "ratio": round(c / total, 4)} for q, c in counter.most_common(limit)]


def misses(limit=50):
    with _lock:
        return list(reversed(_state["misses"]))[:limit]
