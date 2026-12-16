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
On 2026-12-15 main was `39683c8`. No issues or GitHub releases were listed.
Open PRs #1 and #3–11 were dependency updates only. Check manifest relevance
and CI before adopting them. Main is the baseline over older Replit,
subrepl and Freebuff branches.

## Evidence on 2026-12-15 (UTC)

- [CI on 39683c8](https://github.com/qayshp/GridClickerGame/actions/runs/49512103055)
  passed 38 shared JVM tests, 16 server tests including embedded sockets,
  client/server compilation and 18 solo Chromium checks (nine scenarios
  across desktop and emulated phone). This excludes physical devices,
  the full TypeScript build and authenticated saves.
- [Pages](https://github.com/qayshp/GridClickerGame/actions/runs/49512387827)
  and [Fly](https://github.com/qayshp/GridClickerGame/actions/runs/49512387755)
  both completed deploy jobs for that SHA. Check job results, since a
  successful preflight can skip deployment. No current browser cache,
  installed build, Replit deployment or manual Sites revision is established.
- The [live guest check](live-multiplayer-test.md) passed in two headless
  contexts before those deployments. The preceding deployments were for
  `8586b0e`, the last game change. Timing suggests that revision but the
  browsers did not attest a SHA. This was a one-off check, not CI.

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
