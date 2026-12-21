# Continuing Pixel Grid

## Establish the baseline

From a clone with origin pointing to [upstream](https://github.com/qayshp/GridClickerGame),
check for local work and drift before using this checkpoint.

```sh
git status -sb
git fetch origin main
git log --left-right --oneline HEAD...origin/main
git log -1 origin/main
```

Preserve local work. For a separate clean baseline use
`git worktree add --detach ../pixel-baseline origin/main` with an unused path.
Check [branches](https://github.com/qayshp/GridClickerGame/branches),
[issues](https://github.com/qayshp/GridClickerGame/issues),
[pulls](https://github.com/qayshp/GridClickerGame/pulls),
[Actions](https://github.com/qayshp/GridClickerGame/actions) and
[releases](https://github.com/qayshp/GridClickerGame/releases) again.
On 2026-12-21 main was `517eead` (16 Dec 2026, a docs-only handoff commit).
No GitHub releases were listed. Open Dependabot PRs #1 and #3–11 were
dependency updates only; issues #12–#16 track the follow-up work. Check
manifest relevance and CI before adopting dependency PRs. Main is the
baseline over older Replit, subrepl and Freebuff branches.

## Evidence on 2026-12-21 (UTC)

- [CI on 39683c8](https://github.com/qayshp/GridClickerGame/actions/runs/49512103055)
  passed 38 shared JVM tests, 16 server tests including embedded sockets,
  client/server compilation and 18 solo Chromium checks (nine scenarios
  across desktop and emulated phone).
- [CI on 517eead](https://github.com/qayshp/GridClickerGame/actions/runs/49739162342)
  failed on 2026-12-16: `scala` passed, but `browser` stopped at step 8
  "Install Chromium" (exit 1). The deploy runs it triggered,
  [49739354405 Fly](https://github.com/qayshp/GridClickerGame/actions/runs/49739354405)
  and [49739354415 Pages](https://github.com/qayshp/GridClickerGame/actions/runs/49739354415),
  were skipped because their job-level `if` required a successful CI
  conclusion. On 2026-12-21 the failed job was re-run (attempt 2): both jobs
  passed at 11:41 UTC, and the new deploy runs
  [50792725490 Fly](https://github.com/qayshp/GridClickerGame/actions/runs/50792725490)
  and [50792725497 Pages](https://github.com/qayshp/GridClickerGame/actions/runs/50792725497)
  completed successfully for `517eead` (Pages published at 11:42:44 UTC; Fly
  `/healthz` returned 200 with zero rooms at 11:56 UTC).
- Before that re-deploy, the live deployments were from 15 Dec 2026 and served
  a build of `39683c8`: Pages main.js was 842,871 bytes (sha256 `4cce58fb…`)
  with `wss://pixel-grid-rooms.fly.dev/ws` baked in, and Fly was release 3 on
  machine `85729d1c4d5748` (`wandering-dawn-5380`, `iad`, 256 MB), image
  `deployment-01M9WHYDPYN0K60YMFZ8B5796S`, `/healthz` returning
  `{"status":"ok","rooms":0,"connections":0,"players":0,"tickLagMs":0}` at
  11:08 UTC. The Fly app is in the Qays Poonawala organization (slug
  `qays-poonawala`). Neither build exposes a build SHA: no
  `window.__pixelGridBuild` on the page and no `build` in `/healthz` yet.
- **The Freebuff Sites copies are stale solo-only builds.** On 2026-12-21 both
  https://pixel-grid-3q91gr.freebuff.site (307 to
  https://gridclicker.freebuff.site) and
  https://pixel-grid-3q91gr-preview.freebuff.site served the same old bundle:
  `window.__pixelGridSolo = true`, main.js 821,477 bytes (sha256 `8f693b5b…`),
  no room bar or multiplayer strings. They were published manually before
  multiplayer; no workflow or CLI updates them.
- The [live guest check](live-multiplayer-test.md) passed in two headless
  contexts on 15 Dec 2026 before those deployments. It was a one-off manual
  check, not CI. The two-browser room flow is now automated in
  [e2e/rooms.spec.ts](../e2e/rooms.spec.ts) (PR #18).
- Not established: physical devices or the full TypeScript build. A Replit
  deployment and authenticated saves were never verified; that legacy stack
  is retired in #15 (PR #20).

## Pick a task

Follow [setup and tests](../README.md#development). No account, special
hardware or production access is needed for local gameplay checks.

- **Solo or rules** — trace [Main and SoloGame](../game/client/src/main/scala/game/client)
  to [GameState, Rules and Objectives](../game/shared/src/main/scala/game/shared).
  Solo saves locally. Check reset, reload and resume with a fresh browser
  profile and [solo scenarios](../e2e/pixel-grid.spec.ts).
- **Rooms** — trace RoomClient and RoomBar through Protocol to
  [Server, Guards and RoomRegistry](../game/server/src/main/scala/game/server).
  Rooms are ephemeral, with per-tab resume tokens. Neither rooms nor solo
  uses GameApi for persistence. The [Replit stack](../replit.md) is optional.
  Client-supplied identity is not proof of account ownership. Resolve server
  authentication and verify production WebSocket routing before relying on
  Replit for signed-in saves. The old cleanup (`e69b59b`) predates rooms.
- **Suggested next check**, without an assigned priority — automate the
  [two-context flow](live-multiplayer-test.md) against a local JVM and
  the static bundle using `?ws=ws://127.0.0.1:9000/ws`. Keep existing solo
  cases independent. Require distinct players, shared ticks, copied invite,
  stable identity on refresh and socket loss, and host-only reset
  reflected on both boards. Compare identity and player count on reconnect,
  since points can change with ticks. Gifts extend the live check. Isolate
  the transfer from tick scoring and verify sender −5, recipient +8 and
  a 10-tick cooldown. Explicitly close a test socket since Chromium
  offline mode left it open. For queue tests check marker presence, not
  ordering (`91d02bb`). Full queues must still admit close by dropping
  an old frame (`8586b0e`). Verify actual closure too.

See [milestones and outstanding checks](multiplayer-plan.md#11-milestones)
for load targets, failure recovery and optional UI work. Run fault and
load experiments locally. Owner decisions remain on persistence across
deploys, signed-in saves, cap changes and regional expansion. No additional
region can safely share rooms without routing or shared state.
