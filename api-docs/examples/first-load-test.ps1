# The integration tutorial (guides/tutorial-first-load-test.md) in PowerShell 7: sign in, create a
# scenario, start a run on the verified Demo Target, follow it to its end and print the results.
# Nothing secret has a default; the password is read from $env:LTP_PASSWORD or asked for.
#   ./first-load-test.ps1 -Url https://localhost:18543 -SkipCertificateCheck
param(
    [string] $Url = 'https://localhost',
    [string] $Login = 'admin',
    [string] $TargetUrl = 'http://demo-target:8090',
    [int] $Workers = 1,
    # Local and QA stacks use a self-signed certificate
    [switch] $SkipCertificateCheck
)
$ErrorActionPreference = 'Stop'

$password = $env:LTP_PASSWORD
if (-not $password) {
    $password = (Get-Credential -UserName $Login -Message "Password of $Login").GetNetworkCredential().Password
}
$session = New-Object Microsoft.PowerShell.Commands.WebRequestSession
$correlation = "tutorial-$([DateTimeOffset]::UtcNow.ToUnixTimeSeconds())"

# One call. Changes send the CSRF token: the value of the XSRF-TOKEN cookie in the X-XSRF-TOKEN header.
# An error answer is a problem document: show its detail, field errors and correlationId, then stop.
function Invoke-Ltp([string] $Method, [string] $Path, $Body) {
    $headers = @{ 'X-Correlation-Id' = $correlation }
    $csrf = $session.Cookies.GetCookies($Url) | Where-Object Name -EQ 'XSRF-TOKEN'
    if ($csrf) { $headers['X-XSRF-TOKEN'] = $csrf.Value }
    $request = @{
        Method = $Method; Uri = "$Url$Path"; WebSession = $session; Headers = $headers
        SkipCertificateCheck = $SkipCertificateCheck
    }
    if ($null -ne $Body) {
        $request.ContentType = 'application/json'
        $request.Body = $Body | ConvertTo-Json -Depth 5
    }
    try {
        Invoke-RestMethod @request
    } catch {
        $problem = $_.ErrorDetails.Message | ConvertFrom-Json -ErrorAction SilentlyContinue
        $text = "$Method $Path -> HTTP $([int]$_.Exception.Response.StatusCode)"
        if ($problem) {
            $text += "`n  $($problem.detail)"
            foreach ($e in @($problem.errors)) { if ($e) { $text += "`n  $($e.field): $($e.message)" } }
            $text += "`n  correlationId: $($problem.correlationId)"
        }
        throw $text
    }
}

Write-Host "1. Get a CSRF token and sign in as $Login"
Invoke-Ltp GET /api/v1/auth/csrf | Out-Null
$me = Invoke-Ltp POST /api/v1/auth/login @{ login = $Login; password = $password }
Write-Host "   signed in: $($me.login) ($($me.role))"

Write-Host '2. Check that the target is verified'
$targetHost = ([Uri] $TargetUrl).Host
# A JSON array arrives as one object; stored in a variable, it is piped item by item
$targets = Invoke-Ltp GET /api/v1/targets
$target = $targets | Where-Object { $_.host -eq $targetHost -and $_.status -eq 'VERIFIED' }
if (-not $target) { throw "$targetHost is not a verified target: add and verify it first (guides/tutorial-first-load-test.md#step-3)" }
Write-Host "   $targetHost is VERIFIED"

Write-Host '3. Create a scenario'
$script = @'
import http from 'k6/http';
import { check } from 'k6';

export default function () {
  const res = http.get(`${__ENV.BASE_URL}/products`);
  check(res, { 'status is 200': (r) => r.status === 200 });
}
'@
$scenario = Invoke-Ltp POST /api/v1/scenarios @{
    name = "Tutorial $(Get-Date -Format s)"
    description = 'Created by api-docs/examples/first-load-test.ps1'
    script = $script
}
Write-Host "   scenario $($scenario.id), version $($scenario.latestVersion)"

Write-Host '4. Check for free workers'
$workerList = Invoke-Ltp GET /api/v1/workers
$free = @($workerList | Where-Object status -EQ 'ONLINE').Count
Write-Host "   $free free, $Workers needed"
if ($free -lt $Workers) { throw 'Not enough free workers: start more or wait for a run to end' }

Write-Host '5. Start a run: 20 requests/s for 30 s'
$started = Invoke-Ltp POST /api/v1/runs @{
    scenarioId = $scenario.id; targetUrl = $TargetUrl; workers = $Workers; durationSec = 30
    profile = @{ type = 'constant-arrival-rate'; rate = 20; preAllocatedVus = 5; maxVus = 10 }
}
Write-Host "   run $($started.runId) is $($started.status)"

Write-Host '6. Follow the run until it ends'
do {
    $details = Invoke-Ltp GET "/api/v1/runs/$($started.runId)"
    Write-Host "   $(Get-Date -Format HH:mm:ss)  $($details.run.status)"
    $ended = $details.run.status -in 'COMPLETED', 'FAILED', 'CANCELLED'
    if (-not $ended) { Start-Sleep -Seconds 5 }
} until ($ended)

Write-Host '7. Results'
if ($details.summary) {
    $s = $details.summary
    Write-Host "   requests $($s.requests), failed $($s.failed), $([math]::Round($s.rps, 1)) req/s," `
        "p95 $([math]::Round($s.p95)) ms, p99 $([math]::Round($s.p99)) ms"
} else {
    Write-Host "   no metrics: $($details.run.failureReason)"
}
$metrics = Invoke-Ltp GET "/api/v1/runs/$($started.runId)/metrics"
$seconds = @($metrics | ForEach-Object { $_ }).Count
Write-Host "   $seconds cluster seconds in GET /api/v1/runs/$($started.runId)/metrics"

Invoke-Ltp POST /api/v1/auth/logout | Out-Null
Write-Host "Signed out. Correlation ID of every call: $correlation"
if ($details.run.status -ne 'COMPLETED') { exit 1 }
