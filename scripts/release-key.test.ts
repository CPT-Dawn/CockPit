// Runs docs/setup.md's "Making the release key" steps as written, with a fake 1Password CLI
// and a fake clipboard on PATH and a made-up password on stdin, from inside a throwaway
// checkout. Nothing here touches 1Password.
import { afterEach, beforeEach, expect, setDefaultTimeout, test } from "bun:test";
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";

const PASSWORD = "made-up-release-password-0001";
// Each test starts keytool's JVM once or twice to make and check an RSA key, which takes about
// 5 s on a CI runner: past bun's default timeout.
setDefaultTimeout(30_000);
const setup = readFileSync(resolve(import.meta.dir, "../docs/setup.md"), "utf8");
let dir: string;
let checkout: string;
let log: string;

/** The shell block under docs/setup.md's "Making the release key" heading. */
function keySteps(): string {
  const section = setup.split("### Making the release key")[1];
  if (!section) throw new Error("docs/setup.md has no \"Making the release key\" section");
  const block = section.match(/```sh\n([\s\S]*?)```/);
  if (!block) throw new Error("the release key section has no sh block");
  return block[1];
}

/** A fake command that records its arguments, one per line, and its stdin, and prints nothing. */
function fake(name: string) {
  const path = join(dir, "bin", name);
  writeFileSync(path, `#!/usr/bin/env bash\nprintf '%s\\n' "$@" >> "${log}/${name}"\ncat >> "${log}/${name}.stdin"\n`);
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
/** The item template the steps piped to `op item create -`. */
type Template = { title?: string; category?: string; fields?: { id?: string; label?: string; type?: string; value?: string }[] };
const template = (): Template => JSON.parse(readFileSync(join(log, "op.stdin"), "utf8"));
const field = (name: string) => template().fields?.find((f) => f.label === name)?.value;

test("stores a working release key and its password in the 1Password item", () => {
  const run = runSteps();

  expect(run.code, run.output).toBe(0);
  expect(opArgs()).toEqual(["item", "create", "--vault", "Dev", "-"]);
  expect(template().title).toBe("cockpit-signing-release");
  expect(template().category).toBe("PASSWORD");
  for (const name of ["password", "keystore_base64"]) expect(template().fields?.find((f) => f.label === name)?.type, name).toBe("CONCEALED");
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

test("never puts the password or the key in a command's arguments, where other processes can read them", () => {
  const run = runSteps();

  expect(run.code, run.output).toBe(0);
  const args = opArgs().join("\n");
  expect(args).not.toContain(PASSWORD);
  expect(args).not.toContain(field("keystore_base64")!.slice(0, 40));
  // Every command the steps run besides op and keytool is a shell builtin or a real tool whose
  // arguments the steps write out; none of them names the password or the key's text.
  expect(keySteps()).not.toMatch(/=\$\(base64|"password=|\$COCKPIT_STOREPASS"/);
});

test("never writes the key inside the checkout it runs from, and leaves no copy behind", () => {
  const run = runSteps();

  expect(run.code, run.output).toBe(0);
  expect(readdirSync(checkout)).toEqual([]);
  expect(readdirSync(join(dir, "tmp"))).toEqual([]);
});
