#!/usr/bin/env node
// Check that the live GitHub Pages page and the Fly room server report the
// same build SHA, and that the page still points at the room server.
//
// Environment:
//   EXPECTED_SHA      Commit SHA both deployments must report. When unset they
//                     only have to agree on a real SHA.
//   PAGES_URL         Default https://qayshp.github.io/GridClickerGame/
//   ROOM_HEALTH_URL   Default https://pixel-grid-rooms.fly.dev/healthz
//   EXPECTED_WS       Room server URL baked into the page. Default
//                     wss://pixel-grid-rooms.fly.dev/ws. Set to "" to skip.
//   VERIFY_ATTEMPTS   Number of tries (default 6).
//   VERIFY_DELAY_MS   Pause between tries in milliseconds (default 15000).

const pagesUrl = process.env.PAGES_URL || "https://qayshp.github.io/GridClickerGame/";
const healthUrl = process.env.ROOM_HEALTH_URL || "https://pixel-grid-rooms.fly.dev/healthz";
const expectedSha = (process.env.EXPECTED_SHA || "").trim();
const expectedWs = process.env.EXPECTED_WS ?? "wss://pixel-grid-rooms.fly.dev/ws";
const attempts = Math.max(1, Number(process.env.VERIFY_ATTEMPTS || 6));
const delayMs = Math.max(0, Number(process.env.VERIFY_DELAY_MS || 15000));
const placeholders = new Set(["", "unknown", "local", "dev"]);

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function extractAssignment(html, name) {
  const m = html.match(new RegExp(`window\\.${name}\\s*=\\s*"([^"]*)"`));
  return m ? m[1] : "";
}

function reports(actual, expected) {
  if (!actual) return false;
  if (!expected) return true;
  return actual === expected || (expected.length >= 7 && actual.startsWith(expected));
}

async function fetchText(url) {
  const sep = url.includes("?") ? "&" : "?";
  const res = await fetch(`${url}${sep}verify=${Date.now()}`, {
    cache: "no-store",
    headers: { "cache-control": "no-cache", pragma: "no-cache" },
    signal: AbortSignal.timeout(20000),
  });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.text();
}

async function checkOnce() {
  const problems = [];
  let pagesBuild = "";
  let pagesWs = "";
  let pagesSolo = false;
  let health = null;

  const [pagesResult, healthResult] = await Promise.allSettled([fetchText(pagesUrl), fetchText(healthUrl)]);

  if (pagesResult.status === "fulfilled") {
    const html = pagesResult.value;
    pagesBuild = extractAssignment(html, "__pixelGridBuild");
    pagesWs = extractAssignment(html, "__pixelGridWs");
    pagesSolo = html.includes("window.__pixelGridSolo");
    if (!pagesBuild) problems.push("Pages page has no window.__pixelGridBuild marker (deployed before the build stamp existed?)");
    if (expectedSha && !reports(pagesBuild, expectedSha)) {
      problems.push(`Pages build is "${pagesBuild || "missing"}", expected ${expectedSha}`);
    }
    if (expectedWs && pagesWs !== expectedWs) {
      problems.push(`Pages bakes room server "${pagesWs || "none"}", expected ${expectedWs}`);
    }
    if (expectedWs && pagesSolo) problems.push("Pages page is marked solo-only but should point at the room server");
  } else {
    problems.push(`Pages fetch failed: ${pagesResult.reason?.message || pagesResult.reason}`);
  }

  if (healthResult.status === "fulfilled") {
    try {
      health = JSON.parse(healthResult.value);
    } catch {
      problems.push("Room server /healthz did not return JSON");
    }
    if (health) {
      if (health.status !== "ok") problems.push(`Room server /healthz status is "${health.status}", expected "ok"`);
      if (!health.build) problems.push("Room server /healthz has no build field (deployed before the build stamp existed?)");
      if (expectedSha && !reports(health.build, expectedSha)) {
        problems.push(`Room server build is "${health.build || "missing"}", expected ${expectedSha}`);
      }
    }
  } else {
    problems.push(`Room server fetch failed: ${healthResult.reason?.message || healthResult.reason}`);
  }

  if (!expectedSha && !problems.length) {
    if (pagesBuild !== health.build) {
      problems.push(`Deployments disagree: Pages reports "${pagesBuild}", server reports "${health.build}"`);
    }
    if (placeholders.has(pagesBuild.toLowerCase())) {
      problems.push(`Pages build "${pagesBuild}" is a placeholder, not a commit SHA`);
    }
    if (pagesBuild.length < 7) problems.push(`Pages build "${pagesBuild}" is too short to be a commit SHA`);
  }

  return { problems, summary: { pagesBuild, pagesWs, health } };
}

async function main() {
  for (let attempt = 1; attempt <= attempts; attempt++) {
    const { problems, summary } = await checkOnce();
    if (!problems.length) {
      console.log(`Pages:  build=${summary.pagesBuild} ws=${summary.pagesWs || "none"}`);
      console.log(`Server: status=${summary.health.status} build=${summary.health.build}`);
      console.log(expectedSha ? `OK: both deployments report ${expectedSha}` : "OK: both deployments report the same build");
      return 0;
    }
    console.error(`Attempt ${attempt}/${attempts} failed:`);
    for (const problem of problems) console.error(`  - ${problem}`);
    if (attempt < attempts && delayMs > 0) await sleep(delayMs);
  }
  console.error("Deployment verification failed.");
  return 1;
}

process.exitCode = await main();
