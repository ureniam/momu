#!/usr/bin/env bash
set -euo pipefail
cd /root/momu-broker

# Load private environment variables (MOMU_ADMIN_USER, MOMU_ADMIN_PASS, etc.)
if [ -f /root/momu-broker/.env ]; then
  set -a
  . /root/momu-broker/.env
  set +a
fi

export MOMU_PUBLIC_URL="${MOMU_PUBLIC_URL:-https://mk.momumo.shop}"
export MOMU_AUTH_ENABLED="${MOMU_AUTH_ENABLED:-true}"
export MOMU_ALLOW_SIGNUP="${MOMU_ALLOW_SIGNUP:-true}"
export MOMU_DB_PATH="/root/momu-broker/momu.db"
export MOMU_MEDIA_DIR="/root/momu-broker/media"
export MOMU_COLAB_DIR="/root/momu-broker/colab"

while true; do
  echo "[$(date -u +%FT%TZ)] Starting MoMu Broker on 0.0.0.0:8095..."
  /root/momu-broker/venv/bin/uvicorn app:app --host 0.0.0.0 --port 8095 --ws-ping-interval 20 --ws-ping-timeout 20 || true
  echo "[$(date -u +%FT%TZ)] MoMu Broker exited; restarting in 2s..."
  sleep 2
done
