#!/usr/bin/env pwsh
# HMCL X-Ray Launcher (PowerShell version)
# Launches Minecraft 26.2 with PacketAgent + Python X-Ray Monitor

$ErrorActionPreference = "Stop"
$HMCL_DIR = "F:\HMCL"
$MC_ARGS = @("--launch", "26.2", "--ai", "--account", "3pileo", "--java", "C:/Users/LEO/AppData/Roaming/.hmcl/java/windows-x86_64/mojang-java-runtime-epsilon/bin/java.exe")
$AGENT_JAR = "F:\HMCL\minecraft\libraries\PacketInterceptor\build\packet-interceptor.jar"
$MONITOR_SCRIPT = "F:\HMCL\tools\packet_monitor.py"

Write-Host "=== HMCL X-Ray Launcher ===" -ForegroundColor Cyan
Write-Host ""

# 1. Verify agent JAR
if (-not (Test-Path $AGENT_JAR)) {
    Write-Host "[ERROR] Agent JAR not found: $AGENT_JAR" -ForegroundColor Red
    exit 1
}
Write-Host "[OK] Agent JAR: $AGENT_JAR" -ForegroundColor Green

# 2. Launch Minecraft in new window
Write-Host "[1/2] Launching Minecraft 26.2 (AI mode)..." -ForegroundColor Yellow
$mcJob = Start-Job -Name "Minecraft" -ScriptBlock {
    param($dir, $args)
    Set-Location $dir
    & .\gradlew.bat :HMCL:run "-PappArgs=$args"
} -ArgumentList $HMCL_DIR, ($MC_ARGS -join " ")

# 3. Wait for agent port (max 120s)
Write-Host "      Waiting for PacketAgent on port 25580..." -ForegroundColor Yellow
$waited = 0
while ($waited -lt 120) {
    Start-Sleep -Seconds 3
    $waited += 3
    try {
        $conn = [System.Net.Sockets.TcpClient]::new()
        $conn.ConnectAsync("127.0.0.1", 25580).Wait(1000)
        if ($conn.Connected) {
            $conn.Close()
            Write-Host "[OK] PacketAgent ready (port 25580) after ~${waited}s" -ForegroundColor Green
            break
        }
    } catch {}
}
if ($waited -ge 120) {
    Write-Host "[WARN] Timed out waiting for PacketAgent. Starting monitor anyway..." -ForegroundColor DarkYellow
}

# 4. Start Python Monitor
Write-Host "[2/2] Starting Packet Monitor..." -ForegroundColor Yellow
$monJob = Start-Job -Name "Monitor" -ScriptBlock {
    param($script)
    python $script
} -ArgumentList $MONITOR_SCRIPT

# 5. Show status
Write-Host ""
Write-Host "=== All components launched ===" -ForegroundColor Green
Write-Host "  Minecraft:      Job 'Minecraft' (PID style)" 
Write-Host "  Monitor:        Job 'Monitor'"
Write-Host "  Monitor script: $MONITOR_SCRIPT"
Write-Host ""
Write-Host "Commands:"
Write-Host "  Get-Job                     - List running jobs"
Write-Host "  Receive-Job 'Minecraft'     - See MC output"
Write-Host "  Stop-Job 'Minecraft'        - Stop MC"
Write-Host "  Stop-Job 'Monitor'          - Stop monitor"
Write-Host ""

# Keep running until user presses Ctrl+C
try {
    while ($true) {
        Start-Sleep -Seconds 5
        $mcStatus = (Get-Job -Name "Minecraft" -ErrorAction SilentlyContinue).State
        $monStatus = (Get-Job -Name "Monitor" -ErrorAction SilentlyContinue).State
        if ($mcStatus -eq "Completed" -or $mcStatus -eq "Failed") {
            Write-Host "[INFO] Minecraft process ended ($mcStatus)." -ForegroundColor DarkYellow
            if ($monStatus -ne "Stopped") {
                Write-Host "       Stopping monitor..." -ForegroundColor DarkYellow
                Stop-Job "Monitor"
            }
            break
        }
    }
} finally {
    Get-Job | Stop-Job -ErrorAction SilentlyContinue
    Get-Job | Remove-Job -ErrorAction SilentlyContinue
}
