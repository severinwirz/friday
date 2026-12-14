import pytest

from ronie_brain.latency import Latency
from ronie_brain.latency import test_live_models as run_model_test


@pytest.fixture
def latency(settings, home):
    settings.data["live_models"] = ["a-live", "b-live", "c-live"]
    return Latency(settings, home / "latency.db")


def test_stats_have_medians_per_model(latency):
    for ms in (900, 1100, 1000):
        latency.add("a-live", ms)
    latency.add("b-live", 700, "test")
    latency.add("a-live", 0)  # ignored
    by = {m["model"]: m for m in latency.stats()["models"]}
    assert by["a-live"]["voice_ms"] == 1000 and by["a-live"]["voice_count"] == 3
    assert by["b-live"]["test_ms"] == 700 and by["c-live"]["voice_ms"] is None


def test_clearly_faster_model_goes_first_and_failed_last(latency):
    assert latency.choose_fastest({"a-live": 1200, "b-live": None, "c-live": 800}) == ["c-live", "a-live", "b-live"]
    assert latency.settings["live_models"][0] == "c-live"


def test_a_tie_keeps_the_current_model(latency):
    assert latency.choose_fastest({"a-live": 1000, "b-live": 950, "c-live": 1300})[0] == "a-live"


async def test_runs_every_model_and_skips_failures(latency):
    async def timer(key, model):
        if model == "b-live":
            raise RuntimeError("quota")
        return {"a-live": 1000, "c-live": 600}[model]

    results = await run_model_test("k", ["a-live", "b-live", "c-live"], latency, rounds=2, timer=timer)
    assert results == {"a-live": 1000, "b-live": None, "c-live": 600}
    assert {m["model"]: m["test_count"] for m in latency.stats()["models"]}["c-live"] == 2
