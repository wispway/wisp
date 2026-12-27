# Offline smoke test. Use the fetched binary as the fixture, never contact GitHub.
$ErrorActionPreference = 'Stop'
$script = Join-Path $PSScriptRoot 'fetch-singbox-windows.ps1'
$fixture = Join-Path (Split-Path -Parent $PSScriptRoot) 'desktop\bin\sing-box.exe'
$root = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString('N'))
$target = Join-Path $root 'sing-box.exe'
$proxyBefore = $env:HTTPS_PROXY

function Invoke-WebRequest($Uri, $OutFile, [switch]$UseBasicParsing) {
    if ($Uri -notlike '*/v1.14.10/sing-box-1.14.10-windows-amd64.zip') { throw 'Unexpected release' }
    Compress-Archive -LiteralPath $fixture -DestinationPath $OutFile
}

try {
    & $script -OutputDir $root
    if (!(Test-Path -LiteralPath $target -PathType Leaf)) { throw 'Missing installation' }
    if (@(Get-ChildItem -LiteralPath $root).Count -ne 1) { throw 'Staging directory left behind' }
    function Invoke-WebRequest { throw 'Unexpected second download' }
    & $script -OutputDir $root
    if ($env:HTTPS_PROXY -ne $proxyBefore) { throw 'Changed caller proxy' }

    Copy-Item -LiteralPath "$env:SystemRoot\System32\where.exe" -Destination $target -Force
    $rejected = $false
    try { & $script -OutputDir $root } catch { $rejected = $_.Exception.Message -like 'Expected sing-box*' }
    if (!$rejected) { throw 'Accepted wrong binary' }
    Write-Host 'Offline fetch checks passed.'
} finally {
    Remove-Item -LiteralPath $root -Recurse -Force -ErrorAction SilentlyContinue
}
