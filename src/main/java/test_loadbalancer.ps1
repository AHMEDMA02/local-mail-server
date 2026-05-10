# test_loadbalancer.ps1
# ─────────────────────────────────────────────────────────────────────────
# Run from PowerShell (as Administrator):   .\test_loadbalancer.ps1
# Make sure start_cluster.bat was run first.
# Results are saved to lb_test_results.txt
# ─────────────────────────────────────────────────────────────────────────

$BASE     = "http://localhost:8000"   # NGINX front-end (port 8000)
$LOG      = ".\lb_test_results.txt"
$SRC      = 'C:\Users\ahmed\Desktop\TPs\Systèmes Distribués\TP\Partie01-02_Implementation_SMTP_POP3\Partie01-02\src\main\java'
$LIB      = 'C:\Users\ahmed\Desktop\TPs\Systèmes Distribués\TP\Partie01-02_Implementation_SMTP_POP3\Partie01-02\libs\*'
$NGINX_LOG= 'C:\nginx\logs\access.log'

function Log($msg) {
    $ts   = Get-Date -Format "HH:mm:ss"
    $line = "[$ts] $msg"
    Write-Host $line
    Add-Content $LOG $line
}

function LoginRequest() {
    try {
        $r = Invoke-WebRequest -Method Post -Uri "$BASE/api/login" `
             -Body "username=alice@example.com&password=password123" `
             -ContentType "application/x-www-form-urlencoded" `
             -UseBasicParsing
        return $r.StatusCode
    } catch { return 0 }
}

Clear-Content $LOG -ErrorAction SilentlyContinue
Log "Load Balancer Test — target: $BASE"
Log "NGINX log: $NGINX_LOG"
Log ""

# ══════════════════════════════════════════════════════════════════════════
# SCENARIO 1 — Round-Robin: 9 sequential requests
# Expected: upstream cycles  8080 → 8081 → 8082 → 8080 → 8081 → 8082 …
# Verify:   Get-Content C:\nginx\logs\access.log -Tail 9
# ══════════════════════════════════════════════════════════════════════════
Log "═══ S1: Round-Robin distribution (9 sequential requests) ═══"
for ($i = 1; $i -le 9; $i++) {
    $code = LoginRequest
    Log "  Request $i → HTTP $code"
}
Log "  ► Verify distribution in NGINX log:"
Log "    Get-Content '$NGINX_LOG' -Tail 9 | Select-String 'upstream'"
Log ""

# ══════════════════════════════════════════════════════════════════════════
# SCENARIO 2 — Concurrent load: 20 parallel threads, 3 loops each
# ══════════════════════════════════════════════════════════════════════════
Log "═══ S2: Concurrent load (20 parallel requests) ═══"
$jobs = @()
$sw   = [System.Diagnostics.Stopwatch]::StartNew()

1..20 | ForEach-Object {
    $jobs += Start-Job -ScriptBlock {
        param($base)
        $t = [System.Diagnostics.Stopwatch]::StartNew()
        try {
            Invoke-RestMethod -Method Post -Uri "$base/api/login" `
                -Body "username=alice@example.com&password=password123" `
                -ContentType "application/x-www-form-urlencoded" | Out-Null
            $t.Stop(); return $t.ElapsedMilliseconds
        } catch { $t.Stop(); return -1 }
    } -ArgumentList $BASE
}

$results = $jobs | Wait-Job | Receive-Job
$jobs | Remove-Job
$sw.Stop()

$ok   = ($results | Where-Object { $_ -ge 0 }).Count
$errs = ($results | Where-Object { $_ -lt 0 }).Count
$avg  = if ($ok -gt 0) {
    [math]::Round(($results | Where-Object { $_ -ge 0 } |
        Measure-Object -Average).Average, 1)
} else { 0 }

Log "  Wall time : $($sw.ElapsedMilliseconds) ms"
Log "  Success   : $ok / 20"
Log "  Errors    : $errs"
Log "  Avg resp  : $avg ms"
Log ""

# ══════════════════════════════════════════════════════════════════════════
# SCENARIO 3 — Saturation: ramp from 1 to 50 via Apache Bench
# ab.exe ships with Apache HTTPD for Windows (https://www.apachelounge.com)
# ══════════════════════════════════════════════════════════════════════════
Log "═══ S3: Saturation ramp via Apache Bench ═══"

# Write POST body file for ab
"username=alice@example.com&password=password123" | Set-Content ".\login_post.txt"

$abPath = "C:\Apache24\bin\ab.exe"
if (Test-Path $abPath) {
    foreach ($c in @(1, 5, 10, 20, 50)) {
        Log "  ab -n 100 -c $c ..."
        $out  = & $abPath -n 100 -c $c -p .\login_post.txt `
                          -T "application/x-www-form-urlencoded" `
                          "$BASE/api/login" 2>&1
        $rps  = ($out | Select-String "Requests per second") -replace ".*:\s*", "" -replace "\s.*", ""
        $mean = ($out | Select-String "Time per request.*\(mean\)") -replace ".*:\s*", "" -replace "\s.*", ""
        $fail = ($out | Select-String "Failed requests") -replace ".*:\s*", "" -replace "\s.*", ""
        Log "    c=$c  RPS=$rps  MeanTime=${mean}ms  Failures=$fail"
    }
} else {
    Log "  ab.exe not found at $abPath"
    Log "  Install Apache HTTPD or adjust path, then run manually:"
    Log "    ab -n 200 -c 10 -p login_post.txt -T application/x-www-form-urlencoded http://localhost:8000/api/login"
}
Log ""

# ══════════════════════════════════════════════════════════════════════════
# SCENARIO 4 — Node failure: kill backend on 8081, requests must continue
# ══════════════════════════════════════════════════════════════════════════
Log "═══ S4: Node failure (stopping backend on port 8081) ═══"
$pid8081 = (Get-NetTCPConnection -LocalPort 8081 -ErrorAction SilentlyContinue |
            Select-Object -ExpandProperty OwningProcess -First 1)
if ($pid8081) {
    Stop-Process -Id $pid8081 -Force -ErrorAction SilentlyContinue
    Log "  ✓ Killed PID $pid8081 (port 8081 is now down)"
} else {
    Log "  ✗ No process on port 8081 — is instance 2 running?"
}

Start-Sleep -Seconds 2

$failCount = 0
for ($i = 1; $i -le 9; $i++) {
    $code = LoginRequest
    if ($code -eq 200) {
        Log "  Request $i → HTTP 200  (served by 8080 or 8082)"
    } else {
        $failCount++
        Log "  Request $i → FAILED (HTTP $code)"
    }
}
Log "  Failures after node down: $failCount / 9  (target: 0)"
Log ""

# ══════════════════════════════════════════════════════════════════════════
# SCENARIO 5 — Recovery: restart 8081 and verify it re-enters rotation
# ══════════════════════════════════════════════════════════════════════════
Log "═══ S5: Recovery (restarting backend on port 8081) ═══"
Start-Process "cmd" `
    -ArgumentList "/k cd /d `"$SRC`" && java -cp `".;$LIB`" org.example.RestApiServer 8081" `
    -WindowStyle Normal
Log "  Launched API-8081 in new window. Waiting 6 s for it to bind..."
Start-Sleep -Seconds 6

Log "  Sending 9 requests — 8081 should reappear in upstream log..."
for ($i = 1; $i -le 9; $i++) {
    $code = LoginRequest
    Log "  Request $i → HTTP $code"
}
Log "  ► Confirm 8081 is back:"
Log "    Get-Content '$NGINX_LOG' -Tail 9 | Select-String 'upstream'"
Log "  Note: NGINX retries 8081 after fail_timeout=30s."
Log "  If 8081 does not appear yet, wait 30 s and repeat 9 requests."
Log ""

# ══════════════════════════════════════════════════════════════════════════
Log "═══ All scenarios complete ═══"
Log "Results saved to: $LOG"
Log "Full NGINX log  : $NGINX_LOG"