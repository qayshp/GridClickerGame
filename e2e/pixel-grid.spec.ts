import { expect, test, type Page } from "@playwright/test";

type Player = {
  id: string;
  x: number;
  y: number;
  color: string;
  points?: number;
  prestige?: number;
  steerDx?: number;
  steerDy?: number;
  lastDashTick?: number;
  upgrades?: string[];
  moveDx?: number;
  moveDy?: number;
};

type Monster = { x: number; y: number; kind?: string; moveDx?: number; moveDy?: number };

type GameState = {
  tick: number;
  wave?: number;
  modifier?: string;
  players: Record<string, Player>;
  monsters: Monster[];
};

const gameState = (page: Page) =>
  page.evaluate(() => JSON.parse((window as any).__pixelGridState) as GameState);

function soloPlayer(state: GameState): Player {
  const player = state.players["solo"];
  expect(player, "solo player is present").toBeTruthy();
  return player;
}

async function open(page: Page, query = ""): Promise<GameState> {
  await page.goto(`/${query}`);
  await page.waitForFunction(() => Boolean((window as any).__pixelGridState), null, { timeout: 30_000 });
  return gameState(page);
}

async function shot(page: Page, name: string): Promise<void> {
  await page.waitForTimeout(200);
  await page.screenshot({
    path: `artifacts/pixel-grid-test/e2e/${test.info().project.name}-${name}.png`,
    fullPage: true,
  });
}

/** Pause the solo loop and wait for the frame pump to apply the debug placement. */
async function openPausedAt(page: Page, query: string, x: number, y: number): Promise<Player> {
  for (let attempt = 0; attempt < 3; attempt++) {
    await open(page, query);
    await page.click("#pause-btn");
    try {
      await expect
        .poll(
          async () => {
            const player = soloPlayer(await gameState(page));
            return `${player.x},${player.y}`;
          },
          { timeout: 5_000 },
        )
        .toBe(`${x},${y}`);
      return soloPlayer(await gameState(page));
    } catch {
      // A tick raced the pause; reopen and try again.
    }
  }
  throw new Error(`could not pause the solo player at ${x},${y}`);
}

test("solo practice starts with bots and responds to steering", async ({ page }) => {
  const initial = await open(page);
  expect(Object.keys(initial.players)).toHaveLength(3);
  await expect(page.locator("#status")).toContainText("Solo practice");
  await expect(page.locator("#shop-panel")).toBeVisible();
  await expect(page.locator("#pause-btn")).toBeVisible();
  await expect(page.locator("#speed-btn")).toContainText("1×");

  // No horizontal overflow on either viewport.
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1)).toBe(true);
  await shot(page, "solo-start");

  await page.keyboard.press("ArrowLeft");
  await expect.poll(async () => soloPlayer(await gameState(page)).steerDx ?? 0).toBe(-1);
  await expect(page.locator("#status")).toContainText("manual");
});

test("dash moves several cells and starts its cooldown", async ({ page }) => {
  const before = await openPausedAt(page, "?debugTick=10&debugAt=10,10", 10, 10);
  await page.keyboard.press("ArrowRight");
  await page.keyboard.press("Space");

  await expect
    .poll(async () => soloPlayer(await gameState(page)).lastDashTick ?? -1, { timeout: 5_000 })
    .toBeGreaterThanOrEqual(10);

  const after = soloPlayer(await gameState(page));
  expect(Math.abs(after.x - before.x) + Math.abs(after.y - before.y)).toBeGreaterThan(1);
  // The dash records its direction for the arrow on the player. uPickle omits
  // zero values, so a missing component means zero.
  expect(after.moveDx).toBe(1);
  expect(after.moveDy ?? 0).toBe(0);
  await shot(page, "dash");
});

test("on-screen dash is touch-only and counts down its cooldown", async ({ page }) => {
  const phone = test.info().project.name === "phone";
  const before = await openPausedAt(page, "?debugTick=10&debugAt=10,10", 10, 10);
  const dash = page.locator("#dash-btn");

  if (!phone) {
    // Desktop keeps the keyboard dash; the touch control stays out of the way.
    await expect(dash).toBeHidden();
    await page.keyboard.press("Space");
  } else {
    await expect(dash).toBeVisible();
    await expect(dash).toContainText("Dash");
    await expect(dash).toBeEnabled();
    await dash.click();

    // A fresh dash starts the eight-tick cooldown, shown on the button.
    await expect(dash).toBeDisabled();
    await expect(dash).toContainText("8s");

    await page.click("#pause-btn");
    await expect
      .poll(async () => (await dash.textContent()) ?? "", { timeout: 5_000 })
      .toMatch(/Dash [1-7]s/);
  }

  await expect
    .poll(async () => soloPlayer(await gameState(page)).lastDashTick ?? -1, { timeout: 5_000 })
    .toBeGreaterThanOrEqual(10);
  if (phone) {
    const after = soloPlayer(await gameState(page));
    expect(Math.abs(after.x - before.x) + Math.abs(after.y - before.y)).toBeGreaterThan(1);
    await shot(page, "dash-button");
  }
});

test("a refresh offers the autosaved run and restores it", async ({ page }) => {
  await open(page, "?debugTick=12&debugPoints=600&debugAt=10,10");
  const pathfinder = page.locator("#upgrade-pathfinder-btn");
  await expect(pathfinder).toBeEnabled();
  await pathfinder.click();
  // A bought upgrade leaves the shop grid and moves to the green Owned strip.
  await expect(pathfinder).toBeHidden();
  await expect(page.locator("#owned-list")).toContainText("Pathfinder");
  await expect(page.locator("#shop-count")).toHaveText("1/12 owned");

  // Every command and tick autosaves, so the upgrade must already be in storage.
  await expect
    .poll(() => page.evaluate(() => localStorage.getItem("pixelGridRun") ?? ""))
    .toContain("pathfinder");

  await page.click("#pause-btn");
  await page.waitForTimeout(1_200);
  const before = await gameState(page);
  const beforePlayer = soloPlayer(before);

  // Leave the debug query behind: debug URLs seed fresh runs, while a normal
  // page load is what offers the autosaved run.
  await page.goto("/");
  const prompt = page.locator("#resume-prompt");
  await expect(prompt).toBeVisible();
  await expect(page.locator("#resume-text")).toContainText(`${beforePlayer.points} pts`);
  // The preview board and its scores come from the snapshot, and controls that
  // only act on a live run stay out of the prompt.
  await expect(page.locator("#leaderboard")).toContainText("Nova");
  await expect(page.locator("#leaderboard")).toContainText(String(beforePlayer.points));
  await expect(page.locator("#dash-btn")).toBeHidden();
  await expect(page.locator("#prestige-btn")).toBeHidden();
  await expect(page.locator("#gift-btn")).toBeHidden();
  // The saved board is painted behind the prompt, not an empty arena: count
  // the yellow pellet pixels that an unstarted board would not have.
  const foodPixels = await page.evaluate(() => {
    const canvas = document.querySelector("canvas") as HTMLCanvasElement;
    const data = canvas.getContext("2d")!.getImageData(0, 0, canvas.width, canvas.height).data;
    let yellow = 0;
    for (let i = 0; i < data.length; i += 4) {
      if (data[i] > 200 && data[i + 1] > 180 && data[i + 2] < 140) yellow++;
    }
    return yellow;
  });
  expect(foodPixels).toBeGreaterThan(50);
  // A static host has no auth endpoint and the prompt's run has not started.
  await expect(page.locator("#login-btn")).toBeHidden();
  await expect(page.locator("#reset-btn")).toBeHidden();
  await shot(page, "resume-prompt");

  await page.click("#resume-run-btn");
  await page.waitForFunction(() => Boolean((window as any).__pixelGridState), null, { timeout: 30_000 });
  // Pause as soon as the restored state lands so the run does not advance.
  await page.click("#pause-btn");
  const after = await gameState(page);
  const afterPlayer = soloPlayer(after);

  expect(after.tick).toBeGreaterThanOrEqual(before.tick);
  expect(after.tick).toBeLessThan(before.tick + 3);
  expect(afterPlayer.upgrades).toContain("pathfinder");
  expect(afterPlayer.points).toBeGreaterThanOrEqual(beforePlayer.points! - 5);
  expect(Object.keys(after.players)).toHaveLength(3);
  await expect(prompt).toBeHidden();
  await expect(page.locator("#reset-btn")).toBeVisible();
  await expect(page.locator("#prestige-btn")).toBeVisible();
  await expect(page.locator("#gift-btn")).toBeVisible();
  await shot(page, "resumed");
});

test("the player list shows every player and their score", async ({ page }) => {
  await open(page, "?debugPoints=600");
  await page.click("#pause-btn");
  const list = page.locator("#player-list");
  await expect(page.locator("#players-btn")).toBeVisible();
  await expect(list).toBeHidden();

  await page.click("#players-btn");
  await expect(list).toBeVisible();
  await expect(list.locator(".pl-row")).toHaveCount(3);
  await expect(list.locator(".pl-row.you")).toHaveCount(1);
  await expect(list).toContainText("Guest");
  await expect(list).toContainText("Nova");
  await expect(list).toContainText("Rex");
  await expect(page.locator("#players-count")).toHaveText("3");

  // Every row swatch uses the same colour as that player's piece on the board.
  const state = await gameState(page);
  const toRgb = (hex: string) => {
    const n = parseInt(hex.slice(1), 16);
    return `rgb(${(n >> 16) & 255}, ${(n >> 8) & 255}, ${n & 255})`;
  };
  const expectedColors = Object.values(state.players).map((p) => toRgb(p.color)).sort();
  const shownColors = (
    await list.locator(".pl-swatch").evaluateAll((els) =>
      els.map((el) => getComputedStyle(el).backgroundColor)
    )
  ).sort();
  expect(shownColors).toEqual(expectedColors);

  // The active player has a non-colour marker too, so colour is not the only cue.
  await expect(list.locator(".pl-row.you")).toHaveAttribute("aria-current", "true");
  await expect(list.locator(".pl-row.you .pl-you")).toHaveText("YOU");
  await expect(page.locator("#leaderboard .lb-mine")).toContainText("YOU");
  await shot(page, "player-list");

  await page.click("#players-btn");
  await expect(list).toBeHidden();

  // Space on a focused button must open the list, not trigger a dash.
  await page.locator("#players-btn").focus();
  await page.keyboard.press("Space");
  await expect(list).toBeVisible();
  await page.keyboard.press("Space");
  await expect(list).toBeHidden();
});

test("shop purchase and prestige update the run", async ({ page }) => {
  await open(page, "?debugPoints=600");
  const pathfinder = page.locator("#upgrade-pathfinder-btn");
  await expect(pathfinder).toBeEnabled();
  await pathfinder.click();
  // The bought item leaves the grid, so it cannot look buyable when credits rise.
  await expect(pathfinder).toBeHidden();
  await expect(page.locator("#owned-list")).toContainText("Pathfinder");
  await expect(page.locator("#shop-count")).toHaveText("1/12 owned");
  await shot(page, "shop");

  // The header collapses the whole shop, grid and owned strip together.
  await expect(page.locator("#shop-body")).toBeVisible();
  await page.click("#shop-toggle");
  await expect(page.locator("#shop-body")).toBeHidden();
  await page.click("#shop-toggle");
  await expect(page.locator("#shop-body")).toBeVisible();

  // Space on the shop header toggles once and does not dash.
  await page.locator("#shop-toggle").focus();
  const dashBefore = soloPlayer(await gameState(page)).lastDashTick ?? -1000;
  await page.keyboard.press("Space");
  await expect(page.locator("#shop-body")).toBeHidden();
  expect(soloPlayer(await gameState(page)).lastDashTick ?? -1000).toBe(dashBefore);
  await page.keyboard.press("Space");
  await expect(page.locator("#shop-body")).toBeVisible();

  const prestige = page.locator("#prestige-btn");
  await expect(prestige).toBeEnabled();
  page.once("dialog", (dialog) => dialog.accept());
  await prestige.click();

  await expect.poll(async () => soloPlayer(await gameState(page)).prestige ?? 0).toBe(1);
  expect(soloPlayer(await gameState(page)).points ?? 0).toBeLessThan(100);
  await expect.poll(() => page.evaluate(() => localStorage.getItem("pixelGridPrestige"))).toBe("1");
  // Prestige clears upgrades: the item returns to the shop and the strip empties.
  await expect(pathfinder).toBeVisible();
  await expect(page.locator("#shop-count")).toHaveText("0/12 owned");
  await shot(page, "prestige");
});

test("fog wave limits vision and respects the monster cap", async ({ page }) => {
  // Fast-forwarding 661 frames keeps the pump busy, so pause after boot and
  // wait for the state to catch up rather than pinning an exact cell.
  await open(page, "?debugTick=661");
  await page.click("#pause-btn");
  await expect.poll(async () => (await gameState(page)).wave ?? 1).toBe(12);

  const state = await gameState(page);
  expect(state.modifier).toBe("fog");
  expect(state.monsters).toHaveLength(8);
  // Every monster carries a movement direction for its arrow. uPickle leaves
  // out zero values, so a missing component means zero.
  expect(state.monsters.every((m) => [-1, 0, 1].includes(m.moveDx ?? 0) && [-1, 0, 1].includes(m.moveDy ?? 0))).toBe(true);
  await shot(page, "fog");
});

test("dashing through a portal teleports to its partner", async ({ page }) => {
  await openPausedAt(page, "?debugTick=10&debugAt=4,4", 4, 4);

  await page.keyboard.press("ArrowRight");
  await page.keyboard.press("Space");

  await expect
    .poll(
      async () => {
        const player = soloPlayer(await gameState(page));
        return `${player.x},${player.y}`;
      },
      { timeout: 5_000 },
    )
    .toBe("26,15");
  await shot(page, "portal");
});

test("pause freezes the tick and resume advances it", async ({ page }) => {
  await open(page);
  await page.click("#pause-btn");
  await expect(page.locator("#pause-btn")).toContainText("Resume");

  // Let any tick already in flight land, then confirm the loop stays frozen.
  await page.waitForTimeout(1_200);
  const tick = (await gameState(page)).tick;
  await page.waitForTimeout(1_500);
  expect((await gameState(page)).tick).toBe(tick);
  await shot(page, "paused");

  await page.click("#pause-btn");
  await expect.poll(async () => (await gameState(page)).tick, { timeout: 5_000 }).toBeGreaterThan(tick);
});
