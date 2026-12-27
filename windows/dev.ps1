# Resolve a side-by-side SDK without changing the user's PATH.
$ErrorActionPreference = 'Stop'
$roots = @(
    $env:DOTNET_ROOT_X64
    $env:DOTNET_ROOT
    Get-Command dotnet.exe -All -ErrorAction SilentlyContinue | ForEach-Object { Split-Path $_.Source }
    [Environment]::GetEnvironmentVariable('Path', 'User') -split ';'
) | Where-Object { $_ } | Select-Object -Unique

$root = $roots | Where-Object {
    (Test-Path -LiteralPath (Join-Path $_ 'dotnet.exe') -PathType Leaf) -and
    (Get-ChildItem -LiteralPath (Join-Path $_ 'sdk') -Directory -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match '^10\.0\.\d+$' })
} | Select-Object -First 1
if (!$root) { throw 'Install .NET 10 SDK x64 and add its directory to PATH.' }

$previous = $env:PATH, $env:DOTNET_ROOT, $env:DOTNET_ROOT_X64
Push-Location $PSScriptRoot
try {
    $env:PATH = "$root;$env:PATH"
    $env:DOTNET_ROOT = $env:DOTNET_ROOT_X64 = $root
    & (Join-Path $root 'dotnet.exe') @args
    $result = $LASTEXITCODE
} finally {
    $env:PATH, $env:DOTNET_ROOT, $env:DOTNET_ROOT_X64 = $previous
    Pop-Location
}
exit $result
