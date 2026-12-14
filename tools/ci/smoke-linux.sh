#!/usr/bin/env bash
# Installs a Linux package, starts X Omnicron on a virtual display, checks that it stays running and
# listens on its port, then removes it.
#   smoke-linux.sh deb|rpm|appimage FILE
# deb: run on Ubuntu (sudo). rpm: run inside a Fedora container as root. appimage: any distro.
set -euo pipefail
kind="$1"; file="$(realpath "$2")"
data="$(mktemp -d)"
sudo_() { if [ "$(id -u)" = 0 ]; then "$@"; else sudo "$@"; fi; }

# Build servers have no desktop, so the menu folders a desktop system has are missing and the
# package's "add to the applications menu" step (xdg-desktop-menu) would fail. Create them, as on
# a desktop install.
sudo_ mkdir -p /etc/xdg/menus /usr/share/applications /usr/share/desktop-directories
install_log="$data.install.log"
show_install_log() { echo "Install failed. Installer output:"; tail -n 80 "$install_log"; exit 1; }

case "$kind" in
  deb)
    sudo_ apt-get install -y "$file" xvfb xauth iproute2 > "$install_log" 2>&1 || show_install_log ;;
  rpm)
    # A bare container has no fonts at all; every Fedora desktop has some.
    dnf install -y "$file" xorg-x11-server-Xvfb xorg-x11-xauth iproute which procps-ng xdg-utils dejavu-sans-fonts > "$install_log" 2>&1 || show_install_log
    echo "The package requires:"; rpm -q --requires xomnicron
    rpm -q --requires xomnicron | grep -q 'libXrender' || { echo "The RPM doesn't name the libraries its window needs"; exit 1; } ;;
  appimage)
    chmod +x "$file"
    # CI machines have no FUSE: run the AppImage's contents directly (users just double-click it).
    app=("$file" --appimage-extract-and-run)
    export APPIMAGE_EXTRACT_AND_RUN=1 ;;
  *) echo "unknown kind $kind"; exit 2 ;;
esac

if [ "$kind" != appimage ]; then
  # jpackage installs under /opt/<package>/bin/<app name>.
  launcher="$(find /opt -path '*/bin/*' -type f -perm -u+x -iname '*omnicron*' | head -n1)"
  [ -n "$launcher" ] || { echo "Installed launcher not found under /opt"; exit 1; }
  echo "Installed: $launcher"
  app=("$launcher")
  desktop_file=$(ls /usr/share/applications/*xomnicron*.desktop 2>/dev/null | head -n1 || true)
  [ -n "$desktop_file" ] && grep -E '^(Name|Icon)=' "$desktop_file" || echo "No menu entry found (checked /usr/share/applications)"
fi

xvfb-run -a -s "-screen 0 1280x800x24" "${app[@]}" --data-dir="$data" > "$data.log" 2>&1 &
pid=$!
ok=0
for i in $(seq 1 90); do
  sleep 1
  if ! kill -0 "$pid" 2>/dev/null; then echo "The app exited after $i s:"; cat "$data.log"; exit 1; fi
  if ss -ltn | grep -q ':47821 '; then ok=1; break; fi
done
[ "$ok" = 1 ] || { echo "Not listening on 47821 after 90 s:"; cat "$data.log"; exit 1; }
sleep 10
kill -0 "$pid" 2>/dev/null || { echo "The app exited shortly after starting:"; cat "$data.log"; exit 1; }
[ -n "$(ls -A "$data")" ] || { echo "No device identity created"; exit 1; }
# The network part keeps running even if the window fails to start, so check for that too.
if grep -qE 'Exception in thread "main"|UnsatisfiedLinkError|LibraryLoadException' "$data.log"; then
  echo "The app is listening, but its window failed to start:"; cat "$data.log"; exit 1
fi
echo "Running and listening on 47821."
head -n 20 "$data.log"
pkill -f "data-dir=$data" || true
sleep 2

case "$kind" in
  deb) sudo_ apt-get remove -y xomnicron >/dev/null; test ! -e "$launcher" ;;
  rpm) dnf remove -y xomnicron >/dev/null; test ! -e "$launcher" ;;
esac
echo "Smoke test passed ($kind): install, launch, listen, remove."
