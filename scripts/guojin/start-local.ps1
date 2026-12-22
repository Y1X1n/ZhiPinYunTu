param(
    [switch]$SkipBuild,
    [switch]$OfflineRuleMode,
    [switch]$NoVite
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$LogDir = Join-Path $env:TEMP "zpy_logs"
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

Write-Host "Ensuring Docker middleware is up..."
docker compose -f (Join-Path $Root "deploy\docker-compose.yml") up -d
if ($LASTEXITCODE -ne 0) { throw "docker compose middleware failed" }

if (-not $SkipBuild) {
    Write-Host "Packaging Java jars (skipTests)..."
    $env:JAVA_HOME = "E:\Develop\JDK17"
    $Mvn = "C:\Users\yixin\.m2\wrapper\dists\apache-maven-3.9.9-bin\33b4b2b4\apache-maven-3.9.9\bin\mvn.cmd"
    if (-not (Test-Path $Mvn)) { $Mvn = "C:\Users\yixin\.m2\wrapper\dists\apache-maven-3.9.9-bin\33b4b2b4\apache-maven-3.9.9\bin\mvn" }
    & $Mvn -q -DskipTests package -f (Join-Path $Root "backend\pom.xml")
    if ($LASTEXITCODE -ne 0) { throw "Maven package failed" }
}

Write-Host "Stopping previous zpy Java and uvicorn processes (by command line match only)..."
$oldJava = Get-CimInstance Win32_Process -Filter "name='java.exe'" | Where-Object { $_.CommandLine -and $_.CommandLine.Contains("zpy-") -and $_.CommandLine.Contains(".jar") }
foreach ($p in $oldJava) { Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue }
$oldPy = Get-CimInstance Win32_Process -Filter "name='python.exe'" | Where-Object { $_.CommandLine -and $_.CommandLine.Contains("uvicorn app.main:app") }
foreach ($p in $oldPy) { Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue }
if (-not $NoVite) {
    foreach ($port in @(5173, 5174, 5175)) {
        $lines = netstat -ano | Select-String (":$port\s+.*LISTENING")
        foreach ($line in $lines) {
            $parts = ($line.ToString() -split "\s+") | Where-Object { $_ -ne "" }
            $pidToStop = [int]$parts[-1]
            if ($pidToStop -gt 0) { Stop-Process -Id $pidToStop -Force -ErrorAction SilentlyContinue }
        }
    }
}
Start-Sleep -Seconds 2

$env:NACOS_ENABLED = "true"
$env:INTERNAL_TOKEN = "zpy-internal-dev-token"
$env:TALENT_OFFLINE_RULE_MODE = ($OfflineRuleMode.IsPresent.ToString().ToLower())
$env:JAVA_TOOL_OPTIONS = "-Xmx320m"

$services = @(
    @{ Name = "zpy-user-service"; Port = 8101 },
    @{ Name = "zpy-company-service"; Port = 8102 },
    @{ Name = "zpy-job-service"; Port = 8103; Extra = @{ CHANNEL_ALLOW_PRIVATE_HOSTS = "true" } },
    @{ Name = "zpy-resume-service"; Port = 8104 },
    @{ Name = "zpy-application-service"; Port = 8105 },
    @{ Name = "zpy-fair-service"; Port = 8106 },
    @{ Name = "zpy-notify-service"; Port = 8107 },
    @{ Name = "zpy-analytics-service"; Port = 8108 },
    @{ Name = "zpy-hub-service"; Port = 8109 },
    @{ Name = "zpy-talent-service"; Port = 8110 },
    @{ Name = "zpy-gateway"; Port = 18080 }
)

foreach ($svc in $services) {
    $savedMail = $env:MAIL_HOST
    $env:MAIL_HOST = "127.0.0.1"
    $env:MAIL_PORT = "1025"
    $env:MAIL_FROM = "noreply@zhipinyuntu.local"
    if ($svc.Extra) {
        foreach ($k in $svc.Extra.Keys) { Set-Item -Path "Env:$k" -Value $svc.Extra[$k] }
    }
    $jar = Join-Path $Root ("backend\{0}\target\{0}-0.1.0-SNAPSHOT.jar" -f $svc.Name)
    if (-not (Test-Path $jar)) { throw "Missing jar: $jar (run without -SkipBuild)" }
    $outLog = Join-Path $LogDir ($svc.Name + ".out.log")
    $errLog = Join-Path $LogDir ($svc.Name + ".err.log")
    Start-Process "E:\Develop\JDK17\bin\java.exe" -ArgumentList @("-jar", $jar) -WorkingDirectory (Join-Path $Root "backend") -WindowStyle Hidden -RedirectStandardOutput $outLog -RedirectStandardError $errLog
    $env:MAIL_HOST = $savedMail
    Write-Host ("Started {0} on {1}" -f $svc.Name, $svc.Port)
}

$aiDir = Join-Path $Root "ai-service"
$aiPy = Join-Path $aiDir ".venv\Scripts\python.exe"
if (-not (Test-Path (Join-Path $aiDir ".env"))) { Write-Warning "ai-service/.env missing: LLM features will report not configured." }
# Load .env into process environment for child uvicorn (never printed)
if (Test-Path (Join-Path $aiDir ".env")) {
    [System.IO.File]::ReadAllLines((Join-Path $aiDir ".env"), [System.Text.Encoding]::UTF8) | ForEach-Object {
        if ($_ -match "^\s*([^#=\s]+)\s*=\s*(.*)\s*$") {
            Set-Item -Path ("Env:" + $matches[1]) -Value $matches[2].Trim().Trim('"').Trim("'")
        }
    }
}
if ([string]::IsNullOrWhiteSpace($env:DEEPSEEK_API_KEY)) { Write-Warning "DEEPSEEK_API_KEY was not loaded from ai-service/.env; online LLM calls will return AI_NOT_CONFIGURED." }
Start-Process $aiPy -ArgumentList @("-m", "uvicorn", "app.main:app", "--host", "127.0.0.1", "--port", "8200") -WorkingDirectory $aiDir -WindowStyle Hidden -RedirectStandardOutput (Join-Path $LogDir "ai.out.log") -RedirectStandardError (Join-Path $LogDir "ai.err.log")
Write-Host "Started ai-service on 8200"

$deadline = (Get-Date).AddSeconds(150)
$pending = @{}
foreach ($svc in $services) { $pending[$svc.Port] = $false }
while ((Get-Date) -lt $deadline) {
    $allUp = $true
    foreach ($port in @($pending.Keys)) {
        if (-not $pending[$port]) {
            try {
                $r = Invoke-WebRequest -Uri ("http://127.0.0.1:{0}/actuator/health" -f $port) -TimeoutSec 2 -UseBasicParsing
                if ($r.StatusCode -eq 200) { $pending[$port] = $true }
            } catch { $allUp = $false }
        }
        if (-not $pending[$port]) { $allUp = $false }
    }
    if ($allUp) { break }
    Start-Sleep -Seconds 3
}

$notUp = @($pending.GetEnumerator() | Where-Object { -not $_.Value } | ForEach-Object { $_.Key })
if ($notUp.Count -gt 0) { Write-Warning ("Java ports not healthy yet: " + ($notUp -join ",")) } else { Write-Host "ALL 11 JAVA SERVICES HEALTHY" }

try {
    $h = Invoke-WebRequest -Uri "http://127.0.0.1:8200/healthz" -TimeoutSec 3 -UseBasicParsing
    Write-Host ("AI health: " + $h.Content)
} catch { Write-Warning "AI service not healthy yet" }

if (-not $NoVite) {
    $feDir = Join-Path $Root "frontend"
    foreach ($app in @("hr-web", "h5-web", "admin-web")) {
        $outL = Join-Path $LogDir ("vite-" + $app + ".out.log")
        $errL = Join-Path $LogDir ("vite-" + $app + ".err.log")
        Start-Process "pnpm.cmd" -ArgumentList @("--filter", $app, "dev", "--strictPort") -WorkingDirectory $feDir -WindowStyle Hidden -RedirectStandardOutput $outL -RedirectStandardError $errL
    }
    Write-Host "Started Vite dev servers on 5173/5174/5175"
}
