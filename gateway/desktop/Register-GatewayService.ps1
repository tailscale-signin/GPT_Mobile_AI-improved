# Opt-in only. Run from the reviewed installation as a service administrator.
[CmdletBinding(SupportsShouldProcess)]
param([Parameter(Mandatory)][System.Management.Automation.PSCredential]$Credential)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$account = [System.Security.Principal.NTAccount]::new($Credential.UserName)
$sid = $account.Translate([System.Security.Principal.SecurityIdentifier])
if ($sid.Value -notmatch '^S-1-5-21-' -or $sid.Value -match '-500$') {
    throw 'Select the dedicated standard user that owns this installation.'
}
if ((Get-Acl -LiteralPath $root).GetOwner([System.Security.Principal.SecurityIdentifier]) -ne $sid) {
    throw 'The service account must own its installation.'
}
$settings = Get-Content -LiteralPath (Join-Path $root 'settings.json') -Raw | ConvertFrom-Json
if ($settings.start_at_login -ne $false) { throw 'Disable login startup before registering the service.' }
$current = Get-Content -LiteralPath (Join-Path $root 'current.json') -Raw | ConvertFrom-Json
if ($current.pending -or $current.version -notmatch '^[0-9]+\.[0-9]+\.[0-9]+$') { throw 'Finish the pending runtime update first.' }
$exe = Join-Path $root ('releases\' + $current.version + '\Gateway.exe')
if (!(Test-Path -LiteralPath $exe -PathType Leaf)) { throw 'Installed runtime is missing.' }
if ($PSCmdlet.ShouldProcess($exe, 'Register automatic GPT Mobile Gateway service')) {
    $command = '"{0}" service --root "{1}" --quiet' -f $exe, $root
    New-Service -Name GPTMobileGateway -DisplayName 'GPT Mobile Gateway' -BinaryPathName $command -Credential $Credential -StartupType Automatic
}
