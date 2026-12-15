# Pixel Grid Game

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
| Space | Dash up to 3 cells, eating what you cross and phasing through monsters (8 s cooldown) |

Leave the board alone and the auto-pilot (or Pathfinder, if owned) takes over again.

For inspecting a static build at a later state, solo practice accepts `?debugTick=662`, `?debugPoints=600` and `?debugAt=4,4`; the latest frame is exposed as `window.__pixelGridState` (JSON). These hooks only run in the local solo simulation.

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

The browser keeps your five best runs (name, points and wave) in local storage. They appear as `Best` chips next to the player list and are recorded whenever you reset or prestige, so a run is never lost to a refresh.

### Co-op support

- **Gift** — the gift button sends 5 of your points to the lowest-scoring player, who receives 8. There is a 10-second cooldown. It works in solo too, so you can top up a struggling bot.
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

The **⟳ Reset Game** button (below the leaderboard) resets all players' scores, combos, and upgrades, respawns food and monsters, resets the wave, and restarts the tick counter. A confirmation dialog appears before anything happens.

---

## Tech Stack

| Layer | Technology |
|---|---|
| Game client | Scala.js 1.18 + scalajs-dom |
| Game server | Scala 3.3, http4s-ember, Cats Effect 3, WebSockets |
| Shared simulation | Scala 3 `shared` module (waves, combos, upgrades) |
| API server | Node.js + Express |
| Auth | Replit Auth (OpenID Connect) — guest play needs no login |
| Database | PostgreSQL (optional player persistence) |
| Build | SBT + pnpm monorepo |

The bundled sign-in is Replit's OIDC provider. On Fly/Render/Railway it needs
the issuer/client swapped for that provider (or run guest-only, which needs no
API, database, or login).

---

## Development

### Prerequisites
- Java 21 (GraalVM)
- SBT 1.10+
- Node.js / pnpm

### Build & Run

**Compile the Scala code:**
```bash
cd game && sbt "client/fastLinkJS; server/compile"
```

**Start the game server** (port 9000):
```bash
cd game && SCALA_PORT=9000 sbt "server/run"
```

**Start the API server** (port 8080):
```bash
PORT=8080 pnpm --filter @workspace/api-server dev
```

**Start the frontend** (Vite, port 24402):
```bash
PORT=24402 SCALA_PORT=9000 pnpm --filter @workspace/pixel-game dev
```

After recompiling Scala.js, the Vite dev server picks up the new JS automatically — no restart needed. Only restart the game server (`server/run`) after changing server-side Scala.

**Create a production web build:**
```bash
pnpm --filter @workspace/pixel-game build
```

The production build runs the optimized Scala.js linker before Vite, so it is
self-contained on a fresh checkout.

### Tests

The shared rules and engine have a munit suite (`game/shared/src/test`). Run it with:

```bash
cd game && sbt sharedJVM/test
```

GitHub Actions runs `sharedJVM/test`, compiles the client and server, builds the
deployable static bundle with `deploy/sites/prepare.sh`, and runs a headless
browser smoke suite against that bundle on every push and pull request
(`.github/workflows/ci.yml`). Each gameplay change ships with rule-level tests,
and the CI job is the gate for the branch.

The browser suite drives the real solo build at phone (390×844) and desktop
(1280×900) sizes: solo start, steering, keyboard and touch dash cooldowns, shop,
prestige, autosave/resume, fog, portals and pause. It writes screenshots to `artifacts/pixel-grid-test/e2e`, which CI
uploads as the `pixel-grid-smoke` artifact. Run it locally with:

```bash
bash deploy/sites/prepare.sh
pnpm exec playwright install chromium   # once
pnpm exec playwright test
```

Run `pnpm build` from the repository root to validate TypeScript, build both
services, link the Scala.js client, and compile the Scala server. On a 4 GB
machine, stop the game server first: the Scala.js linker and a running JVM
together can exceed available memory.

### Solo practice

If `/ws` is unreachable — for example on a static host — the client starts a
local solo match instead. It boots the same shared `GameState` used by the JVM
server, adds two bots (Nova and Rex), and drives the existing canvas and shop.
The solo loop autosaves the run to local storage on every tick and command, so
a refresh offers to resume the same wave, score, upgrades and objectives.
No server or database is required.

### Deployment

- **Static solo build (GitHub Pages, from Actions):** after CI passes on
  `main`, `.github/workflows/deploy-pages.yml` builds the tested commit with
  `deploy/sites/prepare.sh` (it strips the source map Sites rejects) at
  `BASE_PATH=/GridClickerGame/` and publishes
  `artifacts/pixel-game/dist/public` to
  https://qayshp.github.io/GridClickerGame/. It only publishes when the tested
  commit is still the tip of `main`, so a failing or superseded build never
  reaches the site. No repository secrets are needed. With a custom domain,
  build with `BASE_PATH=/` instead. To republish without a new commit, re-run
  the latest `Deploy to GitHub Pages` run from the Actions tab.
- **Freebuff Sites copy:** https://gridclicker.freebuff.site (preview:
  https://pixel-grid-3q91gr-preview.freebuff.site) serves the same bundle with
  the worker in `deploy/sites/`. Freebuff Sites has no CLI or token for GitHub
  Actions, so CI cannot update it: run `deploy/sites/prepare.sh` and republish
  from a Freebuff chat with the Sites tools. Both hosts serve the static
  build; it plays solo unless the page is built with a game server URL or
  opened with `?ws=`.
- **Multiplayer plan:** [docs/multiplayer-plan.md](docs/multiplayer-plan.md)
  covers rooms, reconnect, the protocol changes and the host choice.
- **Connecting the static page to a separate game server:** append
  `?ws=wss://your-host/ws` to the static URL. Without it the client uses the
  page's own origin and falls back to solo practice when the socket fails.
- **Full multiplayer:** run the Scala server on a container host that supports
  long-lived WebSockets. Guest play needs no database; the Express API plus
  PostgreSQL/OIDC are only needed for sign-in and saved progress. A small
  always-on instance runs about $2–7/month (for example Fly.io 256–512 MB,
  Render paid, or Railway); the static solo site above is free.

## Hosting Costs

| What | Cost |
|---|---|
| Static solo site (GitHub Pages or Freebuff Sites) | **$0** |
| Guest multiplayer, Fly.io 256 MB | ≈ **$2.19/month** (within the $5 free usage allowance) |
| Guest multiplayer, Fly.io 512 MB | ≈ **$3.69/month** |
| Render | Free tier sleeps; ≈ **$7/month** always-on |
| Railway | **$5/month minimum** (usage can exceed it) |
| Koyeb | Free tier with card, sleeps when idle |
| Login + saved progress | Add PostgreSQL (free tier possible) and swap the Replit OIDC issuer |
| Custom domain | Optional, typically $10–15/year |
