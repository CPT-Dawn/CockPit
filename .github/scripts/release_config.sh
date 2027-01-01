# shellcheck shell=bash disable=SC2034
# What is particular to CockPit in an automatic release. Sourced by release_lib.sh,
# which is the same file in every repository of CPT-Dawn that releases itself.

APP=CockPit
# The Host. Its crate has the version, and the app and its gas follow it.
MANIFEST=host/Cargo.toml
SHIPPED_CRATE=host/Cargo.toml
OTHER_CRATES=(android/gas/Cargo.toml)
OTHER_TARGET=aarch64-linux-android
AUR_PACKAGES=()
BUILD_WORKFLOW=release.yml
VERSIONED_DOCS=()
# Changes to these never reach the Host or the app.
UNSHIPPED=(.github .op docs assets contract scripts host/tests android/app/src/test '**/*.md' .oxlintrc.json bun.lock package.json deny.toml)
KEEP_UNRELEASED=yes

# Android takes an update only with a higher versionCode, so that is made from
# the version: 1.2.3 has 1002003. It rises with an undo too. release.yml checks
# the built app against this.
version_code() { awk -F. '{ print $1 * 1000000 + $2 * 1000 + $3 }' <<< "$1"; } # VERSION
also_version() { # DIR NEW
  local gas=$1/android/gas/Cargo.toml app=$1/android/app/build.gradle.kts code
  if [ -f "$gas" ]; then # 1.0.0 had none
    sed -i "0,/^version = .*/s//version = \"$2\"/" "$gas"
    cargo update --quiet --workspace --manifest-path "$gas"
  fi
  code=$(version_code "$2")
  sed -i -E "s/^( *versionCode = ).*/\1$code/; s/^( *versionName = ).*/\1\"$2\"/" "$app"
  if ! grep -qE "^ *versionCode = $code$" "$app" || ! grep -qF "versionName = \"$2\"" "$app"; then
    die "can't set the version in $app"
  fi
}

release_subject() { echo "chore(release): v$1"; }

# The changelog section of an automatic release. FIXES holds one advisory per
# line: id, title, crate, old version, new version. Empty when undoing.
automatic_section() { # VERSION FIXES
  echo "## [$1] - $(date -u +%F)"
  echo
  if [ ! -s "$2" ]; then
    echo "${BAD:?} is withdrawn: this is ${GOOD:?} again."
    return
  fi
  echo "An automatic security release. Nothing to change in your setup."
  echo
  echo "### Security"
  echo
  awk -F'\t' '{ printf "- %s moves to %s (%s: %s).\n", $3, $5, $1, $2 }' "$2"
}

# The section of an ordinary release: what Unreleased says, else the updates.
prepared_section() { # VERSION UNRELEASED UPDATES
  echo "## [$1] - $(date -u +%F)"
  echo
  if [ -s "$2" ]; then
    cat "$2"
  else
    echo "A maintenance release with updated dependencies. Nothing to change in your setup."
    echo
    echo "### Changed"
    echo
    echo "- Updated dependencies: $(cat "$3")."
  fi
}

link_changelog() { # FILE NEW PREVIOUS
  sed -i "s|^\[$3\]: .*|[$2]: https://github.com/CPT-Dawn/CockPit/releases/tag/v$2\n&|" "$1"
}

# What makes a release a major one besides a breaking commit: returns 0 for yes
# and 1 for no, and anything else stops the release. BASE is the last release,
# HEAD is main. Without one of its schemas the Host and an older app, or Gantry,
# no longer understand each other.
also_major() { # BASE
  local gone
  gone=$(git diff --name-only --no-renames --diff-filter=D "$1" HEAD -- 'contract/*.schema.json') || return 2
  [ -n "$gone" ]
}
