#!/usr/bin/env bash
# Installs a release's Host the way docs/setup.md says, as a new user of a
# machine that runs systemd, and checks that it keeps running and waits for its
# tablet. Runs as root in the throwaway container of release.yml. Never run it
# on a PC you use.
#
#   start_installed.sh TARBALL
set -euo pipefail

tarball=$1
[ -f /.dockerenv ] || { echo "this only runs in a container" >&2; exit 2; }

wait_for() { # COMMAND...
  for _ in $(seq 60); do
    if "$@" > /dev/null 2>&1; then return 0; fi
    sleep 1
  done
  echo "gave up waiting for: $*" >&2
  return 1
}
wait_for systemctl is-active multi-user.target
pacman -Syu --noconfirm --needed android-tools
useradd --create-home tester
loginctl enable-linger tester
run=/run/user/$(id -u tester)
wait_for test -S "$run/systemd/private"
tester() { runuser -u tester -- env HOME=/home/tester XDG_RUNTIME_DIR="$run" "$@"; }

cd /home/tester
tester tar -xzf "$tarball"
cd cockpit-host-*/
tester install -Dm755 -t /home/tester/.local/bin cockpit-host
tester install -Dm644 -t /home/tester/.config/systemd/user cockpit-host.service
tester install -Dm600 host.example.toml /home/tester/.config/cockpit/host.toml
tester systemctl --user daemon-reload
tester systemctl --user start cockpit-host.service
sleep 20
journalctl --no-pager _SYSTEMD_USER_UNIT=cockpit-host.service
tester systemctl --user is-active cockpit-host.service
[ "$(tester systemctl --user show --property NRestarts --value cockpit-host.service)" = 0 ]
# It watches adb for the tablet.
pgrep --uid tester --full 'adb.* track-devices'
