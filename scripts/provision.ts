// bun run provision: the one-time step that makes the CockPit the tablet's device owner, so it
// may pin itself in lock-task mode and be the home screen, and sets how soon the screen goes off. Run it once on
// the freshly reset tablet, after the first `bun run deploy`.
import { main, PACKAGE, runMasked, runQuiet, ScriptError, tabletSerial } from "./tablet";

const ADMIN = `${PACKAGE}/.AdminReceiver`;

/** How long the screen stays on, black, once the PC is gone: longer than a restart of the Host or a deploy takes. */
const SCREEN_OFF_MILLIS = 15_000;

/** How far a dumpsys line is indented. */
const indent = (l: string) => l.length - l.trimStart().length;

/** The package `dumpsys device_policy` names as device owner, if any. */
function deviceOwner(dumpsys: string): string | undefined {
  const lines = dumpsys.split("\n");
  const at = lines.findIndex((l) => l.trim() === "Device Owner:");
  if (at < 0) return undefined;
  for (const line of lines.slice(at + 1)) {
    if (indent(line) <= indent(lines[at]!)) break;
    const match = line.trim().match(/^package=(.+)$/);
    if (match) return match[1];
  }
  return undefined;
}

function provision() {
  const serial = tabletSerial();
  const adb = (...args: string[]) => ["adb", "-s", serial, ...args];
  // pm path prints nothing for a package that is not installed; adb prints why it failed.
  const installed = runQuiet(adb("shell", "pm", "path", PACKAGE), serial);
  if (installed.exitCode !== 0) {
    if (installed.output) throw new ScriptError(`adb failed (exit ${installed.exitCode}): ${installed.output}`);
    throw new ScriptError("the CockPit is not installed on the tablet; run `bun run deploy` first");
  }
  const policy = runQuiet(adb("shell", "dumpsys", "device_policy"), serial);
  if (policy.exitCode !== 0) throw new ScriptError(`reading the tablet's device policy failed (exit ${policy.exitCode}): ${policy.output}`);
  if (deviceOwner(policy.output) === PACKAGE) {
    console.log("provision: the CockPit is already the device owner");
  } else {
    // dpm reports a refusal in its output; older adb shells exit 0 either way.
    const output = runMasked("dpm set-device-owner", adb("shell", "dpm", "set-device-owner", ADMIN), serial);
    if (!output.startsWith("Success")) {
      throw new ScriptError(
        "the tablet refused to make the CockPit its device owner (dpm's reason is above). It accepts only while it has " +
          "no accounts, no other users and no other device owner: remove those, or factory reset it, then run this again",
      );
    }
  }
  const timeout = ["settings", "put", "system", "screen_off_timeout", String(SCREEN_OFF_MILLIS)];
  runMasked("setting the screen's timeout", adb("shell", ...timeout), serial);
  runMasked("starting the app", adb("shell", "am", "start", "-n", `${PACKAGE}/.MainActivity`), serial);
}

main("provision", provision);
