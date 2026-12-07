#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BACKEND_PID=""

cleanup() {
  echo ""
  echo "Shutting down CasinoCore dev servers..."
  if [[ -n "${BACKEND_PID}" ]] && kill -0 "${BACKEND_PID}" 2>/dev/null; then
    kill "${BACKEND_PID}" 2>/dev/null || true
    wait "${BACKEND_PID}" 2>/dev/null || true
  fi
}

trap cleanup EXIT INT TERM

cd "${ROOT_DIR}"

if ! docker info >/dev/null 2>&1; then
  echo "Error: Docker is not running. Please start Docker Desktop and retry."
  exit 1
fi

echo "1/4 Starting Docker infrastructure (Postgres, Redis, RabbitMQ)..."
docker compose up -d

if [[ ! -d "${ROOT_DIR}/casino-frontend/node_modules" ]]; then
  echo "2/4 Installing frontend dependencies..."
  (cd "${ROOT_DIR}/casino-frontend" && npm install)
else
  echo "2/4 Frontend dependencies already installed."
fi

if lsof -i :8080 -sTCP:LISTEN >/dev/null 2>&1; then
  echo "3/4 Port 8080 is already listening; reusing existing backend."
else
  echo "3/4 Starting Spring Boot backend on http://localhost:8080 ..."
  chmod +x "${ROOT_DIR}/mvnw"
  bash "${ROOT_DIR}/mvnw" spring-boot:run > "${ROOT_DIR}/.dev-backend.log" 2>&1 &
  BACKEND_PID=$!

  echo -n "Waiting for backend to be ready"
  for _ in $(seq 1 60); do
    if ! kill -0 "${BACKEND_PID}" 2>/dev/null; then
      echo ""
      echo "Backend exited unexpectedly. Last 40 lines of .dev-backend.log:"
      tail -n 40 "${ROOT_DIR}/.dev-backend.log"
      exit 1
    fi
    STATUS="$(curl -s -o /dev/null -w "%{http_code}" http://localhost:8080/api/wallet/balance || true)"
    if [[ "${STATUS}" == "200" || "${STATUS}" == "401" ]]; then
      echo " ready!"
      break
    fi
    echo -n "."
    sleep 2
  done

  STATUS="$(curl -s -o /dev/null -w "%{http_code}" http://localhost:8080/api/wallet/balance || true)"
  if [[ "${STATUS}" != "200" && "${STATUS}" != "401" ]]; then
    echo ""
    echo "Timed out waiting for backend on :8080. Check .dev-backend.log."
    exit 1
  fi
fi

echo "4/4 Starting Vite frontend on http://localhost:5173 (Ctrl+C stops both)..."
echo "    Backend logs: ${ROOT_DIR}/.dev-backend.log"
cd "${ROOT_DIR}/casino-frontend"
npm run dev
