# Optional isolated renderer environment. Supply an independently reviewed,
# hash-locked requirements file containing the selected SDKs and dependencies.
[CmdletBinding(SupportsShouldProcess)]
param(
    [Parameter(Mandatory = $true)][string]$Python,
    [Parameter(Mandatory = $true)][string]$RequirementsLock,
    [Parameter(Mandatory = $true)][string]$Destination,
    [switch]$InstallChromium
)
$ErrorActionPreference = 'Stop'
$pythonPath = (Resolve-Path -LiteralPath $Python).Path
$lockPath = (Resolve-Path -LiteralPath $RequirementsLock).Path
if (Test-Path -LiteralPath $Destination) {
    throw 'Destination must be a new directory. Existing environments are preserved.'
}
if (-not $PSCmdlet.ShouldProcess($Destination, 'Create optional renderer environment')) { return }
& $pythonPath -m venv $Destination
if ($LASTEXITCODE -ne 0) { throw 'Virtual environment creation failed.' }
$venvPython = Join-Path $Destination 'Scripts\python.exe'
& $venvPython -m pip install --require-hashes -r $lockPath
if ($LASTEXITCODE -ne 0) { throw 'Hash-verified dependency installation failed.' }
if ($InstallChromium -and $PSCmdlet.ShouldProcess($Destination, 'Download Playwright Chromium')) {
    & $venvPython -m playwright install chromium
    if ($LASTEXITCODE -ne 0) { throw 'Chromium installation failed.' }
}
Write-Output "Renderer Python: $venvPython"
Write-Output 'Configure the Gateway isolation launcher and renderer selection separately.'
