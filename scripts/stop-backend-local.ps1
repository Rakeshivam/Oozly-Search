$Root = Split-Path -Parent $PSScriptRoot
$PidFile = "$Root\logs\backend-pids.txt"

if (-not (Test-Path $PidFile)) {
    Write-Host "Koi tracked backend PID file ($PidFile) nahi mili."
    exit 0
}

foreach ($line in Get-Content $PidFile) {
    $pidVal = $line.Trim()
    if ($pidVal -match "^\d+$") {
        $proc = Get-Process -Id ([int]$pidVal) -ErrorAction SilentlyContinue
        if ($proc) {
            Stop-Process -Id ([int]$pidVal) -Force -ErrorAction SilentlyContinue
            Write-Host "Stopped PID $pidVal ($($proc.ProcessName))"
        }
    }
}

Remove-Item $PidFile -Force -ErrorAction SilentlyContinue
Write-Host "All tracked Oozly Search backend services stopped."
