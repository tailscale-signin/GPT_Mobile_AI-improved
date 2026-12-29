# Build and run only this plugin's Editor automation tests in a fresh temporary project.
# Use Windows PowerShell or pwsh on a UE 5.9 workstation with the C++ toolchain installed.
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$EngineRoot,
    [string]$Output = (Join-Path ([IO.Path]::GetTempPath()) ("NexusLink-" + [guid]::NewGuid().ToString("N")))
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$uat = Join-Path $EngineRoot 'Engine\Build\BatchFiles\RunUAT.bat'
$editor = Join-Path $EngineRoot 'Engine\Binaries\Win64\UnrealEditor.exe'
$versionFile = Join-Path $EngineRoot 'Engine\Build\Build.version'
foreach ($file in @($uat, $editor, $versionFile)) {
    if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { throw "Missing $file" }
}
$version = Get-Content -LiteralPath $versionFile -Raw | ConvertFrom-Json
if ($version.MajorVersion -ne 5 -or $version.MinorVersion -ne 9) { throw 'Use an Unreal Engine 5.9 installation.' }
if (Test-Path -LiteralPath $Output) { throw 'Choose a new output folder. This script never overwrites an existing project.' }
$root = (New-Item -Path $Output -ItemType Directory).FullName
$package = Join-Path $root 'Plugins\NexusLink'
$source = Join-Path $PSScriptRoot 'NexusLink\NexusLink.uplugin'
$report = Join-Path $root 'Report'
$project = Join-Path $root 'LinkVerification.uproject'
Write-Host "Keeping build output and test evidence at $root"
& $uat BuildPlugin "-Plugin=$source" "-Package=$package" -TargetPlatforms=Win64 -Rocket
if ($LASTEXITCODE -ne 0) { throw "BuildPlugin failed ($LASTEXITCODE)." }
if (-not (Test-Path -LiteralPath (Join-Path $package 'NexusLink.uplugin'))) { throw 'Packaged plugin missing.' }
@{
    FileVersion = 3
    Plugins = @(@{ Name = 'NexusLink'; Enabled = $true })
} | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $project -Encoding ASCII
$arguments = @(
    ('"{0}"' -f $project), '-Unattended', '-NoSplash', '-NoSound', '-NullRHI', '-NoP4',
    '-ExecCmds="Automation RunTests NexusLink."', '-TestExit="Automation Test Queue Empty"',
    ('-ReportExportPath="{0}"' -f $report), ('-abslog="{0}\Verification.log"' -f $root)
)
$process = Start-Process -FilePath $editor -ArgumentList $arguments -PassThru
if (-not $process.WaitForExit(1200000)) {
    throw "Editor verification timed out. Inspect process $($process.Id) and Verification.log."
}
if ($process.ExitCode -ne 0) { throw "Editor exited with code $($process.ExitCode)." }
$results = Get-Content -LiteralPath (Join-Path $report 'index.json') -Raw | ConvertFrom-Json
foreach ($name in @('NexusLink.Import.GlbProfile', 'NexusLink.Studio.Handoff')) {
    $match = @($results.tests | Where-Object { $_.fullTestPath -eq $name })
    if ($match.Count -ne 1 -or $match[0].state -ne 'Success') { throw "Missing or failed test $name." }
}
if ($results.failed -ne 0) { throw "One or more additional tests failed. Review $report." }
Write-Host "Nexus Link built and editor automation passed. See $report. Viewport and device checks require an interactive session."
