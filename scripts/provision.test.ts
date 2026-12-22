// Runs the real provision script with a fake adb on PATH and a temporary HOME whose Host
// config names a fake tablet. Nothing here reaches a device.
import { afterEach, beforeEach, expect, test } from "bun:test";
import { cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const SERIAL = "FAKE-TABLET-0002";
const scripts = import.meta.dir;
let dir: string;
let home: string;
let log: string;

beforeEach(() => {
  dir = mkdtempSync(join(tmpdir(), "cockpit-provision-"));
  home = join(dir, "home");
  log = join(dir, "log");
  for (const d of [join(dir, "bin"), log, join(home, ".config/cockpit")]) mkdirSync(d, { recursive: true });
  cpSync(join(scripts, "fakes/adb"), join(dir, "bin/adb"));
  writeFileSync(join(home, ".config/cockpit/host.toml"), `serial = "${SERIAL}"\n`);
});

afterEach(() => rmSync(dir, { recursive: true, force: true }));

function provision(env: Record<string, string> = {}) {
  const result = Bun.spawnSync([process.execPath, join(scripts, "provision.ts")], {
    env: { HOME: home, PATH: [join(dir, "bin"), "/usr/bin", "/bin"].join(":"), FAKE_LOG: log, ...env },
  });
  return { code: result.exitCode, output: result.stdout.toString() + result.stderr.toString() };
}

const adbCalls = () => (existsSync(join(log, "adb")) ? readFileSync(join(log, "adb"), "utf8").trim().split("\n") : []);
const dpmCalls = () => adbCalls().filter((c) => c.includes("set-device-owner"));

test("makes the CockPit the device owner of the tablet named in the Host's config, then starts it", () => {
  const run = provision();

  expect(run.code, run.output).toBe(0);
  expect(dpmCalls()).toEqual([`-s ${SERIAL} shell dpm set-device-owner dev.cptdawn.cockpit/.AdminReceiver`]);
  expect(adbCalls().at(-1)).toBe(`-s ${SERIAL} shell am start -n dev.cptdawn.cockpit/.MainActivity`);
});

test("lets the screen go off 15 s after the PC is gone, also on a tablet that is provisioned already", () => {
  const run = provision({ FAKE_ADB_OWNER: "dev.cptdawn.cockpit" });

  expect(run.code, run.output).toBe(0);
  expect(adbCalls()).toContain(`-s ${SERIAL} shell settings put system screen_off_timeout 15000`);
});

test("asks for bun run deploy first when the CockPit is not installed yet", () => {
  const run = provision({ FAKE_ADB_NOT_INSTALLED: "1" });

  expect(run.code).not.toBe(0);
  expect(run.output).toContain("bun run deploy");
  expect(dpmCalls()).toEqual([]);
});

test("leaves an existing CockPit device owner alone and starts the app", () => {
  const run = provision({ FAKE_ADB_OWNER: "dev.cptdawn.cockpit" });

  expect(run.code, run.output).toBe(0);
  expect(run.output).toContain("already");
  expect(dpmCalls()).toEqual([]);
  expect(adbCalls().at(-1)).toBe(`-s ${SERIAL} shell am start -n dev.cptdawn.cockpit/.MainActivity`);
});

test("stops with dpm's reason when the tablet refuses, even though adb shell exits 0", () => {
  const refusal = "java.lang.IllegalStateException: Not allowed to set the device owner because there are already some accounts on the device";
  const run = provision({ FAKE_ADB_DPM_OUTPUT: refusal });

  expect(run.code).not.toBe(0);
  expect(run.output).toContain(refusal);
  expect(run.output).toContain("factory reset");
  expect(adbCalls().some((c) => c.includes("am start"))).toBe(false);
});

test("reports adb's own error with the serial masked when the tablet is unreachable", () => {
  const run = provision({ FAKE_ADB_FAIL: "1" });

  expect(run.code).not.toBe(0);
  expect(run.output).toContain("not found");
  expect(run.output).not.toContain(SERIAL);
  expect(dpmCalls()).toEqual([]);
});
