@echo off
title HMCL X-Ray Launcher
echo ============================================
echo   HMCL X-Ray Launcher
echo   Minecraft 26.2 + Packet Monitor v3
echo ============================================
echo.

:: Check if Minecraft is already running
tasklist /FI "WINDOWTITLE eq Minecraft*" 2>nul | find /I "java.exe" >nul
if %errorlevel% equ 0 (
    echo [WARNING] Minecraft appears to be already running.
    echo Close it first or the agent JAR may be locked.
    echo.
)

:: Change to HMCL root
cd /d "F:\HMCL"

:: Start Minecraft in AI mode (new window)
echo [1/2] Starting Minecraft 26.2 (AI mode)...
start "Minecraft 26.2 - X-Ray" cmd /c "title Minecraft 26.2 - X-Ray && .\gradlew.bat :HMCL:run -PappArgs="--launch 26.2 --ai --account 3pileo --java C:/Users/LEO/AppData/Roaming/.hmcl/java/windows-x86_64/mojang-java-runtime-epsilon/bin/java.exe" && pause"

:: Wait for agent to initialize (PacketAgent)
echo        Waiting for PacketAgent to start...
:wait_agent
timeout /t 3 /nobreak >nul
netstat -an 2>nul | find "25580" >nul
if %errorlevel% neq 0 (
    goto wait_agent
)
echo        PacketAgent is ready on port 25580!
echo.

:: Start Python Monitor
echo [2/2] Starting Packet Monitor GUI...
start "HMCL X-Ray Monitor" cmd /c "title HMCL X-Ray Monitor && python F:\HMCL\tools\packet_monitor.py && pause"

echo.
echo ============================================
echo   Both components launched successfully!
echo   - Minecraft window:  Minecraft 26.2 - X-Ray
echo   - Monitor window:    HMCL X-Ray Monitor
echo.
echo   Close windows when finished.
echo ============================================
echo.
pause
