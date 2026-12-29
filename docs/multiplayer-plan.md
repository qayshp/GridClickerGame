# Multiplayer Plan

See [status](status.md) for verification. Provider limits and prices below are historical design inputs, not current guarantees.

Status: first stage built. Date: 2026-12-15.
Scope: real-time multiplayer for Pixel Grid on the JVM room server, with Fly.io for the server and GitHub Pages for the static client.

## 1. Goal

Let 2 to 8 players share one board at one tick per second.

- Players join through an invite link with a short room code, for example
  `GAME42`.
- Scores, shops, gifts and monsters are shared, as they are today.
- A dropped player can return to the same run for five minutes.
- The server is the only authority for state.
- Solo practice stays as it is on static hosts.
- No login is needed to play. Saved progress stays optional.

Stage 1 is done when two real browsers play one room through a public
WebSocket URL, a refresh returns the same player, and the room continues when
one player leaves.

## 2. Where we are

| Piece | Current state |
|---|---|
| Shared engine | `game/shared/.../GameState.scala` runs on the JVM and in the browser |
| JVM server | `game/server/.../Server.scala` serves `/ws?room=CODE` and `/healthz`; `RoomRegistry.scala` owns one `GameState` per room |
| Protocol | `ClientMsg` in, `ServerMsg` envelope out (`Welcome`, `State`, `Error`, `HostChanged`) |
| Client | `RoomClient.scala` + `RoomBar.scala` handle rooms, invite links, heartbeats and reconnect backoff; solo uses `SoloSession` |
| Static hosts | GitHub Pages and FreeBuff Sites serve the bundle; solo works without a server, and Pages bakes in the Fly URL when configured |
| Deployment | `game/server/Dockerfile`, `fly.toml`, `.github/workflows/deploy-fly.yml` and `deploy-pages.yml` |
| Persistence | None wired: rooms live in memory and solo saves stay in browser local storage; the legacy `PlayerStore` hook is removed |

Reported during planning (revision unspecified): one `ServerState` frame with 3 players, 20 pellets and 3
monsters is **1.6 KB**. A player object is about 170 bytes, so 8 players is
about 2.4 KB per frame. At 1 Hz this is far below the 16 KiB realtime message
limit.

Built in this stage:

1. **Private rooms.** Every room has its own `GameState`, 6-character code
   (`GAME42` style), 8-player cap, host and reconnect tokens. A 9th join gets
   `RoomFull`.
2. **Invite links.** A plain visit creates a room and writes `?room=CODE` into
   the address bar. **🔗 Copy invite link** copies the full URL.
3. **Reconnect.** The client keeps a token in `sessionStorage`; a guest body
   stays away for 5 minutes and returns to the same position and score.
4. **Host rules.** The first player is host, carries a **HOST** badge, and is
   the only one who sees **Reset**. After 60 seconds away, the
   longest-connected player becomes host and clients get `HostChanged`.
5. **Guards.** Heartbeat timeout (30 s), rate limit (20 msg/s, burst 40, close
   above 100/s), origin check, and idle room cleanup after 10 minutes without
   connections.
6. **Deployment pipelines.** CI tests the shared rules and room server; after
   CI passes on `main`, one workflow builds and deploys the jar to Fly.io and
   another builds and deploys the static client to GitHub Pages.

The room flow was also checked locally in two headless Chromium pages against
the fat jar: create and join by invite link, shared ticks and steering,
host-only reset, copy invite link, refresh, reconnect after a server restart,
and offline solo fallback. The committed two-browser test in CI now covers the
main two-window flow; offline solo fallback and reconnect after a server
restart were part of that local check only.

Still open: a load test, the gift target picker, ping display, and saved
progress across restarts.

## 3. Constraints

- **GitHub Pages:** static files only. It cannot host the JVM server.
- **FreeBuff Sites:** static assets plus a Worker, with no long-lived process
  and no background timer, so it cannot run a 1 Hz simulation.
- **FreeBuff Sites realtime:** a room bus with 32 connections per room, 128 per
  environment and ephemeral events. It fits presence and invites, not the tick
  loop.
- **D1:** the free write quota is 20,000 rows per day. One tick per second is
  86,400 writes, so D1 cannot store live state.
- **JVM:** the only host that runs the shared engine, the cats-effect loop and a
  WebSocket server together. It needs an always-on machine.

## 4. Options

| Option | What it is | Cost | Main risk | Verdict |
|---|---|---|---|---|
| **A. JVM rooms** | Existing server plus a room registry on a small host | $2–7/month | Needs an always-on machine | **Built** |
| B. Browser host | One tab runs `GameState`; peers use the Sites realtime bus | $0 | Host must stay open; host can cheat | Demo only |
| C. Worker ticks | Worker catches up the state on each message, stores it in D1 | $0 | No timer; write quota; races | Rejected |

Decision: build **Option A** on Fly.io. Keep the browser-host idea as a free
demo, not as ranked play.

## 5. Target architecture

```
Browser (Scala.js)                         GitHub Pages / FreeBuff Sites
  │  static files  ◄───────────────────────────────┘
  │
  │  WSS /ws?room=CODE
  ▼
JVM game server on Fly.io (http4s + cats-effect)
  ├── RoomRegistry: code → Room
  ├── One shared 1 Hz fiber advances every active room
  ├── Reconnect tokens and away bodies (in memory)
  ├── Per-connection rate limiter and heartbeat timeout
  └── /healthz (rooms, connections, players, tickLagMs, build)

No database: rooms are in memory and solo saves stay in browser local storage.
```

- `RoomRegistry` owns `Map[String, Room]` under a mutex, creates a room on the
  first valid join, and drops it after 10 minutes with no connections.
- **One shared tick fiber** advances all rooms once per second. A room with no
  connected player is skipped. Shard later only if a single machine cannot keep
  up.
- A room accepts at most 8 players. A 9th join gets `RoomFull` and the socket
  closes.
- Room codes are 4 to 8 upper-case letters or digits, minus look-alikes
  (0/O, 1/I, L). For example `GAME42`. The client generates 6-character
  codes from that alphabet.
- The first connected player is the **host**. If the host leaves for 60 s, the
  longest-connected player becomes host. `Welcome.hostId` and
  `HostChanged.hostId` tell every client.
- Room state lives in memory. A deploy or crash resets live rooms. Say so in
  the UI; do not promise saved rooms before persistence ships.

### Join flow (stage 1)

Stage 1 uses invite links only. There is no public room and no code-entry box.

1. The static build has an optional game-server URL, set at build time with
   `PIXEL_GRID_WS=wss://host/ws`; `?ws=` overrides it. Local dev uses the page
   origin (Vite proxies `/ws` to the JVM server).
2. With a server URL and no `?room=`, the client creates a random room code and
   writes `?room=CODE` into the address bar with `history.replaceState` only
   once the join succeeds. An offline plain visit therefore stays a plain visit
   and keeps falling back to solo on refresh.
3. The **Copy invite link** button copies the full URL with `?room=CODE`
   (available as soon as the room code is created).
4. A visitor who opens an invite link joins that room with the code in both the
   query string and `Join.room`.
5. If the room is full, invalid, or the version is wrong, the client shows the
   server's error and offers **Play solo**.
6. With no server URL, the page starts solo exactly as today. With a server URL
   that cannot be reached (including a malformed `?ws=`), a plain visit falls
   back to solo automatically and offers the saved-run prompt when a run exists;
   an invite link shows **Play solo** unless the player explicitly chooses solo
   earlier. **Play solo** uses the same solo entry path, including the saved-run
   prompt, and clears `?room=` so a refresh is a plain visit again.

## 6. Protocol

All messages are `upickle` sealed traits with a `$type` discriminator and a
`version` field on `Join`/`Welcome` (`ProtocolVersion = 1`).

Client → server:

| Message | Fields | Notes |
|---|---|---|
| `Join` | `name`, `clientId`, `userId`, `prestige`, `room`, `resumeToken`, `version` | `userId`, `prestige`, `room`, `resumeToken`, `version` default so old callers and tests still compile; `resumeToken` empty on first join |
| `Dir` | `dx`, `dy` | Server normalises to one axis step |
| `Dash` | `dx`, `dy` | Server checks cooldown |
| `BuyUpgrade` | `upgradeId` | Server checks cost and ownership |
| `Prestige` | — | Server checks the cost |
| `Gift` | `targetId` | Server checks online target, self-gift and cooldown |
| `Heartbeat` | — | Every 10 s; server drops a silent socket after 30 s |
| `Reset` | — | Host only; others get `Error(NotHost)` |

Server → client:

| Message | Fields | Notes |
|---|---|---|
| `Welcome` | `room`, `youId`, `hostId`, `tickRate`, `resumeToken`, `version` | Sent once after a join or reconnect, before any state |
| `State` | `state: ServerState` | Full snapshot at 1 Hz; shape unchanged |
| `Error` | `code`, `message` | `RoomFull`, `BadRoom`, `RateLimited`, `NotHost`, `VersionMismatch`, `BadMessage`, `NotJoined` |
| `HostChanged` | `hostId` | Sent when the host left for 60 s and another player took over |

Rules:

- The server sends no state before a valid `Join`.
- A token maps to `(room, playerId)` in the room. While the player is connected
  it does not expire; after a disconnect the body is kept away for 5 minutes.
  A valid token returns the same body and position. Reconnecting issues a fresh
  token and invalidates the old one.
- Guests use `clientId` (128 random bits stored in `sessionStorage` for the
  tab) unless a valid resume token overrides it. A static-page guest joins as
  `Guest-XXXX` (last four characters of the client id) so tabs are
  distinguishable. The `Join.userId` field stays in the protocol for
  compatibility and is ignored by the server.
- Keep full snapshots. Deltas are a later optimisation; 2.4 KB per second does
  not need them.
- `version` lets an old client get `Error(VersionMismatch)` and close instead of
  a parse crash.

## 7. Server work

Implemented in `game/server`:

1. **Room registry** (`RoomRegistry.scala`): `Room` owns a `GameState`, a mutex,
   members, away bodies, tokens, host state and outbox queues; `RoomRegistry`
   owns `getOrCreate`, `tickAll`, `housekeeping`, `health` and the background
   loops. Pure decisions (code validation, rate window, origin policy) are
   separate and tested without sockets.
2. **Rooms over `GameState`**: one instance per room via
   `GameState.make(roomOnly = true)`. `GameState` gained `currentState`,
   `removePlayer` and a `keepGuests` disconnect mode so away bodies survive.
3. **Join path**: validates the code against both the query and `Join.room`,
   enforces the 8-player cap, sends `Welcome` then the current `State`, then
   subscribes the connection for broadcasts. Errors send `Error` and close the
   socket. A second socket for the same player replaces the first (fast
   refresh).
4. **Reconnect**: tokens are random 32-character strings kept per room.
   Disconnects keep the body as away for 5 minutes; housekeeping evicts expired
   bodies and removes their tokens. Away bodies keep their score and position
   until the reconnect window ends.
5. **Heartbeat timeout**: any allowed message updates `lastSeenMs`; silent
   connections past 30 s are moved away and their outbox ends.
6. **Host rules**: first player becomes host. If the host leaves, other players
   keep playing; after 60 s the longest-connected connected player becomes host
   and receives a `HostChanged` broadcast. Housekeeping promotes that player
   before evicting an expired away host, so a host is never left unassigned
   when the reconnect window ends. The host can leave and return, cancelling
   the transfer. Resets are accepted only from the host's connection.
7. **Rate limit**: `RateState` is a token bucket (20 msg/s, burst 40) plus a
   one-second window that closes above 100 messages with
   `Error(RateLimited)`.
8. **Idle GC**: a room with no connections is skipped by the tick loop and
   dropped 10 minutes after its last connection left. Joins and idle-room drops
   take the same registry lock, so a join cannot land in a room that is dropped
   from the registry at the same instant.
9. **Health and logs**: `GET /healthz` returns
   `{"status":"ok","rooms":N,"connections":N,"players":N,"tickLagMs":N,"build":"<sha>"}`.
   `build` comes from the `PIXEL_GRID_BUILD` environment variable: the tested
   commit SHA in deployments, `unknown` when unset. Logs use room code and
   player/connection id, never a name plus IP.
10. **Origin check**: WebSocket upgrades without an `Origin` header (CLI/tests)
    pass. Browser origins must match `ALLOWED_ORIGINS`; defaults are the GitHub
    Pages origin and the two FreeBuff Sites origins. Localhost origins are
    allowed only when `ALLOWED_ORIGINS` is unset (local dev).
11. **Build**: `sbt-assembly` produces `game/server/target/pixel-grid-server.jar`
    with `Main-Class: game.server.Server`; `game/server/Dockerfile` runs it on
    `eclipse-temurin:21-jre` with heap/metaspace flags tuned for 256 MB, and
    copies the `PIXEL_GRID_BUILD` build argument into the image environment so
    `/healthz` reports it.

Not in this stage: per-user persistence in rooms, Prometheus-style metrics,
multi-region sharding.

## 8. Client work

Implemented in two new files plus small hooks in `Main.scala`:

- `RoomClient.scala`: opens `serverUrl?room=CODE`, sends `Join` with tab
  `clientId`, a `Guest-XXXX` room name for static guests, and stored
  `resumeToken`, sends `Heartbeat` every 10 s, decodes
  `ServerMsg`, retries a lost connection with backoff 0.5, 1, 2, 4, 8 s (five
  attempts), and stops on fatal errors. A second connection timeout (4 s)
  catches blocked handshakes, and a failed `WebSocket` constructor (malformed
  or blocked URL) is routed to the same unavailable/fallback path.
- `RoomBar.scala`: room code, online count (`n/8`), connection state, **Copy
  invite link** (Clipboard API with an `execCommand` fallback), and **Play
  solo** on errors.

`Main.scala` behaviour:

- Static builds with no server URL keep the old solo flow and resume prompt.
- A server URL (build-time `PIXEL_GRID_WS`, `?ws=`, or local dev origin) creates
  or joins a room and writes/reads `?room=CODE`.
- The room bar stays visible through reconnects; the last board stays on screen
  and the bar says **Reconnecting…**.
- A failed first connect on a plain visit enters solo automatically, with the
  same saved-run prompt as a static solo build. An invite link or a room error
  shows **Play solo**, which enters that same solo flow and removes `?room=`
  from the address bar.
- The auto-created room code is written to the address bar only after
  `Welcome`, never before the join succeeds.
- Reset is hidden for non-hosts and the server rejects their resets.
- Player list marks the host with a **HOST** badge; host changes update it.
- Pause and Speed stay solo-only.

Still open on the client: choosing a gift target from the player list (currently
the lowest-scoring online teammate, as in solo), ping display, throttling `Dir`
to once per 100 ms, and a dedicated browser test for two live tabs.

## 9. Fairness and safety

- Server authority stays. Clients request purchases. The server checks costs and applies changes.
  Join identity and initial prestige are client inputs, not authenticated claims.
- Accept only `-1`, `0`, `1` for a direction, and only on one axis (existing
  `Rules.normalizeDir`).
- Cap names at 12 characters (existing `GameState`/`Room.safeName` trims) and
  escape them on render (existing).
- Gift cannot target yourself, an away player, or repeat inside the sender's
  cooldown (existing).
- No chat in this stage.
- Reset, rate limits and idle GC are specified once in §7. Do not repeat the
  rules elsewhere.

## 10. Deployment

Host: **Fly.io**, one 256 MB `shared-cpu-1x` machine in `iad` (change
`primary_region` if needed). Rooms live in memory: `min_machines_running = 1`,
`auto_stop_machines = "off"`, and the deploy workflow passes `--ha=false` to
avoid splitting rooms. Verify machine count after deployment. Fly terminates TLS; clients use
`wss://`.

Pipeline, all from GitHub Actions on `main` after CI passes:

- **CI** (`.github/workflows/ci.yml`): runs `sbt "sharedJVM/test" "server/test"`,
  compiles client and server, builds the static bundle and the room server jar,
  then runs the solo browser suite and the two-browser room test against the
  jar. No secrets needed.
- **Deploy to Fly.io** (`.github/workflows/deploy-fly.yml`): triggered by
  `workflow_run` of CI on `main`; checks that CI passed and tested the current
  tip of `main`, and that `FLY_API_TOKEN` exists (otherwise skips with a
  warning annotation); builds `server/assembly`; deploys with
  `flyctl deploy --remote-only --ha=false --build-arg PIXEL_GRID_BUILD=<tested sha>`
  to the existing app named in `fly.toml`. The app `pixel-grid-rooms` is live
  in the `qays-poonawala` Fly org (Qays Poonawala, region `iad`), and
  `fly.toml` is the single source for the app name, region and Pages server
  URL. The repository secret `FLY_API_TOKEN` holds an app-scoped deploy token
  (rotate with `fly tokens create deploy -a pixel-grid-rooms -x 8760h`). Create
  a new app on Fly first if you rename it; the workflow does not create apps.
- **Deploy to GitHub Pages** (`.github/workflows/deploy-pages.yml`): after CI
  passes on `main`, builds with `BASE_PATH=/GridClickerGame/`, `PIXEL_GRID_WS`
  set to the repository variable when present, otherwise
  `wss://<app>.fly.dev/ws` from `fly.toml`/`FLY_APP_NAME`, and
  `PIXEL_GRID_BUILD` set to the tested commit SHA. Publishes
  `artifacts/pixel-game/dist/public` to GitHub Pages. Optional repository
  variables: `FLY_APP_NAME`, `PIXEL_GRID_WS`.
- **Build stamps:** `prepare.sh` injects `window.__pixelGridBuild` (and the
  footer shows its short form) next to `window.__pixelGridWs` or
  `window.__pixelGridSolo`; the server image carries `PIXEL_GRID_BUILD` in its
  environment and reports it from `/healthz` as `build`.
- **Verify deployments** (`.github/workflows/verify-deploy.yml`): runs
  `node scripts/verify-deploy.mjs` after a Pages or Fly deploy workflow
  completes on `main`, and can be dispatched by hand with an optional
  `expected_sha`. The script checks `window.__pixelGridBuild`, the baked
  `window.__pixelGridWs` and `/healthz`'s `build`; with `EXPECTED_SHA` both
  deployments must report that commit, otherwise they must agree on a real
  SHA. It retries for a few minutes so the other deploy can finish.
- **FreeBuff Sites**: manual publish only (no CLI/token for Actions). The live
  copies (https://pixel-grid-3q91gr.freebuff.site, which redirects to
  https://gridclicker.freebuff.site, and
  https://pixel-grid-3q91gr-preview.freebuff.site) are stale solo-only builds
  published before multiplayer (`window.__pixelGridSolo = true`, no room URL,
  no room bar). To refresh, run
  `PIXEL_GRID_WS=wss://<app>.fly.dev/ws bash deploy/sites/prepare.sh` and
  publish again from Freebuff Sites; keep its origin in `ALLOWED_ORIGINS`.

Cost: about $2.19/month at 256 MB inside the $5 free usage allowance. 512 MB is
about $3.69/month. One machine only for in-memory rooms.

## 11. Milestones

| Milestone | Work | Status |
|---|---|---|
| M0 | Plan, host choice | done |
| M1 | Room registry, cap, `Welcome`, room URL, `/healthz` | **built** — 13 registry tests + 3 socket tests |
| M2 | Reconnect tokens, heartbeat timeout, away state | **built** — token/away/heartbeat tests pass |
| M3 | `RoomClient`, `RoomBar`, invite link, reconnect banner | **built** (gift picker, ping, `Dir` throttle still open) |
| M4 | Host reset, rate limits, idle GC, metrics | **built** server side — host transfer, rate limiter, idle GC, `/healthz` counters; no Prometheus metrics |
| M5 | Docker + Fly deploy, CI integration test, links on both hosts | **live** — Dockerfile, `fly.toml`, Fly/Pages workflows, socket integration in CI; Fly app and Pages site deployed; no load test yet |
| M6 (optional) | Sites presence/invites, saved progress | not started |

## 12. Test plan

Implemented now:

- **Unit (munit, no sockets)** in `game/server/src/test/.../RoomRegistrySuite.scala`:
  room code rules, envelope round-trip, room separation, 9th-player refusal,
  token reconnect and expiry, host-only reset, host transfer after grace,
  host reassignment before an away host is evicted, heartbeat timeout, full
  outbox close, idle drop, rate limiter, origin policy.
- **Socket integration** in `ServerSocketSuite.scala`: embedded Ember server on
  a free port; two Java WebSocket clients join one room, a third joins another
  room, `/healthz` reports counts; bad room, old `version`, full room and
  unknown origin are rejected; a silent socket closes after the heartbeat
  timeout. Runs in CI via `sbt server/test`.
- **Existing solo browser suite** (`e2e/pixel-grid.spec.ts`) still runs on the
  static solo bundle in CI.
- **Committed two-browser E2E in CI** (`e2e/rooms.spec.ts`, desktop project):
  two Playwright contexts against the JVM room server, which
  `playwright.config.ts` starts when `game/server/target/pixel-grid-server.jar`
  exists (CI builds it with `sbt server/assembly`). Covers room create, copied
  invite link, join, shared ticks and steering, refresh, reconnect after a
  socket close, host-only reset on both boards, and a gift with exact −5/+8
  points and its 10-tick cooldown. A deterministic gift test through a room
  lives in `RoomGiftSuite.scala`. Not covered there: colours, offline solo fallback,
  reconnect after a server restart.
- **Live two-window check (15 Dec 2026):** a manual Playwright run against the
  live GitHub Pages site and Fly room server passed room create, clipboard
  invite copy, join, both players in the list, refresh and automatic
  reconnect, and host reset. Results are in
  [live-multiplayer-test.md](live-multiplayer-test.md).

Still to add:

- **Load:** 8 players for 10 minutes; tick lag, frame size, memory, message
  rate. Target p95 tick lag under 200 ms.
- **Failure:** kill the server mid-run; client shows the reconnect/error state
  and offers solo (implemented in client logic, needs a live browser check).

## 13. Risks

| Risk | Effect | Mitigation |
|---|---|---|
| One machine restarts or deploys | Live rooms reset | In-memory rooms announced; single machine; persistence later |
| Two machines run | Same invite link lands on separate rooms | `--ha=false`, `--ha` never used, single-machine note |
| A room is too quiet | Players leave | Invite link plus player count; no empty public room |
| Tick drift under load | Movement lags | One shared loop, bounded queues, `tickLagMs` health field |
| Griefing by reset | Bad first game | Host-only reset plus rate limits |
| URL points at a dead server | Page looks broken | Reconnect banner, solo fallback or **Play solo** |
| Fly region too far | High latency | Pick one close region; add more later |
| FreeBuff Sites origin not allowed | Sites build cannot connect | Keep origins in `ALLOWED_ORIGINS` |
| Background tab throttles heartbeats | Brief away/reconnect | 5-minute token window returns same body |

## 14. Open questions

1. Should a room survive a deploy with a snapshot, or is a reset acceptable?
2. Is an 8-player cap right for the 30×20 board and the 1 Hz tick?
3. The first region is `iad`. Is there evidence for adding another?
4. Do signed-in saves ship in M6, or later with a Postgres plan?

## 15. First three steps

1. Add `RoomRegistry` and `?room=` handling, with unit tests for codes and caps.
   — done.
2. Add the `Welcome`/`Error` envelope, `hostId` and reconnect tokens, keeping
   `ServerState` unchanged. — done.
3. Add `RoomClient` and `RoomBar`, add a `Dockerfile` + `fly.toml`, deploy the
   server, and connect Pages to Fly. — done for Pages. Manual Sites configuration
   remains unverified; the live Sites copies are stale solo-only builds.
