# Pixel Grid contributor guide

Start with [current evidence and next work](docs/status.md), then use
[development](README.md#development) for commands. Read only the relevant
[room design](docs/multiplayer-plan.md) sections for protocol or hosting work.

- Keep rules in [shared Scala](game/shared/src/main/scala/game/shared). Both
  the Scala.js solo loop and the JVM use GameState. In rooms the server alone
  decides state, purchases and reset rights. Keep Protocol and both peers
  compatible during separate client and server rollouts.
- Add rule tests with gameplay changes. Run the README shared and server
  suites and compile both targets. For UI work also run the solo Playwright
  suite and check affected room flows with two isolated contexts. Run
  `pnpm build` for workspace changes. Report skipped checks and reasons.
- Use disposable local data and trusted socket endpoints. Invite links can
  carry a ws override. Never publish resume tokens, private links, auth data,
  database contents or unredacted browser traces. Request scoped access
  from the maintainer through a private channel if needed.
- Get explicit owner authorization before production changes, credential
  changes or destructive operations. Even docs on main can trigger Pages
  and Fly deployment after CI and clear rooms. Keep one room machine.

## Definition of done

Update affected docs in the same change or PR. README owns usage and setup,
the plan owns design rationale and open options, and status links to dated
evidence and outstanding work. For significant findings record revision,
environment, method, result, limitations and next acceptance check. Preserve
failed approaches and mark superseded conclusions. Link issues or runs
instead of copying trackers. Routine edits only need relevant updates.

At milestones compare these entry points with main, open work, source,
workflows and actual deploy jobs. Check links and try the documented baseline
from a clean checkout. Have a fresh reader identify the next task and gaps.
