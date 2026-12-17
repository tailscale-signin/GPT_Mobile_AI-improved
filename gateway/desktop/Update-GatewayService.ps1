# Run from the reviewed installation in an elevated PowerShell session.
[CmdletBinding(SupportsShouldProcess, ConfirmImpact = 'High')]
param([Parameter(Mandatory)][ValidatePattern('^[0-9a-fA-F]{64}$')][string]$ExpectedExecutableSha256)
$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath($PSScriptRoot).TrimEnd('\')
$serviceName = 'GPTMobileGateway'
$current = Get-Content -LiteralPath (Join-Path $root 'current.json') -Raw | ConvertFrom-Json
if ($current.pending -or $current.version -notmatch '^\d+\.\d+\.\d+$') {
    throw 'Finish the pending Gateway update before switching the service.'
}
$settings = Get-Content -LiteralPath (Join-Path $root 'settings.json') -Raw | ConvertFrom-Json
if ($settings.start_at_login -ne $false) { throw 'Disable login startup before switching the service.' }
$exe = Join-Path $root ("releases\{0}\Gateway.exe" -f $current.version)
if (!(Test-Path -LiteralPath $exe -PathType Leaf)) { throw 'The staged Gateway executable is missing.' }
if ((Get-FileHash -LiteralPath $exe -Algorithm SHA256).Hash -ne $ExpectedExecutableSha256) {
    throw 'The staged executable does not match the independently verified release hash.'
}
$service = Get-CimInstance Win32_Service -Filter "Name='$serviceName'"
if (!$service) { throw 'Register the Gateway service before updating it.' }
$pattern = '^"(?<exe>' + [regex]::Escape($root) + '\\releases\\\d+\.\d+\.\d+\\Gateway\.exe)" service --root "' + [regex]::Escape($root) + '" --quiet$'
if ($service.PathName -notmatch $pattern) { throw 'The existing service is not bound to this installation.' }
$oldCommand = $service.PathName
$newCommand = '"{0}" service --root "{1}" --quiet' -f $exe, $root
if ($oldCommand -eq $newCommand) { Write-Host 'The service already targets this release.'; return }
$oldState = $service.State
if ($oldState -notin @('Running', 'Stopped')) { throw 'Wait for the service transition to finish.' }

function Set-GatewayServiceCommand([string]$command) {
    $entry = Get-CimInstance Win32_Service -Filter "Name='$serviceName'"
    $result = Invoke-CimMethod -InputObject $entry -MethodName Change -Arguments @{ PathName = $command }
    if ($result.ReturnValue -ne 0) { throw "Service configuration failed ($($result.ReturnValue))." }
}

function Stop-GatewayServiceAndWait {
    $entry = Get-Service -Name $serviceName
    if ($entry.Status -ne 'Stopped') {
        Stop-Service -Name $serviceName
        $entry.WaitForStatus('Stopped', [TimeSpan]::FromSeconds(90))
    }
}

if ($PSCmdlet.ShouldProcess($serviceName, "Switch service to Gateway $($current.version), with rollback on failure")) {
    $changed = $false
    try {
        Stop-GatewayServiceAndWait
        Set-GatewayServiceCommand $newCommand
        $changed = $true
        if ($oldState -eq 'Running') {
            $started = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
            Start-Service -Name $serviceName
            (Get-Service -Name $serviceName).WaitForStatus('Running', [TimeSpan]::FromSeconds(60))
            $deadline = [DateTime]::UtcNow.AddSeconds(120)
            $healthy = $false
            do {
                Start-Sleep -Seconds 2
                try {
                    $status = Get-Content -LiteralPath (Join-Path $root 'status.json') -Raw | ConvertFrom-Json
                    $proof = $status.runtimeVerification
                    $healthy = $status.state -eq 'running' -and $status.version -eq $current.version -and
                        $proof.protocol -eq 1 -and $proof.instanceId -and $proof.verifiedAt -ge $started
                } catch { $healthy = $false }
            } while (!$healthy -and [DateTime]::UtcNow -lt $deadline)
            if (!$healthy) { throw 'The replacement runtime did not produce fresh health evidence.' }
        }
        Write-Host 'Gateway service target updated. Verify the live Gateway and its logs.'
    } catch {
        $failure = $_
        try {
            Stop-GatewayServiceAndWait
            if ($changed) { Set-GatewayServiceCommand $oldCommand }
            if ($oldState -eq 'Running') { Start-Service -Name $serviceName }
        } catch {
            throw "Service update failed and rollback needs operator attention. Original error: $failure. Rollback error: $_"
        }
        throw $failure
    }
}
