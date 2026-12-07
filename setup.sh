#!/bin/sh
# setup.sh — idempotent setup/verification for handler.js + server.js.
# Termux: installs nodejs via pkg. Linux/macOS: never installs anything.
set -eu

cd "$(dirname "$0")"

PORT="${PORT:-8787}"
BASE_URL="http://localhost:${PORT}"
MIN_NODE_MAJOR=18

node_major() {
  node -p 'process.versions.node.split(".")[0]' 2>/dev/null || echo 0
}

node_is_new_enough() {
  command -v node >/dev/null 2>&1 && [ "$(node_major)" -ge "$MIN_NODE_MAJOR" ]
}

# 1. Platform detection (Termux sets PREFIX).
if [ -n "${PREFIX:-}" ]; then
  echo "==> Termux detected (PREFIX=${PREFIX})"
  if node_is_new_enough; then
    echo "==> nodejs already installed ($(node -v)); skipping pkg install"
  else
    echo "==> Installing nodejs via pkg"
    pkg install -y nodejs
  fi
else
  echo "==> Generic Linux/macOS detected; no automatic package installation"
  if ! command -v node >/dev/null 2>&1; then
    echo "ERROR: Node.js is not installed. This script only auto-installs on Termux;" >&2
    echo "       please install Node.js ${MIN_NODE_MAJOR}+ yourself and re-run." >&2
    exit 1
  fi
fi

# 2. Verify node >= 18.
if ! command -v node >/dev/null 2>&1; then
  echo "ERROR: node was not found in PATH after setup." >&2
  exit 1
fi

NODE_VERSION="$(node -v)"
NODE_MAJOR="$(node_major)"
if [ "${NODE_MAJOR}" -lt "${MIN_NODE_MAJOR}" ]; then
  echo "ERROR: Node.js ${MIN_NODE_MAJOR}+ is required but ${NODE_VERSION} was found." >&2
  exit 1
fi
echo "==> Node ${NODE_VERSION} OK (>= ${MIN_NODE_MAJOR})"

if ! command -v curl >/dev/null 2>&1; then
  echo "ERROR: curl is required for the /ping check." >&2
  exit 1
fi

# 3. Start the server (reusing an already healthy one) and probe /ping.
SERVER_PID=""
cleanup() {
  if [ -n "${SERVER_PID}" ]; then
    kill "${SERVER_PID}" 2>/dev/null || true
    wait "${SERVER_PID}" 2>/dev/null || true
  fi
}
trap cleanup EXIT INT TERM

if curl -s -o /dev/null --max-time 2 "${BASE_URL}/ping"; then
  echo "==> A server is already answering on ${BASE_URL}"
else
  echo "==> Starting server: node server.js (PORT=${PORT})"
  PORT="${PORT}" node server.js &
  SERVER_PID=$!
  tries=0
  while [ "${tries}" -lt 50 ]; do
    if curl -s -o /dev/null --max-time 1 "${BASE_URL}/ping"; then
      break
    fi
    tries=$((tries + 1))
    sleep 0.2
  done
fi

echo "==> GET ${BASE_URL}/ping"
curl -i "${BASE_URL}/ping"
echo "==> Done"