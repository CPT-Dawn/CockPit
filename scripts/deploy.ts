// bun run deploy: builds the release APK, signs it with the local key, and installs it on
// the tablet named in the Host's config. The serial and the key stay outside the repo:
// the serial in ~/.config/cockpit/host.toml, the key in ~/.local/share/cockpit at mode 600.
import { randomBytes } from "node:crypto";
import { chmodSync, existsSync, mkdirSync, readFileSync, realpathSync, statSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { join, relative, resolve } from "node:path";

const PACKAGE = "dev.cptdawn.cockpit";
const ALIAS = "cockpit";
const repo = resolve(import.meta.dir, "..");

function fail(message: string): never {
  console.error(`deploy: ${message}`);
  process.exit(1);
}

function xdg(variable: string, fallback: string): string {
  const value = process.env[variable];
  return value ? value : join(process.env.HOME || homedir(), fallback);
}

function tabletSerial(): string {
  const path = join(xdg("XDG_CONFIG_HOME", ".config"), "cockpit", "host.toml");
  if (!existsSync(path)) fail(`no Host config at ${path}; it names the tablet's serial`);
  let config: Record<string, unknown>;
  try {
    config = Bun.TOML.parse(readFileSync(path, "utf8")) as Record<string, unknown>;
  } catch (e) {
    fail(`${path} is not valid TOML: ${e}`);
  }
  const serial = config.serial;
  if (typeof serial !== "string" || serial.trim() === "") fail(`${path} has no serial for the tablet`);
  return serial;
}

function isInside(dir: string, path: string): boolean {
  const rel = relative(realpathSync(dir), realpathSync(path));
  return rel === "" || (!rel.startsWith("..") && !rel.startsWith("/"));
}

/** The release key and its password, made on the first deploy. Both files stay at mode 600. */
function signingKey(): { keystore: string; password: string } {
  const dir = join(xdg("XDG_DATA_HOME", ".local/share"), "cockpit");
  const keystore = join(dir, "release.p12");
  const passFile = join(dir, "release.pass");
  mkdirSync(dir, { recursive: true, mode: 0o700 });
  if (isInside(repo, dir)) fail(`the signing key's folder ${dir} is inside the repo`);

  const haveKey = existsSync(keystore);
  const havePass = existsSync(passFile);
  if (haveKey !== havePass) fail(`found only one of ${keystore} and ${passFile}; restore the other or remove both`);
  if (!haveKey) {
    const password = randomBytes(24).toString("base64url");
    writeFileSync(passFile, password + "\n", { mode: 0o600 });
    const made = Bun.spawnSync(
      ["keytool", "-genkeypair", "-keystore", keystore, "-storetype", "PKCS12", "-alias", ALIAS, "-keyalg", "RSA", "-keysize", "4096",
        "-validity", "36500", "-dname", "CN=CockPit", "-storepass:env", "COCKPIT_KEYSTORE_PASSWORD", "-keypass:env", "COCKPIT_KEYSTORE_PASSWORD"],
      { env: { ...process.env, COCKPIT_KEYSTORE_PASSWORD: password }, stdout: "ignore", stderr: "pipe" },
    );
    if (made.exitCode !== 0) fail(`keytool could not make the signing key: ${made.stderr.toString().trim()}`);
    chmodSync(keystore, 0o600);
    console.log(`deploy: made a new signing key in ${dir}; keep it, the tablet only accepts updates signed with it`);
  }
  for (const path of [keystore, passFile]) {
    const mode = statSync(path).mode & 0o777;
    if (mode !== 0o600) fail(`${path} has mode ${mode.toString(8)}; the signing key must be mode 600 (chmod 600 ${path})`);
  }
  return { keystore, password: readFileSync(passFile, "utf8").trim() };
}

function run(what: string, cmd: string[], options: { cwd?: string; env?: Record<string, string> } = {}) {
  const result = Bun.spawnSync(cmd, { cwd: options.cwd, env: { ...process.env, ...options.env }, stdout: "inherit", stderr: "inherit" });
  if (result.exitCode !== 0) fail(`${what} failed (exit ${result.exitCode})`);
}

const serial = tabletSerial();
const { keystore, password } = signingKey();
const android = join(repo, "android");

console.log("deploy: building the release APK");
run("the release build", [join(android, "gradlew"), ":app:assembleRelease"], {
  cwd: android,
  env: { COCKPIT_KEYSTORE: keystore, COCKPIT_KEYSTORE_PASSWORD: password, COCKPIT_KEY_ALIAS: ALIAS },
});
const apk = join(android, "app/build/outputs/apk/release/app-release.apk");
if (!existsSync(apk)) fail(`the build left no signed APK at ${apk}`);

console.log("deploy: installing on the tablet named in the Host's config");
run("adb install", ["adb", "-s", serial, "install", "-r", apk]);
run("starting the app", ["adb", "-s", serial, "shell", "am", "start", "-n", `${PACKAGE}/.MainActivity`]);
console.log("deploy: done");
