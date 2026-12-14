#!/usr/bin/env bash
# Puts the packages in ./artifacts on the repository's Releases page as the pre-release v$VERSION.
#   publish-release.sh prepare [--without-macos]
#       collect the packages into ./release, check their sizes, scan them for malware with ClamAV
#       (the build stops if anything is found) and write CHECKSUMS.txt
#   publish-release.sh create   first publish of this commit (replaces an earlier test build of the
#                               same version; a full release is never touched)
#   publish-release.sh update   add the macOS packages, which finish later, to this commit's release
# Needs: VERSION, TAG, GH_TOKEN, GH_REPO, GITHUB_SHA, GITHUB_REPOSITORY (set by the workflow).
# SOURCE_SHA: the commit the packages were built from, when that isn't GITHUB_SHA (a workflow
# started by another workflow's run).
set -euo pipefail
SHA="${SOURCE_SHA:-$GITHUB_SHA}"
mode="$1"
shopt -s nullglob

if [ "$mode" = prepare ]; then
  rm -rf release; mkdir -p release
  for f in artifacts/*; do
    case "$f" in
      *UNSIGNED*) echo "Skipping $f: not signed." ;;
      *macOS*) [ "${2:-}" = --without-macos ] && echo "Skipping $f: macOS is added in its own step." || cp "$f" release/ ;;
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

  # Malware scan: the official ClamAV image ships with current virus signatures. Size limits are
  # raised so no package is skipped, and anything too large to scan fully counts as a finding.
  docker pull -q clamav/clamav:stable
  engine=$(docker run --rm --entrypoint clamscan clamav/clamav:stable --version)
  echo "Scanner: $engine"
  set +e
  docker run --rm -v "$PWD/release:/scan:ro" --entrypoint clamscan clamav/clamav:stable \
    --recursive --infected --alert-exceeds-max=yes --max-filesize=1000M --max-scansize=4000M \
    --max-files=200000 --max-scantime=1800000 /scan | tee scan.log
  result=${PIPESTATUS[0]}
  set -e
  [ "$result" = 0 ] || { echo "::error::The malware scan did not pass (clamscan exit $result). Nothing is published."; exit 1; }
  scanned=$(grep -E '^Scanned files' scan.log | head -n1 || true)
  echo "Scanned with **$engine** (open-source antivirus, current signatures): **no threats found** in ${#files[@]} packages${scanned:+ ($scanned)}." > scan-result.md
  cat scan-result.md

  (cd release && sha256sum X-Omnicron-* > CHECKSUMS.txt)
  cat release/CHECKSUMS.txt
  exit 0
fi

files=(release/X-Omnicron-*)

# ---- Release text
{
  echo "**X Omnicron v$VERSION** · test build of commit ${SHA::7} · $(date -u +%Y-%m-%d)"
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
  echo "How to install each one: [INSTALLATION.md](https://github.com/${GITHUB_REPOSITORY}/blob/${SHA}/X-Omnicron-Distribution/Documentation/INSTALLATION.md)."
  echo
  echo "iOS and iPadOS: not available (there is no iOS app yet)."
  wanted="Windows-x64.exe Windows-x64.msi Windows-arm64.exe Windows-arm64.msi Android Ubuntu-Debian-x64.deb Fedora-x64.rpm Linux-x64.AppImage Ubuntu-Debian-arm64.deb Fedora-arm64.rpm Linux-arm64.AppImage"
  missing=""
  for want in $wanted; do
    compgen -G "release/*$want*" >/dev/null || missing="$missing $want"
  done
  [ -z "$missing" ] || { echo; echo "Not in this build (its build or install test did not pass; see the Actions run):$missing"; }
  for mac in arm64 x64; do
    if ! compgen -G "release/*macOS-$mac*" >/dev/null; then
      [ "$mac" = arm64 ] && what="Apple silicon" || what="Intel"
      echo; echo "macOS ($what): added to this page when its build finishes. GitHub's Mac machines can take a while to become free; if none is free, it comes with the next build."
    fi
  done
  echo
  echo "### Is it safe? How to check your download"
  echo
  echo "- **Virus scan:** $(cat scan-result.md)"
  echo "- **Proof of origin:** every file carries a signed GitHub *build provenance attestation*: proof that it was built by this repository's public build from commit \`${SHA::7}\`, not changed afterwards. Check it with the [GitHub CLI](https://cli.github.com): \`gh attestation verify FILE --repo ${GITHUB_REPOSITORY}\`, or see the [attestations page](https://github.com/${GITHUB_REPOSITORY}/attestations)."
  echo "- **Checksums:** compare a file's SHA-256 with \`CHECKSUMS.txt\` (Windows: \`Get-FileHash FILE\`; macOS/Linux: \`shasum -a 256 FILE\`)."
  echo "- **Why Windows or macOS may still warn:** the installers are not yet signed with a paid publisher certificate, so Windows SmartScreen says *\"Windows protected your PC\"* (choose **More info → Run anyway**) and macOS says it can't check the developer (right-click the app → **Open**). That warning is about the missing publisher signature, not about anything found in the file. No software can promise to be completely secure; the release notes list the known limits."
  echo "- **Code signing policy:** who builds, reviews and approves signed releases, and what the app sends over the network: [Code signing policy](https://github.com/${GITHUB_REPOSITORY}#code-signing-policy)."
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
  gh release create "$TAG" release/* --target "$SHA" --prerelease \
    --title "X Omnicron v$VERSION (test build)" --notes-file release-body.md
else
  [ "$state" = test ] || { echo "::warning::No test release $TAG to add the macOS packages to."; exit 0; }
  # Only this commit's release: a newer upload may already have replaced it.
  tagged=$(gh api "repos/$GH_REPO/git/ref/tags/$TAG" --jq .object.sha 2>/dev/null || echo "")
  if [ "$tagged" != "$SHA" ]; then
    echo "::notice::$TAG now belongs to a newer commit; these macOS packages are not added to it."
    exit 0
  fi
  mac=(release/*macOS*)
  [ "${#mac[@]}" -gt 0 ] || { echo "::warning::No macOS package passed; nothing to add."; exit 0; }
  gh release upload "$TAG" "${mac[@]}" release/CHECKSUMS.txt --clobber
  gh release edit "$TAG" --notes-file release-body.md
fi
echo "Published: https://github.com/${GITHUB_REPOSITORY}/releases/tag/$TAG" | tee -a "$GITHUB_STEP_SUMMARY"
