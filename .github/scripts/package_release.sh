#!/usr/bin/env bash
# Packs a release build of the Host, with what installing it takes, into
# cockpit-host-<version>-x86_64-linux.tar.gz plus a .sha256. Runs in a checkout
# of the release.
#
#   package_release.sh TAG [BINARY] [OUTDIR]
#
# The tarball is reproducible: sorted entries, fixed owner, the commit's time and
# no timestamp in gzip, so the same binary gives the same checksum.
set -euo pipefail

tag=${1:?a tag, as in v1.1.1}
binary=${2:-host/target/release/cockpit-host}
outdir=${3:-dist}
name=cockpit-host-${tag#v}-x86_64-linux

stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
install -Dm755 "$binary" "$stage/$name/cockpit-host"
install -Dm644 -t "$stage/$name" packaging/cockpit-host.service packaging/70-cockpit-camera.rules.in \
  packaging/host.example.toml LICENSE-APACHE LICENSE-MIT

mkdir -p "$outdir"
tar --sort=name --mtime="@$(git log -1 --format=%ct)" --owner=0 --group=0 --numeric-owner \
  -C "$stage" -cf - "$name" | gzip -9n > "$outdir/$name.tar.gz"
(cd "$outdir" && sha256sum "$name.tar.gz" | tee "$name.tar.gz.sha256")
