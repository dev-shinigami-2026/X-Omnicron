#!/usr/bin/env bash
# Puts the packages in ./artifacts on the repository's Releases page as the pre-release v$VERSION.
#   publish-release.sh create   first publish of this commit (replaces an earlier test build of the
#                               same version; a full release is never touched)
#   publish-release.sh update   add packages that finished later (macOS) to this commit's release
# Needs: VERSION, TAG, GH_TOKEN, GH_REPO, GITHUB_SHA, GITHUB_REPOSITORY (set by the workflow).
set -euo pipefail
mode="$1"

mkdir -p release
shopt -s nullglob
for f in artifacts/*; do
  case "$f" in
    *UNSIGNED*) echo "Skipping $f: not signed." ;;
    *) cp "$f" release/ ;;
  esac
done
files=(release/X-Omnicron-*)
[ "${#files[@]}" -gt 0 ] || { echo "::error::No package passed its tests"; exit 1; }
# Nothing empty or truncated is published.
for f in "${files[@]}"; do
  size=$(stat -c %s "$f")
  [ "$size" -gt 1000000 ] || { echo "::error::$f is only $size bytes"; exit 1; }
done
(cd release && sha256sum X-Omnicron-* > CHECKSUMS.txt)
cat release/CHECKSUMS.txt

# ---- Release text
{
  echo "**X Omnicron v$VERSION** · test build of commit ${GITHUB_SHA::7} · $(date -u +%Y-%m-%d)"
  echo
  echo "One Ecosystem. All Your Devices. Zero Internet Dependency. Everything runs between your own devices over Wi-Fi, a hotspot or a USB cable; no account, no cloud."
  echo
  echo "> **Pre-release.** Each desktop package below was installed and started automatically on a clean machine of that system, where it ran and accepted connections; packages that failed this are left out. They have not all been tried by a person yet. The Android app was built but not started on a phone by the build."
  echo
  echo "### Downloads"
  echo
  echo "| Your system | File | Size |"
  echo "| --- | --- | --- |"
  for f in "${files[@]}"; do
    n=$(basename "$f")
    case "$n" in
      *Windows-x64.exe) os="**Windows 10/11** (most PCs): start here" ;;
      *Windows-x64.msi) os="Windows 10/11, MSI for IT deployment" ;;
      *Windows-arm64.exe) os="Windows 11 on ARM (Snapdragon PCs)" ;;
      *Windows-arm64.msi) os="Windows 11 on ARM, MSI" ;;
      *Android.apk) os="**Android** 8.0 and newer" ;;
      *Android-test.apk) os="**Android** 8.0 and newer (test key: uninstall an older test build first)" ;;
      *Ubuntu-Debian-x64.deb) os="**Ubuntu / Debian / Mint** (Intel/AMD)" ;;
      *Ubuntu-Debian-arm64.deb) os="Ubuntu / Debian (ARM64, e.g. Raspberry Pi 4/5)" ;;
      *Fedora-x64.rpm) os="**Fedora / RHEL / openSUSE** (Intel/AMD)" ;;
      *Fedora-arm64.rpm) os="Fedora / RHEL (ARM64)" ;;
      *Linux-x64.AppImage) os="Any Linux (Intel/AMD), no install needed" ;;
      *Linux-arm64.AppImage) os="Any Linux (ARM64), no install needed" ;;
      *macOS-arm64.dmg) os="**Mac** with Apple silicon (M1 and later)" ;;
      *macOS-x64.dmg) os="**Mac** with Intel processor" ;;
      *) os="" ;;
    esac
    size=$(numfmt --to=iec-i --suffix=B "$(stat -c %s "$f")")
    echo "| $os | [\`$n\`](https://github.com/${GITHUB_REPOSITORY}/releases/download/${TAG}/$n) | $size |"
  done
  echo
  echo "How to install each one: [INSTALLATION.md](https://github.com/${GITHUB_REPOSITORY}/blob/${GITHUB_SHA}/X-Omnicron-Distribution/Documentation/INSTALLATION.md). To check a download, compare its SHA-256 with \`CHECKSUMS.txt\`."
  echo
  echo "Not signed with a paid certificate: Windows may show \"Windows protected your PC\" (choose *More info → Run anyway*) and macOS may say the app can't be checked (right-click the app → *Open*)."
  echo
  echo "iOS and iPadOS: not available (there is no iOS app yet)."
  wanted="Windows-x64.exe Windows-x64.msi Windows-arm64.exe Windows-arm64.msi Android Ubuntu-Debian-x64.deb Fedora-x64.rpm Linux-x64.AppImage Ubuntu-Debian-arm64.deb Fedora-arm64.rpm Linux-arm64.AppImage"
  # macOS is added later in its own step, so it only counts as missing once that step has run.
  [ "$mode" = update ] && wanted="$wanted macOS-arm64.dmg macOS-x64.dmg"
  missing=""
  for want in $wanted; do
    ls release/*"$want"* >/dev/null 2>&1 || missing="$missing $want"
  done
  [ -z "$missing" ] || { echo; echo "Not in this build (its build or install test did not pass, or GitHub had no machine free for it; see the Actions run):$missing"; }
  if [ "$mode" = create ] && ! ls release/*macOS* >/dev/null 2>&1; then
    echo; echo "macOS downloads are added to this page when the Mac builds finish (GitHub's Mac machines can take longer to become free)."
  fi
  echo
  cat X-Omnicron-Distribution/Documentation/RELEASE-NOTES.md
} > release-body.md
cat release-body.md >> "$GITHUB_STEP_SUMMARY"

# ---- Publish
state=$(gh release view "$TAG" --json isPrerelease,isDraft --jq 'if (.isPrerelease or .isDraft) then "test" else "final" end' 2>/dev/null || echo none)
if [ "$state" = final ]; then
  echo "::warning::$TAG is already a full release and is left as it is. Raise APP_VERSION in core/src/main/kotlin/xo/core/Model.kt to publish new downloads."
  exit 0
fi

if [ "$mode" = create ]; then
  # Replace the previous test build of this version, tag included, so it points at this commit.
  if [ "$state" = test ]; then gh release delete "$TAG" --cleanup-tag --yes; fi
  gh release create "$TAG" release/* --target "$GITHUB_SHA" --prerelease \
    --title "X Omnicron v$VERSION (test build)" --notes-file release-body.md
else
  [ "$state" = test ] || { echo "::warning::No test release $TAG to add the macOS packages to."; exit 0; }
  # Only this commit's release: a newer upload may already have replaced it.
  tagged=$(gh api "repos/$GH_REPO/git/ref/tags/$TAG" --jq .object.sha 2>/dev/null || echo "")
  if [ "$tagged" != "$GITHUB_SHA" ]; then
    echo "::notice::$TAG now belongs to a newer commit; these macOS packages are not added to it."
    exit 0
  fi
  mac=(release/*macOS*)
  [ "${#mac[@]}" -gt 0 ] || { echo "::warning::No macOS package passed; nothing to add."; exit 0; }
  gh release upload "$TAG" "${mac[@]}" release/CHECKSUMS.txt --clobber
  gh release edit "$TAG" --notes-file release-body.md
fi
echo "Published: https://github.com/${GITHUB_REPOSITORY}/releases/tag/$TAG" | tee -a "$GITHUB_STEP_SUMMARY"
