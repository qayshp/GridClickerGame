#!/usr/bin/env bash
# Build the static client and strip the Scala.js source map, which Sites rejects.
# Stop the local game server first on a 4 GB machine: the linker and JVM need the memory.
set -euo pipefail
cd "$(dirname "$0")/../.."

pnpm --filter @workspace/pixel-game build
rm -f artifacts/pixel-game/dist/public/main.js.map

# Static hosting has no game server, so flag the page as solo-only. The client
# then starts the browser simulation immediately instead of attempting a
# WebSocket handshake that cannot succeed. `?ws=wss://host/ws` still opts back in.
node -e '
const fs = require("fs");
const path = "artifacts/pixel-game/dist/public/index.html";
let html = fs.readFileSync(path, "utf8");
if (!html.includes("__pixelGridSolo")) {
  html = html.replace("<head>", "<head>\n  <script>window.__pixelGridSolo = true;</script>");
  fs.writeFileSync(path, html);
}
'
echo "Prepared artifacts/pixel-game/dist/public for deploy (solo flag set, source map removed)."
