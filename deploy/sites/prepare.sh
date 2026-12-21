#!/usr/bin/env bash
# Build the static client and strip the Scala.js source map, which Sites rejects.
# Stop the local game server first on a 4 GB machine: the linker and JVM need the memory.
#
# PIXEL_GRID_WS (optional) bakes the room server URL into the page, for example
#   PIXEL_GRID_WS="wss://pixel-grid-rooms.fly.dev/ws" bash deploy/sites/prepare.sh
# Without it the bundle is solo-only; `?ws=wss://host/ws` still works on any build.
# PIXEL_GRID_BUILD (optional) stamps the commit the page was built from, for
# example PIXEL_GRID_BUILD="$(git rev-parse HEAD)". It is exposed as
# window.__pixelGridBuild and shown in the footer; the default is "local".
set -euo pipefail
cd "$(dirname "$0")/../.."

PIXEL_GRID_WS="$(printf '%s' "${PIXEL_GRID_WS:-}" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//')"
if [ -n "$PIXEL_GRID_WS" ]; then
  # Fail before the slow Scala.js build on an unusable server URL.
  PIXEL_GRID_WS="$PIXEL_GRID_WS" node -e '
const ws = process.env.PIXEL_GRID_WS || "";
let ok = false;
if (ws && !/\s/.test(ws)) {
  try {
    const u = new URL(ws);
    ok = (u.protocol === "ws:" || u.protocol === "wss:") && Boolean(u.hostname);
  } catch {}
}
if (!ok) {
  console.error("PIXEL_GRID_WS must be a valid ws:// or wss:// URL (got: " + ws + ")");
  process.exit(1);
}
'
fi

PIXEL_GRID_BUILD="$(printf '%s' "${PIXEL_GRID_BUILD:-}" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//')"
if [ -z "$PIXEL_GRID_BUILD" ]; then
  PIXEL_GRID_BUILD="local"
fi
if ! printf '%s' "$PIXEL_GRID_BUILD" | grep -Eq '^[A-Za-z0-9._-]{1,64}$'; then
  echo "PIXEL_GRID_BUILD must be 1-64 characters of letters, digits, '.', '_' or '-' (got: $PIXEL_GRID_BUILD)" >&2
  exit 1
fi

pnpm --filter @workspace/pixel-game build
rm -f artifacts/pixel-game/dist/public/main.js.map

# Inject the build stamp plus either the solo flag or the game server URL.
# A page with a server URL still falls back to solo play when that server
# cannot be reached.
PIXEL_GRID_WS="$PIXEL_GRID_WS" PIXEL_GRID_BUILD="$PIXEL_GRID_BUILD" node -e '
const fs = require("fs");
const path = "artifacts/pixel-game/dist/public/index.html";
const ws = (process.env.PIXEL_GRID_WS || "").trim();
const build = (process.env.PIXEL_GRID_BUILD || "local").trim();
let html = fs.readFileSync(path, "utf8");
if (!html.includes("__pixelGridBuild")) {
  const mode = ws
    ? "window.__pixelGridWs = " + JSON.stringify(ws) + ";"
    : "window.__pixelGridSolo = true;";
  const inject = "window.__pixelGridBuild = " + JSON.stringify(build) + ";" + mode;
  html = html.replace("<head>", "<head>\n  <script>" + inject + "</script>");
  fs.writeFileSync(path, html);
}
'
if [ -n "$PIXEL_GRID_WS" ]; then
  echo "Prepared artifacts/pixel-game/dist/public for deploy (build: ${PIXEL_GRID_BUILD}, game server: ${PIXEL_GRID_WS}, source map removed)."
else
  echo "Prepared artifacts/pixel-game/dist/public for deploy (build: ${PIXEL_GRID_BUILD}, solo flag set, source map removed)."
fi
