$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root

$EnvFile = Join-Path $Root ".env"
if (Test-Path $EnvFile) {
    Get-Content $EnvFile | ForEach-Object {
        $line = $_.Trim()
        if ($line -and -not $line.StartsWith("#") -and $line -match '^([A-Za-z_][A-Za-z0-9_]*)=(.*)$') {
            $k = $matches[1]
            $v = $matches[2].Trim()
            if (-not [Environment]::GetEnvironmentVariable($k, "Process")) {
                [Environment]::SetEnvironmentVariable($k, $v, "Process")
            }
        }
    }
}

if (-not (Get-Command java -ErrorAction SilentlyContinue)) {
    Write-Error "JDK 21 ('java') PATH par nahi mila. Pehle JDK 21 install karke terminal restart karein."
}
if (-not (Get-Command mvn -ErrorAction SilentlyContinue)) {
    Write-Error "Apache Maven ('mvn') PATH par nahi mila. Pehle Maven install karke terminal restart karein."
}

New-Item -ItemType Directory -Force -Path "$Root\logs" | Out-Null
$PidFile = "$Root\logs\backend-pids.txt"
if (Test-Path $PidFile) { Remove-Item $PidFile -Force }

# Stop previously running Oozly Java services occupying ports 8081..8087, 8090, 8091 before rebuild
foreach ($port in @(8081, 8082, 8083, 8084, 8085, 8086, 8087, 8090, 8091)) {
    $conns = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue
    foreach ($c in $conns) {
        $proc = Get-Process -Id $c.OwningProcess -ErrorAction SilentlyContinue
        if ($proc -and $proc.ProcessName -eq "java") {
            Write-Host "Stopping old $($proc.ProcessName) (PID $($proc.Id)) on port $port..." -ForegroundColor Yellow
            Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
        }
    }
}
Start-Sleep -Seconds 1

Write-Host "==> Building all Oozly Search JARs (mvn clean install -DskipTests)..." -ForegroundColor Cyan
mvn clean install -DskipTests
if ($LASTEXITCODE -ne 0) {
    throw "Maven build failed with exit code $LASTEXITCODE"
}

$Services = @(
    @{ Name = "crawler-coordinator"; Jar = "services\crawler-coordinator\target\crawler-coordinator-0.1.0-SNAPSHOT.jar"; Port = 8081 },
    @{ Name = "fetcher-worker";      Jar = "services\fetcher-worker\target\fetcher-worker-0.1.0-SNAPSHOT.jar";           Port = 8082 },
    @{ Name = "document-processor";  Jar = "services\document-processor\target\document-processor-0.1.0-SNAPSHOT.jar";   Port = 8083 },
    @{ Name = "indexing-worker";     Jar = "services\indexing-worker\target\indexing-worker-0.1.0-SNAPSHOT.jar";         Port = 8084 },
    @{ Name = "index-manager";       Jar = "services\index-manager\target\index-manager-0.1.0-SNAPSHOT.jar";             Port = 8085 },
    @{ Name = "ranking-service";     Jar = "services\ranking-service\target\ranking-service-0.1.0-SNAPSHOT.jar";         Port = 8087 },
    @{ Name = "search-shard-node";   Jar = "services\search-shard-node\target\search-shard-node-0.1.0-SNAPSHOT.jar";     Port = 8090 },
    @{ Name = "search-shard-node-2"; Jar = "services\search-shard-node\target\search-shard-node-0.1.0-SNAPSHOT.jar";     Port = 8091; AppArgs = @("--server.port=8091", "--oozly.shard.replica-id=replica-local-2", "--oozly.shard.self-base-url=http://localhost:8091", "--oozly.shard.cache-dir=./data/search-shard-node-2") },
    @{ Name = "query-coordinator";   Jar = "services\query-coordinator\target\query-coordinator-0.1.0-SNAPSHOT.jar";     Port = 8086 }
)

foreach ($svc in $Services) {
    if (-not (Test-Path $svc.Jar)) {
        throw "Expected JAR missing: $($svc.Jar)"
    }
    $outLog = "$Root\logs\$($svc.Name).out.log"
    $errLog = "$Root\logs\$($svc.Name).err.log"
    Write-Host "Starting $($svc.Name) on port $($svc.Port)..." -ForegroundColor Green
    $argList = @("-Xms128m", "-Xmx512m")
    if ($svc.JvmArgs) { $argList += $svc.JvmArgs }
    $argList += @("-jar", "`"$Root\$($svc.Jar)`"")
    if ($svc.AppArgs) { $argList += $svc.AppArgs }
    $proc = Start-Process -FilePath "java" `
        -ArgumentList $argList `
        -WorkingDirectory $Root `
        -RedirectStandardOutput $outLog `
        -RedirectStandardError $errLog `
        -PassThru `
        -WindowStyle Hidden
    Add-Content -Path $PidFile -Value $proc.Id
}

Write-Host ""
Write-Host "Waiting for all $($Services.Count) backend services to pass /actuator/health..." -ForegroundColor Cyan
$Deadline = (Get-Date).AddSeconds(90)
$Ready = @{}
while ((Get-Date) -lt $Deadline -and $Ready.Count -lt $Services.Count) {
    foreach ($svc in $Services) {
        if ($Ready.ContainsKey($svc.Port)) { continue }
        try {
            $h = Invoke-RestMethod "http://localhost:$($svc.Port)/actuator/health" -TimeoutSec 2
            if ($h.status -eq "UP") {
                $Ready[$svc.Port] = $true
                Write-Host ("  [UP]   {0} (:{1})" -f $svc.Name, $svc.Port) -ForegroundColor Green
            }
        } catch {
            # Still booting
        }
    }
    if ($Ready.Count -lt $Services.Count) { Start-Sleep -Seconds 2 }
}

foreach ($svc in $Services) {
    if (-not $Ready.ContainsKey($svc.Port)) {
        Write-Host ("  [FAIL] {0} (:{1}) -> check logs\{0}.out.log" -f $svc.Name, $svc.Port) -ForegroundColor Red
    }
}

Write-Host ""
Write-Host "Logs: $Root\logs\ | Stop: .\scripts\stop-backend-local.ps1" -ForegroundColor Yellow
