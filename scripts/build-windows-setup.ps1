# Build Wisp Windows multi-language Inno Setup (.exe) installer and portable (.zip) archive.
param(
    [string]$Version = (Get-Content (Join-Path (Split-Path -Parent $PSScriptRoot) "desktop\src\main\resources\desktop-version.txt") -Raw).Trim(),
    [string]$SourceDir = (Join-Path (Split-Path -Parent $PSScriptRoot) "desktop\build\compose\binaries\main\app\Wisp"),
    [string]$OutputDir = (Join-Path (Split-Path -Parent $PSScriptRoot) "desktop\build\compose\binaries\main\setup")
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$IssFile = Join-Path $RepoRoot "desktop\installer\wisp-setup.iss"
$IconFile = Join-Path $RepoRoot "desktop\src\main\resources\icons\wisp.ico"

if (-not (Test-Path -LiteralPath (Join-Path $SourceDir "Wisp.exe"))) {
    throw "Distributable not found at $SourceDir. Run .\gradlew.bat :desktop:createDistributable first."
}

New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
# ISCC resolves relative paths against the .iss file, not the caller's directory.
$SourceDir = (Resolve-Path -LiteralPath $SourceDir).ProviderPath
$OutputDir = (Resolve-Path -LiteralPath $OutputDir).ProviderPath

# Locate Inno Setup Compiler (iscc.exe)
$iscc = (Get-Command iscc -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source -First 1)
if (-not $iscc) {
    $candidates = @(
        "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe",
        "$env:ProgramFiles\Inno Setup 6\ISCC.exe",
        "$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe"
    )
    $iscc = $candidates | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
}
if (-not $iscc) {
    throw "Inno Setup 6 (ISCC.exe) not found. Install Inno Setup 6 or build via GitHub Actions windows-latest."
}

Write-Host "Building Wisp $Version multi-language setup via $iscc ..."
& $iscc "/DAppVersion=$Version" "/DSourceDir=$SourceDir" "/DOutputDir=$OutputDir" "/DIconPath=$IconFile" $IssFile
if ($LASTEXITCODE -ne 0) {
    throw "ISCC failed with exit code $LASTEXITCODE"
}

$zipPath = Join-Path $OutputDir "Wisp-$Version-windows-x64-portable.zip"
if (Test-Path -LiteralPath $zipPath) { Remove-Item -LiteralPath $zipPath -Force }
Compress-Archive -Path (Join-Path $SourceDir "*") -DestinationPath $zipPath -Force

Get-Item (Join-Path $OutputDir "Wisp-$Version-windows-x64-setup.exe"), $zipPath |
    Select-Object Name, @{N='SizeMB';E={[math]::Round($_.Length/1MB,2)}}, LastWriteTime
