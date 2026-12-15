# Multiplayer Plan

Status: plan, not built. Date: 2026-12-15.
Scope: real-time multiplayer for Pixel Grid on the existing Scala server.

## 1. Goal

Let 2 to 8 players share one board at one tick per second.

- Players join through an invite link with a short room code, for example
  `GRID42`.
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
| JVM server | `game/server/.../Server.scala`, http4s on `/ws`, one global board |
| Protocol | `ClientMsg` in, full `ServerState` JSON out every tick |
| Client | `Main.scala` connects to `/ws` or `?ws=`, falls back to solo |
| Static hosts | GitHub Pages and FreeBuff Sites serve solo only |
| Persistence | `PlayerStore` → local Express API + Postgres, optional and legacy |

Measured today: one `ServerState` frame with 3 players, 20 pellets and 3
monsters is **1.6 KB**. A player object is about 170 bytes, so 8 players is
about 2.4 KB per frame. At 1 Hz this is far below the 16 KiB realtime message
limit.

Current gaps:

1. **One room for everyone.** All connections join the same map, so a stranger
   can change your run.
2. **Guests are removed on disconnect.** `GameState.disconnect` deletes a guest
   body and marks a signed-in player `online = false` at once. The client never
   reconnects, so a refresh loses a guest run.
3. **No host.** Any client can `Reset` the whole board.
4. **No room lifecycle.** The server never stops an idle board.
5. **No input limit.** Any client can send unlimited messages.
6. **No game URL.** The static sites cannot reach the server unless the link
   carries `?ws=wss://...`.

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
| **A. JVM rooms** | Existing server plus a room registry on a small host | $2–7/month | Needs an always-on machine | **Recommended** |
| B. Browser host | One tab runs `GameState`; peers use the Sites realtime bus | $0 | Host must stay open; host can cheat | Demo only |
| C. Worker ticks | Worker catches up the state on each message, stores it in D1 | $0 | No timer; write quota; races | Rejected |

Decision: build **Option A**. Keep the browser-host idea as a free demo, not as
ranked play.

## 5. Target architecture

```
Browser (Scala.js)                         GitHub Pages / FreeBuff Sites
  │  static files  ◄───────────────────────────────┘
  │
  │  WSS /ws?room=CODE
  ▼
JVM game server (http4s + cats-effect)
  ├── RoomRegistry: code → Room
  ├── One 1 Hz fiber advances every active room
  ├── Reconnect tokens (in memory)
  ├── Rate limiter per connection
  └── /healthz + metrics
        │
        └── optional Postgres (saved progress, M6)
```

- `RoomRegistry` owns `Map[String, RoomHandle]`, creates a room on first join,
  and drops it after 10 minutes with no connections.
- **One shared tick fiber** advances all rooms once per second. This is simpler
  than one fiber per room and keeps clocks aligned. A room with no connections
  is skipped. Shard later only if a single machine cannot keep up.
- A room accepts at most 8 players. A 9th join gets `RoomFull`.
- Room codes are 4 to 8 upper-case letters or digits, minus look-alikes
  (`0/O`, `1/I`). Example: `GRID42`.
- The first connected player is the **host**. If the host leaves for 60 s, the
  longest-connected player becomes host. `Welcome.hostId` tells every client.
- Room state lives in memory. A deploy or crash resets live rooms. Say so in
  the UI; do not promise saved rooms before M6.

### Join flow (stage 1)

Stage 1 uses invite links only. There is no public room and no code-entry box.

1. The static build has an optional game-server URL, set at build time with
   `PIXEL_GRID_WS=wss://host/ws`; `?ws=` overrides it.
2. With a server URL and no `?room=`, the client creates a random room code and
   writes `?room=CODE` into the address bar with `history.replaceState`.
3. The **Copy invite link** button copies the full URL.
4. A visitor who opens an invite link joins that room.
5. If the room is full, the client shows `RoomFull` and offers **Play solo**.
6. With no server URL, the page starts solo exactly as today.

## 6. Protocol changes

Keep `ServerState` and the client `applyState` path. Add a thin envelope and a
few messages, all `upickle` sealed traits with a `version` field.

Client → server:

| Message | Fields | Notes |
|---|---|---|
| `Join` | `version`, `room`, `name`, `clientId`, `resumeToken`, `prestige` | `resumeToken` empty on first join |
| `Dir` | `dx`, `dy` | Already exists; server normalises |
| `Dash` | `dx`, `dy` | Already exists; server checks cooldown |
| `BuyUpgrade` | `upgradeId` | Already exists; server checks cost and ownership |
| `Prestige` | — | Already exists |
| `Gift` | `targetId` | Change: the player picks a target, not the lowest score |
| `Heartbeat` | — | Every 10 s; server drops a silent socket after 30 s |
| `Reset` | — | Host only in stage 1 |

Server → client:

| Message | Fields | Notes |
|---|---|---|
| `Welcome` | `version`, `youId`, `room`, `hostId`, `tickRate`, `resumeToken` | Sent once after join |
| `State` | `state: ServerState` | Full snapshot at 1 Hz, unchanged shape |
| `Error` | `code`, `message` | `RoomFull`, `BadRoom`, `RateLimited`, `NotHost` |

Rules:

- The server sends no state before a valid `Join`.
- A token maps to `(room, playerId, expiry)` for 5 minutes. The client keeps it
  in `sessionStorage`. A valid token returns the same body and position.
- Signed-in players already use `userId` as a stable id; the token is still
  useful to skip a spawn. Guests are identified by `clientId`.
- Keep full snapshots. Deltas are a later optimisation; 2.4 KB per second does
  not need them.
- `version` lets an old client get `Error` instead of a parse crash.

## 7. Server work

1. **Room registry** (`RoomRegistry.scala`): `create`, `get`, `drop`, `count`.
   Keep it pure so it is testable without sockets.
2. **Rooms over `GameState`**: one instance per room. `GameApi` persistence can
   stay per user for signed-in players.
3. **Join path**: validate the code, enforce the cap, send `Welcome`, then
   broadcast. Reject with a close code when full.
4. **Reconnect**: token map `token → (room, playerId, expiry)`. On disconnect,
   mark the player away and keep the body for 5 minutes, for guests too. On a
   valid token, reattach and set `online = true`.
5. **Idle GC**: the shared tick loop skips rooms with no connections; drop a
   room after 10 minutes empty and log one line.
6. **Rate limit**: 20 messages per second per connection, burst 40. Above that,
   drop messages. Close the socket above 100 per second.
7. **Reset policy**: host only. Return `Error(NotHost)` otherwise. A vote is
   out of scope for stage 1.
8. **Health and metrics**: add `/healthz` with room count, player count and
   tick lag. Log joins, leaves, reconnects and resets with the room code, never
   a name plus IP.
9. **Origin check**: accept WebSocket upgrades only from the known Pages and
   Sites origins, plus localhost in dev. Do not trust the `Host` header.
10. **Build and test**: add `munit` to the `server` project in `game/build.sbt`
    and a `server/test` suite. Package with `sbt-assembly` to one jar; add
    `game/server/Dockerfile` (runtime `eclipse-temurin:21-jre`) and `fly.toml`.

## 8. Client work

Put the new code in two files, not in `Main.scala` (already 1,353 lines):

- `RoomClient.scala`: socket, envelope decode, heartbeat, reconnect with
  backoff 0.5, 1, 2, 4, 8 s, and the token store.
- `RoomBar.scala`: room code, player count, host mark, connection state and the
  **Copy invite link** button.

`Main.scala` keeps the canvas, input, shop and render path. It calls
`RoomClient` and `RoomBar` instead of owning the socket.

Behaviour:

- Keep the last board on screen while reconnecting; show "Reconnecting…".
- On a failed first connect, offer **Play solo** instead of switching silently.
- Keep the solo fallback and the existing `?ws=` override.
- Pause and Speed already appear only in solo; keep it that way.
- Reset is visible in multiplayer and is server-wide today. Show it only when
  `hostId == youId`; otherwise hide it.
- Player list: mark the host and show ping on your own row.
- Gift: choose a target from the player list. Keep the 5 → 8 trade and the
  sender's 10-second cooldown.
- Send `Dir` at most once per 100 ms, and once per key press, not on every
  mouse move.

## 9. Fairness and safety

- Server authority stays. The client never sends points, positions or purchases.
- Accept only `-1`, `0`, `1` for a direction, and only on one axis.
- Cap names at 12 characters (already) and escape them on render (already).
- Gift cannot target yourself, an away player, or repeat inside the sender's
  cooldown (already).
- No chat in stage 1. If added later, rate-limit, cap length, escape, and keep
  logs free of message bodies.
- Reset, rate limits and idle GC are specified once in §7. Do not repeat the
  rules elsewhere.

## 10. Deployment

Recommended host: **Fly.io**, one 256 MB machine, one region close to players.

- Set `SCALA_PORT=8080`, `min_machines_running = 1` and a `/healthz` check.
  Scale-to-zero loses rooms.
- Fly terminates TLS; the client uses `wss://`.
- Cost: about $2.19/month at 256 MB inside the $5 allowance. 512 MB is about
  $3.69/month. Render's free tier sleeps and loses rooms; paid Render is about
  $7/month. Railway starts at $5/month.
- Build Pages with `BASE_PATH=/GridClickerGame/`; build Sites with
  `BASE_PATH=/`. Add `PIXEL_GRID_WS=wss://<app>.fly.dev/ws` to both builds so a
  plain visit can create a room.
- Add a CI job that runs the two-client integration test against the real
  server. Deploy only from `main`, after CI passes, as Pages does today.
- FreeBuff Sites realtime is not part of stage 1. M6 can use it for presence and
  invites while the game loop stays on the JVM.

## 11. Milestones

| Milestone | Work | Acceptance | Estimate |
|---|---|---|---|
| M0 | This plan, host choice | Plan reviewed | done |
| M1 | Room registry, cap, `Welcome`, room URL, `/healthz` | Two rooms stay separate; a 9th player is refused | 2–3 days |
| M2 | Reconnect tokens, heartbeat timeout, away state | Refresh rejoins the same body within 5 min | 1–2 days |
| M3 | `RoomClient`, `RoomBar`, invite link, reconnect banner | Two browsers play one link; a dropped tab returns | 1–2 days |
| M4 | Host reset, rate limits, idle GC, metrics | Spam cannot reset or freeze a room; idle room stops | 1–2 days |
| M5 | Docker + Fly deploy, CI integration test, links on both hosts | Public URL plays with 2 players | 1 day |
| M6 (optional) | Sites presence/invites, saved progress | Lobby shows rooms without polling | 2–3 days |

## 12. Test plan

- **Unit (munit, no sockets):** room code check, player cap, token expiry, idle
  GC decision, rate-limit window, host transfer. Add `munit` to the server
  project and run `sbt server/test` in CI.
- **Integration (two clients):** start the server on a random port, open two
  WebSockets, join one room, move and score, buy, gift, disconnect one,
  reconnect, confirm the same id and position. Add a second room and confirm no
  shared state.
- **Browser E2E:** two Playwright contexts on the built page with `?ws=` to the
  test server. Check the room bar, both players in the list, colours, gifts and
  the reconnect banner. Keep the existing solo suite.
- **Load:** 8 players for 10 minutes. Measure tick lag, frame size, memory and
  message rate. Target: p95 tick lag under 200 ms, no dropped frames.
- **Failure:** kill the server mid-run. The client must show a clear error and
  offer solo, not freeze.

## 13. Risks

| Risk | Effect | Mitigation |
|---|---|---|
| One machine restarts | Live rooms reset | Announce it; save only signed-in progress later |
| A room is too quiet | Players leave | Invite link plus player count; no empty public room |
| Tick drift under load | Movement lags | One shared loop, bounded queues, tick-lag metric |
| Griefing by reset | Bad first game | Host-only reset and rate limits |
| URL points at a dead server | Page looks broken | Reconnect banner, then **Play solo** |
| Fly region too far | High latency | Pick one close region; add more later |

## 14. Open questions

1. Should a room survive a deploy with a snapshot, or is a reset acceptable?
2. Is an 8-player cap right for the 30×20 board and the 1 Hz tick?
3. Which Fly region first, and is a second region needed at launch?
4. Do signed-in saves ship in M6, or later with a Postgres plan?

## 15. First three steps

1. Add `RoomRegistry` and `?room=` handling, with unit tests for codes and caps.
2. Add the `Welcome`/`Error` envelope, `hostId` and reconnect tokens, keeping
   `ServerState` unchanged.
3. Add `RoomClient` and `RoomBar`, add a `Dockerfile` + `fly.toml`, deploy the
   server, and set `PIXEL_GRID_WS` in both static builds.

Files to touch: `game/server/.../Server.scala`, new `RoomRegistry.scala`,
`game/shared/.../Protocol.scala`, new `game/client/.../RoomClient.scala` and
`RoomBar.scala`, `game/client/.../Main.scala`, `game/build.sbt`, new
`game/server/src/test`, `game/server/Dockerfile`, `fly.toml`,
`deploy/sites/prepare.sh`, `.github/workflows/ci.yml` and `README.md`.
