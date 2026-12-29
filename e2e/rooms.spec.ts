import { existsSync } from "node:fs";
import { expect, test, type BrowserContext, type Page } from "@playwright/test";

const ROOM_JAR = "game/server/target/pixel-grid-server.jar";
const ROOM_WS = "ws://127.0.0.1:9000/ws";
const MAX_PLAYERS = 8;

type PlayerState = {
  id: string;
  name: string;
  online?: boolean;
  points?: number;
  x: number;
  y: number;
  steerDx?: number;
  steerDy?: number;
  lastGiftTick?: number;
};

type RoomState = {
  tick: number;
  players: Record<string, PlayerState>;
};

type Row = { name: string; you: boolean; host: boolean; meta: string; score: string };

type View = {
  url: string;
  roomState: string;
  roomCode: string;
  roomPlayers: string;
  resetVisible: boolean;
  rows: Row[];
  state: RoomState | null;
};

/**
 * Record every state broadcast and keep a handle on the WebSocket, so the spec
 * can inspect same-tick frames and close the connection without offline mode.
 */
async function trackContext(context: BrowserContext): Promise<void> {
  await context.addInitScript(() => {
    const w = window as any;
    const log: any[] = [];
    let current: string | undefined;
    Object.defineProperty(window, "__pixelGridState", {
      configurable: true,
      get: () => current,
      set: (value: unknown) => {
        current = typeof value === "string" ? value : JSON.stringify(value);
        try {
          log.push(JSON.parse(current));
          if (log.length > 600) log.splice(0, log.length - 600);
        } catch {
          // Ignore non-JSON values; the client always writes JSON.
        }
      },
    });
    w.__roomStateLog = log;

    const Native = window.WebSocket;
    const sockets: WebSocket[] = [];
    w.__roomSockets = sockets;
    function Tracked(url: string | URL, protocols?: string | string[]) {
      const ws = protocols === undefined ? new Native(url) : new Native(url, protocols);
      sockets.push(ws);
      return ws;
    }
    Tracked.prototype = Native.prototype;
    for (const key of ["CONNECTING", "OPEN", "CLOSING", "CLOSED"] as const) {
      Object.defineProperty(Tracked, key, { value: Native[key] });
    }
    w.WebSocket = Tracked;
  });
}

async function view(page: Page): Promise<View> {
  return page.evaluate(() => {
    const raw = (window as any).__pixelGridState;
    let state: RoomState | null = null;
    try {
      state = raw ? (typeof raw === "string" ? JSON.parse(raw) : raw) : null;
    } catch {
      state = null;
    }
    const reset = document.getElementById("reset-btn");
    const resetStyle = reset ? getComputedStyle(reset) : null;
    const rows = [...document.querySelectorAll("#player-list .pl-row")].map((row) => {
      const nameEl = row.querySelector(".pl-name");
      const clone = nameEl ? (nameEl.cloneNode(true) as Element) : null;
      clone?.querySelectorAll(".pl-you, .pl-host").forEach((node) => node.remove());
      return {
        name: clone?.textContent?.trim() || "",
        you: row.classList.contains("you"),
        host: Boolean(row.querySelector(".pl-host")),
        meta: row.querySelector(".pl-meta")?.textContent?.trim() || "",
        score: row.querySelector(".pl-score")?.textContent?.trim() || "",
      };
    });
    return {
      url: location.href,
      roomState: document.getElementById("room-state")?.textContent?.trim() || "",
      roomCode: document.getElementById("room-code")?.textContent?.trim() || "",
      roomPlayers: document.getElementById("room-players")?.textContent?.trim() || "",
      resetVisible: Boolean(resetStyle && resetStyle.display !== "none" && resetStyle.visibility !== "hidden"),
      rows,
      state,
    };
  });
}

const stateOf = (page: Page): Promise<RoomState> =>
  page.evaluate(() => {
    const raw = (window as any).__pixelGridState;
    return (typeof raw === "string" ? JSON.parse(raw) : raw) as RoomState;
  });

const stateLogOf = (page: Page): Promise<RoomState[]> =>
  page.evaluate(() => ((window as any).__roomStateLog || []) as RoomState[]);

const clientId = (page: Page): Promise<string> =>
  page.evaluate(() => sessionStorage.getItem("pixelGridClientId") || "");

/** Wait until the page shows Connected with exactly the expected players, all online. */
async function waitConnected(page: Page, expectedOnline: number): Promise<View> {
  await page.waitForFunction(
    (expected) => {
      if (document.getElementById("room-state")?.textContent?.trim() !== "Connected") return false;
      const raw = (window as any).__pixelGridState;
      if (!raw) return false;
      try {
        const state = JSON.parse(raw);
        const players = Object.values(state.players || {}) as any[];
        return players.length === expected && players.filter((p) => p.online !== false).length === expected;
      } catch {
        return false;
      }
    },
    expectedOnline,
    { timeout: 30_000 },
  );
  return view(page);
}

/** Wait until both pages report the same tick and the same board positions. */
async function waitForSameTick(pageA: Page, pageB: Page, minTick: number): Promise<number> {
  let seen = -1;
  await expect
    .poll(
      async () => {
        const [a, b] = await Promise.all([stateOf(pageA), stateOf(pageB)]);
        if (!a || !b || a.tick < minTick) return "";
        const aIds = Object.keys(a.players).sort();
        const bIds = Object.keys(b.players).sort();
        const same =
          a.tick === b.tick &&
          aIds.join(",") === bIds.join(",") &&
          aIds.every((id) => a.players[id].x === b.players[id].x && a.players[id].y === b.players[id].y);
        if (!same) return "";
        seen = a.tick;
        return `tick ${a.tick}`;
      },
      { timeout: 15_000 },
    )
    .not.toBe("");
  return seen;
}

test.describe("private rooms", () => {
  test("two browser windows play one room with reconnect, reset and gifts", async ({ browser, baseURL }, testInfo) => {
    test.skip(testInfo.project.name !== "desktop", "the two-window room flow runs once in the desktop project");
    test.skip(!existsSync(ROOM_JAR), "room server jar missing: run `cd game && sbt server/assembly` first");
    test.setTimeout(180_000);

    const origin = new URL(baseURL!).origin;
    const plainUrl = new URL("/?ws=" + encodeURIComponent(ROOM_WS), baseURL!).href;
    const contextA = await browser.newContext({ viewport: { width: 1380, height: 1050 } });
    const contextB = await browser.newContext({ viewport: { width: 1380, height: 1050 } });
    const pageErrors: string[] = [];

    try {
      await trackContext(contextA);
      await trackContext(contextB);
      await contextA.grantPermissions(["clipboard-read", "clipboard-write"], { origin });
      const pageA = await contextA.newPage();
      const pageB = await contextB.newPage();
      for (const p of [pageA, pageB]) p.on("pageerror", (err) => pageErrors.push(String(err)));

      // 1. A plain visit creates a room and writes ?room=CODE, keeping ?ws=.
      await pageA.goto(plainUrl, { waitUntil: "domcontentloaded" });
      const aStart = await waitConnected(pageA, 1);
      const roomCode = aStart.roomCode;
      expect(roomCode).toMatch(/^[A-Z2-9]{6}$/);
      const urlA = new URL(pageA.url());
      expect(urlA.searchParams.get("room")).toBe(roomCode);
      expect(urlA.searchParams.get("ws")).toBe(ROOM_WS);
      expect(aStart.roomPlayers).toBe(`1/${MAX_PLAYERS}`);
      expect(aStart.resetVisible).toBe(true);
      expect(aStart.rows).toHaveLength(1);
      expect(aStart.rows[0]).toMatchObject({ you: true, host: true });
      const aId = await clientId(pageA);
      const aName = aStart.state!.players[aId].name;
      expect(aName).toMatch(/^Guest-[0-9A-F]{4}$/);

      // 2. The invite button copies the full link with room and ws.
      await pageA.bringToFront();
      await pageA.click("#copy-invite-btn");
      await expect(pageA.locator("#copy-invite-btn")).toContainText("Invite link copied");
      const inviteUrl = (await pageA.evaluate(() => navigator.clipboard.readText())).trim();
      const invite = new URL(inviteUrl);
      expect(invite.origin).toBe(origin);
      expect(invite.searchParams.get("room")).toBe(roomCode);
      expect(invite.searchParams.get("ws")).toBe(ROOM_WS);

      // 3. B opens the invite link and joins the same board.
      await pageB.goto(inviteUrl, { waitUntil: "domcontentloaded" });
      const bJoined = await waitConnected(pageB, 2);
      const aJoined = await waitConnected(pageA, 2);
      const bId = await clientId(pageB);
      expect(bId).not.toBe(aId);
      const bName = bJoined.state!.players[bId].name;
      expect(bName).not.toBe(aName);
      for (const v of [aJoined, bJoined]) {
        expect(v.roomCode).toBe(roomCode);
        expect(v.roomPlayers).toBe(`2/${MAX_PLAYERS}`);
        expect(Object.keys(v.state!.players).sort()).toEqual([aId, bId].sort());
        expect(v.rows.map((r) => r.name).sort()).toEqual([aName, bName].sort());
        expect(v.rows.find((r) => r.host)?.name).toBe(aName);
      }
      expect(aJoined.rows.find((r) => r.you)?.host).toBe(true);
      expect(bJoined.rows.find((r) => r.you)?.host).toBe(false);
      expect(aJoined.resetVisible).toBe(true);
      expect(bJoined.resetVisible).toBe(false);

      // 4. Both windows see the same ticks, positions and steering.
      await waitForSameTick(pageA, pageB, 2);
      await pageA.bringToFront();
      await pageA.keyboard.press("ArrowLeft");
      await expect
        .poll(
          async () => {
            const [a, b] = await Promise.all([stateOf(pageA), stateOf(pageB)]);
            return Boolean(a && b && a.players[aId]?.steerDx === -1 && b.players[aId]?.steerDx === -1);
          },
          { timeout: 10_000 },
        )
        .toBe(true);
      await waitForSameTick(pageA, pageB, 2);

      // 5. Refresh in B resumes the same player.
      const tokenKey = `pixelGridRoomToken:${roomCode}`;
      const tokenBeforeReload = await pageB.evaluate((key) => sessionStorage.getItem(key), tokenKey);
      expect(tokenBeforeReload).toBeTruthy();
      const bBeforeReload = (await stateOf(pageB)).players[bId];
      await pageB.reload({ waitUntil: "domcontentloaded" });
      const bReloaded = await waitConnected(pageB, 2);
      await waitConnected(pageA, 2);
      expect(await clientId(pageB)).toBe(bId);
      const bAfterReload = bReloaded.state!.players[bId];
      expect(bAfterReload.name).toBe(bBeforeReload.name);
      expect(bAfterReload.online).not.toBe(false);
      expect(Object.keys(bReloaded.state!.players).sort()).toEqual([aId, bId].sort());
      expect(bReloaded.roomPlayers).toBe(`2/${MAX_PLAYERS}`);
      expect(bReloaded.rows.find((r) => r.host)?.name).toBe(aName);
      expect(bReloaded.resetVisible).toBe(false);
      expect(await pageB.evaluate((key) => sessionStorage.getItem(key), tokenKey)).toBeTruthy();
      const aSeesReload = await waitConnected(pageA, 2);
      expect(aSeesReload.rows.find((r) => r.host)?.name).toBe(aName);

      // 6. Closing B's socket shows Reconnecting…, then B resumes the same player.
      await pageB.evaluate(() => {
        const w = window as any;
        const el = document.getElementById("room-state");
        w.__roomStateLogText = [el?.textContent?.trim() || ""];
        const observer = new MutationObserver(() => {
          const text = el?.textContent?.trim() || "";
          if (w.__roomStateLogText[w.__roomStateLogText.length - 1] !== text) w.__roomStateLogText.push(text);
        });
        if (el) observer.observe(el, { childList: true, characterData: true, subtree: true });
        w.__roomStateObserver = observer;
      });
      const tokenBeforeDrop = await pageB.evaluate((key) => sessionStorage.getItem(key), tokenKey);
      const closed = await pageB.evaluate(() => {
        const sockets: WebSocket[] = (window as any).__roomSockets || [];
        const active = [...sockets].reverse().find((ws) => ws.readyState === 1);
        if (!active) return false;
        active.close(4000, "test reconnect");
        return true;
      });
      expect(closed).toBe(true);
      await pageB.waitForFunction(
        () => ((window as any).__roomStateLogText || []).some((t: string) => t.startsWith("Reconnecting")),
        null,
        { timeout: 10_000 },
      );
      const bReconnected = await waitConnected(pageB, 2);
      await waitConnected(pageA, 2);
      const stateLog = await pageB.evaluate(() => {
        const w = window as any;
        w.__roomStateObserver?.disconnect();
        return w.__roomStateLogText as string[];
      });
      expect(stateLog.some((t) => t.startsWith("Reconnecting"))).toBe(true);
      expect(await clientId(pageB)).toBe(bId);
      const bAfterDrop = bReconnected.state!.players[bId];
      expect(bAfterDrop.name).toBe(bBeforeReload.name);
      expect(bAfterDrop.online).not.toBe(false);
      expect(Object.keys(bReconnected.state!.players).sort()).toEqual([aId, bId].sort());
      expect(bReconnected.roomPlayers).toBe(`2/${MAX_PLAYERS}`);
      expect(bReconnected.rows.find((r) => r.host)?.name).toBe(aName);
      expect(bReconnected.resetVisible).toBe(false);
      const tokenAfterDrop = await pageB.evaluate((key) => sessionStorage.getItem(key), tokenKey);
      expect(tokenAfterDrop).toBeTruthy();
      expect(tokenAfterDrop !== tokenBeforeDrop, "resume token rotated").toBe(true);
      const aAfterDrop = await waitConnected(pageA, 2);
      expect(aAfterDrop.resetVisible).toBe(true);

      // 7. Only the host can reset; both boards clear.
      await expect
        .poll(
          async () => Object.values((await stateOf(pageA)).players).reduce((sum, p) => sum + (p.points ?? 0), 0),
          { timeout: 15_000 },
        )
        .toBeGreaterThan(0);
      const beforeReset = await stateOf(pageA);
      const tickBeforeReset = beforeReset.tick;
      expect(tickBeforeReset).toBeGreaterThan(0);
      await pageA.bringToFront();
      pageA.once("dialog", (dialog) => dialog.accept());
      await pageA.click("#reset-btn");
      const resetSeen = (page: Page) =>
        page.waitForFunction(
          (prevTick) => {
            const raw = (window as any).__pixelGridState;
            if (!raw) return false;
            const state = JSON.parse(raw);
            const players = Object.values(state.players || {}) as any[];
            return (
              state.tick < prevTick &&
              players.length === 2 &&
              players.every((p) => (p.points ?? 0) === 0)
            );
          },
          tickBeforeReset,
          { timeout: 10_000 },
        );
      await Promise.all([resetSeen(pageA), resetSeen(pageB)]);
      const aAfterReset = await view(pageA);
      const bAfterReset = await view(pageB);
      for (const v of [aAfterReset, bAfterReset]) {
        expect(Object.values(v.state!.players).every((p) => (p.points ?? 0) === 0)).toBe(true);
        expect(v.roomPlayers).toBe(`2/${MAX_PLAYERS}`);
      }
      expect(aAfterReset.resetVisible).toBe(true);
      expect(bAfterReset.resetVisible).toBe(false);

      // 8. Gift: wait for a tick, then click at once, so the immediate gift
      // broadcast lands in the same tick as the state before it. This isolates
      // the transfer from tick scoring (movement gives +1 per tick).
      await expect
        .poll(async () => (await stateOf(pageA)).players[aId].points ?? 0, { timeout: 30_000 })
        .toBeGreaterThanOrEqual(10);
      await expect(pageA.locator("#gift-btn")).toBeEnabled();
      await expect(pageA.locator("#gift-btn")).toContainText(`5→8 · ${bName}`);

      const tickBeforeGift = (await stateOf(pageA)).tick;
      await pageA.waitForFunction(
        (prev) => {
          const raw = (window as any).__pixelGridState;
          return Boolean(raw && JSON.parse(raw).tick > prev);
        },
        tickBeforeGift,
        { timeout: 5_000 },
      );
      await pageA.evaluate(() => {
        const w = window as any;
        const log: any[] = w.__roomStateLog;
        log.length = 0;
        log.push(JSON.parse(w.__pixelGridState));
        (document.getElementById("gift-btn") as HTMLButtonElement).click();
      });
      await expect
        .poll(
          async () => {
            const log = await stateLogOf(pageB);
            return log.some(
              (s, i) => i > 0 && (s.players[aId]?.lastGiftTick ?? -1000) !== (log[i - 1].players[aId]?.lastGiftTick ?? -1000),
            );
          },
          { timeout: 5_000 },
        )
        .toBe(true);
      const bLog = await stateLogOf(pageB);
      const giftAt = bLog.findIndex(
        (s, i) => i > 0 && (s.players[aId]?.lastGiftTick ?? -1000) !== (bLog[i - 1].players[aId]?.lastGiftTick ?? -1000),
      );
      expect(giftAt).toBeGreaterThan(0);
      const beforeGift = bLog[giftAt - 1];
      const afterGift = bLog[giftAt];
      const firstGiftTick = afterGift.players[aId].lastGiftTick!;
      expect(beforeGift.tick).toBe(afterGift.tick);
      expect(afterGift.tick).toBe(firstGiftTick);
      expect(beforeGift.players[aId].points! - afterGift.players[aId].points!).toBe(5);
      expect(afterGift.players[bId].points! - beforeGift.players[bId].points!).toBe(8);
      await expect
        .poll(async () => (await stateOf(pageA)).players[aId].lastGiftTick ?? -1000, { timeout: 5_000 })
        .toBe(firstGiftTick);

      // A second click inside the 10-tick cooldown is ignored.
      await pageA.evaluate(() => (document.getElementById("gift-btn") as HTMLButtonElement).click());
      await pageA.waitForTimeout(1_300);
      const afterBlocked = await stateOf(pageA);
      expect(afterBlocked.players[aId].lastGiftTick ?? -1000).toBe(firstGiftTick);

      // Once 10 ticks have passed, the next gift is accepted.
      await expect
        .poll(async () => (await stateOf(pageA)).tick, { timeout: 20_000 })
        .toBeGreaterThanOrEqual(firstGiftTick + 10);
      await expect
        .poll(async () => (await stateOf(pageA)).players[aId].points ?? 0, { timeout: 10_000 })
        .toBeGreaterThanOrEqual(5);
      await expect(pageA.locator("#gift-btn")).toBeEnabled();
      await pageA.evaluate(() => (document.getElementById("gift-btn") as HTMLButtonElement).click());
      await expect
        .poll(async () => (await stateOf(pageB)).players[aId].lastGiftTick ?? -1000, { timeout: 5_000 })
        .toBeGreaterThanOrEqual(firstGiftTick + 10);
      await waitForSameTick(pageA, pageB, firstGiftTick + 10);
    } finally {
      await contextB.close();
      await contextA.close();
    }

    expect(pageErrors).toEqual([]);
  });
});
