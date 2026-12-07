#!/usr/bin/env bash
set -euo pipefail

if ! docker info >/dev/null 2>&1; then
  echo "Docker daemon is not running. Start Docker Desktop first."
  exit 1
fi

docker compose up -d >/dev/null
mvn -q package -DskipTests
python3 scripts/simulate_user_journey.py
