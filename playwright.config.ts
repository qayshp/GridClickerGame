import { existsSync } from "node:fs";
import { defineConfig } from "@playwright/test";

const port = 4173;
const roomJar = "game/server/target/pixel-grid-server.jar";
const roomServerUrl = "http://127.0.0.1:9000/healthz";

type Server = {
  command: string;
  url: string;
  env?: Record<string, string>;
  reuseExistingServer: boolean;
  timeout: number;
};

const servers: Server[] = [
  {
    command: `python3 -m http.server ${port} --bind 127.0.0.1 --directory artifacts/pixel-game/dist/public`,
    url: `http://127.0.0.1:${port}`,
    reuseExistingServer: !process.env.CI,
    timeout: 30_000,
  },
];

// The rooms spec drives the JVM room server. Start it when the jar exists
// (`cd game && sbt server/assembly`); without the jar that spec is skipped.
// ALLOWED_ORIGINS is removed so the server accepts localhost origins.
if (existsSync(roomJar)) {
  const env: Record<string, string> = {};
  for (const [key, value] of Object.entries(process.env)) {
    if (value !== undefined && key !== "ALLOWED_ORIGINS") env[key] = value;
  }
  env.SCALA_PORT = "9000";
  servers.push({
    command: `java -XX:MaxRAMPercentage=50 -jar ${roomJar}`,
    url: roomServerUrl,
    env,
    reuseExistingServer: !process.env.CI,
    timeout: 30_000,
  });
}

export default defineConfig({
  testDir: "./e2e",
  fullyParallel: true,
  forbidOnly: Boolean(process.env.CI),
  retries: process.env.CI ? 1 : 0,
  workers: process.env.CI ? 2 : undefined,
  timeout: 90_000,
  expect: { timeout: 15_000 },
  reporter: "list",
  outputDir: "artifacts/pixel-grid-test/playwright-results",
  use: {
    baseURL: `http://127.0.0.1:${port}`,
    trace: "retain-on-failure",
    screenshot: "only-on-failure",
  },
  projects: [
    {
      name: "desktop",
      use: { viewport: { width: 1280, height: 900 } },
    },
    {
      name: "phone",
      testIgnore: "**/rooms.spec.ts",
      use: {
        viewport: { width: 390, height: 844 },
        isMobile: true,
        hasTouch: true,
        deviceScaleFactor: 2,
      },
    },
  ],
  webServer: servers,
});
