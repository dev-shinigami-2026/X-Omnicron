# Puts this project on GitHub, or updates it there. Run it by double-clicking
# PUBLISH-TO-GITHUB.cmd in the project folder. It:
#   1. checks that Git is installed and that commits use your GitHub name and private email,
#   2. checks that the GitHub repository exists (and opens github.com/new if it doesn't),
#   3. saves (commits) your changes, after showing them,
#   4. uploads (pushes) the main branch. GitHub then builds, tests and publishes the installers.
# Only the main branch is uploaded: backup branches and build output never leave this PC.
# Passwords are never asked for or stored here: Git opens GitHub's own sign-in window if needed.
#
#   -DryRun   check everything and say what would happen, without committing or uploading
param([switch]$DryRun)

$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)

function Say([string]$text, [string]$color = 'Gray') { Write-Host $text -ForegroundColor $color }
function Stop-With([string]$text) { Say ""; Say $text 'Red'; exit 1 }
# Git writes progress to stderr; Windows PowerShell would treat that as an error, so collect it as text.
function Invoke-Git { $ErrorActionPreference = 'Continue'; & git @args 2>&1 | ForEach-Object { "$_" } }

Say ""
Say "X Omnicron - publish to GitHub" 'Cyan'
Say "=============================" 'Cyan'
if ($DryRun) { Say "(dry run: nothing will be committed or uploaded)" 'Yellow' }

# 1. Git
if (-not (Get-Command git -ErrorAction SilentlyContinue)) {
    Stop-With "Git is not installed. Install 'Git for Windows' from https://git-scm.com/download/win (keep the default options), then run this again."
}
if (-not (Test-Path .git)) { Stop-With "This folder is not a Git project: run the script from the X Omnicron folder." }

$branch = (Invoke-Git rev-parse --abbrev-ref HEAD) -join ''
if ($branch -ne 'main') { Stop-With "You are on the branch '$branch'. Switch to main first:  git switch main" }

# Who the commits say they are by. A GitHub private address keeps your real email out of the history.
$name = (Invoke-Git config user.name) -join ''
$email = (Invoke-Git config user.email) -join ''
if (-not $email -or $email -notlike '*@users.noreply.github.com') {
    Say ""
    Say "Commits from this PC should use your GitHub user name and GitHub's private email address," 'Yellow'
    Say "so your real email is not visible on GitHub. Find the address at" 'Yellow'
    Say "https://github.com/settings/emails (it looks like 12345678+YourName@users.noreply.github.com)." 'Yellow'
    if ($DryRun) { Say "Would ask for your GitHub name and that address." } else {
        $name = Read-Host "Your GitHub user name"
        $email = Read-Host "Your GitHub private email address"
        if ($email -notlike '*@users.noreply.github.com') { Stop-With "That is not a GitHub private address (it must end in @users.noreply.github.com)." }
        Invoke-Git config user.name $name | Out-Null
        Invoke-Git config user.email $email | Out-Null
    }
}
Say "Commits are signed as: $name <$email>" 'Green'

# 2. The GitHub repository
$remote = (Invoke-Git remote get-url origin) -join ''
if ($LASTEXITCODE -ne 0 -or -not $remote) {
    Say ""
    Say "Which GitHub repository? Example: https://github.com/YourName/X-Omnicron" 'Yellow'
    if ($DryRun) { Stop-With "No GitHub repository is set (dry run stops here)." }
    $remote = (Read-Host "Repository address").Trim().TrimEnd('/')
    if ($remote -notmatch '^https://github\.com/[^/]+/[^/]+$') { Stop-With "That doesn't look like https://github.com/NAME/REPOSITORY" }
    if (-not $remote.EndsWith('.git')) { $remote += '.git' }
    Invoke-Git remote add origin $remote | Out-Null
}
$web = $remote -replace '\.git$', '' -replace '^git@github\.com:', 'https://github.com/'
Say "GitHub repository: $web" 'Green'

for ($try = 1; ; $try++) {
    Invoke-Git ls-remote --heads origin | Out-Null
    if ($LASTEXITCODE -eq 0) { break }
    Say ""
    Say "GitHub says this repository doesn't exist (or you are not signed in to the account that owns it)." 'Yellow'
    Say "Create it now in the browser window that opens:" 'Yellow'
    Say "  - Repository name: $(($web -split '/')[-1])"
    Say "  - Public (so anyone can download the app)"
    Say "  - Leave 'Add a README', '.gitignore' and 'license' OFF (this project has its own)"
    Say "  - Press 'Create repository', then come back here."
    if ($DryRun -or $try -gt 3) { Stop-With "The repository was not found." }
    Start-Process "https://github.com/new"
    Read-Host "Press Enter when the repository is created" | Out-Null
}

# 3. Save changes
$changes = Invoke-Git status --porcelain
if ($changes) {
    Say ""
    Say "Changes on this PC that aren't saved in Git yet:" 'Yellow'
    $changes | Select-Object -First 40 | ForEach-Object { Say "  $_" }
    if (@($changes).Count -gt 40) { Say "  ... and $(@($changes).Count - 40) more" }
    # Nothing big or secret goes up: installers and keys are excluded by .gitignore; check sizes too.
    $big = Invoke-Git ls-files --others --modified --exclude-standard | Where-Object { (Test-Path $_ -PathType Leaf) -and (Get-Item $_).Length -gt 50MB }
    if ($big) { Stop-With "These files are over 50 MB and should not be uploaded: $($big -join ', ')" }
    if ($DryRun) { Say "Would save these changes in a commit." } else {
        $message = Read-Host "Describe the changes in a few words (Enter for 'Update X Omnicron')"
        if (-not $message.Trim()) { $message = 'Update X Omnicron' }
        Invoke-Git add -A | Out-Null
        Invoke-Git commit -q -m $message | Out-Null
        if ($LASTEXITCODE -ne 0) { Stop-With "Saving the changes failed." }
        Say "Saved." 'Green'
    }
} else { Say "No unsaved changes." 'Green' }

# 4. Upload
Say ""
if ($DryRun) {
    Say "Would upload the main branch to $web" 'Cyan'
    Say "Dry run finished: everything needed is in place." 'Green'
    exit 0
}
Say "Uploading to GitHub (a GitHub sign-in window may open the first time)..." 'Cyan'
$out = Invoke-Git push -u origin main
$out | ForEach-Object { Say "  $_" }
if ($LASTEXITCODE -ne 0) {
    if (($out -join "`n") -match 'rejected|non-fast-forward|fetch first') {
        Say ""
        Say "GitHub has a different history for 'main' than this PC (for example the commits from before" 'Yellow'
        Say "your name and email were changed). Replacing it uploads this PC's version and removes the" 'Yellow'
        Say "commits that exist only on GitHub. Your files on this PC are not changed." 'Yellow'
        $answer = Read-Host "Type YES to replace GitHub's copy with this PC's version"
        if ($answer -cne 'YES') { Stop-With "Nothing was uploaded." }
        Invoke-Git push --force -u origin main | ForEach-Object { Say "  $_" }
        if ($LASTEXITCODE -ne 0) { Stop-With "The upload failed (see the message above)." }
    } else {
        Stop-With "The upload failed (see the message above). Check your internet connection and that you signed in to the GitHub account that owns $web."
    }
}

Say ""
Say "Uploaded." 'Green'
Say "GitHub is now building and testing the app for every system (about 20-30 minutes)."
Say "  Progress:   $web/actions"
Say "  Downloads:  $web/releases   (appear when the build finishes)"
Start-Process "$web/actions"
