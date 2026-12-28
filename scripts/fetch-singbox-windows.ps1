# Fetch pinned sing-box Windows amd64 binary into desktop/bin/sing-box.exe
param(
    [string]$OutputDir = (Join-Path (Split-Path -Parent $PSScriptRoot) "desktop\bin")
)

$ErrorActionPreference = "Stop"
$Version = "1.14.10"
$ArchiveName = "sing-box-$Version-windows-amd64.zip"
$Url = "https://github.com/SagerNet/sing-box/releases/download/v$Version/$ArchiveName"

$PinFile = Join-Path $PSScriptRoot '..\desktop\service\sing-box-windows-amd64.sha256'
$ExpectedSHA256 = (Get-Content -LiteralPath $PinFile -Raw).Trim()

function Assert-PinnedVersion([string]$Path) {
    # A version string alone requires executing the unverified file first.
    if ($ExpectedSHA256 -notmatch '^[0-9a-f]{64}$' -or (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash -ne $ExpectedSHA256) {
        throw "Expected sing-box $Version SHA-256 at $Path. Check the pinned distribution."
    }
    $info = & $Path version
    if ($LASTEXITCODE -ne 0 -or @($info)[0] -ne "sing-box version $Version") {
        throw "Expected sing-box $Version at $Path. Move any old binary aside and retry."
    }
}

$OutputDir = (New-Item -ItemType Directory -Force -Path $OutputDir).FullName
$TargetExe = Join-Path $OutputDir "sing-box.exe"
if (Test-Path -LiteralPath $TargetExe) {
    Assert-PinnedVersion $TargetExe
    Write-Host "sing-box $Version already exists at $TargetExe"
    return
}

# Stage on the destination volume so a failed copy cannot leave a partial executable.
$TmpDir = Join-Path $OutputDir ("wisp-singbox-" + [System.Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path $TmpDir | Out-Null
$ZipPath = Join-Path $TmpDir $ArchiveName
try {
    Write-Host "Downloading $Url ..."
    # Let .NET resolve Windows per-protocol proxies and bypass rules without changing the caller's environment.
    Invoke-WebRequest -Uri $Url -OutFile $ZipPath -UseBasicParsing
    Expand-Archive -LiteralPath $ZipPath -DestinationPath $TmpDir
    $Found = Get-ChildItem -LiteralPath $TmpDir -File -Recurse -Filter 'sing-box.exe' | Select-Object -First 1
    if (-not $Found) { throw "sing-box.exe not found inside archive" }
    Assert-PinnedVersion $Found.FullName
    [System.IO.File]::Move($Found.FullName, $TargetExe)
    Write-Host "Installed sing-box $Version to $TargetExe"
} finally {
    Remove-Item -LiteralPath $TmpDir -Recurse -Force -ErrorAction SilentlyContinue
}
