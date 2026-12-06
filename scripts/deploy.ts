// bun run deploy: builds the release APK, signs it with the release key, and installs it on
// the tablet named in the Host's config. Neither enters the repo: the serial stays in
// ~/.config/cockpit/host.toml, and the key lives in 1Password (item cockpit-signing-release),
// which the owner's `dots secrets pull` writes to .signing.local.json, gitignored at mode 600.
import { existsSync, mkdtempSync, readFileSync, realpathSync, rmSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, isAbsolute, join, relative, resolve, sep } from "node:path";
import { main, PACKAGE, runMasked, ScriptError, tabletSerial } from "./tablet";

const ALIAS = "cockpit";
const SECRETS = ".signing.local.json";
const repo = resolve(import.meta.dir, "..");

/** The checkout `dots secrets pull` fills: the main one, also when deploy runs in a worktree. */
function mainCheckout(): string {
  const result = Bun.spawnSync(["git", "rev-parse", "--path-format=absolute", "--git-common-dir"], { cwd: repo, stdout: "pipe", stderr: "pipe" });
  if (result.exitCode !== 0) throw new ScriptError(`${repo} is not a git checkout`);
  return dirname(result.stdout.toString().trim());
}

/** True when `path` is `dir` or anywhere under it, after resolving links. */
function isInside(dir: string, path: string): boolean {
  const rel = relative(realpathSync(dir), realpathSync(path));
  return rel === "" || (rel !== ".." && !rel.startsWith(`..${sep}`) && !isAbsolute(rel));
}

/** Where the key's short-lived copy may go: a private tmpfs when there is one, never a checkout. */
function scratchBase(checkouts: string[]): string {
  const base = process.env.XDG_RUNTIME_DIR || tmpdir();
  if (checkouts.some((checkout) => isInside(checkout, base))) {
    throw new ScriptError(`the scratch folder ${base} is inside the repo, where the key could be committed; point XDG_RUNTIME_DIR or TMPDIR elsewhere`);
  }
  return base;
}

/** The release key as `dots secrets pull` wrote it, after checking it cannot be committed or read by others. */
function signingKey(checkout: string): { keystoreBase64: string; password: string } {
  const path = join(checkout, SECRETS);
  if (!existsSync(path)) {
    throw new ScriptError(`no release key at ${path}. Ask the owner to run \`dots secrets pull\` in ${checkout} (1Password item cockpit-signing-release).`);
  }
  const mode = statSync(path).mode & 0o777;
  if (mode !== 0o600) throw new ScriptError(`${path} has mode ${mode.toString(8)}; the release key must be mode 600 (chmod 600 ${path})`);
  const ignored = Bun.spawnSync(["git", "check-ignore", "-q", SECRETS], { cwd: checkout });
  if (ignored.exitCode !== 0) throw new ScriptError(`${path} is not covered by .gitignore; it must never be committed`);
  let secrets: Record<string, unknown>;
  try {
    secrets = JSON.parse(readFileSync(path, "utf8"));
  } catch {
    throw new ScriptError(`${path} is not valid JSON; run \`dots secrets pull\` again`);
  }
  const { keystore_base64: keystoreBase64, password } = secrets;
  if (typeof keystoreBase64 !== "string" || keystoreBase64 === "" || typeof password !== "string" || password === "") {
    throw new ScriptError(`${path} lacks keystore_base64 or password; check the 1Password item cockpit-signing-release`);
  }
  return { keystoreBase64, password };
}

function deploy() {
  const serial = tabletSerial();
  const checkout = mainCheckout();
  const { keystoreBase64, password } = signingKey(checkout);
  const android = join(repo, "android");
  // A private copy of the key for Gradle, outside the repo, removed whatever happens.
  const scratch = mkdtempSync(join(scratchBase([repo, checkout]), "cockpit-deploy-"));
  try {
    const keystore = join(scratch, "release.p12");
    writeFileSync(keystore, Buffer.from(keystoreBase64, "base64"), { mode: 0o600 });
    console.log("deploy: building the release APK");
    const build = Bun.spawnSync([join(android, "gradlew"), ":app:assembleRelease"], {
      cwd: android,
      env: { ...process.env, COCKPIT_KEYSTORE: keystore, COCKPIT_KEYSTORE_PASSWORD: password, COCKPIT_KEY_ALIAS: ALIAS },
      stdout: "inherit",
      stderr: "inherit",
    });
    if (build.exitCode !== 0) throw new ScriptError(`the release build failed (exit ${build.exitCode})`);
  } finally {
    rmSync(scratch, { recursive: true, force: true });
  }
  const apk = join(android, "app/build/outputs/apk/release/app-release.apk");
  if (!existsSync(apk)) throw new ScriptError(`the build left no signed APK at ${apk}`);

  console.log("deploy: installing on the tablet named in the Host's config");
  runMasked("adb install", ["adb", "-s", serial, "install", "-r", apk], serial);
  // Launching once takes the app out of the stopped state Android puts new installs in.
  runMasked("starting the app", ["adb", "-s", serial, "shell", "am", "start", "-n", `${PACKAGE}/.MainActivity`], serial);
  console.log("deploy: done");
}

main("deploy", deploy);
