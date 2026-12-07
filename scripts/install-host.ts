// bun run host:install: builds the Host, installs it as ~/.local/bin/cockpit-host, links its
// systemd user unit and (re)starts it. The Host's config, ~/.config/cockpit/host.toml, holds
// the tablet's serial and is never written here: copy host.example.toml and fill it in.
import { existsSync, mkdirSync, copyFileSync, rmSync, symlinkSync } from "node:fs";
import { homedir } from "node:os";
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

if (!existsSync(config)) {
  console.error(`host:install: no config at ${config}. Copy ${join(repo, "packaging/host.example.toml")} there and set the tablet's serial.`);
  process.exit(1);
}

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
run(["systemctl", "--user", "daemon-reload"]);
run(["systemctl", "--user", "enable", "cockpit-host.service"]);
run(["systemctl", "--user", "restart", "cockpit-host.service"]);
console.log("host:install: cockpit-host is running; journalctl --user -u cockpit-host follows it");
