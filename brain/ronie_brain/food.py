"""Food and body-weight diary, kept on the server next to the memory.

Meals: what the user ate with calories and macros (protein, carbs, fat). The voice model estimates the numbers from
what the user says or a photo from the glasses and calls log_food; the app can add, list and delete entries too.
Weight: one entry per weigh-in, with an optional goal weight. Daily goals (kcal and macros) and the goal weight live
in the settings ("food_goals", "weight_goal"). Days are counted in the user's time zone.
"""
from __future__ import annotations

import sqlite3
import time
from datetime import date, datetime, timedelta
from pathlib import Path

from .config import Settings, data_dir, local_now

SCHEMA = """
CREATE TABLE IF NOT EXISTS meals (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    ts REAL NOT NULL,
    day TEXT NOT NULL,
    meal TEXT NOT NULL DEFAULT '',
    food TEXT NOT NULL,
    amount TEXT NOT NULL DEFAULT '',
    kcal REAL NOT NULL DEFAULT 0,
    protein REAL NOT NULL DEFAULT 0,
    carbs REAL NOT NULL DEFAULT 0,
    fat REAL NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS meals_day ON meals(day);
CREATE TABLE IF NOT EXISTS weights (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    ts REAL NOT NULL,
    day TEXT NOT NULL,
    kg REAL NOT NULL,
    note TEXT NOT NULL DEFAULT ''
);
CREATE INDEX IF NOT EXISTS weights_day ON weights(day);
"""

MEALS = ("breakfast", "lunch", "dinner", "snack")
GOAL_KEYS = ("kcal", "protein", "carbs", "fat")
MIN_KG, MAX_KG = 20.0, 400.0


def _num(value) -> float:
    try:
        return max(0.0, round(float(str(value).replace(",", ".").split()[0]), 1))
    except (ValueError, IndexError):
        return 0.0


class FoodLog:
    def __init__(self, settings: Settings, path: Path | None = None) -> None:
        self.settings = settings
        self.db = sqlite3.connect(path or data_dir() / "food.db", check_same_thread=False)
        self.db.row_factory = sqlite3.Row
        self.db.executescript(SCHEMA)
        self.db.commit()

    # ---------- days ----------

    def _today(self) -> date:
        return local_now(self.settings).date()

    def _day(self, text: str = "") -> str:
        """'' or 'today' -> today; 'yesterday' -> yesterday; or a YYYY-MM-DD date."""
        text = (text or "").strip().lower()
        if text in ("", "today", "heute"):
            return self._today().isoformat()
        if text in ("yesterday", "gestern"):
            return (self._today() - timedelta(days=1)).isoformat()
        try:
            return date.fromisoformat(text[:10]).isoformat()
        except ValueError:
            return self._today().isoformat()

    # ---------- goals ----------

    def goals(self) -> dict:
        raw = self.settings.data.get("food_goals") or {}
        return {k: float(raw[k]) for k in GOAL_KEYS if raw.get(k)}

    def set_goals(self, **values) -> dict:
        """kcal, protein, carbs, fat: a number sets it, 0 clears it, None leaves it as it is."""
        goals = dict(self.settings.data.get("food_goals") or {})
        for k in GOAL_KEYS:
            if values.get(k) is None:
                continue
            n = _num(values[k])
            if n > 0:
                goals[k] = n
            else:
                goals.pop(k, None)
        # Settings.update merges dicts (a removed goal would stay), so replace the whole entry.
        self.settings.data["food_goals"] = goals
        self.settings.save()
        return self.goals()

    # ---------- meals ----------

    def add(self, food: str, kcal=0, protein=0, carbs=0, fat=0, amount: str = "", meal: str = "",
            day: str = "") -> dict:
        food = (food or "").strip()
        if not food:
            raise ValueError("no food given")
        meal = meal.strip().lower() if meal and meal.strip().lower() in MEALS else self._guess_meal()
        row = (time.time(), self._day(day), meal, food, (amount or "").strip(),
               _num(kcal), _num(protein), _num(carbs), _num(fat))
        cur = self.db.execute(
            "INSERT INTO meals (ts, day, meal, food, amount, kcal, protein, carbs, fat) VALUES (?,?,?,?,?,?,?,?,?)", row)
        self.db.commit()
        return {"id": cur.lastrowid, "day": row[1], "meal": meal, "food": food, "amount": row[4], "kcal": row[5],
                "protein_g": row[6], "carbs_g": row[7], "fat_g": row[8]}

    def _guess_meal(self) -> str:
        hour = local_now(self.settings).hour
        if 5 <= hour < 11:
            return "breakfast"
        if 11 <= hour < 15:
            return "lunch"
        if 17 <= hour < 22:
            return "dinner"
        return "snack"

    def entries(self, day: str = "") -> list[sqlite3.Row]:
        return self.db.execute("SELECT * FROM meals WHERE day = ? ORDER BY ts", (self._day(day),)).fetchall()

    def summary(self, day: str = "") -> dict:
        d = self._day(day)
        rows = self.entries(d)
        total = {k: round(sum(r[k] for r in rows), 1) for k in GOAL_KEYS}
        goals = self.goals()
        out = {
            "day": d,
            "entries": [{"id": r["id"], "meal": r["meal"], "food": r["food"], "amount": r["amount"], "kcal": r["kcal"],
                         "protein_g": r["protein"], "carbs_g": r["carbs"], "fat_g": r["fat"],
                         "time": datetime.fromtimestamp(r["ts"]).strftime("%H:%M")} for r in rows],
            "total": {"kcal": total["kcal"], "protein_g": total["protein"], "carbs_g": total["carbs"],
                      "fat_g": total["fat"]},
            "goals": {"kcal": goals.get("kcal", 0), "protein_g": goals.get("protein", 0),
                      "carbs_g": goals.get("carbs", 0), "fat_g": goals.get("fat", 0)},
        }
        if goals.get("kcal"):
            out["goal_kcal"] = goals["kcal"]
            out["kcal_left"] = round(goals["kcal"] - total["kcal"], 1)
        for k in ("protein", "carbs", "fat"):
            if goals.get(k):
                out[f"{k}_left_g"] = round(goals[k] - total[k], 1)
        return out

    def week(self) -> list[dict]:
        today = self._today()
        days = [(today - timedelta(days=i)).isoformat() for i in range(6, -1, -1)]
        return [{"day": d, **self.summary(d)["total"]} for d in days]

    def undo(self, entry_id: int | None = None) -> dict | None:
        if entry_id:
            row = self.db.execute("SELECT * FROM meals WHERE id = ?", (int(entry_id),)).fetchone()
        else:
            row = self.db.execute("SELECT * FROM meals ORDER BY ts DESC LIMIT 1").fetchone()
        if row is None:
            return None
        self.db.execute("DELETE FROM meals WHERE id = ?", (row["id"],))
        self.db.commit()
        return {"removed": row["food"], "day": row["day"], "kcal": row["kcal"]}

    # ---------- weight ----------

    def weight_goal(self) -> float:
        try:
            return float(self.settings.data.get("weight_goal") or 0)
        except (TypeError, ValueError):
            return 0.0

    def set_weight_goal(self, kg) -> float:
        n = _num(kg)
        self.settings.data["weight_goal"] = n if MIN_KG <= n <= MAX_KG else 0
        self.settings.save()
        return self.weight_goal()

    def add_weight(self, kg, day: str = "", note: str = "") -> dict:
        n = _num(kg)
        if not MIN_KG <= n <= MAX_KG:
            raise ValueError(f"weight must be between {MIN_KG:g} and {MAX_KG:g} kg")
        d = self._day(day)
        cur = self.db.execute("INSERT INTO weights (ts, day, kg, note) VALUES (?,?,?,?)",
                              (time.time(), d, n, (note or "").strip()))
        self.db.commit()
        return {"id": cur.lastrowid, "day": d, "kg": n}

    def delete_weight(self, entry_id) -> dict | None:
        row = self.db.execute("SELECT * FROM weights WHERE id = ?", (int(entry_id),)).fetchone()
        if row is None:
            return None
        self.db.execute("DELETE FROM weights WHERE id = ?", (row["id"],))
        self.db.commit()
        return {"removed_kg": row["kg"], "day": row["day"]}

    def weights(self, days: int = 365) -> dict:
        since = (self._today() - timedelta(days=max(1, int(days)))).isoformat()
        rows = self.db.execute("SELECT * FROM weights WHERE day >= ? ORDER BY day, ts", (since,)).fetchall()
        entries = [{"id": r["id"], "day": r["day"], "kg": r["kg"], "note": r["note"]} for r in rows]
        goal = self.weight_goal()
        out: dict = {"entries": entries, "goal_kg": goal}
        if entries:
            first, last = entries[0]["kg"], entries[-1]["kg"]
            out.update({"latest_kg": last, "latest_day": entries[-1]["day"], "start_kg": first,
                        "change_kg": round(last - first, 1)})
            if goal:
                out["to_goal_kg"] = round(last - goal, 1)
        return out

    # ---------- export ----------

    def export_csv(self) -> str:
        lines = ["datum,zeit,mahlzeit,essen,menge,kcal,protein_g,kohlenhydrate_g,fett_g"]
        for r in self.db.execute("SELECT * FROM meals ORDER BY ts"):
            when = datetime.fromtimestamp(r["ts"]).strftime("%H:%M")
            food = r["food"].replace('"', "'")
            amount = r["amount"].replace('"', "'")
            lines.append(f'{r["day"]},{when},{r["meal"]},"{food}","{amount}",{r["kcal"]},{r["protein"]},'
                         f'{r["carbs"]},{r["fat"]}')
        return "\n".join(lines) + "\n"
