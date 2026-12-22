# Fund safety E2E: balance insufficient, trade-service outage recovery, idempotency checks
param(
    [string]$BaseUrl = "",
    [string]$DeviceId = "",
    [string]$ConsumerPhone = "13800138000",
    [string]$ConsumerPassword = "123456",
    [switch]$SkipBalanceTest,
    [switch]$SkipOutageTest
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot "e2e-lib.ps1")
$BaseUrl = Resolve-E2eBaseUrl $BaseUrl
$DeviceId = Resolve-E2eTestDevice -DeviceId $DeviceId -UnlockSales
$E2eSku = Resolve-E2eTestSku -DeviceId $DeviceId

function Get-E2eAuth {
    param([string]$Phone, [string]$Password, [int]$MaxAttempts = 5)
    for ($i = 1; $i -le $MaxAttempts; $i++) {
        try {
            $login = Invoke-E2eApi -BaseUrl $BaseUrl -Method POST -Path "/api/v2/auth/password-login" -Body @{
                phoneNumber = $Phone
                password    = $Password
            }
            if ($login.token) {
                return @{ Authorization = "Bearer $($login.token)" }
            }
        } catch {
            if ($i -eq $MaxAttempts) { throw }
            Start-Sleep -Seconds 2
        }
    }
    throw "login failed after $MaxAttempts attempts"
}

Write-Host "========== Fund Safety E2E =========="
$e2eLock = Enter-E2eLock -Owner "e2e-fund-safety"
try {
    Clear-E2eDeviceBlockingSessions -DeviceId $DeviceId | Out-Null
    $auth = Get-E2eAuth -Phone $ConsumerPhone -Password $ConsumerPassword

    # Waive leftover OPEN disputes so a delayed CONFIRM cannot charge after balance reset.
    $opsLogin = Invoke-E2eApi -BaseUrl $BaseUrl -Method POST -Path "/api/v2/auth/admin-password-login" -Body @{
        phoneNumber = "13900000001"
        password    = "123456"
    }
    $ops = @{ Authorization = "Bearer $($opsLogin.token)" }
    try {
        $open = Invoke-E2eApi -BaseUrl $BaseUrl -Method GET -Path "/api/v2/ops/disputes?status=OPEN&page=0&size=50" -Headers $ops
        foreach ($t in @($open.items)) {
            if (-not $t.ticketId) { continue }
            try {
                $resolveBody = @{ resolutionType = "WAIVE" }
                # C 方案录像核验闸：互斥二选一（有 videoUri ⇒ videoReviewed；无录像 ⇒ noVideoAck）
                if (-not [string]::IsNullOrWhiteSpace([string]$t.videoUri)) {
                    $resolveBody.videoReviewed = $true
                } else {
                    $resolveBody.noVideoAck = $true
                }
                Invoke-E2eApi -BaseUrl $BaseUrl -Method POST -Path "/api/v2/ops/disputes/$($t.ticketId)/resolve" -Headers $ops -Body $resolveBody | Out-Null
                Write-Host "    waived leftover dispute $($t.ticketId)"
            } catch {
                Write-Warning "waive $($t.ticketId) failed: $($_.Exception.Message)"
            }
        }
    } catch {
        Write-Warning "list OPEN disputes failed: $($_.Exception.Message)"
    }

    if (-not $SkipBalanceTest) {
        Write-Host "`n--- TC-5.9-01 No silent charge when held (DISPUTED) ---"
        # 开门预授权默认 2000 分；余额须 >= preauth 才能创建会话，再验证 DISPUTED 时不静默扣款。
        $preauthCents = 2000
        try {
            $cfg = Invoke-E2eApi -BaseUrl $BaseUrl -Method GET -Path "/api/v2/ops/system-config" -Headers $ops
            if ($cfg.checkout -and $cfg.checkout.preauthCents) {
                $preauthCents = [int]$cfg.checkout.preauthCents
            }
        } catch { }
        $pinBalance = $preauthCents + 600
        Set-E2eConsumerBalance -BalanceCents $pinBalance | Out-Null
        $pinned = (docker exec ai-cabinet-postgres-1 psql -U aicabinet -d aicabinet -t -A -c `
            "SELECT balance_cents FROM user_account WHERE user_id=10001;").Trim()
        if ($pinned -ne "$pinBalance") { throw "Failed to pin balance at $pinBalance, got $pinned" }
        & (Join-Path $RepoRoot "scripts\set-simulator-cart.ps1") -Items @("${E2eSku}:2") -ShoppingSeconds 8

        $result = Invoke-E2eMqttShopping -BaseUrl $BaseUrl -DeviceId $DeviceId -Auth $auth `
            -RepoRoot $RepoRoot -KeepSimulator
        $sessionId = $result.SessionId
        Write-Host "Session=$sessionId finalState=$($result.FinalState)"

        if ($result.FinalState -ne "DISPUTED") {
            throw "Expected DISPUTED (balance or recognition hold), got $($result.FinalState)"
        }

        $db = docker exec ai-cabinet-postgres-1 psql -U aicabinet -d aicabinet -c @"
SELECT ss.session_id, ss.state, ss.order_id,
       (SELECT COUNT(*) FROM cabinet_order o WHERE o.session_id = ss.session_id) AS order_count,
       (SELECT exception_type FROM ops_exception e WHERE e.session_id = ss.session_id ORDER BY created_at DESC LIMIT 1) AS exception_type,
       ua.balance_cents
FROM shopping_session ss, user_account ua
WHERE ss.session_id = '$sessionId' AND ua.user_id = 10001;
"@ 2>&1
        Write-Host $db

        $orderCount = (docker exec ai-cabinet-postgres-1 psql -U aicabinet -d aicabinet -t -A -c `
            "SELECT COUNT(*) FROM cabinet_order WHERE session_id='$sessionId';").Trim()
        if ($orderCount -ne "0") {
            throw "Expected no order for held session, got order_count=$orderCount"
        }
        $afterBalance = (docker exec ai-cabinet-postgres-1 psql -U aicabinet -d aicabinet -t -A -c `
            "SELECT balance_cents FROM user_account WHERE user_id=10001;").Trim()
        if ($afterBalance -ne "$pinBalance") {
            throw "Balance changed unexpectedly: before=$pinBalance after=$afterBalance"
        }
        Write-Host "PASS TC-5.9-01: session=$sessionId no order, balance unchanged at $pinBalance cents (preauth=$preauthCents + surplus 600)"
    }

    if (-not $SkipOutageTest) {
        Write-Host "`n--- TC-6.1-01 Trade-service outage during shopping ---"
        Clear-E2eDeviceBlockingSessions -DeviceId $DeviceId | Out-Null
        Set-E2eConsumerBalance -BalanceCents 11300 | Out-Null
        & (Join-Path $RepoRoot "scripts\set-simulator-cart.ps1") -Items @("${E2eSku}:1") -ShoppingSeconds 30

        $dev = Invoke-E2eApi -BaseUrl $BaseUrl -Method GET -Path "/api/v2/devices/$DeviceId/status" -Headers $auth
        if (-not $dev.available) {
            Write-Host "Device busy after cart setup (online=$($dev.online) available=$($dev.available)); restarting simulator"
            Restart-E2eDeviceSimulator
        }

        $idempotencyKey = "e2e-outage-$([guid]::NewGuid().ToString('N'))"
        $session = Invoke-E2eApi -BaseUrl $BaseUrl -Method POST -Path "/api/v2/sessions" -Headers $auth -Body @{
            deviceId       = $DeviceId
            idempotencyKey = $idempotencyKey
        }
        $sessionId = $session.sessionId
        Write-Host "Created session=$sessionId state=$($session.state)"

        $shoppingBeforeOutage = $false
        for ($i = 1; $i -le 30; $i++) {
            Start-Sleep -Seconds 2
            $current = Invoke-E2eApi -BaseUrl $BaseUrl -Method GET -Path "/api/v2/sessions/$sessionId" -Headers $auth
            if ($current.state -eq "SHOPPING") {
                $shoppingBeforeOutage = $true
                Write-Host "Session reached SHOPPING before outage (poll=$i)"
                break
            }
            if ($current.state -in @("COMPLETED", "DISPUTED", "FAILED", "CANCELLED")) {
                throw "Session finished early as $($current.state) before outage simulation"
            }
        }
        if (-not $shoppingBeforeOutage) {
            $stuck = Invoke-E2eApi -BaseUrl $BaseUrl -Method GET -Path "/api/v2/sessions/$sessionId" -Headers $auth
            throw "Session never reached SHOPPING before outage simulation, state=$($stuck.state)"
        }

        Invoke-TradeServiceOutage -DurationSec 15 | Out-Null
        Start-Sleep -Seconds 5

        $loginAfter = $null
        for ($i = 1; $i -le 8; $i++) {
            try {
                $loginAfter = Invoke-E2eApi -BaseUrl $BaseUrl -Method POST -Path "/api/v2/auth/password-login" -Body @{
                    phoneNumber = $ConsumerPhone
                    password    = $ConsumerPassword
                }
                if ($loginAfter.token) { break }
            } catch {
                if ($i -eq 8) { throw }
                Start-Sleep -Seconds 2
            }
        }
        $auth = @{ Authorization = "Bearer $($loginAfter.token)" }
        Write-Host "Re-authenticated after outage"
        Restart-E2eDeviceSimulator
        $activeAfter = $null
        try {
            $activeAfter = Invoke-E2eApi -BaseUrl $BaseUrl -Method GET -Path "/api/v2/sessions/active" -Headers $auth
        } catch { }
        $outageDone = $false
        if ($null -ne $activeAfter -and $activeAfter.sessionId -eq $sessionId) {
            Write-Host "Active session restored: $($activeAfter.sessionId) state=$($activeAfter.state)"
            if ($activeAfter.state -eq "SHOPPING") {
                Write-Host "Waiting for simulator auto-close (up to 36s)..."
                $waited = Wait-E2eSessionTerminal -BaseUrl $BaseUrl -SessionId $sessionId -Auth $auth -MaxPolls 18 -IntervalSec 2
                if ($waited -in @("COMPLETED", "DISPUTED", "FAILED", "CANCELLED")) {
                    Write-Host "PASS TC-6.1-01: session=$sessionId recovered and finished as $waited"
                    $outageDone = $true
                } else {
                    Write-Host "Still shopping; sending internal door-close"
                    try { Invoke-E2eInternalDoorClose -BaseUrl $BaseUrl -SessionId $sessionId } catch { Write-Warning $_.Exception.Message }
                }
            }
        } else {
            $direct = Invoke-E2eApi -BaseUrl $BaseUrl -Method GET -Path "/api/v2/sessions/$sessionId" -Headers $auth
            Write-Host "No active session handle; direct query state=$($direct.state)"
            if ($direct.state -in @("COMPLETED", "DISPUTED")) {
                Write-Host "PASS TC-6.1-01: session=$sessionId already finished as $($direct.state)"
                $outageDone = $true
            } elseif ($direct.state -eq "SHOPPING") {
                try { Invoke-E2eInternalDoorClose -BaseUrl $BaseUrl -SessionId $sessionId } catch { Write-Warning $_.Exception.Message }
            }
        }

        if (-not $outageDone) {
            $final = Wait-E2eSessionTerminal -BaseUrl $BaseUrl -SessionId $sessionId -Auth $auth -MaxPolls 60
            if ($final -notin @("COMPLETED", "DISPUTED")) {
                throw "Session did not reach terminal state after outage, state=$final"
            }
            Write-Host "PASS TC-6.1-01: session=$sessionId recovered and finished as $final"
        }
    }

    Write-Host "`n--- TC-5.7 Idempotent session replay ---"
    Clear-E2eDeviceBlockingSessions -DeviceId $DeviceId | Out-Null
    $idemKey = "e2e-idem-$([guid]::NewGuid().ToString('N'))"
    $s1 = Invoke-E2eApi -BaseUrl $BaseUrl -Method POST -Path "/api/v2/sessions" -Headers $auth -Body @{
        deviceId = $DeviceId; idempotencyKey = $idemKey
    }
    Start-Sleep -Seconds 1
    try {
        $s2 = Invoke-E2eApi -BaseUrl $BaseUrl -Method POST -Path "/api/v2/sessions" -Headers $auth -Body @{
            deviceId = $DeviceId; idempotencyKey = $idemKey
        }
        if ($s2.sessionId -ne $s1.sessionId) {
            throw "Idempotent replay created different session: $($s1.sessionId) vs $($s2.sessionId)"
        }
        Write-Host "PASS TC-5.7: idempotent replay returned same session $($s1.sessionId)"
    } finally {
        if ($s1.state -in @("CREATED", "OPENING", "SHOPPING")) {
            try {
                Invoke-E2eApi -BaseUrl $BaseUrl -Method POST -Path "/api/v2/sessions/$($s1.sessionId)/cancel" -Headers $auth -Body @{}
            } catch { }
        }
    }

    Write-Host "`n========== Fund Safety E2E PASSED =========="
} finally {
    Exit-E2eLock $e2eLock
}
