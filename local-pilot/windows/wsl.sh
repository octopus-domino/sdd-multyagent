#!/bin/bash
set -euo pipefail
test "$(id -u)" = 0
. /etc/os-release
test "$ID:$VERSION_ID" = ubuntu:24.04
if [ "$(cat /proc/1/comm)" != systemd ] || mountpoint -q /mnt/c || [ -e /proc/sys/fs/binfmt_misc/WSLInterop ]; then
  echo "Dedicated WSL with systemd enabled and Windows mounts/interop disabled required." >&2
  exit 2
fi
test "$(stat -fc %T /sys/fs/cgroup)" = cgroup2fs
export DEBIAN_FRONTEND=noninteractive
packages=(podman uidmap slirp4netns fuse-overlayfs dbus-user-session python3-psycopg ca-certificates curl)
for package in "${packages[@]}"; do
  if ! dpkg-query -W -f='${Status}' "$package" 2>/dev/null | grep -q 'install ok installed'; then
    apt-get update
    apt-get install -y "${packages[@]}"
    break
  fi
done
for account in sddinfra sddpilot sddgateway; do
  if ! id "$account" >/dev/null 2>&1; then
    useradd --create-home --user-group --shell /bin/bash "$account"
  fi
  test "$(id -u "$account")" -ge 1000
  test "$(getent passwd "$account" | cut -d: -f6)" = "/home/$account"
  test "$(stat -c %U "/home/$account")" = "$account"
  if id -nG "$account" | tr ' ' '\n' | grep -Eq '^(sudo|root|docker|lxd)$'; then exit 3; fi
  if [ "$account" != sddgateway ]; then
    for f in /etc/subuid /etc/subgid; do
      awk -F: -v u="$account" '$1==u && $3>=65536 {ok=1} END{exit !ok}' "$f"
    done
    loginctl enable-linger "$account"
    systemctl start "user@$(id -u "$account").service"
  fi
done
if [ ! -e /home/sddgateway/receipts ]; then
  install -d -o sddgateway -g sddgateway -m 700 /home/sddgateway/receipts
fi
test "$(stat -c '%U:%a' /home/sddgateway/receipts)" = 'sddgateway:700'
test ! -L /home/sddgateway/receipts
/usr/bin/python3 -I -c 'import psycopg; print("psycopg",psycopg.__version__)'
