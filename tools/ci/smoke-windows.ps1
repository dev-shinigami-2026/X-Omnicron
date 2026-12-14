# Installs a Windows MSI or EXE, starts the installed X Omnicron, checks that it stays running and
# accepts connections on its port, then uninstalls it and checks the files are gone.
#   smoke-windows.ps1 -Installer path\to\file.msi|.exe
param([Parameter(Mandatory)] [string]$Installer)
$ErrorActionPreference = 'Stop'
$Installer = (Resolve-Path $Installer).Path
$isMsi = $Installer.EndsWith('.msi')
$log = Join-Path $env:RUNNER_TEMP "install-$([IO.Path]::GetFileName($Installer)).log"

function Find-App {
    @("$env:LOCALAPPDATA\X Omnicron", "$env:ProgramFiles\X Omnicron", "${env:ProgramFiles(x86)}\X Omnicron") |
        ForEach-Object { Join-Path $_ 'X Omnicron.exe' } | Where-Object { Test-Path $_ } | Select-Object -First 1
}

Write-Host "Installing $Installer"
if ($isMsi) {
    $p = Start-Process msiexec -ArgumentList "/i `"$Installer`" /qn /norestart /l*v `"$log`"" -Wait -PassThru
} else {
    # jpackage EXE installers wrap an MSI and pass /qn through for a silent install.
    $p = Start-Process $Installer -ArgumentList '/qn' -Wait -PassThru
}
if ($p.ExitCode -ne 0) { throw "Install failed with exit code $($p.ExitCode)" }
$app = Find-App
if (-not $app) { throw 'Installed app not found' }
Write-Host "Installed: $app"
$shortcut = Get-ChildItem "$env:APPDATA\Microsoft\Windows\Start Menu", "$env:ProgramData\Microsoft\Windows\Start Menu" -Recurse -Filter 'X Omnicron*.lnk' -ErrorAction SilentlyContinue | Select-Object -First 1
if (-not $shortcut) { throw 'No Start menu shortcut named X Omnicron' }
Write-Host "Start menu: $($shortcut.FullName)"

$data = Join-Path $env:RUNNER_TEMP 'xo-smoke-data'
$proc = Start-Process $app -ArgumentList "--data-dir=$data" -PassThru
$ok = $false
for ($i = 0; $i -lt 60; $i++) {
    Start-Sleep 1
    if ($proc.HasExited) { throw "The app exited after $i s (code $($proc.ExitCode))" }
    if (Get-NetTCPConnection -LocalPort 47821 -State Listen -ErrorAction SilentlyContinue) { $ok = $true; break }
}
if (-not $ok) { throw 'The app did not start listening on port 47821 within 60 s' }
Start-Sleep 10
if ($proc.HasExited) { throw 'The app exited shortly after starting' }
if (-not (Test-Path (Join-Path $data 'identity.json')) -and -not (Get-ChildItem $data -ErrorAction SilentlyContinue)) { throw 'The app created no device identity' }
Write-Host 'Running and listening on 47821; device identity created.'
Stop-Process -Id $proc.Id -Force
Start-Sleep 2

Write-Host 'Uninstalling'
if ($isMsi) {
    $p = Start-Process msiexec -ArgumentList "/x `"$Installer`" /qn /norestart" -Wait -PassThru
} else {
    # Ask Windows Installer for the product (per-user and per-machine installs alike); a per-user
    # install may have no Uninstall registry key at all on a clean machine.
    $wi = New-Object -ComObject WindowsInstaller.Installer
    $code = @($wi.ProductsEx('', '', 7)) | Where-Object { $_.InstallProperty('ProductName') -eq 'X Omnicron' } |
        ForEach-Object { $_.ProductCode() } | Select-Object -First 1
    if (-not $code) { throw 'X Omnicron is not registered with Windows Installer' }
    Write-Host "Product code: $code"
    $p = Start-Process msiexec -ArgumentList "/x $code /qn /norestart" -Wait -PassThru
}
if ($p.ExitCode -ne 0) { throw "Uninstall failed with exit code $($p.ExitCode)" }
if (Find-App) { throw 'Files are still there after uninstalling' }
Write-Host 'Smoke test passed: install, launch, listen, uninstall.'
