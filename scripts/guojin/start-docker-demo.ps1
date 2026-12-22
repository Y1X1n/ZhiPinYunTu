param(
    [switch]$SkipBuild
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path

if (-not $SkipBuild) {
    Write-Host "Building Java jars..."
    $env:JAVA_HOME = "E:\Develop\JDK17"
    $Mvn = "C:\Users\yixin\.m2\wrapper\dists\apache-maven-3.9.9-bin\33b4b2b4\apache-maven-3.9.9\bin\mvn.cmd"
    & $Mvn -q -DskipTests package -f (Join-Path $Root "backend\pom.xml")
    if ($LASTEXITCODE -ne 0) { throw "Maven package failed" }

    Write-Host "Building frontend bundles..."
    Push-Location (Join-Path $Root "frontend")
    pnpm -r build
    if ($LASTEXITCODE -ne 0) { Pop-Location; throw "pnpm build failed" }
    Pop-Location
}

# Inject DEEPSEEK_API_KEY from ai-service/.env into process environment (never echoed)
$envFile = Join-Path $Root "ai-service\.env"
if (Test-Path $envFile) {
    Get-Content $envFile | ForEach-Object {
        if ($_ -match "^\s*([^#=\s]+)\s*=\s*(.*)\s*$") {
            Set-Item -Path ("Env:" + $matches[1]) -Value $matches[2].Trim('"').Trim("'")
        }
    }
}

Write-Host "Starting full Docker stack (middleware + 11 Java + AI + Nginx)..."
$deployDir = Join-Path $Root "deploy"
Push-Location $deployDir
docker compose -f docker-compose.yml -f compose.app.yml up -d --build
if ($LASTEXITCODE -ne 0) { Pop-Location; throw "docker compose full stack up failed" }
Pop-Location

$deadline = (Get-Date).AddSeconds(180)
$ready = $false
while ((Get-Date) -lt $deadline) {
    try {
        $r = Invoke-WebRequest -Uri "http://127.0.0.1:18080/actuator/health" -TimeoutSec 3 -UseBasicParsing
        if ($r.StatusCode -eq 200) { $ready = $true; break }
    } catch { }
    Start-Sleep -Seconds 5
}
if (-not $ready) { throw "Gateway did not become healthy in 180s (check: docker compose -f docker-compose.yml -f compose.app.yml logs)" }

$aiPy = Join-Path $Root "ai-service\.venv\Scripts\python.exe"
& $aiPy (Join-Path $Root "scripts\e2e\bootstrap_guojin_demo.py") --base-url "http://127.0.0.1:18080"
Write-Host "Docker demo ready: HR/Interviewer workbench http://localhost:5173 , Admin http://localhost:5175/admin/login"
