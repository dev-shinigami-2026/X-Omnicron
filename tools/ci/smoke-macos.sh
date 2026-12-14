#!/usr/bin/env bash
# Mounts a DMG, copies X Omnicron.app out, checks its bundle (name, icon, local-network text,
# architecture, signature), starts it, checks it stays running and listens, then removes it.
#   smoke-macos.sh FILE.dmg EXPECTED_ARCH(arm64|x86_64)
set -euo pipefail
dmg="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"; arch="$2"
mnt="$(mktemp -d)"; dest="$(mktemp -d)"; data="$(mktemp -d)"
hdiutil attach -nobrowse -readonly -mountpoint "$mnt" "$dmg" >/dev/null
cp -R "$mnt/X Omnicron.app" "$dest/"
hdiutil detach "$mnt" >/dev/null
app="$dest/X Omnicron.app"
plist="$app/Contents/Info.plist"

/usr/libexec/PlistBuddy -c 'Print :CFBundleName' "$plist"
/usr/libexec/PlistBuddy -c 'Print :CFBundleIconFile' "$plist"
/usr/libexec/PlistBuddy -c 'Print :NSLocalNetworkUsageDescription' "$plist" >/dev/null || { echo "Local network usage text missing"; exit 1; }
bin="$app/Contents/MacOS/X Omnicron"
file "$bin"
file "$bin" | grep -q "$arch" || { echo "Launcher is not $arch"; exit 1; }
codesign -dv "$app" 2>&1 | head -n 5 || echo "Not signed"
spctl -a -vv "$app" 2>&1 || echo "Gatekeeper would not open this app without the user's approval (not notarised)."

"$bin" --data-dir="$data" > "$data.log" 2>&1 &
pid=$!
ok=0
for i in $(seq 1 90); do
  sleep 1
  if ! kill -0 "$pid" 2>/dev/null; then echo "The app exited after $i s:"; cat "$data.log"; exit 1; fi
  if lsof -nP -iTCP:47821 -sTCP:LISTEN >/dev/null 2>&1; then ok=1; break; fi
done
[ "$ok" = 1 ] || { echo "Not listening on 47821 after 90 s:"; cat "$data.log"; exit 1; }
sleep 10
kill -0 "$pid" 2>/dev/null || { echo "The app exited shortly after starting:"; cat "$data.log"; exit 1; }
[ -n "$(ls -A "$data")" ] || { echo "No device identity created"; exit 1; }
# The network part keeps running even if the window fails to start, so check for that too.
if grep -qE 'Exception in thread "main"|UnsatisfiedLinkError|LibraryLoadException' "$data.log"; then
  echo "The app is listening, but its window failed to start:"; cat "$data.log"; exit 1
fi
head -n 20 "$data.log"
kill "$pid"; sleep 2
rm -rf "$app"
echo "Smoke test passed: mount, copy, launch, listen, remove."
