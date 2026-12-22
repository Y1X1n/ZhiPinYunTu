$ErrorActionPreference = "SilentlyContinue"
$oldJava = Get-CimInstance Win32_Process -Filter "name='java.exe'" | Where-Object { $_.CommandLine -and $_.CommandLine.Contains("zpy-") -and $_.CommandLine.Contains(".jar") }
foreach ($p in $oldJava) { Stop-Process -Id $p.ProcessId -Force }
$oldPy = Get-CimInstance Win32_Process -Filter "name='python.exe'" | Where-Object { $_.CommandLine -and $_.CommandLine.Contains("uvicorn app.main:app") }
foreach ($p in $oldPy) { Stop-Process -Id $p.ProcessId -Force }
foreach ($port in @(5173, 5174, 5175)) {
    $lines = netstat -ano | Select-String (":$port\s+.*LISTENING")
    foreach ($line in $lines) {
        $parts = ($line.ToString() -split "\s+") | Where-Object { $_ -ne "" }
        $pidToStop = [int]$parts[-1]
        if ($pidToStop -gt 0) { Stop-Process -Id $pidToStop -Force }
    }
}
Write-Host "Stopped local zpy Java, AI uvicorn and Vite processes (Docker middleware untouched)."
