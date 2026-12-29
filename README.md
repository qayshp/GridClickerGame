# Pixel Grid Game

Contributors and agents: first check [which branch is current and what is live](docs/status.md),
then [project rules](AGENTS.md) and [local development](#development).
See the [multiplayer plan](docs/multiplayer-plan.md) for design tradeoffs.

A cooperative/competitive real-time pixel art game built with **Scala.js** (frontend) and **http4s + Cats Effect** (backend), running over WebSockets. The simulation is shared Scala code, so the same rules also run in the browser for solo practice when no server is reachable.

---

## How to Play

Players auto-move every second, but you can take the wheel at any time. Your goal is to rack up points by eating food pellets while avoiding monsters.

### Controls

| Input | Effect |
|---|---|
| Arrow keys / WASD | Steer in that direction (overrides auto-pilot for 4 seconds) |
| Click / tap a cell | Steer toward that cell |
| Swipe on the board | Steer in the swipe direction |
| Space / touch Dash button | Dash up to 3 cells, eating what you cross and phasing through monsters (8 ticks) |

Leave the board alone and the auto-pilot (or Pathfinder, if owned) takes over again.

### Private rooms (multiplayer)

When the page is built with a room server (see [Deployment](#deployment)), a plain visit opens a new private room and writes its code into the address bar, for example `?room=GAME42`.

- Press **🔗 Copy invite link** and send the full link to your friends. Up to **8 players** share one board.
- The first player in the room is the host and gets a **HOST** badge in the player list. Only the host sees **Reset**. If the host leaves for 60 seconds, the longest-connected player becomes host.
- Static pages have no sign-in, so each browser tab joins with its own `Guest-XXXX` name (based on a random per-tab client id).
- Refreshing or losing the connection keeps your body and score for **5 minutes**; the room bar shows **Reconnecting…** while the client retries in the background.
- Rooms live in the server's memory. A server restart or deploy resets live rooms.
- If no room server can be reached, a plain visit falls back to solo practice, including the saved-run prompt when a run exists. An invite link shows **Play solo** instead of switching silently, and a full room or a bad code shows an error with the same button. **Play solo** uses the same solo flow and offers any saved run.

For testing solo practice, use `?debugTick=662`, `?debugPoints=600` or
`?debugAt=4,4`. These overrides are solo-only. Both modes expose the latest
frame as `window.__pixelGridState` (JSON); keep real room data private.

In solo practice the controls row adds **Pause** (or the P key) and a **1×/2×/3×** speed toggle, plus a sound on/off switch. Eating, hits and new waves play short synthesized blips, and hits flash the board red.

- **Yellow pellets** are food. Movement is automatic; the Pathfinder upgrade steers your player toward the nearest pellet.
- **Monsters** roam the grid, occasionally chasing players. Getting caught costs you **5 points** (2 with Ward), breaks your combo, and knocks you to a free neighbouring cell. Four kinds appear:
  - **Grunts** (red) chase about half the time.
  - **Stalkers** (purple) always chase.
  - **Drifters** (blue) never chase but move two cells per tick.
  - **Brutes** (crowned) lead every fifth wave, chase three quarters of the time and hit for double damage.
- **Combos** — eat pellets within two ticks of each other to build a streak. Each step adds **+2 points per pellet**, up to **+12**. The streak is drawn above your player with a decay bar showing how long it has left.
- **Fever** — reaching an 8-streak doubles every pellet you eat while the streak holds. The HUD and canvas call it out so you know when to push.
- **Waves** — a new wave begins every 60 seconds. Each wave adds another monster (maximum 8) and makes pellets worth one more base point (the base caps at 10). Push it higher with Overclock. A banner marks each new wave.
- **Wave modifiers** — every third wave applies a twist: **Gold rush** (pellets ×2), **Swarm** (three extra monsters), **Drought** (the board keeps only half its pellets), or **Fog** (you only see a small area around your player). They cycle in that order.
- **Score** accumulates from moving and eating. Spend points in the Shop to buy upgrades.

---

## Upgrades (Shop)

| Upgrade | Cost | Effect |
|---|---|---|
| Pathfinder ★ | 5 pts | Actively navigates toward the nearest food pellet |
| Sprint ⚡ | 15 pts | Moves 2 squares per tick, consuming both cells |
| Bounty ✦ | 20 pts | Doubles the value of every pellet |
| Magnet ◆ | 25 pts | Pulls a pellet 1 step closer each tick |
| Repel ⊗ | 30 pts | Pushes monsters away if they come within 3 squares |
| Ward ▣ | 35 pts | Monster hits cost 2 points instead of 5 |
| Aura ◉ | 40 pts | Auto-eats adjacent food after moving |
| Feast ✹ | 55 pts | Food is worth 50% more |
| Blink ◈ | 60 pts | Teleports you to a safe cell instead of taking monster damage |
| Sprint II ⚡ | 75 pts | Moves 3 squares per tick |
| Ward II ▣ | 85 pts | Monster hits cost 1 point instead of 2 |
| Magnet II ◆ | 90 pts | Pulls two pellets closer each tick |
| Overclock ⟳ | 60 pts, +50% per level | Repeatable: +1 point per pellet at every level |

### Run objectives

Each run lists five objectives under the players bar. They pay points the first time they complete and reset with the game:

| Objective | Reward |
|---|---|
| Eat 20 pellets | +10 |
| Reach a 6 combo | +15 |
| Survive to wave 5 | +20 |
| Buy 4 upgrades | +15 |
| Dash 10 times | +10 |

### Terrain

- **Pillars** of solid wall break up the open board. Players, monsters and pellets all respect them, and the Pathfinder steers around them.
- **Teleport pads** come in two colours. Stepping on a pad drops you on its partner across the board, with a short cooldown so you do not bounce straight back.

### Timed power-ups

Eating a pellet has an 8% chance to drop a temporary effect that lasts 20 seconds:

| Power-up | Effect |
|---|---|
| Rush | +1 extra step per tick |
| Shield | Absorbs the next monster hits without losing points or combo |
| Frenzy | Every pellet is worth double while it lasts |

Active effects are listed in the top-left of the board and shown in the HUD.

### Hall of fame

The browser keeps your five best runs (name, points and wave) in local storage. They appear as `Best` chips next to the player list and are recorded whenever you reset or prestige, separately from the solo autosave.

### Co-op support

- **Gift** — spend 5 points to give the lowest-scoring online teammate 8. The cooldown is 10 ticks (10 seconds at normal speed). In solo you can help a bot.
- **Guard** — if a teammate is standing next to you when a monster hits, the damage is halved, your combo survives, and every adjacent teammate earns 2 points.

### Prestige

Once you bank **500 points** you can prestige: the run resets (points, upgrades, combo, Overclock), but every pellet is worth **15% more forever**. Each level stacks, the button shows the next level, and solo practice remembers your level in the browser so it survives a reload.

Upgrades are permanent for the session and stack. Overclock is the endless sink: each level
costs 50% more than the last, so there is always a next purchase.

---

## Visual Guide

- **Colored squares** — players. Each player gets a unique color.
- **Yellow dots** — food pellets.
- **Red blocks with eyes** — monsters.
- **`×N`** above a player — current combo streak.
- **Corner badges** on a player square indicate upgrades:
  - ★ top-right (Pathfinder) · ◆ top-left (Magnet) · ⚡ bottom-right (Sprint) · ✦ bottom-left (Bounty)
- **Rings** around a player square:
  - Green inner ring — Aura
  - Blue middle ring — Repel
  - Teal outer ring — Blink
  - Pale steel inset ring — Ward
- **Rose pip** at the bottom of a player square — Feast
- **Wave badge** in the bottom-left of the canvas, plus a banner when a new wave starts.

---

## Reset

The **⟳ Reset Game** button (below the leaderboard) resets all players' scores, combos, and upgrades, respawns food and monsters, resets the wave, and restarts the tick counter. A confirmation dialog appears before anything happens. In a private room only the host sees this button; the server rejects resets from other players.

---

## Tech Stack

| Layer | Technology |
|---|---|
| Game client | Scala.js 1.18 + scalajs-dom |
| Game server | Scala 3.3, http4s-ember, Cats Effect 3, WebSockets; private rooms held in memory |
| Shared simulation | Scala 3 `shared` module (waves, combos, upgrades) |
| Build | SBT + pnpm monorepo |

Play is guest-only: no account, separate API or database is needed. Solo
saves stay in this browser's local storage, not in the room server.

---

## Development

### Prerequisites
Use JDK 21 (CI uses Temurin), sbt (project pins 1.10.11), Node 22.12+ (22.x),
pnpm 10.34.9, Bash and Python 3 (Playwright server). Allow network access
for dependencies. From a clean clone run `pnpm install --frozen-lockfile`.
The preinstall script removes npm and Yarn lockfiles. Use pnpm only.
Check `java -version`, `node --version` and `pnpm --version` in your shell.
The first sbt run may take minutes to download dependencies. No cloud
account, device, browser profile or private file is required.

### Build & Run

Run each block from the root, with separate terminals for services.
For guest rooms leave ALLOWED_ORIGINS unset locally, start the game
server and frontend, then visit http://localhost:24402/ in two independent
browser contexts using the same invite. Check http://localhost:9000/healthz
for status, counts and the build stamp. Use a trusted network: both Vite
and the JVM bind all interfaces. The JVM defaults to 8081; use 9000 to
match Vite and the browser tests.

**Compile the Scala code:**
```bash
cd game && sbt "client/fastLinkJS; server/compile"
```

**Start the game server** (port 9000):
```bash
cd game && SCALA_PORT=9000 sbt "server/run"
```

A Vite page writes `?room=CODE` after joining. Use a separate browser
profile for the copied invite. Don't share raw server logs: they include
room codes and player or connection IDs.

**Start the frontend** (Vite, port 24402):
```bash
PORT=24402 SCALA_PORT=9000 pnpm --filter @workspace/pixel-game dev
```

After recompiling Scala.js, the Vite dev server picks up the new JS automatically — no restart needed. Only restart the game server (`server/run`) after changing server-side Scala.

**Create a production web build:**
```bash
pnpm --filter @workspace/pixel-game build
```

This runs the optimized Scala.js linker before Vite. For a **static** build
use the preparation script below: it also selects solo or a room URL, stamps
the build and removes the source map. The raw Vite build tries same-origin
`/ws` without these settings.

### Tests

The shared rules and engine have a munit suite (`game/shared/src/test`). Run it with:

```bash
cd game && sbt sharedJVM/test
```

The room server has its own munit suite (`game/server/src/test`). It covers room codes, the 8-player cap, separate rooms, reconnect tokens, host transfer and host-only reset, heartbeat timeout, idle cleanup, rate limits and origin checks. A second suite opens real WebSocket clients against an embedded server and checks `Welcome`, `State`, `Error`, room isolation and `/healthz`. Run both with:

```bash
cd game && sbt server/test
```

Build the deployable server jar (used by the Fly.io pipeline) with:

```bash
cd game && sbt server/assembly
# game/server/target/pixel-grid-server.jar
```

GitHub Actions runs `sharedJVM/test` and `server/test`, compiles the client and server, builds the deployable static bundle with `deploy/sites/prepare.sh`, builds the room server jar, and runs a headless browser suite against that bundle on every push and pull request (`.github/workflows/ci.yml`). Each gameplay change ships with rule-level tests, and the CI job is the gate for the branch. The browser suite covers solo play in `e2e/pixel-grid.spec.ts` and, when the room server jar exists, the two-browser room flow in `e2e/rooms.spec.ts` (desktop project only).

Keep port 4173 free to avoid reusing a stale local server, and port 9000 free
for the room server the room spec starts. On Linux CI uses
`pnpm exec playwright install --with-deps chromium` for browser libraries.
The solo suite drives the real build at phone (390×844) and desktop
(1280×900) sizes: solo start, steering, keyboard and touch dash cooldowns, shop,
prestige, autosave/resume, fog, portals and pause. The room spec drives two
browser contexts through create, invite copy, join, shared ticks, steering,
refresh, socket-loss reconnect, host-only reset and gifts. It is skipped with a
reason when the jar is missing. CI uploads only solo PNGs from
`artifacts/pixel-grid-test/e2e` as `pixel-grid-smoke` (7 days). Do not
publish the sibling failure traces. From the root, run:

```bash
unset ALLOWED_ORIGINS
(cd game && sbt -batch sharedJVM/test server/test client/compile server/compile server/assembly)
PIXEL_GRID_WS= BASE_PATH=/ bash deploy/sites/prepare.sh
pnpm exec playwright install chromium   # once
CI=1 pnpm exec playwright test --retries=0
```

Expect both browser projects and one desktop room test, **no skips**.
`CI=1` prevents reusing another server. The tests use a solo bundle with
a loopback `?ws=` override only for the room flow. Rerun the assembly and
preparation steps after source changes; an existing jar may be stale.

Run `pnpm build` separately from the root to typecheck the shell, link the
Scala.js client and compile the Scala server. Run it **before** static
preparation; it overwrites the prepared bundle. On a 4 GB
machine, stop the game server first: the Scala.js linker and a running JVM
together can exceed available memory.

### Local marker check

Optional, after assembling the jar. Use a clean checkout and a trusted
local network. From the root, in separate terminals with the **same**
`PIXEL_GRID_BUILD` (full output of `git rev-parse HEAD`):

```sh
export PIXEL_GRID_BUILD="$(git rev-parse HEAD)"
PIXEL_GRID_WS=ws://127.0.0.1:9000/ws BASE_PATH=/ bash deploy/sites/prepare.sh
python3 -m http.server 4173 --bind 127.0.0.1 --directory artifacts/pixel-game/dist/public
```

```sh
unset ALLOWED_ORIGINS
PIXEL_GRID_BUILD="$(git rev-parse HEAD)" SCALA_PORT=9000 java -jar game/server/target/pixel-grid-server.jar
```

In a third terminal override **all** endpoints so nothing targets production:

```sh
PAGES_URL=http://127.0.0.1:4173/ ROOM_HEALTH_URL=http://127.0.0.1:9000/healthz \
EXPECTED_WS=ws://127.0.0.1:9000/ws EXPECTED_SHA="$(git rev-parse HEAD)" \
VERIFY_ATTEMPTS=1 node scripts/verify-deploy.mjs
```

Expect exit 0; substituting a different full SHA should give exit 1.
Stop both servers with Ctrl-C. Rerun the solo preparation in [Tests](#tests)
before browser tests; this bundle opens rooms by default.

### Solo practice

On a plain visit, if `/ws` is unreachable — for example on a static host — the client starts a
local solo match instead. It boots the same shared `GameState` used by the JVM
server, adds two bots (Nova and Rex), and drives the existing canvas and shop.
The solo loop autosaves the run to local storage on every tick and command, so
a refresh offers to resume the same wave, score, upgrades and objectives.
No server or database is required.

### Deployment

These are the workflows in **this checkout**. Check [current deployment
evidence](docs/status.md#what-is-live) before assuming they run on main.
Obtain owner approval before merging to main, redeploying, changing
secrets or publishing a manual copy. Even a documentation push to main
can clear live rooms. A non-main branch runs CI without these deployments.

- **Static client (GitHub Pages, from Actions):** after CI passes on `main`,
  `.github/workflows/deploy-pages.yml` builds the tested commit with
  `deploy/sites/prepare.sh` at `BASE_PATH=/GridClickerGame/` and publishes
  `artifacts/pixel-game/dist/public` to
  https://qayshp.github.io/GridClickerGame/. It only publishes when the tested
  commit is still the tip of `main`, so the check rejects builds already superseded
  at preflight. The workflow bakes the room server URL into the page: it
  uses the repository variable `PIXEL_GRID_WS` when set, otherwise
  `wss://<app>.fly.dev/ws` from `fly.toml` (or the `FLY_APP_NAME` variable).
  If that server is not reachable, a plain visit still plays solo. The workflow
  also passes the tested commit SHA as `PIXEL_GRID_BUILD`; `prepare.sh` stamps
  it into the page as `window.__pixelGridBuild` and the footer shows its short
  form. With a custom domain, build with `BASE_PATH=/` instead. To republish
  without a new commit, re-run the latest `Deploy to GitHub Pages` run from
  the Actions tab.
- **Room server (Fly.io, from Actions):** after CI passes on `main`,
  `.github/workflows/deploy-fly.yml` builds `game/server/target/pixel-grid-server.jar`
  with `sbt server/assembly` and runs
  `flyctl deploy --remote-only --ha=false --build-arg PIXEL_GRID_BUILD=<tested sha>`
  against the existing Fly app named in `fly.toml`, using
  `game/server/Dockerfile`. The build argument is stored in the image
  environment, so `/healthz` reports it as `build`. It deploys one always-on 256 MB machine in the
  region set by `primary_region` (default `iad`). Rooms live in that process's
  memory, so never scale this app above one machine; each deploy or restart
  starts with empty rooms. Create the Fly app before the first deploy; the
  workflow deploys an existing app and does not create one.
- **Configuration and access:** [fly.toml](fly.toml) sets the defaults
  for `pixel-grid-rooms` (Fly org `qays-poonawala`). The workflow needs the
  app-scoped `FLY_API_TOKEN` repository secret. Request scoped access privately
  from the maintainer. Use the Fly dashboard and GitHub Actions settings for
  approved rotation; never put a token in an issue or build command.
  `FLY_APP_NAME` overrides the target and `PIXEL_GRID_WS` overrides the public
  socket URL. Check `ALLOWED_ORIGINS` and the verifier defaults if these change.
  URLs are visible in HTML, logs and invites; use public endpoints without
  credentials. Fly terminates TLS; production browsers use `wss://`.
- **Verification:** [verify-deploy.yml](.github/workflows/verify-deploy.yml)
  runs after each successful main deployment workflow (unless superseded)
  or on manual dispatch. Inspect the actual `deploy` jobs: even a warning
  followed by a skipped job can leave the parent workflow green. The verifier
  retries while the other service updates. Check for **both** deployments
  and the comparison step, not just a green workflow badge.
  For a read-only check against the default public endpoints, set
  `EXPECTED_SHA` to the full tested main commit and run
  `node scripts/verify-deploy.mjs`. Without it this checks agreement, not
  freshness. The script expects stamped builds and the configured socket;
  unstamped releases will fail. It does not play a room or check cached JS.
- **Manual static copies:** no repository workflow updates Freebuff Sites.
  See [observed versions](docs/status.md#what-is-live). If approved, prepare
  the bundle with `BASE_PATH=/`, `PIXEL_GRID_BUILD` set to the clean revision
  and `PIXEL_GRID_WS=wss://pixel-grid-rooms.fly.dev/ws`. Publish the prepared
  assets via the authorized host using [the manifest](deploy/sites/manifest.json);
  verify the origin allowlist and the resulting page markers separately.
- **Multiplayer plan:** [docs/multiplayer-plan.md](docs/multiplayer-plan.md)
  covers rooms, reconnect, the protocol and the host choice.
- **Connecting the static page to a separate game server:** builds can bake in
  `PIXEL_GRID_WS` (see `deploy/sites/prepare.sh`) or you can append
  `?ws=wss://your-host/ws` to the page URL; a valid override wins over the baked-in URL
  and also works on solo-only static builds. Add `&room=CODE` to join a
  specific room. Without a server URL the page plays solo exactly as before.

## Hosting Costs

Historical planning estimates only. Confirm current pricing and account credits before budgeting.

| What | Cost |
|---|---|
| Static solo site (GitHub Pages or Freebuff Sites) | **$0** |
| Guest multiplayer, Fly.io 256 MB | ≈ **$2.19/month** (within the $5 free usage allowance) |
| Guest multiplayer, Fly.io 512 MB | ≈ **$3.69/month** |
| Render | Free tier sleeps; ≈ **$7/month** always-on |
| Railway | **$5/month minimum** (usage can exceed it) |
| Koyeb | Free tier with card, sleeps when idle |
| Account-backed saves | Not implemented; authentication and storage choices remain open |
| Custom domain | Optional, typically $10–15/year |
