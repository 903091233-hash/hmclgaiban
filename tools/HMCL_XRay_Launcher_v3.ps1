# HMCL X-Ray Direct Launcher
# Runs HeadlessCLI directly, bypassing HMCL GUI

$ErrorActionPreference = "Stop"

$HMCL_DIR = "F:\HMCL"
$HMCL_JAR = "$HMCL_DIR\HMCL\build\libs\HMCL-3.16.SNAPSHOT.jar"
$JAVA_BIN = "$env:USERPROFILE\AppData\Roaming\.hmcl\java\windows-x86_64\mojang-java-runtime-epsilon\bin\java.exe"
$JAVA_FX = "$HMCL_DIR\.hmcl\dependencies\windows-x86_64\openjfx"
$AGENT_JAR = "$HMCL_DIR\minecraft\libraries\PacketInterceptor\build\packet-interceptor.jar"

# Build classpath
$cp = @($HMCL_JAR) + (Get-ChildItem "$JAVA_FX\*.jar" | Select-Object -ExpandProperty FullName)
$cpStr = $cp -join ";"

Write-Host "=== HMCL X-Ray Direct Launcher ===" -ForegroundColor Cyan
Write-Host "Java: $JAVA_BIN"
Write-Host "Agent: $AGENT_JAR"
Write-Host ""

# Kill any existing Minecraft
Get-Process | Where-Object { $_.MainWindowTitle -like "*Minecraft*" } | Stop-Process -Force -ErrorAction SilentlyContinue

# Start HeadlessCLI
Write-Host "[1/2] Launching Minecraft 26.2 (HeadlessCLI)..." -ForegroundColor Yellow
$argsList = @(
    "--add-exports", "javafx.base/com.sun.javafx=ALL-UNNAMED"
    "--add-exports", "javafx.graphics/com.sun.prism=ALL-UNNAMED"
    "--add-opens", "javafx.graphics/com.sun.prism=ALL-UNNAMED"
    "-cp", $cpStr
    "-Dhmcl.offline.auth.restricted=false"
    "org.jackhuang.hmcl.EntryPoint"
    "--launch", "26.2", "--ai", "--account", "3pileo"
    "--java", $JAVA_BIN
)

$mcJob = Start-Process -FilePath $JAVA_BIN -ArgumentList $argsList -NoNewWindow -PassThru
Write-Host "      PID: $($mcJob.Id)"

# Wait for agent port
Write-Host "      Waiting for PacketAgent (port 25580)..." -ForegroundColor Yellow
$waited = 0
$connected = $false
while ($waited -lt 120) {
    Start-Sleep -Seconds 2
    $waited += 2
    try {
        $tcp = [System.Net.Sockets.TcpClient]::new()
        $tcp.ConnectAsync("127.0.0.1", 25580).Wait(1000)
        if ($tcp.Connected) {
            $tcp.Close()
            $connected = $true
            break
        }
    } catch {}
}
if ($connected) {
    Write-Host "[OK] PacketAgent ready after ${waited}s!" -ForegroundColor Green
    Write-Host ""
    Write-Host "[2/2] Starting X-Ray Monitor..." -ForegroundColor Yellow
    python "$HMCL_DIR\tools\packet_monitor.py"
} else {
    Write-Host "[WARN] Agent not detected after 120s" -ForegroundColor DarkYellow
}
