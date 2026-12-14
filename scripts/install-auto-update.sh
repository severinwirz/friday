#!/bin/bash
# Einmalig auf der VM ausführen: richtet das automatische Update alle 10 Minuten ein.
set -euo pipefail
chmod +x /home/ubuntu/ronie/scripts/vm-auto-update.sh
sudo tee /etc/systemd/system/friday-update.service >/dev/null <<'UNIT'
[Unit]
Description=Friday: neue Version von GitHub holen
After=network-online.target
[Service]
Type=oneshot
ExecStart=/home/ubuntu/ronie/scripts/vm-auto-update.sh
UNIT
sudo tee /etc/systemd/system/friday-update.timer >/dev/null <<'UNIT'
[Unit]
Description=Friday: alle 10 Minuten nach Updates schauen
[Timer]
OnBootSec=2min
OnUnitActiveSec=10min
[Install]
WantedBy=timers.target
UNIT
sudo systemctl daemon-reload
sudo systemctl enable --now friday-update.timer
sudo systemctl start friday-update.service
systemctl is-active ronie-brain && echo "AUTO-UPDATE AKTIV"
