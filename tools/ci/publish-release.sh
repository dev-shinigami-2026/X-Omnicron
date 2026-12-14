#!/usr/bin/env bash
# Publishes the packages in ./artifacts on the Releases page as release $TAG (X Omnicron $VERSION).
#   publish-release.sh prepare   collect this run's packages into ./release (and ./fresh, the ones
#                                to attest), add those already on the release (one from this run
#                                replaces one of the same name), check sizes, scan everything for
#                                malware with ClamAV (stops if anything is found), write CHECKSUMS.txt
#   publish-release.sh publish   create the release as a pre-release, or update the pre-release.
#                                A full release is never changed. Tags are never moved.
# Needs: VERSION, TAG, GH_TOKEN, GH_REPO, GITHUB_SHA, GITHUB_REPOSITORY (set by the workflow).
# MACOS_TESTS: result of the macOS tests; macOS packages are left out unless it is "success".
set -euo pipefail
mode="$1"
shopt -s nullglob

if [ "$mode" = prepare ]; then
  rm -rf release fresh existing; mkdir -p release fresh
  for f in artifacts/*; do
    case "$f" in
      *UNSIGNED*) echo "Skipping $f: not signed." ;;
      *macOS*) if [ "${MACOS_TESTS:-success}" = success ]; then cp "$f" release/; else echo "Skipping $f: the macOS tests did not pass."; fi ;;
      *) cp "$f" release/ ;;
    esac
  done
  new=(release/X-Omnicron-*)
  [ "${#new[@]}" -gt 0 ] || { echo "::error::No package passed its tests"; exit 1; }
  cp "${new[@]}" fresh/
  # Packages already on this release (e.g. added by the Apple-silicon workflow) stay on it.
  if gh release view "$TAG" >/dev/null 2>&1; then
    # (A release created on the website has no packages yet.)
    gh release download "$TAG" --dir existing --pattern 'X-Omnicron-*' || echo "No packages on $TAG yet."
    for f in existing/X-Omnicron-*; do [ -e "release/$(basename "$f")" ] || cp "$f" release/; done
  fi
  files=(release/X-Omnicron-*)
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
  echo "scanned with $engine (open-source antivirus, current signatures): no threats found in ${#files[@]} packages." > scan-result.md
  cat scan-result.md

  (cd release && sha256sum X-Omnicron-* > CHECKSUMS.txt)
  cat release/CHECKSUMS.txt
  exit 0
fi

[ "$mode" = publish ] || { echo "unknown mode $mode"; exit 2; }
repo="https://github.com/${GITHUB_REPOSITORY}"
# Only this commit's release: the tag is never moved to another commit.
tagged=$(gh api "repos/$GH_REPO/commits/$TAG" --jq .sha 2>/dev/null || echo "")
if [ "$tagged" != "$GITHUB_SHA" ]; then
  echo "::error::Tag $TAG is on commit ${tagged:0:7}, not on ${GITHUB_SHA:0:7} that was built. Nothing is published."
  exit 1
fi

# ---- Release text
row() { # pattern, description
  local f; f=$(compgen -G "release/X-Omnicron-*$1" | head -n1 || true)
  [ -n "$f" ] || return 0
  local n size; n=$(basename "$f"); size=$(numfmt --to=iec-i --suffix=B "$(stat -c %s "$f")")
  echo "| $2 | [\`$n\`]($repo/releases/download/$TAG/$n) | $size |"
}
{
  echo "**X Omnicron $VERSION** connects your computers and phones directly: over Wi-Fi, a hotspot or a USB cable. No cloud, no account, no internet needed."
  echo
  echo "## Downloads"
  echo
  echo "| Your system | File | Size |"
  echo "| --- | --- | --- |"
  row "Windows-x64.exe"          "**Windows 10/11** (most PCs): start here"
  row "Windows-x64.msi"          "Windows 10/11, MSI for IT deployment"
  row "Windows-arm64.exe"        "Windows 11 on ARM (Snapdragon PCs)"
  row "Windows-arm64.msi"        "Windows 11 on ARM, MSI"
  row "macOS-arm64.dmg"          "**Mac** with Apple silicon (M1 and later)"
  row "macOS-x64.dmg"            "**Mac** with Intel processor"
  row "Ubuntu-Debian-x64.deb"    "**Ubuntu / Debian / Mint** (Intel/AMD)"
  row "Fedora-x64.rpm"           "**Fedora / RHEL** (Intel/AMD)"
  row "Linux-x64.AppImage"       "Any Linux (Intel/AMD), no install needed"
  row "Ubuntu-Debian-arm64.deb"  "Ubuntu / Debian (ARM64, e.g. Raspberry Pi 4/5)"
  row "Fedora-arm64.rpm"         "Fedora / RHEL (ARM64)"
  row "Linux-arm64.AppImage"     "Any Linux (ARM64), no install needed"
  row "Android.apk"              "**Android** 8.0 and newer"
  row "Android-test.apk"         "**Android** 8.0 and newer (test key: uninstall an older test build first)"
  echo
  echo "How to install each one: [INSTALLATION.md]($repo/blob/$TAG/X-Omnicron-Distribution/Documentation/INSTALLATION.md). iPhone and iPad: there is no iOS app; an iPad can use the computer app's web viewer (preview)."
  missing=""
  for want in Windows-x64.exe Windows-x64.msi Windows-arm64.exe Windows-arm64.msi \
              Ubuntu-Debian-x64.deb Fedora-x64.rpm Linux-x64.AppImage Ubuntu-Debian-arm64.deb \
              Fedora-arm64.rpm Linux-arm64.AppImage Android; do
    compgen -G "release/*$want*" >/dev/null || missing="$missing $want"
  done
  [ -z "$missing" ] || { echo; echo "Not in this release (its build or install test did not pass; see the Actions run):$missing"; }
  # The Mac packages come from their own workflow (macos.yml), which adds them when a Mac is free.
  compgen -G "release/*macOS-x64*" >/dev/null \
    || { echo; echo "Mac with Intel processor: built separately and added to this page when one of GitHub's Macs is free."; }
  compgen -G "release/*macOS-arm64*" >/dev/null \
    || { echo; echo "Mac with Apple silicon: not in this release yet (GitHub had no Apple-silicon build machine free)."; }
  echo
  echo "## How these packages were checked"
  echo
  echo "- **Install test:** each desktop package was installed and started by GitHub Actions on a clean machine of its system, where it ran and accepted connections; packages that failed are left out. The Android app was built and its signature verified, but not started on a phone by the build."
  echo "- **Virus scan:** $(cat scan-result.md)"
  echo "- **Proof of origin:** every file has a signed [build provenance attestation]($repo/attestations): it was built by this repository's public workflow from commit \`${GITHUB_SHA::7}\` and not changed afterwards. Check with the [GitHub CLI](https://cli.github.com): \`gh attestation verify FILE --repo ${GITHUB_REPOSITORY}\`."
  echo "- **Checksums:** compare a file's SHA-256 with \`CHECKSUMS.txt\` (Windows: \`Get-FileHash FILE\`; macOS/Linux: \`shasum -a 256 FILE\`)."
  echo "- **Why Windows or macOS may still warn:** the installers are not yet signed with a paid publisher certificate, so Windows SmartScreen says *\"Windows protected your PC\"* (choose **More info → Run anyway**) and macOS says it can't check the developer (right-click the app → **Open**). That is about the missing publisher signature, not about anything found in the file. No software can promise to be completely secure; the known limits are listed below."
  echo "- **Code signing policy:** [who builds and approves releases, and what the app sends over the network]($repo#code-signing-policy)."
  echo
  # The release notes, without their own title.
  sed '1{/^# /d}' X-Omnicron-Distribution/Documentation/RELEASE-NOTES.md
  echo
  echo "---"
  echo "All changes: [CHANGELOG.md]($repo/blob/$TAG/CHANGELOG.md)"
} > release-body.md
cat release-body.md >> "$GITHUB_STEP_SUMMARY"

# ---- Publish
state=$(gh release view "$TAG" --json isPrerelease,isDraft --jq 'if (.isPrerelease or .isDraft) then "pre" else "full" end' 2>/dev/null || echo none)
case "$state" in
  full)
    echo "::notice::$TAG is a full release and is left as it is. Raise APP_VERSION and tag a new version to publish new packages."
    exit 0 ;;
  none)
    gh release create "$TAG" release/* --verify-tag --prerelease \
      --title "X Omnicron $VERSION" --notes-file release-body.md ;;
  pre)
    gh release upload "$TAG" release/* --clobber
    gh release edit "$TAG" --title "X Omnicron $VERSION" --notes-file release-body.md ;;
esac
echo "Published: $repo/releases/tag/$TAG" | tee -a "$GITHUB_STEP_SUMMARY"
