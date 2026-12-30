param(
    [switch]$SkipBuild,
    [switch]$OfflineRuleMode,
    [switch]$KeepLocalRunning
)

$ErrorActionPreference = "Stop"
Write-Host "Demo only. This initializes data and cannot provision a fresh V2 acceptance fixture."
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path

# Container stack binds 18080 / 8200 / 5173-5175 and registers into the same Nacos;
# stop host-local app processes first so ports are free and lb:// never hits dead host IPs.
if (-not $KeepLocalRunning) {
    Write-Host "Stopping host-local zpy Java / uvicorn / Vite processes to free ports and Nacos..."
    & (Join-Path $Root "scripts\guojin\stop-local.ps1")
    Start-Sleep -Seconds 3
}

if (-not $SkipBuild) {
    Write-Host "Building Java jars..."
    $env:JAVA_HOME = "E:\Develop\JDK17"
    $Mvn = "C:\Users\yixin\.m2\wrapper\dists\apache-maven-3.9.9-bin\33b4b2b4\apache-maven-3.9.9\bin\mvn.cmd"
    if (-not (Test-Path $Mvn)) { $Mvn = "mvn" }
    & $Mvn -q -DskipTests package -f (Join-Path $Root "backend\pom.xml")
    if ($LASTEXITCODE -ne 0) { throw "Maven package failed" }

    Write-Host "Building frontend bundles..."
    Push-Location (Join-Path $Root "frontend")
    pnpm --filter hr-web --filter h5-web --filter admin-web build
    if ($LASTEXITCODE -ne 0) { Pop-Location; throw "pnpm build failed" }
    Pop-Location
}

# Inject DEEPSEEK_API_KEY and friends from ai-service/.env (never echoed)
$envFile = Join-Path $Root "ai-service\.env"
if (Test-Path $envFile) {
    [System.IO.File]::ReadAllLines($envFile, [System.Text.Encoding]::UTF8) | ForEach-Object {
        if ($_ -match "^\s*([^#=\s]+)\s*=\s*(.*)\s*$") {
            Set-Item -Path ("Env:" + $matches[1]) -Value $matches[2].Trim().Trim('"').Trim("'")
        }
    }
}
if ([string]::IsNullOrWhiteSpace($env:DEEPSEEK_API_KEY)) { Write-Warning "DEEPSEEK_API_KEY was not loaded from ai-service/.env; compose env_file will still try to load it." }
if ($OfflineRuleMode) { $env:TALENT_OFFLINE_RULE_MODE = "true" } else { $env:TALENT_OFFLINE_RULE_MODE = "false" }

# Remove stale Nacos instances so only freshly started containers receive lb:// traffic
try {
    $list = Invoke-RestMethod -Uri "http://127.0.0.1:8848/nacos/v1/ns/service/list?pageNo=1&pageSize=50" -TimeoutSec 5
    foreach ($svc in $list.doms) {
        if ($svc -like "zpy-*") {
            $inst = Invoke-RestMethod -Uri ("http://127.0.0.1:8848/nacos/v1/ns/instance/list?serviceName=" + $svc) -TimeoutSec 5
            foreach ($i in $inst.hosts) {
                $url = "http://127.0.0.1:8848/nacos/v1/ns/instance?serviceName=$svc&ip=$($i.ip)&port=$($i.port)&groupName=$($i.groupName)&ephemeral=true"
                try { Invoke-RestMethod -Uri $url -Method Delete -TimeoutSec 5 | Out-Null } catch { }
            }
        }
    }
    Write-Host "Cleared stale Nacos instances."
} catch {
    Write-Warning ("Nacos cleanup skipped: " + $_.Exception.Message)
}

Write-Host "Starting full Docker stack (middleware + 11 Java + AI + Nginx)..."
$deployDir = Join-Path $Root "deploy"
Push-Location $deployDir
docker compose -f docker-compose.yml -f compose.app.yml up -d --build
if ($LASTEXITCODE -ne 0) { Pop-Location; throw "docker compose full stack up failed" }
Pop-Location

$svcNames = @("zpy-gateway", "zpy-user-service", "zpy-company-service", "zpy-job-service", "zpy-resume-service",
              "zpy-application-service", "zpy-fair-service", "zpy-notify-service", "zpy-analytics-service",
              "zpy-hub-service", "zpy-talent-service")
$deadline = (Get-Date).AddSeconds(300)
while ((Get-Date) -lt $deadline) {
    $allUp = $true
    foreach ($s in $svcNames) {
        try {
            $inst = Invoke-RestMethod -Uri ("http://127.0.0.1:8848/nacos/v1/ns/instance/list?serviceName={0}&healthyOnly=true" -f $s) -TimeoutSec 3
            $alive = @($inst.hosts | Where-Object { $_.healthy -and $_.enabled }).Count
            if ($alive -lt 1) { $allUp = $false }
        } catch { $allUp = $false }
    }
    $gwCode = (& curl.exe -s -o NUL -w "%{http_code}" --max-time 2 http://127.0.0.1:18080/actuator/health)
    $aiCode = (& curl.exe -s -o NUL -w "%{http_code}" --max-time 2 http://127.0.0.1:8200/healthz)
    if ($allUp -and $gwCode -eq "200" -and $aiCode -eq "200") {
        Write-Host "All 11 Java services healthy in Nacos (container instances), gateway 200, AI 200."
        break
    }
    Start-Sleep -Seconds 5
}

$aiPy = Join-Path $Root "ai-service\.venv\Scripts\python.exe"
& $aiPy (Join-Path $Root "scripts\e2e\bootstrap_guojin_demo.py") --base-url "http://127.0.0.1:18080"
if ($LASTEXITCODE -ne 0) { throw "bootstrap_guojin_demo failed" }
Write-Host "Docker demo ready: HR workbench http://localhost:5173 , H5 http://localhost:5174/h5/login , Admin http://localhost:5175/admin/login"
