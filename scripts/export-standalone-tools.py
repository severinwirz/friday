"""Writes the tool declarations the app uses without a server (Standalone mode) from the brain's own list.

Run after changing a phone tool in brain/ronie_brain/persona.py:
    cd brain && python ../scripts/export-standalone-tools.py
"""
import json
from pathlib import Path

from ronie_brain import persona

# Tools the phone runs itself (VoiceController.runLocalTool and Standalone.runTool). Everything else needs the server.
PHONE_TOOLS = [
    "look", "clock", "battery", "remember", "recall", "forget", "take_photo", "set_timer", "set_alarm", "navigate",
    "call_contact", "calendar_events", "live_camera", "play_music", "record_video",
]

out = Path(__file__).resolve().parent.parent / "android-app/app/src/main/assets/standalone_tools.json"
functions = [f for f in persona.LIVE_FUNCTIONS if f["name"] in PHONE_TOOLS]
missing = set(PHONE_TOOLS) - {f["name"] for f in functions}
assert not missing, f"not in LIVE_FUNCTIONS: {missing}"
out.write_text(json.dumps(functions, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
print(f"{len(functions)} tools -> {out}")
