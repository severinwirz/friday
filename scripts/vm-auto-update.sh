#!/bin/bash
# Holt neue Versionen von GitHub und startet das Brain neu, nur wenn sich etwas geändert hat.
# Läuft als root über den systemd-Timer friday-update.timer (alle 10 Minuten).
set -euo pipefail
cd /home/ubuntu/ronie
sudo -u ubuntu git fetch -q origin main
if [ "$(sudo -u ubuntu git rev-parse HEAD)" = "$(sudo -u ubuntu git rev-parse origin/main)" ]; then
  exit 0
fi
sudo -u ubuntu git merge -q --ff-only origin/main
if sudo -u ubuntu git diff --name-only HEAD@{1} HEAD | grep -q '^brain/'; then
  sudo -u ubuntu /home/ubuntu/ronie/brain/.venv/bin/pip install -q /home/ubuntu/ronie/brain
  systemctl restart ronie-brain
  echo "Friday-Brain aktualisiert auf $(sudo -u ubuntu git log --oneline -1)"
fi
