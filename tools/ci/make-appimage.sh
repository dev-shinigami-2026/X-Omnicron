#!/usr/bin/env bash
# Wraps the self-contained Linux app (gradle :desktop:createDistributable) in an AppImage.
#   make-appimage.sh OUTPUT.AppImage
# Downloads appimagetool (official AppImage project release) for this machine's architecture.
set -euo pipefail
out="$(realpath -m "$1")"; mkdir -p "$(dirname "$out")"
root="$(cd "$(dirname "$0")/../.." && pwd)"
src="$root/desktop/build/compose/binaries/main/app/X Omnicron"
[ -d "$src" ] || { echo "Run :desktop:createDistributable first ($src missing)"; exit 1; }
arch="$(uname -m)"   # x86_64 or aarch64
work="$(mktemp -d)"; appdir="$work/XOmnicron.AppDir"
mkdir -p "$appdir/usr/lib"
cp -a "$src" "$appdir/usr/lib/xomnicron"
cp "$root/desktop/icons/icon.png" "$appdir/xomnicron.png"
cat > "$appdir/xomnicron.desktop" <<'EOF'
[Desktop Entry]
Type=Application
Name=X Omnicron
Comment=One Ecosystem. All Your Devices. Zero Internet Dependency.
Exec=xomnicron
Icon=xomnicron
Categories=Network;FileTransfer;Utility;
Terminal=false
EOF
cat > "$appdir/AppRun" <<'EOF'
#!/bin/sh
here="$(dirname "$(readlink -f "$0")")"
exec "$here/usr/lib/xomnicron/bin/X Omnicron" "$@"
EOF
chmod +x "$appdir/AppRun"
tool="$work/appimagetool"
curl -fsSL -o "$tool" "https://github.com/AppImage/appimagetool/releases/download/continuous/appimagetool-$arch.AppImage"
chmod +x "$tool"
ARCH="$arch" APPIMAGE_EXTRACT_AND_RUN=1 "$tool" --no-appstream "$appdir" "$out"
ls -l "$out"
