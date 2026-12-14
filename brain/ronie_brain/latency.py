"""How fast Friday answers: real answer times from the phone, plus a test that times every Gemini Live model.

The phone measures, for every voice answer, the time from the end of the user's speech to Friday's first sound
(`ms` in the "answer" event). Those land here per model. The test opens a short Live session per model from this
server, asks for one word and times the first audio, so models that aren't in use get a number too. Picking the
fastest moves it to the front of `live_models`, the order the phone tries them in.
"""
from __future__ import annotations

import asyncio
import json
import logging
import sqlite3
import statistics
import time
from pathlib import Path

from .config import Settings, data_dir

log = logging.getLogger("ronie.latency")

LIVE_KEY_URL = (
    "wss://generativelanguage.googleapis.com/ws/"
    "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key={key}"
)
TEST_PROMPT = "Antworte nur mit einem Wort: Hallo."
TEST_ROUNDS = 3
TEST_TIMEOUT_S = 15
# The model in front keeps its place unless another is clearly faster: 3.8-live hears names better, so a tie
# shouldn't push it out for a model that is only a few milliseconds quicker.
CLEARLY_FASTER_MS = 150

SCHEMA = """
CREATE TABLE IF NOT EXISTS answer_times (
    id INTEGER PRIMARY KEY, ts REAL NOT NULL, model TEXT NOT NULL, ms INTEGER NOT NULL, kind TEXT NOT NULL
);
"""


class Latency:
    def __init__(self, settings: Settings, path: Path | None = None) -> None:
        self.settings = settings
        self.db = sqlite3.connect(path or data_dir() / "latency.db", check_same_thread=False)
        self.db.row_factory = sqlite3.Row
        self.db.executescript(SCHEMA)

    def add(self, model: str, ms: int, kind: str = "voice") -> None:
        if not model or ms <= 0 or ms > 60_000:
            return
        self.db.execute("INSERT INTO answer_times (ts, model, ms, kind) VALUES (?, ?, ?, ?)", (time.time(), model, ms, kind))
        self.db.commit()

    def stats(self, days: int = 14) -> dict:
        """Median and count per model over the last `days`, real answers and test runs apart."""
        since = time.time() - days * 86400
        rows = self.db.execute("SELECT model, ms, kind FROM answer_times WHERE ts >= ?", (since,)).fetchall()
        per: dict[str, dict[str, list[int]]] = {}
        for r in rows:
            per.setdefault(r["model"], {}).setdefault(r["kind"], []).append(r["ms"])
        models = []
        for name in list(self.settings["live_models"]) + [m for m in per if m not in self.settings["live_models"]]:
            kinds = per.get(name, {})
            voice, test = kinds.get("voice", []), kinds.get("test", [])
            models.append({
                "model": name,
                "voice_ms": int(statistics.median(voice)) if voice else None, "voice_count": len(voice),
                "test_ms": int(statistics.median(test)) if test else None, "test_count": len(test),
            })
        return {"models": models, "active": (self.settings["live_models"] or [""])[0], "days": days}

    def choose_fastest(self, results: dict[str, int | None]) -> list[str]:
        """Reorders live_models: fastest working model first, unless the current first is within CLEARLY_FASTER_MS.
        Models that failed the test go last, in their old order. Saves and returns the new order."""
        order = list(self.settings["live_models"])
        timed = {m: ms for m, ms in results.items() if ms is not None}
        if not timed:
            return order
        current = order[0] if order else None
        best = min(timed, key=timed.get)
        if current in timed and timed[current] - timed[best] < CLEARLY_FASTER_MS:
            best = current
        working = sorted((m for m in order if m in timed and m != best), key=lambda m: timed[m])
        failed = [m for m in order if m not in timed and m != best]
        new = [best] + working + failed
        if new != order:
            self.settings.update({"live_models": new})
            log.info("live models reordered by speed: %s", new)
        return new


async def time_live_model(api_key: str, model: str, prompt: str = TEST_PROMPT) -> int:
    """Milliseconds from sending one short text turn to the first audio from `model` over the Live API."""
    import websockets  # comes with uvicorn[standard]

    async with websockets.connect(LIVE_KEY_URL.format(key=api_key), max_size=None, open_timeout=TEST_TIMEOUT_S) as ws:
        await ws.send(json.dumps({"setup": {"model": f"models/{model}",
                                            "generationConfig": {"responseModalities": ["AUDIO"]}}}))
        while True:
            msg = json.loads(await ws.recv())
            if "setupComplete" in msg:
                break
        await ws.send(json.dumps({"clientContent": {
            "turns": [{"role": "user", "parts": [{"text": prompt}]}], "turnComplete": True}}))
        sent = time.perf_counter()
        while True:
            msg = json.loads(await ws.recv())
            parts = (msg.get("serverContent") or {}).get("modelTurn", {}).get("parts", [])
            if any("inlineData" in p for p in parts):
                return int((time.perf_counter() - sent) * 1000)
            if (msg.get("serverContent") or {}).get("turnComplete"):
                raise RuntimeError("answered without audio")


async def test_live_models(api_key: str, models: list[str], latency: Latency, rounds: int = TEST_ROUNDS,
                           timer=time_live_model) -> dict[str, int | None]:
    """Times every model `rounds` times (one after another, so they don't slow each other) and records each run.
    Returns the median per model, or None for a model that didn't answer."""
    out: dict[str, int | None] = {}
    for model in models:
        times = []
        for _ in range(rounds):
            try:
                ms = await asyncio.wait_for(timer(api_key, model), TEST_TIMEOUT_S)
            except Exception as e:  # a model that's gone or over its quota just doesn't get a time
                log.info("latency test: %s failed: %s", model, e)
                break
            times.append(ms)
            latency.add(model, ms, "test")
        out[model] = int(statistics.median(times)) if times else None
    return out
