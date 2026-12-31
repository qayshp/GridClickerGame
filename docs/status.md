# Continuing Pixel Grid

## Start here

Start from [main](https://github.com/qayshp/GridClickerGame/tree/main).
It incorporated `codex/unify-handoff` at `65f2b71` on **2026-12-30 UTC**.
Compare the [dependency checkpoint](#dependency-checkpoint) with the
current branch and the last [deploy jobs](#what-is-live). Check that `origin` is
[upstream](https://github.com/qayshp/GridClickerGame) before fetching:

```sh
git status -sb
git worktree list
git remote
git ls-remote --symref origin HEAD 'refs/heads/*'
git fetch --no-prune origin '+refs/heads/*:refs/remotes/origin/*'
git branch -avv
git log --left-right --oneline HEAD...origin/main
git branch -r --contains 472420a
```

A cached tracking ref can outlive a remote branch.
Check [pulls](https://github.com/qayshp/GridClickerGame/pulls),
[issues](https://github.com/qayshp/GridClickerGame/issues) and
[Actions](https://github.com/qayshp/GridClickerGame/actions) for newer or
squash-merged work. Preserve local changes. For a clean review use an unused
path, e.g. `git worktree add --detach ../pixel-review origin/main`.
Follow [setup](../README.md#development) and
[tests](../README.md#tests) in **that checkout**.

## Dependency checkpoint

**2026-12-31 UTC, local macOS arm64, Node 22.24.0, pnpm 10.34.9, JDK 21:**
full `pnpm audit` found five advisories on `65f2b71`, four on
[#22](https://github.com/qayshp/GridClickerGame/pull/22) alone (`04a30f3`)
and zero on `472420a`. The frontend's development dependency chain now
resolves to Vite 7.3.8 → PostCSS 8.5.35 → Nano ID 3.3.20. PostCSS
also requires source-map-js ^1.3.0. Frozen install, `pnpm build`, both
Scala compiles, assembly, 38 shared, 18 server and 19 browser tests passed
without skips. These checks do not establish deployment or GitHub alert state.

The [PostCSS](https://github.com/qayshp/GridClickerGame/actions/runs/52645435573)
and [Nano ID](https://github.com/qayshp/GridClickerGame/actions/runs/52645435395)
jobs reported no upgrade even though pnpm exited successfully. Replaying their
versioned selectors on `65f2b71` left the lockfile unchanged: the
[pnpm 10.34.9 matcher](https://github.com/pnpm/pnpm/blob/aa97047a81b4a7ed41f9a2f5479555ed7f7685b6/pkg-manager/plugin-commands-installation/src/update/index.ts#L305-L309)
only looks for indirect updates with unversioned names. For this case,
`pnpm update postcss nanoid -r --lockfile-only` honored the parent ranges.
Inspect the diff and `pnpm why -r vite postcss nanoid`, keep the 24-hour
release delay, then run a frozen install and **full** audit (production-only
misses these). After landing, check [Dependabot](https://github.com/qayshp/GridClickerGame/security/dependabot)
for alerts 7, 12, 13, 14 and 61 and verify both deployments below.

## What is combined

The PR heads below were open individually against `517eead`. They are
ancestors of `ac3202e`; don't apply them a second time. Read follow-up
comments and the actual diff if a PR description disagrees.

| Area | Source and decision |
|---|---|
| CI and releases | [#17](https://github.com/qayshp/GridClickerGame/pull/17) retries Chromium installation and warns on skipped deploys. [#19](https://github.com/qayshp/GridClickerGame/pull/19) stamps client/server builds and compares them. [#21](https://github.com/qayshp/GridClickerGame/pull/21) updates Actions. |
| Room tests | [#18](https://github.com/qayshp/GridClickerGame/pull/18) adds [two browser contexts](../e2e/rooms.spec.ts). The deterministic gift test moved to [RoomGiftSuite](../game/server/src/test/scala/game/server/RoomGiftSuite.scala) to avoid depending on the old storage API. |
| Guest-only play | Per [decision #15](https://github.com/qayshp/GridClickerGame/issues/15), [#20](https://github.com/qayshp/GridClickerGame/pull/20) removes the disconnected Replit API, database, login and finally the storage hook (`9a21a79`). The registry also ignores legacy `Join.userId` on entry and resume; retain the wire field. |
| Dependencies | [#6](https://github.com/qayshp/GridClickerGame/pull/6) and [#8](https://github.com/qayshp/GridClickerGame/pull/8) updated source-map-js and Vite at integration. Eight older bumps targeted packages no longer in the lockfile (see [#16](https://github.com/qayshp/GridClickerGame/issues/16)). |

**Other work checked:** no unpublished source found in the two original local
worktrees, stash or unreachable Git history. Ignored dependencies, builds,
local metadata and browser outputs are not source. The Freebuff tip
`39683c8` is in main; Replit `98ef224` has the same tree as `e9ee373`;
subrepl `2dd11d1` differs from `41f75cd` only under generated targets.
The old mockups were deliberately retired in `e69b59b`; use its parent for
historical research. No reason to import those branches or generated files.
This is not an inventory of other machines or private cloud workspaces.

## Evidence for the candidate

- **2026-12-29, `ac3202e`, local macOS arm64:** JDK 21.0.2, sbt 1.10.11,
  Node 22.24.0, pnpm 10.34.9. Frozen install, `pnpm build`, both Scala
  compiles, server assembly and static preparation passed. 38 shared JVM
  and 18 server tests passed. Chromium headless: 19 passed without retries
  (nine solo scenarios × desktop and emulated phone, one desktop room
  scenario). The legacy-ID regression first failed on `c50d458` with
  the new test, then passed after the registry fix.
- Same revision, local requests: the prepared page and jar reported the
  same full SHA. The [verifier](../scripts/verify-deploy.mjs) accepted
  matching stamps with and without an expected SHA and rejected a wrong
  expected SHA. A guest connected with the correct footer and no account
  request. See [local marker check](../README.md#local-marker-check).
  No hardware test, production rollout or load result implied.
- **2026-12-29, branch CI:** [ac3202e](https://github.com/qayshp/GridClickerGame/actions/runs/52633663359)
  and [77deacc](https://github.com/qayshp/GridClickerGame/actions/runs/52634467620)
  both passed (38 shared, 18 server, 19 browser). The first smoke archive
  contained only 21 PNGs. Branch CI does not exercise production jobs.
- **Local spot check, `ac3202e`:** in a fresh Chromium context open
  `/?ws=ws://127.0.0.1:19090/ws` on the prepared local site with that socket
  port **unused**. A solo run saved; reload offered resume. Adding
  `&room=GAME42` showed **Play solo**; choosing it removed the room parameter
  and offered resume. Non-WebSocket overrides can be ignored, so do not
  use them to simulate a disconnected server. This check is not in CI.
- **2026-12-29, local Chromium, `77deacc` (same code as `ac3202e`):**
  two isolated browsers joined via the [Vite setup](../README.md#build--run).
  Separately, with the [local stamped bundle](../README.md#local-marker-check)
  and a fresh profile, stopping the disposable jar showed **Reconnecting**.
  Restart during retries rejoined the same room code but the tick went
  from 5 to 0: a new board, not a restored run. Leaving the jar down on
  the second stop exposed **Play solo** after retries. Selecting it removed
  the room parameter and started solo. No production room was involved.

## What is live

- **2026-12-30 UTC, `65f2b71`:** [CI](https://github.com/qayshp/GridClickerGame/actions/runs/52645054821),
  [Pages](https://github.com/qayshp/GridClickerGame/actions/runs/52645411442),
  [Fly](https://github.com/qayshp/GridClickerGame/actions/runs/52645411493)
  and both [verification](https://github.com/qayshp/GridClickerGame/actions/runs/52645727574)
  [runs](https://github.com/qayshp/GridClickerGame/actions/runs/52645765402)
  passed. Both public build markers matched and the socket pointed to Fly.
  This supersedes the unstamped baseline below; recheck before relying on it.
- **2026-12-29, public HTTP reads:** [Pages](https://qayshp.github.io/GridClickerGame/)
  had the Fly socket URL and room bar; [Fly health](https://pixel-grid-rooms.fly.dev/healthz)
  returned `ok`. Neither exposed a build SHA. **Deploy jobs then:
  `517eead`**, not proof of current bytes, a browser's cache or Fly machine
  count. An authorized maintainer can check the app's release, image and
  single running machine in the Fly dashboard, and the Pages deployment
  and actual jobs in Actions. No GitHub [release](https://github.com/qayshp/GridClickerGame/releases)
  or Git tag was listed.
- [CI on 517eead](https://github.com/qayshp/GridClickerGame/actions/runs/49739162342)
  failed installing Chromium on Dec 16; [Fly](https://github.com/qayshp/GridClickerGame/actions/runs/49739354405)
  and [Pages](https://github.com/qayshp/GridClickerGame/actions/runs/49739354415)
  skipped. Attempt 2 passed Dec 21, followed by successful **deploy** jobs
  for [Fly](https://github.com/qayshp/GridClickerGame/actions/runs/50792725490)
  and [Pages](https://github.com/qayshp/GridClickerGame/actions/runs/50792725497).
  This supersedes the earlier [39683c8 baseline](https://github.com/qayshp/GridClickerGame/actions/runs/49512103055).
  The [Dec 15 live guest test](live-multiplayer-test.md) predates both.
- **Manual copies:** [original URL](https://pixel-grid-3q91gr.freebuff.site)
  redirects to [Freebuff Sites](https://gridclicker.freebuff.site/).
  Both that page and [preview](https://pixel-grid-3q91gr-preview.freebuff.site/)
  still served solo-only HTML on Dec 29. Exact revisions unknown. No
  scheduled publish; see [deployment](../README.md#deployment). CI runs
  on branch pushes and PRs. Main CI completion triggers Pages and Fly;
  verification follows successful deployment workflows. No cron in
  these repository workflows.

## Where to resume

- **Updates:** compare against current main, recheck branch CI and the
  [open PRs](https://github.com/qayshp/GridClickerGame/pulls).
  Get owner approval before landing: a main push can reset rooms. After an
  authorized rollout check both deploy jobs, the expected full SHA on
  both endpoints and the socket URL ([#12](https://github.com/qayshp/GridClickerGame/issues/12)).
  Verify skip warnings on a real skipped run ([#13](https://github.com/qayshp/GridClickerGame/issues/13)).
  Refreshing or retiring the manual copies is a separate owner decision.
- **Independent work:** [client](../game/client/src/main/scala/game/client)
  → [shared rules and protocol](../game/shared/src/main/scala/game/shared)
  → [room server](../game/server/src/main/scala/game/server). A useful
  follow-up to [#14](https://github.com/qayshp/GridClickerGame/issues/14)
  is to automate the local fallback and restart checks above. Own the
  disposable JVM in the test; never stop an existing user's process.
  Assert a fresh board after restart, not a fixed tick at observation time.
  See [load targets and open
  options](multiplayer-plan.md#12-test-plan); no priority assigned.
- **Avoid false positives:** Chromium offline mode did not close an existing
  socket; close the test socket explicitly. Check identity and player count,
  not exact scores across ticks. A full outbox must admit a close marker by
  dropping a frame (`8586b0e`); check presence, not final position
  (`91d02bb`), and confirm actual socket closure.

## Refresh the handoff

At milestones use the [review standard](https://gist.github.com/qayshp/0238dd40b2e951c3fa985c6e8af80c61)
as a checklist. Compare worktrees, ignored files, stash, current remote
heads and PR tips with source; distinguish equal trees from missing commits.
Check links, a clean build, actual job logs, deployments and manual copies.
Review author metadata, downloadable artifacts, logs and third-party data
before publication; report unexpected exposure privately. Record dated
evidence, gaps and the next acceptance check. Have a fresh reader try it
from the README without prior chat. Routine changes follow [AGENTS.md](../AGENTS.md).
