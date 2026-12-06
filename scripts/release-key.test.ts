// Runs the README's "Making the release key" steps as written, with a fake 1Password CLI
// and a fake clipboard on PATH and a made-up password on stdin, from inside a throwaway
// checkout. Nothing here touches 1Password.
import { afterEach, beforeEach, expect, test } from "bun:test";
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";

const PASSWORD = "made-up-release-password-0001";
const readme = readFileSync(resolve(import.meta.dir, "../README.md"), "utf8");
let dir: string;
let checkout: string;
let log: string;

/** The shell block under the README's "Making the release key" heading. */
function keySteps(): string {
  const section = readme.split("### Making the release key")[1];
  if (!section) throw new Error("the README has no \"Making the release key\" section");
  const block = section.match(/```sh\n([\s\S]*?)```/);
  if (!block) throw new Error("the release key section has no sh block");
  return block[1];
}

/** A fake command that records its arguments, one per line, and prints nothing. */
function fake(name: string) {
  const path = join(dir, "bin", name);
  writeFileSync(path, `#!/usr/bin/env bash\nprintf '%s\\n' "$@" >> "${log}/${name}"\ncat > /dev/null\n`);
  chmodSync(path, 0o755);
}

beforeEach(() => {
  dir = mkdtempSync(join(tmpdir(), "cockpit-release-key-"));
  checkout = join(dir, "checkout");
  log = join(dir, "log");
  for (const d of [checkout, log, join(dir, "bin"), join(dir, "tmp")]) mkdirSync(d, { recursive: true });
  for (const name of ["op", "wl-copy", "xclip", "xsel"]) fake(name);
});

afterEach(() => rmSync(dir, { recursive: true, force: true }));

function runSteps() {
  if (!Bun.which("keytool")) throw new Error("the release key test needs keytool (a JDK) on PATH");
  const result = Bun.spawnSync(["bash", "-euo", "pipefail", "-c", keySteps()], {
    cwd: checkout,
    env: { HOME: dir, TMPDIR: join(dir, "tmp"), XDG_RUNTIME_DIR: checkout, PATH: [join(dir, "bin"), process.env.PATH].join(":") },
    stdin: new TextEncoder().encode(`${PASSWORD}\n`),
  });
  return { code: result.exitCode, output: result.stdout.toString() + result.stderr.toString() };
}

const opArgs = () => (existsSync(join(log, "op")) ? readFileSync(join(log, "op"), "utf8").trim().split("\n") : []);
const field = (name: string) => opArgs().find((a) => a.startsWith(`${name}`) && a.includes("="))?.split("=").slice(1).join("=");

test("stores a working release key and its password in the 1Password item", () => {
  const run = runSteps();

  expect(run.code, run.output).toBe(0);
  expect(opArgs()).toContain("cockpit-signing-release");
  expect(field("password")).toBe(PASSWORD);
  const keystore = join(dir, "check.p12");
  writeFileSync(keystore, Buffer.from(field("keystore_base64")!, "base64"));
  const list = Bun.spawnSync(["keytool", "-list", "-keystore", keystore, "-storepass:env", "P"], { env: { ...process.env, P: PASSWORD } });
  expect(list.exitCode, list.stderr.toString()).toBe(0);
  expect(list.stdout.toString()).toContain("cockpit, ");
});

test("never puts the key on the clipboard or the terminal", () => {
  const run = runSteps();

  expect(run.code, run.output).toBe(0);
  for (const clipboard of ["wl-copy", "xclip", "xsel"]) expect(existsSync(join(log, clipboard)), clipboard).toBe(false);
  expect(run.output).not.toContain(PASSWORD);
  expect(run.output).not.toContain(field("keystore_base64")!.slice(0, 40));
});

test("never writes the key inside the checkout it runs from, and leaves no copy behind", () => {
  const run = runSteps();

  expect(run.code, run.output).toBe(0);
  expect(readdirSync(checkout)).toEqual([]);
  expect(readdirSync(join(dir, "tmp"))).toEqual([]);
});
