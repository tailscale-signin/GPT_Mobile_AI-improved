param(
    [Parameter(Mandatory=$true)][ValidatePattern('^GPTMobileGateway-[a-f0-9]{24}(-phone)?$')][string]$RuleName,
    [ValidateRange(1024,65535)][int]$Port = 8090,
    [ValidateRange(1024,65535)][int]$ControlPort,
    [string]$ControlAddress,
    [string]$BindAddress = '0.0.0.0',
    [switch]$Remove
)
$ErrorActionPreference = 'Stop'
if ($Remove) {
    Get-NetFirewallRule -Name $RuleName -ErrorAction SilentlyContinue | Remove-NetFirewallRule
    if (-not $RuleName.EndsWith('-phone')) {
        Get-NetFirewallRule -Name ($RuleName + '-phone') -ErrorAction SilentlyContinue | Remove-NetFirewallRule
    }
    exit 0
}
# Overlay addresses may be assigned a Public Windows profile. Keep both
# endpoints constrained to the overlay range and the selected local interface.
function Get-GatewayRuleScope([System.Net.IPAddress]$Address) {
    $bytes = $Address.GetAddressBytes()
    if ($bytes.Length -eq 4 -and $bytes[0] -eq 100 -and $bytes[1] -ge 64 -and $bytes[1] -le 127) {
        return @{ Profile = 'Any'; Remote = '100.64.0.0/10' }
    }
    if ($bytes.Length -eq 16 -and $bytes[0] -eq 0xfd -and $bytes[1] -eq 0x7a -and
        $bytes[2] -eq 0x11 -and $bytes[3] -eq 0x5c -and $bytes[4] -eq 0xa1 -and $bytes[5] -eq 0xe0) {
        return @{ Profile = 'Any'; Remote = 'fd7a:115c:a1e0::/48' }
    }
    return @{ Profile = 'Private'; Remote = 'LocalSubnet' }
}
$address = [System.Net.IPAddress]::Parse($BindAddress)
if ([System.Net.IPAddress]::IsLoopback($address)) { throw 'A loopback listener needs no firewall rule.' }
$scope = Get-GatewayRuleScope $address
$localAddress = $BindAddress
if ($BindAddress -eq '0.0.0.0' -or $BindAddress -eq '::') { $localAddress = 'Any' }
$separateControl = $PSBoundParameters.ContainsKey('ControlAddress')
if ($separateControl) {
    if (-not $PSBoundParameters.ContainsKey('ControlPort') -or $RuleName.EndsWith('-phone')) { throw 'Invalid phone rule request.' }
    $control = [System.Net.IPAddress]::Parse($ControlAddress)
    if ([System.Net.IPAddress]::IsLoopback($control) -or $ControlAddress -eq '0.0.0.0' -or $ControlAddress -eq '::') {
        throw 'The phone control listener must use one private interface.'
    }
}
# Installation-specific rules, replaced only after an explicit user action.
# Do not leave a newly opened, untracked inference port if the phone rule fails.
$attemptedRules = @()
try {
    Get-NetFirewallRule -Name $RuleName -ErrorAction SilentlyContinue | Remove-NetFirewallRule
    $ports = @($Port)
    if ($PSBoundParameters.ContainsKey('ControlPort') -and -not $separateControl) { $ports += $ControlPort }
    $attemptedRules += $RuleName
    New-NetFirewallRule -Name $RuleName -DisplayName 'GPT Mobile Gateway (scoped network)' `
        -Direction Inbound -Action Allow -Enabled True -Profile $scope.Profile `
        -Protocol TCP -LocalPort $ports -LocalAddress $localAddress `
        -RemoteAddress $scope.Remote -EdgeTraversalPolicy Block | Out-Null

    if ($separateControl) {
        $phoneRule = $RuleName + '-phone'
        Get-NetFirewallRule -Name $phoneRule -ErrorAction SilentlyContinue | Remove-NetFirewallRule
        $attemptedRules += $phoneRule
        $phoneScope = Get-GatewayRuleScope $control
        New-NetFirewallRule -Name $phoneRule -DisplayName 'GPT Mobile Gateway phone controls (scoped network)' `
            -Direction Inbound -Action Allow -Enabled True -Profile $phoneScope.Profile `
            -Protocol TCP -LocalPort $ControlPort -LocalAddress $ControlAddress `
            -RemoteAddress $phoneScope.Remote -EdgeTraversalPolicy Block | Out-Null
    }
} catch {
    $failure = $_
    foreach ($attemptedRule in $attemptedRules) {
        try { Get-NetFirewallRule -Name $attemptedRule -ErrorAction SilentlyContinue | Remove-NetFirewallRule } catch { }
    }
    throw $failure
}
