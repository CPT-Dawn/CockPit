// What deploy and provision share: the tablet's serial from the Host's config, and adb runs
// whose output is printed with that serial masked, so it never lands in a log or the repo.
import { existsSync, readFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";

export const PACKAGE = "dev.cptdawn.cockpit";

/** A failure the script explains in one line and exits 1 on. */
export class ScriptError extends Error {}

export function tabletSerial(): string {
  const configHome = process.env.XDG_CONFIG_HOME || join(process.env.HOME || homedir(), ".config");
  const path = join(configHome, "cockpit", "host.toml");
  if (!existsSync(path)) throw new ScriptError(`no Host config at ${path}; it names the tablet's serial`);
  let config: Record<string, unknown>;
  try {
    config = Bun.TOML.parse(readFileSync(path, "utf8")) as Record<string, unknown>;
  } catch {
    // Not the parser's message: it may quote the line that holds the serial.
    throw new ScriptError(`${path} is not valid TOML`);
  }
  const serial = config.serial;
  if (typeof serial !== "string" || serial.trim() === "") throw new ScriptError(`${path} has no serial for the tablet`);
  return serial;
}

/** Runs a command whose output may name the tablet; returns that output with the serial masked. */
export function runQuiet(cmd: string[], serial: string): { exitCode: number; output: string } {
  const result = Bun.spawnSync(cmd, { stdout: "pipe", stderr: "pipe" });
  const output = (result.stdout.toString() + result.stderr.toString()).replaceAll(serial, "<tablet>").trim();
  return { exitCode: result.exitCode, output };
}

/** Like runQuiet, but prints the masked output and throws when the command fails. */
export function runMasked(what: string, cmd: string[], serial: string): string {
  const { exitCode, output } = runQuiet(cmd, serial);
  if (output) console.log(output);
  if (exitCode !== 0) throw new ScriptError(`${what} failed (exit ${exitCode})`);
  return output;
}

/** Runs a script's main, turning a ScriptError into a one-line message and exit 1. */
export function main(name: string, body: () => void) {
  try {
    body();
  } catch (e) {
    if (!(e instanceof ScriptError)) throw e;
    console.error(`${name}: ${e.message}`);
    process.exit(1);
  }
}
