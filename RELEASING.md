# Releasing a new version

Pushes to `main` only build and test (the green tick on each commit). A version is published by
pushing a **version tag**. The build then puts the packages that passed on the
[Releases page](https://github.com/dev-shinigami-2026/X-Omnicron/releases) as a **pre-release**.
You try them, then make it the stable release.

## 1. Prepare

1. Raise `APP_VERSION` in `core/src/main/kotlin/xo/core/Model.kt`, for example to `0.3.0`
   (`MAJOR.MINOR.PATCH`, numbers only; it becomes the version of every package).
2. In `CHANGELOG.md`, move the items under **Unreleased** into a new section `## [0.3.0] - date`,
   and update `X-Omnicron-Distribution/Documentation/RELEASE-NOTES.md`, which becomes the text of
   the release.
3. Commit, push, and wait until the **Build** run for that commit is green
   (GitHub → **Actions** → **Build**).

## 2. Publish the pre-release

Tag the commit with `v` + the version and push the tag:

```powershell
git tag -a v0.3.0 -m "X Omnicron 0.3.0"
git push origin v0.3.0
```

Or on GitHub: **Releases** → **Draft a new release** → **Choose a tag** → type `v0.3.0` →
**Create new tag** → leave title and text empty → tick **Set as a pre-release** →
**Publish release**. The build fills in the files and the text.

This starts **Build** (Windows, Linux and Android, about 15 minutes) and **macOS**, which tests
and builds the Intel Mac package and adds it to the release once Build has published it (when one
of GitHub's Macs is free; if not, open that run later and choose **Re-run all jobs**). Wait until
the Mac package is on the page before making the release stable. A tag that doesn't match `APP_VERSION` stops the build with a clear
error.

## 3. Test, then make it stable

1. Download the packages from the pre-release and try them on real devices.
2. When you're happy: **Releases** → the release → **Edit** (pencil icon) → untick
   **Set as a pre-release** → tick **Set as the latest release** → **Update release**.
   Or: `gh release edit v0.3.0 --prerelease=false --latest`

A full (stable) release is never changed by a later build. If something is wrong, fix it and
publish the next version (`0.3.1`); a tag is never moved to another commit.

## If something fails

- **A platform is missing from the release:** open the run in **Actions**, look at the failed
  job, fix the cause, and publish a new patch version.
- **Mac with Apple silicon:** it's built by hand, because GitHub's Apple-silicon Macs have not
  been available to this project. **Actions** → **macOS** → **Run workflow** →
  under *Use workflow from* choose the tag (e.g. `v0.3.0`), set *Which Mac* to **arm64** → **Run workflow**. If a Mac is free, it
  builds, tests and adds the package to that release; if not, the run is cancelled after waiting
  and nothing changes.
