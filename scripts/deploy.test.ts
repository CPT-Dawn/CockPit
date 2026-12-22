// Runs the real deploy script in a throwaway git repo with a fake Gradle wrapper, a fake adb
// on PATH and a temporary HOME. The signing key stands in for what `dots secrets pull`
// writes. Nothing here reaches a device.
import { afterEach, beforeAll, beforeEach, expect, test } from "bun:test";
import { chmodSync, cpSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const SERIAL = "FAKE-TABLET-0001";
const PASSWORD = "fake-store-password-0001";
const SECRETS = ".signing.local.json";
const fakes = join(import.meta.dir, "fakes");
let keystoreBase64: string;
let dir: string;
let repo: string;
let home: string;
let log: string;

function sh(cmd: string[], cwd: string) {
  const result = Bun.spawnSync(cmd, { cwd, stdout: "pipe", stderr: "pipe" });
  if (result.exitCode !== 0) throw new Error(`${cmd.join(" ")}: ${result.stderr.toString()}`);
}

function git(cwd: string, ...args: string[]) {
  sh(["git", "-c", "user.name=test", "-c", "user.email=ping@cptdawn.dev", "-c", "init.defaultBranch=main", ...args], cwd);
}

// keytool's JVM makes a 2048-bit RSA key here, which can take more than bun's default 5 s on a
// CI runner: the same 30 s allowance as release-key.test.ts.
beforeAll(() => {
  const keyDir = mkdtempSync(join(tmpdir(), "cockpit-key-"));
  const keystore = join(keyDir, "release.p12");
  sh(["keytool", "-genkeypair", "-keystore", keystore, "-storetype", "PKCS12", "-alias", "cockpit", "-keyalg", "RSA",
    "-keysize", "2048", "-validity", "1", "-dname", "CN=CockPit test", "-storepass", PASSWORD, "-keypass", PASSWORD], keyDir);
  keystoreBase64 = readFileSync(keystore).toString("base64");
  rmSync(keyDir, { recursive: true, force: true });
}, 30_000);

beforeEach(() => {
  dir = mkdtempSync(join(tmpdir(), "cockpit-deploy-"));
  repo = join(dir, "repo");
  home = join(dir, "home");
  log = join(dir, "log");
  for (const d of [join(repo, "scripts"), join(repo, "android"), join(dir, "bin"), log, home]) mkdirSync(d, { recursive: true });
  for (const script of ["deploy.ts", "tablet.ts"]) cpSync(join(import.meta.dir, script), join(repo, "scripts", script));
  cpSync(join(fakes, "gradlew"), join(repo, "android/gradlew"));
  cpSync(join(fakes, "adb"), join(dir, "bin/adb"));
  writeFileSync(join(repo, ".gitignore"), `/${SECRETS}\n/android/app/build/\n`);
  git(repo, "init", "-q");
  git(repo, "add", "-A");
  git(repo, "commit", "-q", "-m", "init");
  writeSecrets(repo);
  writeConfig(`serial = "${SERIAL}"\n`);
});

afterEach(() => rmSync(dir, { recursive: true, force: true }));

function writeConfig(text: string) {
  mkdirSync(join(home, ".config/cockpit"), { recursive: true });
  writeFileSync(join(home, ".config/cockpit/host.toml"), text);
}

/** What `dots secrets pull` leaves in the checkout: gitignored, mode 600. */
function writeSecrets(checkout: string) {
  const path = join(checkout, SECRETS);
  writeFileSync(path, JSON.stringify({ keystore_base64: keystoreBase64, password: PASSWORD }), { mode: 0o600 });
  chmodSync(path, 0o600);
}

function deploy(checkout = repo, env: Record<string, string> = {}) {
  const keytool = Bun.which("keytool");
  if (!keytool) throw new Error("the deploy test needs keytool (a JDK) on PATH");
  const result = Bun.spawnSync([process.execPath, join(checkout, "scripts/deploy.ts")], {
    cwd: checkout,
    env: { HOME: home, PATH: [join(dir, "bin"), "/usr/bin", "/bin"].join(":"), FAKE_LOG: log, ...env },
  });
  return { code: result.exitCode, output: result.stdout.toString() + result.stderr.toString() };
}

const lines = (name: string) => (existsSync(join(log, name)) ? readFileSync(join(log, name), "utf8").trim().split("\n") : []);
const gradleSaw = (key: string) => lines("gradle").find((l) => l.startsWith(`${key}=`))?.slice(key.length + 1);

test("builds the release APK and installs it on the tablet named in the Host's config", () => {
  const run = deploy();

  expect(run.code, run.output).toBe(0);
  const apk = join(repo, "android/app/build/outputs/apk/release/app-release.apk");
  expect(lines("gradle")).toContain("args=:app:assembleRelease");
  expect(lines("adb")).toEqual([
    `-s ${SERIAL} install -r ${apk}`,
    `-s ${SERIAL} shell cmd package compile -m speed -f dev.cptdawn.cockpit`,
    `-s ${SERIAL} shell am start -n dev.cptdawn.cockpit/.MainActivity`,
  ]);
});

test("signs with the pulled key from a private copy outside the repo that it removes afterwards", () => {
  const run = deploy();

  expect(run.code, run.output).toBe(0);
  const keystore = gradleSaw("keystore")!;
  expect(gradleSaw("keystore_exists")).toBe("yes");
  expect(gradleSaw("keystore_mode")).toBe("600");
  expect(gradleSaw("password_set")).toBe("yes");
  expect(keystore.startsWith(dir)).toBe(false);
  expect(existsSync(keystore)).toBe(false);
});

test("uses the key pulled into the main checkout when run from a worktree", () => {
  const worktree = join(dir, "worktree");
  git(repo, "worktree", "add", "-q", worktree);

  const run = deploy(worktree);

  expect(run.code, run.output).toBe(0);
  expect(gradleSaw("keystore_exists")).toBe("yes");
  expect(lines("adb")[0]).toBe(`-s ${SERIAL} install -r ${join(worktree, "android/app/build/outputs/apk/release/app-release.apk")}`);
});

test("asks for dots secrets pull when the key has not been pulled", () => {
  rmSync(join(repo, SECRETS));

  const run = deploy();

  expect(run.code).not.toBe(0);
  expect(run.output).toContain("dots secrets pull");
  expect(lines("gradle")).toEqual([]);
  expect(lines("adb")).toEqual([]);
});

test("refuses a pulled key that others can read", () => {
  chmodSync(join(repo, SECRETS), 0o644);

  const run = deploy();

  expect(run.code).not.toBe(0);
  expect(run.output).toContain("600");
  expect(lines("gradle")).toEqual([]);
});

test("refuses a pulled key that git would commit", () => {
  writeFileSync(join(repo, ".gitignore"), "/android/app/build/\n");

  const run = deploy();

  expect(run.code).not.toBe(0);
  expect(run.output).toContain("gitignore");
  expect(lines("gradle")).toEqual([]);
});

for (const [variable, folder] of [["XDG_RUNTIME_DIR", "..runtime"], ["TMPDIR", "tmp"]] as const) {
  test(`refuses to copy the key into the repo when ${variable} points inside it`, () => {
    const inside = join(repo, folder);
    mkdirSync(inside);
    const env: Record<string, string> = { [variable]: inside };

    const run = deploy(repo, env);

    expect(run.code).not.toBe(0);
    expect(run.output).toContain("inside the repo");
    expect(lines("gradle")).toEqual([]);
    expect(readdirSync(inside)).toEqual([]);
  });

  test(`refuses to copy the key into another worktree of the repo when ${variable} points inside it`, () => {
    const other = join(dir, "other-worktree");
    git(repo, "worktree", "add", "-q", other);
    const inside = join(other, folder);
    mkdirSync(inside);
    const env: Record<string, string> = { [variable]: inside };

    const run = deploy(repo, env);

    expect(run.code).not.toBe(0);
    expect(run.output).toContain("inside the repo");
    expect(lines("gradle")).toEqual([]);
    expect(readdirSync(inside)).toEqual([]);
  });
}

test("stops before building when the Host's config names no tablet", () => {
  writeConfig("idle_minutes = 5\n");

  const run = deploy();

  expect(run.code).not.toBe(0);
  expect(run.output).toContain("serial");
  expect(lines("gradle")).toEqual([]);
  expect(lines("adb")).toEqual([]);
});

test("keeps the serial out of its output even when adb names it in an error", () => {
  const run = deploy(repo, { FAKE_ADB_FAIL: "1" });

  expect(run.code).not.toBe(0);
  expect(run.output).toContain("not found");
  expect(run.output).not.toContain(SERIAL);
});

test("leaves neither the serial nor the key in the repo or its output", () => {
  const run = deploy();

  expect(run.code, run.output).toBe(0);
  expect(run.output).not.toContain(SERIAL);
  expect(run.output).not.toContain(PASSWORD);
  for (const path of filesUnder(repo).filter((p) => !p.includes("/.git/") && !p.endsWith(SECRETS))) {
    const text = readFileSync(path, "utf8");
    expect(text.includes(SERIAL), path).toBe(false);
    expect(text.includes(PASSWORD), path).toBe(false);
    expect(/\.(p12|jks|keystore)$/.test(path), path).toBe(false);
  }
});

function filesUnder(root: string): string[] {
  return readdirSync(root, { recursive: true, withFileTypes: true })
    .filter((e) => e.isFile())
    .map((e) => join(e.parentPath, e.name));
}
