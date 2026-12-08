# Fills X-Omnicron-Distribution with genuine, tested packages, CHECKSUMS.txt and the release list
# the app shows in Settings > About and downloads.
#
#   powershell -ExecutionPolicy Bypass -File tools\make-distribution.ps1
#       Builds what this Windows PC can build: Windows x64 MSI and EXE, and the Android APK
#       (release-signed when XO_ANDROID_KEYSTORE* are set, otherwise the debug build, named so).
#   powershell -ExecutionPolicy Bypass -File tools\make-distribution.ps1 -FromRelease v0.2.0
#       Also downloads that GitHub release's packages (built and tested by GitHub Actions on each
#       platform) into their folders. Needs the GitHub CLI (gh), signed in.
#
# Installers are never committed (see .gitignore); only the documentation is.
param([string]$FromRelease, [switch]$SkipBuild)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
Set-Location $root
$version = (Select-String -Path core\src\main\kotlin\xo\core\Model.kt -Pattern 'APP_VERSION = "([^"]+)"').Matches[0].Groups[1].Value
$dist = Join-Path $root 'X-Omnicron-Distribution'
$bin = Join-Path $root 'desktop\build\compose\binaries\main'

# Remove earlier packages (documentation and folder notes stay).
Get-ChildItem $dist -Recurse -File -Include *.exe, *.msi, *.apk, *.deb, *.rpm, *.AppImage, *.dmg, *.zip -ErrorAction SilentlyContinue | Remove-Item

if (-not $SkipBuild) {
    & .\gradlew.bat :desktop:packageMsi :desktop:packageExe :android:assembleRelease :android:assembleDebug --console=plain -q
    if ($LASTEXITCODE -ne 0) { throw 'Build failed' }
}
New-Item -ItemType Directory -Force "$dist\Windows", "$dist\Android" | Out-Null
Copy-Item (Get-ChildItem "$bin\msi\*.msi" | Select-Object -First 1).FullName "$dist\Windows\X-Omnicron-Windows-x64.msi"
Copy-Item (Get-ChildItem "$bin\exe\*.exe" | Select-Object -First 1).FullName "$dist\Windows\X-Omnicron-Windows-x64.exe"
$signedApk = Get-ChildItem android\build\outputs\apk\release\*.apk -ErrorAction SilentlyContinue | Where-Object Name -NotLike '*unsigned*' | Select-Object -First 1
if ($signedApk) {
    Copy-Item $signedApk.FullName "$dist\Android\X-Omnicron-Android.apk"
} else {
    Write-Warning 'No release keystore set: using the debug-signed APK (fine for testing, not for public release).'
    Copy-Item android\build\outputs\apk\debug\android-debug.apk "$dist\Android\X-Omnicron-Android-debug-signed.apk"
}

if ($FromRelease) {
    $tmp = Join-Path $env:TEMP "xo-release-$FromRelease"
    if (Test-Path $tmp) { Remove-Item $tmp -Recurse -Force }
    gh release download $FromRelease --dir $tmp
    if ($LASTEXITCODE -ne 0) { throw "Could not download release $FromRelease" }
    $map = [ordered]@{
        '*-Windows-arm64.exe' = 'Windows\ARM64'; '*-Windows-arm64.msi' = 'Windows\ARM64'
        '*-Ubuntu-Debian-x64.deb' = 'Linux\Ubuntu-Debian'; '*-Fedora-x64.rpm' = 'Linux\Fedora'; '*-Linux-x64.AppImage' = 'Linux\AppImage'
        '*-arm64.deb' = 'Linux\ARM64'; '*-arm64.rpm' = 'Linux\ARM64'; '*-arm64.AppImage' = 'Linux\ARM64'
        '*-macOS-arm64.dmg' = 'macOS\Apple-Silicon'; '*-macOS-x64.dmg' = 'macOS\Intel'
        '*-Android.apk' = 'Android'
    }
    foreach ($pattern in $map.Keys) {
        Get-ChildItem $tmp -Filter $pattern | ForEach-Object {
            $name = $_.Name -replace "-v$([regex]::Escape($FromRelease.TrimStart('v')))", ''
            Copy-Item $_.FullName (Join-Path "$dist\$($map[$pattern])" $name)
        }
    }
    # The published (release-signed) APK replaces a local debug one.
    if (Test-Path "$dist\Android\X-Omnicron-Android.apk") { Remove-Item "$dist\Android\X-Omnicron-Android-debug-signed.apk" -ErrorAction SilentlyContinue }
}

# Checksums of every package, with paths relative to the distribution folder.
$files = Get-ChildItem $dist -Recurse -File -Include *.exe, *.msi, *.apk, *.deb, *.rpm, *.AppImage, *.dmg
$lines = foreach ($f in $files) {
    '{0}  {1}' -f (Get-FileHash $f.FullName -Algorithm SHA256).Hash.ToLower(), $f.FullName.Substring($dist.Length + 1).Replace('\', '/')
}
[IO.File]::WriteAllLines("$dist\Documentation\CHECKSUMS.txt", [string[]]@("# X Omnicron $version, SHA-256") + $lines)

# The list the app shows in Settings > About and downloads.
function Get-Files($folder, $arch) {
    @(Get-ChildItem "$dist\$folder\*" -File -Include *.exe, *.msi, *.apk, *.deb, *.rpm, *.AppImage, *.dmg -ErrorAction SilentlyContinue | ForEach-Object {
        $kind = switch -Wildcard ($_.Name) {
            '*.msi' { 'MSI installer' } '*.exe' { 'Installer' } '*debug-signed.apk' { 'APK, debug-signed (testing)' } '*.apk' { 'APK, release-signed' }
            '*.deb' { 'Debian package' } '*.rpm' { 'RPM package' } '*.AppImage' { 'AppImage' } '*.dmg' { 'Disk image' }
        }
        [ordered]@{ name = $_.Name; arch = $arch; kind = $kind; size = $_.Length; sha256 = (Get-FileHash $_.FullName -Algorithm SHA256).Hash.ToLower() }
    })
}
function Get-Platform($os, $folder, $arch, $note, $install) {
    $f = Get-Files $folder $arch
    [ordered]@{
        os = $os; folder = $folder.Replace('\', '/')
        status = $(if ($f.Count) { 'Ready' } else { 'From Releases' })
        note = $(if ($f.Count) { $note } else { "$note Built and tested by GitHub Actions; download it from the project's Releases page." })
        install = $install; files = $f
    }
}
$manifest = [ordered]@{
    version = $version; date = (Get-Date -Format 'yyyy-MM-dd')
    platforms = @(
        Get-Platform 'Windows' 'Windows' 'x64' 'Windows 10 and 11, 64-bit. Installs for your Windows account.' 'Run the installer, then allow X Omnicron on private networks when Windows Firewall asks.'
        Get-Platform 'Windows on ARM' 'Windows\ARM64' 'arm64' 'Windows 11 on ARM (preview).' 'Run the installer.'
        Get-Platform 'Android' 'Android' 'arm64, armv7, x86, x86_64' 'Android 8.0 or later.' 'Open the APK on the phone and allow installing from that source when asked.'
        Get-Platform 'Ubuntu and Debian' 'Linux\Ubuntu-Debian' 'x64' 'Built on Ubuntu 24.04; older releases: use the AppImage (preview).' 'sudo apt install ./FILE.deb'
        Get-Platform 'Fedora' 'Linux\Fedora' 'x64' 'Fedora and RHEL-compatible systems (preview).' 'sudo dnf install ./FILE.rpm'
        Get-Platform 'Linux (AppImage)' 'Linux\AppImage' 'x64' 'Most Linux distributions (preview).' 'chmod +x FILE.AppImage, then run it.'
        Get-Platform 'Linux ARM64' 'Linux\ARM64' 'arm64' 'ARM64 Linux: .deb, .rpm and AppImage (preview).' 'As for x64.'
        Get-Platform 'macOS (Apple silicon)' 'macOS\Apple-Silicon' 'arm64' 'Macs with M-series chips (preview).' 'Open the DMG and drag X Omnicron to Applications.'
        Get-Platform 'macOS (Intel)' 'macOS\Intel' 'x64' 'Macs with Intel processors (preview).' 'Open the DMG and drag X Omnicron to Applications.'
        [ordered]@{ os = 'iOS and iPadOS'; folder = 'iOS'; status = 'Not available'; note = 'There is no iOS or iPadOS app yet.'; install = 'See iOS/Distribution-Information.'; files = @() }
    )
}
$json = $manifest | ConvertTo-Json -Depth 6
[IO.File]::WriteAllText("$dist\release-manifest.json", $json)
New-Item -ItemType Directory -Force desktop\src\main\resources | Out-Null
[IO.File]::WriteAllText((Join-Path $root 'desktop\src\main\resources\release-manifest.json'), $json)
Get-Content "$dist\Documentation\CHECKSUMS.txt"
