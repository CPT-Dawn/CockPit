// bun run host:install: builds the Host, installs it as ~/.local/bin/cockpit-host, links its
// systemd user unit and (re)starts it. The Host's config, ~/.config/cockpit/host.toml, holds
// the tablet's serial and is never written here: copy host.example.toml and fill it in.
// It also installs, through sudo, the udev rule that lets the running user's group turn the
// camera off and on (packaging/70-cockpit-camera.rules.in), filled with that group's name.
import { existsSync, mkdirSync, mkdtempSync, copyFileSync, readFileSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { homedir, tmpdir } from "node:os";
import { join, resolve } from "node:path";

const repo = resolve(import.meta.dir, "..");
const home = process.env.HOME || homedir();
const configHome = process.env.XDG_CONFIG_HOME || join(home, ".config");
const config = join(configHome, "cockpit", "host.toml");

function run(cmd: string[], cwd = repo) {
  const result = Bun.spawnSync(cmd, { cwd, stdout: "inherit", stderr: "inherit" });
  if (result.exitCode !== 0) {
    console.error(`host:install: ${cmd.join(" ")} failed (exit ${result.exitCode})`);
    process.exit(1);
  }
}

const RULE = "/etc/udev/rules.d/70-cockpit-camera.rules";

/** The running user's group, which the camera rule grants; only a plain group name is taken. */
function ownersGroup(): string {
  const result = Bun.spawnSync(["id", "-gn"], { stdout: "pipe", stderr: "inherit" });
  const group = result.stdout.toString().trim();
  if (result.exitCode !== 0 || !/^[A-Za-z_][A-Za-z0-9_.-]*\$?$/.test(group)) {
    console.error(`host:install: the running user's group (${JSON.stringify(group)}) is no plain group name; the camera rule is not installed`);
    process.exit(1);
  }
  return group;
}

/** Fills the camera rule's template for `group`, installs it as root and applies it to the camera plugged in now. */
function installCameraRule(group: string) {
  const template = readFileSync(join(repo, "packaging/70-cockpit-camera.rules.in"), "utf8");
  const scratch = mkdtempSync(join(tmpdir(), "cockpit-rule-"));
  try {
    const filled = join(scratch, "70-cockpit-camera.rules");
    writeFileSync(filled, template.replaceAll("@GROUP@", group));
    run(["sudo", "install", "-m", "0644", filled, RULE]);
  } finally {
    rmSync(scratch, { recursive: true, force: true });
  }
  run(["sudo", "udevadm", "control", "--reload"]);
  run(["sudo", "udevadm", "trigger", "--action=add", "--subsystem-match=usb", "--attr-match=bInterfaceClass=0e"]);
}

if (!existsSync(config)) {
  console.error(`host:install: no config at ${config}. Copy ${join(repo, "packaging/host.example.toml")} there and set the tablet's serial.`);
  process.exit(1);
}

const group = ownersGroup();
run(["cargo", "build", "--release", "--locked"], join(repo, "host"));
const bin = join(home, ".local/bin");
mkdirSync(bin, { recursive: true });
copyFileSync(join(repo, "host/target/release/cockpit-host"), join(bin, "cockpit-host.new"));
run(["mv", "-f", join(bin, "cockpit-host.new"), join(bin, "cockpit-host")]);

const units = join(configHome, "systemd/user");
mkdirSync(units, { recursive: true });
const unit = join(units, "cockpit-host.service");
rmSync(unit, { force: true });
symlinkSync(join(repo, "packaging/cockpit-host.service"), unit);
installCameraRule(group);
run(["systemctl", "--user", "daemon-reload"]);
run(["systemctl", "--user", "enable", "cockpit-host.service"]);
run(["systemctl", "--user", "restart", "cockpit-host.service"]);
console.log("host:install: cockpit-host is running; journalctl --user -u cockpit-host follows it");
