import pytest

from ronie_brain.config import Settings
from ronie_brain.food import FoodLog
from ronie_brain.persona import LIVE_FUNCTIONS
from ronie_brain.tools import Tools


@pytest.fixture
def food(tmp_path):
    settings = Settings(tmp_path / "settings.json")
    settings.data["timezone"] = "Europe/Zurich"
    return FoodLog(settings, tmp_path / "food.db")


def test_add_and_sum_a_day(food):
    food.add("Cappuccino", 120, 6, 10, 6, amount="1 Tasse", meal="breakfast")
    food.add("Rösti mit Spiegelei", "650 kcal", "22", "55,5", 38)
    s = food.summary()
    assert [e["food"] for e in s["entries"]] == ["Cappuccino", "Rösti mit Spiegelei"]
    assert s["total"] == {"kcal": 770.0, "protein_g": 28.0, "carbs_g": 65.5, "fat_g": 44.0}


def test_goal_and_yesterday(food):
    food.settings.data["food_goals"] = {"kcal": 2200, "protein": 140}
    food.add("Gipfeli", 230, 5, 25, 12, day="yesterday")
    food.add("Apfel", 80, 0, 20, 0)
    assert food.summary()["kcal_left"] == 2120.0
    assert food.summary("yesterday")["total"]["kcal"] == 230.0
    assert len(food.week()) == 7


def test_undo_last_and_by_id(food):
    first = food.add("Bier", 200, 2, 15, 0)
    food.add("Chips", 500, 6, 50, 30)
    assert food.undo()["removed"] == "Chips"
    assert food.undo(first["id"])["removed"] == "Bier"
    assert food.undo() is None


def test_empty_food_is_refused(food):
    with pytest.raises(ValueError):
        food.add("  ", 100, 1, 1, 1)


def test_csv_export(food):
    food.add('Pizza "Margherita"', 800, 30, 90, 30)
    csv = food.export_csv().splitlines()
    assert csv[0].startswith("datum,")
    assert "Pizza 'Margherita'" in csv[1]


async def test_tools_round_trip(tmp_path, monkeypatch):
    monkeypatch.setenv("RONIE_HOME", str(tmp_path))
    settings = Settings(tmp_path / "settings.json")

    class R:
        pass

    router = R()
    router.settings = settings
    tools = Tools.__new__(Tools)
    tools.router, tools.food = router, None
    r = await tools.run("log_food", {"food": "Müesli", "kcal": 350, "protein_g": 12, "carbs_g": 50, "fat_g": 9})
    assert r["saved"]["food"] == "Müesli" and r["today_total"]["kcal"] == 350.0
    assert (await tools.run("food_summary", {}))["total"]["protein_g"] == 12.0
    assert len((await tools.run("food_summary", {"period": "week"}))["last_7_days"]) == 7
    assert (await tools.run("undo_food", {}))["removed"] == "Müesli"
    assert "error" in await tools.run("log_food", {"food": ""})


def test_food_functions_are_offered_to_the_voice_model():
    names = {f["name"] for f in LIVE_FUNCTIONS}
    assert {"log_food", "food_summary", "undo_food", "log_weight", "weight_summary"} <= names


def test_goals_and_macros_left(food):
    assert food.set_goals(kcal=2200, protein=150, carbs=220, fat=70) == {
        "kcal": 2200.0, "protein": 150.0, "carbs": 220.0, "fat": 70.0}
    food.add("Poulet mit Reis", 600, 45, 70, 12)
    s = food.summary()
    assert s["goals"] == {"kcal": 2200.0, "protein_g": 150.0, "carbs_g": 220.0, "fat_g": 70.0}
    assert (s["kcal_left"], s["protein_left_g"], s["carbs_left_g"], s["fat_left_g"]) == (1600.0, 105.0, 150.0, 58.0)
    assert s["entries"][0]["protein_g"] == 45.0
    assert food.set_goals(fat=0) == {"kcal": 2200.0, "protein": 150.0, "carbs": 220.0}


def test_weight_log_goal_and_delete(food):
    food.set_weight_goal(78)
    first = food.add_weight("84,2", day="2026-11-01")
    food.add_weight(82.5)
    w = food.weights(400)
    assert (w["start_kg"], w["latest_kg"], w["change_kg"], w["to_goal_kg"], w["goal_kg"]) == (84.2, 82.5, -1.7, 4.5, 78.0)
    assert food.delete_weight(first["id"])["removed_kg"] == 84.2
    with pytest.raises(ValueError):
        food.add_weight(5)


async def test_app_tools(tmp_path):
    settings = Settings(tmp_path / "settings.json")

    class R:
        pass

    router = R()
    router.settings = settings
    tools = Tools.__new__(Tools)
    tools.router, tools.food = router, FoodLog(settings, tmp_path / "food.db")
    assert (await tools.run("food_goals", {"kcal": 2000, "protein_g": 140, "weight_goal_kg": 80}))["weight_goal_kg"] == 80.0
    r = await tools.run("log_food", {"food": "Apfel", "kcal": 80, "protein_g": 0, "carbs_g": 20, "fat_g": 0})
    day = await tools.run("food_day", {})
    assert day["total"]["kcal"] == 80.0 and len(day["week"]) == 7 and day["weight"]["goal_kg"] == 80.0
    assert (await tools.run("food_delete", {"id": r["saved"]["id"]}))["removed"] == "Apfel"
    w = await tools.run("log_weight", {"kg": 83})
    assert w["to_goal_kg"] == 3.0
    assert (await tools.run("weight_summary", {}))["latest_kg"] == 83.0
    assert (await tools.run("weight_delete", {"id": w["saved"]["id"]}))["removed_kg"] == 83.0
    assert "error" in await tools.run("log_weight", {"kg": "abc"})
