# Created: 2026-09-18 13:10:00 UTC+8
# Windows entry point for the home performance baseline. The collection logic lives only in
# measure-home.sh (adb + on-device dumpsys/top); duplicating it in PowerShell would let the
# two measurement protocols drift, which is exactly what a baseline must not do.

[CmdletBinding()]
param(
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$Arguments = @()
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$scriptPath = Join-Path $PSScriptRoot 'measure-home.sh'
if (-not (Test-Path -LiteralPath $scriptPath)) {
    throw "Missing $scriptPath"
}

$bashCandidates = @()
if ($env:BASH) { $bashCandidates += $env:BASH }
$bashCandidates += (Get-Command bash.exe -ErrorAction SilentlyContinue | ForEach-Object { $_.Source })
$bashCandidates += (Get-Command bash -ErrorAction SilentlyContinue | ForEach-Object { $_.Source })
$bashCandidates += 'C:\Program Files\Git\bin\bash.exe'
$bashCandidates += 'C:\Program Files\Git\usr\bin\bash.exe'

$bash = $bashCandidates | Where-Object { $_ -and (Get-Command $_ -ErrorAction SilentlyContinue) } | Select-Object -First 1
if (-not $bash) {
    throw 'bash not found. Install Git for Windows, or set $env:BASH / add bash to PATH.'
}

Write-Host "Using bash: $bash"
& $bash $scriptPath @Arguments
exit $LASTEXITCODE
