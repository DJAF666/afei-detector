[CmdletBinding()]
param([switch]$TestOnly)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$script = Join-Path $PSScriptRoot 'build.py'
$arguments = @('-B', '-X', 'utf8', $script)
if ($TestOnly) { $arguments += '--test-only' }
& python.exe @arguments
exit $LASTEXITCODE
