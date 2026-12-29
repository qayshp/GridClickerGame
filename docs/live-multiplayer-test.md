# Live multiplayer check — 15 December 2026

## Result

**Pass (historical, not a check of the current branch).** No build stamp
was available. Room and player identifiers below are aliases; the original
invite is not a test fixture.

A two-window Playwright check ran against the live GitHub Pages site and the
live Fly.io room server. All requested steps passed:

- create a room;
- copy the invite link;
- join from a second window;
- see both players in both windows;
- reconnect after a refresh and after a dropped socket;
- run a host-only reset that both windows received.

## Environment

| Item | Value |
|---|---|
| Client | https://qayshp.github.io/GridClickerGame/ |
| Room server | `wss://pixel-grid-rooms.fly.dev/ws` |
| Health check | https://pixel-grid-rooms.fly.dev/healthz |
| Fly app | `pixel-grid-rooms`, one 256 MB machine in `iad`, release 2 |
| Test run (UTC) | 2026-12-15 09:49:46 to 09:49:53 |
| Browser | Headless Chromium 159.0.8154.6 through Playwright 1.65.2 |
| Windows | Two separate browser contexts at 1380 × 1050 |
| Room | `GAME42` |

## Steps and results

### 1. Create a room

Window A opened the plain Pages URL with no parameters.

| Check | Result |
|---|---|
| Room bar state | `Connected` (green) |
| Room code shown | `GAME42` |
| Address bar | `https://qayshp.github.io/GridClickerGame/?room=GAME42` |
| Online count | `1/8` |
| Player | `Guest-AAAA`, online, marked `YOU` and `HOST` |
| Reset button | Visible |

### 2. Copy the invite link

Window A clicked **🔗 Copy invite link**.

| Check | Result |
|---|---|
| Button text | `✓ Invite link copied` |
| Clipboard text | `https://qayshp.github.io/GridClickerGame/?room=GAME42` |
| Clipboard matches room | Yes |

The clipboard was read back with `navigator.clipboard.readText()` after
granting clipboard permissions to the Pages origin.

### 3. Join from the copied link

Window B opened the copied invite URL.

| Check | Window A | Window B |
|---|---|---|
| Address / join URL | `...?room=GAME42` | `...?room=GAME42` |
| Room state | `Connected` | `Connected` |
| Online count | `2/8` | `2/8` |
| Player list contains `Guest-AAAA` | Yes, online, `HOST` | Yes, online, `HOST` |
| Player list contains `Guest-BBBB` | Yes, online | Yes, online, `YOU` |
| Reset button visible | Yes | No (hidden) |

Both windows showed the same two player ids and names. The names were
distinct (`Guest-AAAA` and `Guest-BBBB`), and `Guest-AAAA` remained the host.

### 4. Reconnect after a refresh

Window B reloaded the room URL. Its stored resume token was present before and
after the reload.

| Check | Result |
|---|---|
| Player id before / after | `guest-b` / same |
| Player name before / after | `Guest-BBBB` / same |
| Points before / after | 3 / 3 |
| Online count after reload | `2/8` in both windows |
| Duplicate player created | No |
| Host after reload | Still `Guest-AAAA` in window A |
| Reset visibility after reload | Host visible, guest hidden |

### 5. Automatic reconnect after a dropped socket

The test wrapped `window.WebSocket` in window B, recorded room-state text
changes, and closed window B's active socket. The room bar changed:

`Connected` → `Reconnecting…` → `Connected`

| Check | Result |
|---|---|
| Reconnecting banner | `Reconnecting…` |
| Player id before / after | `guest-b` / same |
| Player name before / after | `Guest-BBBB` / same |
| Points before / after | 3 / 3 |
| Online count after retry | `2/8` in both windows |
| Duplicate player created | No |
| Host after retry | Still `Guest-AAAA` |
| Reset visibility after retry | Host visible, guest hidden |

Headless Chromium's offline emulation did not close the existing WebSocket, so
the automatic reconnect was triggered by closing the active socket directly.
The refresh check above covers reconnect after a reload.

### 6. Host reset

Before the reset both windows showed tick `7` and these scores:

- `Guest-BBBB`: 4 points
- `Guest-AAAA`: 12 points

Window A (the host) clicked **⟳ Reset** and accepted this confirmation dialog:

> Reset the game? All scores, upgrades, food, monsters and waves will be reset for everyone.

| Check | Window A | Window B |
|---|---|---|
| Tick after reset | `0` | `0` |
| Scores after reset | `Guest-BBBB` 0, `Guest-AAAA` 0 | `Guest-BBBB` 0, `Guest-AAAA` 0 |
| Online count after reset | `2/8` | `2/8` |
| Reset button after reset | Visible | Hidden |

Both windows received the reset frame within the same second.

## Errors and notes

- No browser console errors or uncaught page errors occurred. The expected
  `404` for `/api/auth/user` on the static Pages host was ignored because it
  was how the client detected a guest session at the time; the auth probe and
  login UI have since been retired.
- The test room was left to expire through the server's normal 10-minute idle
  cleanup after both windows closed. Rooms live in the Fly process memory, so
  a deploy or restart clears rooms.
- Screenshots and the raw JSON result were saved locally under
  `artifacts/pixel-grid-test/live/` (git-ignored). This live check was an ad-hoc
  run against the deployed site and server. The committed two-browser test
  [e2e/rooms.spec.ts](../e2e/rooms.spec.ts) now automates the main two-window
  flow locally and in CI. Offline fallback and restart were reported in an
  [earlier local check](multiplayer-plan.md#2-where-we-are), not demonstrated
  by this live run. Request any retained, redacted evidence privately from
  the maintainer; the original files are not required to rerun the test.
