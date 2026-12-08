// Runs the real install script in a throwaway copy of the repo with a fake cargo, systemctl, sudo
// and id on PATH and a temporary HOME. Nothing here builds, starts a service or touches /etc.
import { afterEach, beforeEach, expect, test } from "bun:test";
import { cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir, userInfo } from "node:os";
import { join, resolve } from "node:path";

const GROUP = "fake-owner-group";
const RULE = "/etc/udev/rules.d/70-cockpit-camera.rules";
const TEMPLATE = resolve(import.meta.dir, "../packaging/70-cockpit-camera.rules.in");
const fakes = join(import.meta.dir, "fakes");
let dir: string;
let repo: string;
let home: string;
let log: string;

beforeEach(() => {
  dir = mkdtempSync(join(tmpdir(), "cockpit-install-"));
  repo = join(dir, "repo");
  home = join(dir, "home");
  log = join(dir, "log");
  for (const d of [join(repo, "scripts"), join(repo, "host"), join(dir, "bin"), log, join(home, ".config/cockpit")]) mkdirSync(d, { recursive: true });
  cpSync(join(import.meta.dir, "install-host.ts"), join(repo, "scripts/install-host.ts"));
  cpSync(resolve(import.meta.dir, "../packaging"), join(repo, "packaging"), { recursive: true });
  for (const fake of ["cargo", "systemctl", "sudo", "id"]) cpSync(join(fakes, fake), join(dir, "bin", fake));
  writeFileSync(join(home, ".config/cockpit/host.toml"), 'serial = "FAKE-TABLET-0003"\n');
});

afterEach(() => rmSync(dir, { recursive: true, force: true }));

function install(group = GROUP) {
  const result = Bun.spawnSync([process.execPath, join(repo, "scripts/install-host.ts")], {
    env: { HOME: home, PATH: [join(dir, "bin"), "/usr/bin", "/bin"].join(":"), FAKE_LOG: log, FAKE_GROUP: group },
  });
  return { code: result.exitCode, output: result.stdout.toString() + result.stderr.toString() };
}

const calls = (tool: string) => (existsSync(join(log, tool)) ? readFileSync(join(log, tool), "utf8").trim().split("\n") : []);
const installed = () => readFileSync(join(log, "installed-70-cockpit-camera.rules"), "utf8");
/** The rule's lines that do something: not comments, not blank. */
const ruleLines = (text: string) => text.split("\n").filter((l) => l.trim() !== "" && !l.trimStart().startsWith("#"));
/** Every command a rule runs, as RUN+= gives it. */
const runs = (text: string) => [...text.matchAll(/RUN\+="([^"]*)"/g)].map((m) => m[1]!);

test("installs the camera's udev rule as root, filled with the running user's group, and applies it at once", () => {
  const run = install();

  expect(run.code, run.output).toBe(0);
  const sudo = calls("sudo");
  expect(sudo.find((c) => c.startsWith("install "))).toMatch(new RegExp(`^install -m 0644 \\S+ ${RULE}$`));
  expect(sudo).toContain("udevadm control --reload");
  expect(sudo).toContain("udevadm trigger --action=add --subsystem-match=usb --attr-match=bInterfaceClass=0e");
  expect(runs(installed())).toEqual([`/usr/bin/chgrp ${GROUP} /sys%p/../authorized`, "/usr/bin/chmod g+w /sys%p/../authorized"]);
  // The service is still installed and restarted as before.
  expect(calls("systemctl").at(-1)).toBe("--user restart cockpit-host.service");
});

test("the rule reaches only a USB camera's authorized file", () => {
  install();
  const lines = ruleLines(installed());

  expect(lines).toHaveLength(1);
  // A video interface of a USB device as it is added: its device is the camera.
  expect(lines[0]).toContain('SUBSYSTEM=="usb"');
  expect(lines[0]).toContain('ENV{DEVTYPE}=="usb_interface"');
  expect(lines[0]).toContain('ATTR{bInterfaceClass}=="0e"');
  // It changes the one file, and gives the group write, nothing more: no MODE, OWNER or GROUP of a device node.
  expect(runs(lines[0]!).every((cmd) => cmd.endsWith(" /sys%p/../authorized"))).toBe(true);
  expect(lines[0]).not.toMatch(/MODE|OWNER|GROUP=/);
});

test("the template in the repo names no real user or group, only a place for the running user's", () => {
  const template = readFileSync(TEMPLATE, "utf8");

  expect(runs(template)).toEqual(["/usr/bin/chgrp @GROUP@ /sys%p/../authorized", "/usr/bin/chmod g+w /sys%p/../authorized"]);
  expect(template).not.toContain(userInfo().username);
  expect(template).not.toContain("arch-sense");
});

test("refuses a group name that could reach past the rule, and installs nothing", () => {
  const run = install('wheel /etc/shadow"; RUN+="/bin/sh');

  expect(run.code).not.toBe(0);
  expect(run.output).toContain("group");
  expect(calls("sudo")).toEqual([]);
  expect(calls("cargo")).toEqual([]);
});
