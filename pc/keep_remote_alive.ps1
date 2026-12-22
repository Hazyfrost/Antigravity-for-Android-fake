<#
.SYNOPSIS
  Guard the Windows remote-control keepalive chain during sleep-mode scripts.

.DESCRIPTION
  Protects the components required by Antigravity Remote:
    - Windows services whose name/display name matches agy/antigravity
      (e.g. the `agy remote-control` service)
    - Scheduled task `AntigravityAddModelProxy`
    - Local antigravity-add-model proxy listener on 127.0.0.1:50999
    - Whitelisted proxy/TUN services and a TUN network adapter (best effort)

  Modes:
    -Check                Report health only; exit 1 on any critical issue.
    -Ensure               Start missing/stopped whitelisted services/task, wait for 50999,
                          then report; exit 1 if still unhealthy.
    -RunSleepScript PATH  Execute the user's sleep-mode script, then run Ensure and report.
                          (Useful as a safe wrapper: keep_remote_alive.ps1 -RunSleepScript .\sleep.ps1)

  This script never kills processes and never edits the user's sleep script or system
  configuration. To explicitly go offline during sleep mode, stop services yourself via a
  separate switch in your own script; do not pass that switch when you want remote control
  to stay online.

.PARAMETER Check
  Report-only mode (default if no other mode switch is provided).

.PARAMETER Ensure
  Attempt to restore protected services/task/port and report.

.PARAMETER RunSleepScript
  Path to the user's sleep-mode script. Executed first, then Ensure runs.

.PARAMETER Quiet
  Suppress normal status output (errors/issues still printed).

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File pc\keep_remote_alive.ps1 -Check
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File pc\keep_remote_alive.ps1 -RunSleepScript C:\Scripts\sleep.ps1
#>
[CmdletBinding()]
param(
    [switch]$Check,
    [switch]$Ensure,
    [string]$RunSleepScript = "",
    [switch]$Quiet
)

$ErrorActionPreference = "Continue"

# ---- Whitelist configuration (override via environment variables if needed) ----
$ProtectedServicePattern = if ($env:PC_KEEP_PROTECTED_SERVICE_REGEX) { $env:PC_KEEP_PROTECTED_SERVICE_REGEX } else { 'agy|antigravity' }
$ProxyServicePattern = if ($env:PC_KEEP_PROXY_SERVICE_REGEX) { $env:PC_KEEP_PROXY_SERVICE_REGEX } else { 'clash|mihomo|sing-box|singbox|v2ray|xray|verge|nekoray|nekobox|flclash' }
$ProxyServiceNamesRaw = if ($env:PC_KEEP_PROXY_SERVICE_NAMES) { $env:PC_KEEP_PROXY_SERVICE_NAMES } else { '' }
$ProtectedTaskNames = @('AntigravityAddModelProxy')
$ProxyPort = if ($env:ANTIGRAVITY_PROXY_PORT) { [int]$env:ANTIGRAVITY_PROXY_PORT } else { 50999 }
$ProtectedTaskNames = $ProtectedTaskNames | Where-Object { $_ -and $_.Trim().Length -gt 0 }
$ExplicitProxyNames = @()
if ($ProxyServiceNamesRaw.Trim().Length -gt 0) {
    $ExplicitProxyNames = $ProxyServiceNamesRaw.Split(',') | ForEach-Object { $_.Trim() } | Where-Object { $_ }
}

function Write-Status {
    param([string]$Message, [string]$Level = "INFO")
    if ($Quiet -and $Level -eq "INFO") { return }
    $line = "[{0}] {1}" -f $Level, $Message
    if ($Level -eq "ERROR") { Write-Host $line -ForegroundColor Red }
    elseif ($Level -eq "WARN") { Write-Host $line -ForegroundColor Yellow }
    elseif ($Level -eq "OK") { Write-Host $line -ForegroundColor Green }
    else { Write-Host $line }
}

function Get-ProtectedServices {
    try {
        $all = Get-Service -ErrorAction SilentlyContinue
        return @($all | Where-Object {
            ($_.Name -match $ProtectedServicePattern) -or ($_.DisplayName -match $ProtectedServicePattern)
        })
    } catch {
        return @()
    }
}

function Get-ProxyServices {
    try {
        $all = Get-Service -ErrorAction SilentlyContinue
        $matched = @($all | Where-Object {
            ($_.Name -match $ProxyServicePattern) -or ($_.DisplayName -match $ProxyServicePattern)
        })
        if ($ExplicitProxyNames.Count -gt 0) {
            foreach ($name in $ExplicitProxyNames) {
                $svc = $all | Where-Object { $_.Name -ieq $name -or $_.DisplayName -ieq $name } | Select-Object -First 1
                if ($svc -and ($matched -notcontains $svc)) { $matched += $svc }
            }
        }
        return $matched
    } catch {
        return @()
    }
}

function Test-LocalPort {
    param([int]$Port)
    try {
        $conns = Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue
        if ($conns) {
            return @{ Listening = $true; Pids = @($conns | Select-Object -ExpandProperty OwningProcess -Unique) }
        }
        return @{ Listening = $false; Pids = @() }
    } catch {
        try {
            $lines = & netstat.exe -ano -p tcp 2>$null | Select-String -Pattern (":{0}\s+.*LISTENING\s+(\d+)" -f $Port)
            if ($lines) {
                $pids = @()
                foreach ($line in $lines) {
                    if ($line.Line -match "LISTENING\s+(\d+)") { $pids += [int]$Matches[1] }
                }
                return @{ Listening = $true; Pids = @($pids | Select-Object -Unique) }
            }
        } catch { }
        return @{ Listening = $false; Pids = @() }
    }
}

function Get-TunAdapters {
    try {
        return @(Get-NetAdapter -ErrorAction SilentlyContinue | Where-Object {
            $_.Status -eq 'Up' -and ($_.InterfaceDescription -match 'Wintun|TAP|WireGuard|TUN|Meta|Clash|sing-box|Mihomo' -or $_.Name -match 'TUN|Wintun|WireGuard')
        })
    } catch {
        return @()
    }
}

function Invoke-HealthCheck {
    param([bool]$AttemptRestore)

    $issues = New-Object System.Collections.Generic.List[string]
    $warnings = New-Object System.Collections.Generic.List[string]
    $actions = New-Object System.Collections.Generic.List[string]
    $protected = @(Get-ProtectedServices)
    $proxyServices = @(Get-ProxyServices)
    $servicesSummary = @()

    if ($protected.Count -eq 0) {
        $warnings.Add("No protected Windows service matching '$ProtectedServicePattern' was found (CLI-only or differently named stacks may not use a service; set PC_KEEP_PROTECTED_SERVICE_REGEX if needed).") | Out-Null
    }
    foreach ($svc in $protected) {
        $status = $svc.Status
        if ($AttemptRestore -and $status -ne [System.ServiceProcess.ServiceControllerStatus]::Running) {
            try {
                Start-Service -Name $svc.Name -ErrorAction Stop
                Start-Sleep -Seconds 2
                $svc.Refresh()
                $actions.Add("Started protected service '$($svc.Name)'")
            } catch {
                $issues.Add("Failed to start protected service '$($svc.Name)': $($_.Exception.Message)") | Out-Null
            }
            $status = $svc.Status
        }
        $servicesSummary += [pscustomobject]@{ Name = $svc.Name; DisplayName = $svc.DisplayName; Status = "$status" }
        if ($status -ne [System.ServiceProcess.ServiceControllerStatus]::Running) {
            $issues.Add("Protected service '$($svc.Name)' is not running (status=$status).") | Out-Null
        }
    }

    $taskSummary = @()
    foreach ($taskName in $ProtectedTaskNames) {
        $task = Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue | Select-Object -First 1
        if (-not $task) {
            $warnings.Add("Scheduled task '$taskName' not found (optional if antigravity-add-model runs another way; port $ProxyPort is checked below).") | Out-Null
            $taskSummary += [pscustomobject]@{ Name = $taskName; State = "Missing" }
            continue
        }
        $state = "$($task.State)"
        if ($AttemptRestore -and $state -ne "Running") {
            try {
                Start-ScheduledTask -TaskName $taskName -ErrorAction Stop
                Start-Sleep -Seconds 2
                $task = Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue | Select-Object -First 1
                if ($task) { $state = "$($task.State)" }
                $actions.Add("Started scheduled task '$taskName'")
            } catch {
                $issues.Add("Failed to start scheduled task '$taskName': $($_.Exception.Message)") | Out-Null
            }
        }
        $taskSummary += [pscustomobject]@{ Name = $taskName; State = $state }
        if ($state -eq "Disabled") {
            $issues.Add("Scheduled task '$taskName' is disabled.") | Out-Null
        } elseif ($AttemptRestore -and $state -eq "Running") {
            # A long-running task stays Running while the proxy listener holds the port.
        } elseif (-not $AttemptRestore -and $state -ne "Running") {
            $warnings.Add("Scheduled task '$taskName' state is '$state' (may still be listening on port $ProxyPort).") | Out-Null
        }
    }

    $portInfo = Test-LocalPort -Port $ProxyPort
    if ($AttemptRestore -and -not $portInfo.Listening) {
        for ($i = 0; $i -lt 5 -and -not $portInfo.Listening; $i++) {
            Start-Sleep -Seconds 1
            $portInfo = Test-LocalPort -Port $ProxyPort
        }
    }
    if (-not $portInfo.Listening) {
        $issues.Add("Local proxy port 127.0.0.1:$ProxyPort is not listening (antigravity-add-model).") | Out-Null
    }

    $proxySummary = @()
    if ($proxyServices.Count -eq 0) {
        $warnings.Add("No whitelisted proxy/TUN service matched '$ProxyServicePattern'; set PC_KEEP_PROXY_SERVICE_REGEX/PC_KEEP_PROXY_SERVICE_NAMES if you use one.") | Out-Null
    }
    foreach ($svc in $proxyServices) {
        $status = $svc.Status
        if ($AttemptRestore -and $status -ne [System.ServiceProcess.ServiceControllerStatus]::Running) {
            try {
                Start-Service -Name $svc.Name -ErrorAction Stop
                Start-Sleep -Seconds 2
                $svc.Refresh()
                $actions.Add("Started proxy service '$($svc.Name)'")
            } catch {
                $warnings.Add("Could not start proxy service '$($svc.Name)': $($_.Exception.Message)") | Out-Null
            }
            $status = $svc.Status
        }
        $proxySummary += [pscustomobject]@{ Name = $svc.Name; Status = "$status" }
        if ($status -ne [System.ServiceProcess.ServiceControllerStatus]::Running) {
            $issues.Add("Whitelisted proxy service '$($svc.Name)' is not running (status=$status).") | Out-Null
        }
    }

    $tunAdapters = @(Get-TunAdapters)
    $tunSummary = @($tunAdapters | ForEach-Object { "$($_.Name) [$($_.InterfaceDescription)]" })
    if ($tunAdapters.Count -eq 0) {
        $warnings.Add("No Up TUN adapter detected (system proxy Mode may still work; check TUN if required).") | Out-Null
    }

    $report = [pscustomobject]@{
        Timestamp         = (Get-Date).ToString("o")
        Healthy           = ($issues.Count -eq 0)
        ProtectedServices = $servicesSummary
        ScheduledTasks    = $taskSummary
        ProxyPort         = $ProxyPort
        ProxyListening    = $portInfo.Listening
        ProxyPids         = $portInfo.Pids
        ProxyServices     = $proxySummary
        TunAdapters       = $tunSummary
        Actions           = $actions
        Issues            = $issues
        Warnings          = $warnings
        WhitelistNote     = "Exclude above services, task '$($ProtectedTaskNames -join ', ')', proxy/TUN processes (listener PID(s): $($portInfo.Pids -join ', ')), and antigravity-add-model / agy remote-control processes from your sleep-mode cleanup script."
    }

    if (-not $Quiet) {
        Write-Status "Protected services: $(($servicesSummary | ForEach-Object { "$($_.Name)=$($_.Status)" }) -join ', ')"
        Write-Status "Scheduled tasks: $(($taskSummary | ForEach-Object { "$($_.Name)=$($_.State)" }) -join ', ')"
        if ($portInfo.Listening) {
            Write-Status "Proxy port $ProxyPort listening (PID: $($portInfo.Pids -join ','))" "OK"
        } else {
            Write-Status "Proxy port $ProxyPort NOT listening" "ERROR"
        }
        Write-Status "Whitelisted proxy services: $(($proxySummary | ForEach-Object { "$($_.Name)=$($_.Status)" }) -join ', ')"
        Write-Status "TUN adapters: $(if ($tunSummary.Count -gt 0) { $tunSummary -join '; ' } else { 'none' })"
        foreach ($act in $actions) { Write-Status "Action: $act" "OK" }
        foreach ($warn in $warnings) { Write-Status $warn "WARN" }
        foreach ($issue in $issues) { Write-Status $issue "ERROR" }
        if ($issues.Count -eq 0) { Write-Status "Remote-control host chain healthy." "OK" }
    } else {
        foreach ($issue in $issues) { Write-Status $issue "ERROR" }
    }
    return $report
}

# ---- Entry point -------------------------------------------------------------

$modeEnsure = $Ensure.IsPresent
$runScript = -not [string]::IsNullOrWhiteSpace($RunSleepScript)

if ($Check.IsPresent -and ($Ensure.IsPresent -or $runScript)) {
    Write-Host "Note: -Check ignored because -Ensure/-RunSleepScript was also specified."
}

if ($runScript) {
    if (-not (Test-Path -LiteralPath $RunSleepScript -PathType Leaf)) {
        Write-Status "Sleep script not found: $RunSleepScript" "ERROR"
        exit 2
    }
    Write-Status "Running sleep-mode script: $RunSleepScript"
    & $RunSleepScript
    $sleepCode = $LASTEXITCODE
    if ($null -eq $sleepCode) { $sleepCode = 0 }
    Write-Status "Sleep script finished (exit=$sleepCode). Verifying protected chain..."
    $modeEnsure = $true
}

if (-not $modeEnsure -and -not $Check.IsPresent) {
    # Default to report-only when no mode was specified.
    $Check = $true
}

$result = Invoke-HealthCheck -AttemptRestore:$modeEnsure
try {
    $hbDir = if (-not [string]::IsNullOrWhiteSpace($env:ANTIGRAVITY_REMOTE_CONFIG_DIR)) {
        $env:ANTIGRAVITY_REMOTE_CONFIG_DIR
    } elseif (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
        Join-Path $env:LOCALAPPDATA "AntigravityRemote"
    } else {
        Join-Path $HOME ".antigravity_remote"
    }
    if (-not (Test-Path -LiteralPath $hbDir -PathType Container)) {
        New-Item -ItemType Directory -Path $hbDir -Force | Out-Null
    }
    $hbPath = Join-Path $hbDir "keepalive_heartbeat.json"
    $hbTmp = Join-Path $hbDir ("keepalive_heartbeat." + $PID + ".tmp")
    $hbMode = if ($modeEnsure) { "ensure" } else { "check" }
    $hbIssues = @()
    if ($null -ne $result.Issues) { $hbIssues = @($result.Issues | ForEach-Object { "$_" }) }
    $hbObj = [pscustomobject]@{
        pid       = $PID
        ts        = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
        timestamp = (Get-Date).ToString("o")
        mode      = $hbMode
        healthy   = [bool]$result.Healthy
        issues    = $hbIssues
    }
    $hbJson = $hbObj | ConvertTo-Json -Depth 4 -Compress
    [System.IO.File]::WriteAllText($hbTmp, $hbJson, [System.Text.Encoding]::UTF8)
    Move-Item -LiteralPath $hbTmp -Destination $hbPath -Force
} catch {
    # Heartbeat is best-effort; never fail the health check because of it.
}
if (-not $Quiet) {
    Write-Status $result.WhitelistNote
}
if ($result.Healthy) { exit 0 } else { exit 1 }
