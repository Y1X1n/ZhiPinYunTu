param(
    [switch]$IncludeMiddleware
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$deployDir = Join-Path $Root "deploy"
Push-Location $deployDir
if ($IncludeMiddleware) {
    docker compose -f docker-compose.yml -f compose.app.yml down
} else {
    docker compose -f docker-compose.yml -f compose.app.yml stop web zpy-gateway zpy-user-service zpy-company-service zpy-job-service zpy-resume-service zpy-application-service zpy-fair-service zpy-notify-service zpy-analytics-service zpy-hub-service zpy-talent-service ai-service
}
Pop-Location
Write-Host "Stopped Docker application stack (middleware preserved unless -IncludeMiddleware)."
