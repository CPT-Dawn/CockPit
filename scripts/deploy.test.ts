// Runs the real deploy script in a throwaway copy of the repo, with a fake Gradle wrapper,
// a fake adb on PATH and a temporary HOME. Nothing here reaches a device.
import { afterEach, beforeEach, expect, test } from "bun:test";
import { chmodSync, cpSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const SERIAL = "FAKE-TABLET-0001";
const fakes = join(import.meta.dir, "fakes");
let dir: string;
let repo: string;
let home: string;
let log: string;

beforeEach(() => {
  dir = mkdtempSync(join(tmpdir(), "cockpit-deploy-"));
  repo = join(dir, "repo");
  home = join(dir, "home");
  log = join(dir, "log");
  for (const d of [join(repo, "scripts"), join(repo, "android"), join(dir, "bin"), log, home]) mkdirSync(d, { recursive: true });
  cpSync(join(import.meta.dir, "deploy.ts"), join(repo, "scripts/deploy.ts"));
  cpSync(join(fakes, "gradlew"), join(repo, "android/gradlew"));
  cpSync(join(fakes, "adb"), join(dir, "bin/adb"));
  writeConfig(`serial = "${SERIAL}"\nport = 47800\n`);
});

afterEach(() => rmSync(dir, { recursive: true, force: true }));

function writeConfig(text: string) {
  mkdirSync(join(home, ".config/cockpit"), { recursive: true });
  writeFileSync(join(home, ".config/cockpit/host.toml"), text);
}

function deploy() {
  const keytool = Bun.which("keytool");
  if (!keytool) throw new Error("the deploy test needs keytool (a JDK) on PATH");
  const result = Bun.spawnSync([process.execPath, join(repo, "scripts/deploy.ts")], {
    cwd: repo,
    env: {
      HOME: home,
      PATH: [join(dir, "bin"), join(keytool, ".."), "/usr/bin", "/bin"].join(":"),
      FAKE_LOG: log,
    },
  });
  return { code: result.exitCode, output: result.stdout.toString() + result.stderr.toString() };
}

const lines = (name: string) => (existsSync(join(log, name)) ? readFileSync(join(log, name), "utf8").trim().split("\n") : []);
const keyDir = () => join(home, ".local/share/cockpit");
const mode = (path: string) => statSync(path).mode & 0o777;

test("builds the release APK and installs it on the tablet named in the Host's config", () => {
  const run = deploy();

  expect(run.code, run.output).toBe(0);
  const apk = join(repo, "android/app/build/outputs/apk/release/app-release.apk");
  expect(lines("gradle")).toContain("args=:app:assembleRelease");
  expect(lines("adb")).toEqual([
    `-s ${SERIAL} install -r ${apk}`,
    `-s ${SERIAL} shell am start -n dev.cptdawn.cockpit/.MainActivity`,
  ]);
});

test("makes a signing key outside the repo at mode 600 and hands it to Gradle", () => {
  const run = deploy();

  expect(run.code, run.output).toBe(0);
  const gradle = lines("gradle");
  expect(gradle).toContain(`keystore=${join(keyDir(), "release.p12")}`);
  expect(gradle).toContain("keystore_exists=yes");
  expect(gradle).toContain("password_set=yes");
  expect(mode(keyDir())).toBe(0o700);
  for (const name of readdirSync(keyDir())) expect(mode(join(keyDir(), name))).toBe(0o600);
});

test("keeps the same key from one deploy to the next", () => {
  expect(deploy().code).toBe(0);
  const before = readFileSync(join(keyDir(), "release.p12"));

  const run = deploy();

  expect(run.code, run.output).toBe(0);
  expect(readFileSync(join(keyDir(), "release.p12")).equals(before)).toBe(true);
});

test("refuses a key whose files others can read", () => {
  expect(deploy().code).toBe(0);
  chmodSync(join(keyDir(), "release.p12"), 0o644);
  rmSync(join(log, "adb"));

  const run = deploy();

  expect(run.code).not.toBe(0);
  expect(run.output).toContain("600");
  expect(lines("adb")).toEqual([]);
});

test("stops before building when the Host's config names no tablet", () => {
  writeConfig("port = 47800\n");

  const run = deploy();

  expect(run.code).not.toBe(0);
  expect(run.output).toContain("serial");
  expect(lines("gradle")).toEqual([]);
  expect(lines("adb")).toEqual([]);
});

test("leaves neither the serial nor the key in the repo or its output", () => {
  const run = deploy();

  expect(run.code, run.output).toBe(0);
  const password = readFileSync(join(keyDir(), "release.pass"), "utf8").trim();
  expect(run.output).not.toContain(SERIAL);
  expect(run.output).not.toContain(password);
  for (const path of filesUnder(repo)) {
    const text = readFileSync(path, "utf8");
    expect(text.includes(SERIAL), path).toBe(false);
    expect(text.includes(password), path).toBe(false);
  }
  expect(filesUnder(repo).some((p) => /\.(p12|jks|keystore)$/.test(p))).toBe(false);
});

function filesUnder(root: string): string[] {
  return readdirSync(root, { recursive: true, withFileTypes: true })
    .filter((e) => e.isFile())
    .map((e) => join(e.parentPath, e.name));
}
