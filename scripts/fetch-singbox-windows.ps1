# Fetch pinned sing-box Windows amd64 binary (v1.14.10) into desktop/bin/sing-box.exe
param(
    [string]$OutputDir = (Join-Path (Split-Path -Parent $PSScriptRoot) "desktop\bin")
)

$ErrorActionPreference = "Stop"
$Version = "1.14.10"
$ArchiveName = "sing-box-$Version-windows-amd64.zip"
$Url = "https://github.com/SagerNet/sing-box/releases/download/v$Version/$ArchiveName"

# Respect Windows system proxy if enabled
$reg = Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings' -ErrorAction SilentlyContinue
if ($reg -and $reg.ProxyEnable -eq 1 -and $reg.ProxyServer) {
    $p = $reg.ProxyServer
    if ($p -notmatch '://') { $p = "http://$p" }
    $env:HTTPS_PROXY = $p
    $env:HTTP_PROXY = $p
}

New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
$TargetExe = Join-Path $OutputDir "sing-box.exe"
if (Test-Path $TargetExe) {
    Write-Host "sing-box.exe already exists at $TargetExe"
    & $TargetExe version
    exit 0
}

$TmpDir = Join-Path ([System.IO.Path]::GetTempPath()) ("wisp-singbox-" + [System.Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $TmpDir | Out-Null
$ZipPath = Join-Path $TmpDir $ArchiveName
try {
    Write-Host "Downloading $Url ..."
    Invoke-WebRequest -Uri $Url -OutFile $ZipPath -UseBasicParsing
    Expand-Archive -Path $ZipPath -DestinationPath $TmpDir -Force
    $Found = Get-ChildItem -Path $TmpDir -Recurse -Filter "sing-box.exe" | Select-Object -First 1
    if (-not $Found) { throw "sing-box.exe not found inside archive" }
    Copy-Item -Path $Found.FullName -Destination $TargetExe -Force
    Write-Host "Installed sing-box $Version to $TargetExe"
    & $TargetExe version
} finally {
    Remove-Item -Path $TmpDir -Recurse -Force -ErrorAction SilentlyContinue
}
