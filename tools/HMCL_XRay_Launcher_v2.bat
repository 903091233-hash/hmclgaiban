@echo off
title HMCL X-Ray Launcher v2
setlocal enabledelayedexpansion

echo ============================================
echo   HMCL X-Ray Launcher v2
echo   Minecraft 26.2 + PacketAgent + X-Ray
echo ============================================
echo.

:: Kill any running Minecraft
taskkill /FI "WINDOWTITLE eq Minecraft*" /F 2>nul >nul
taskkill /FI "WINDOWTITLE eq HMCL*" /F 2>nul >nul
timeout /t 2 /nobreak >nul

:: Set paths
set HMCL_DIR=F:\HMCL
set HMCL_JAR=%HMCL_DIR%\HMCL\build\libs\HMCL-3.16.SNAPSHOT.jar
set JAVA_BIN=C:\Users\LEO\AppData\Roaming\.hmcl\java\windows-x86_64\mojang-java-runtime-epsilon\bin\java.exe
set JAVA_FX=%HMCL_DIR%\.hmcl\dependencies\windows-x86_64\openjfx
set AGENT_JAR=%HMCL_DIR%\minecraft\libraries\PacketInterceptor\build\packet-interceptor.jar

:: Build classpath (HMCL JAR + JavaFX)
set CP=%HMCL_JAR%
for %%j in (%JAVA_FX%\*.jar) do set CP=!CP!;%%j

:: Start Minecraft via HeadlessCLI directly (no GUI)
echo [1/2] Starting Minecraft with PacketAgent...
start "Minecraft 26.2 - X-Ray" cmd /c "title Minecraft 26.2 - X-Ray && "%JAVA_BIN%" --add-exports javafx.base/com.sun.javafx=ALL-UNNAMED --add-exports javafx.graphics/com.sun.prism=ALL-UNNAMED --add-opens javafx.graphics/com.sun.prism=ALL-UNNAMED -cp "%CP%" -Dhmcl.offline.auth.restricted=false org.jackhuang.hmcl.HeadlessCLI --launch 26.2 --ai --account 3pileo --java "%JAVA_BIN%" && pause"

:: Wait for PacketAgent port
echo        Waiting for PacketAgent (port 25580)...
:wait_agent
timeout /t 2 /nobreak >nul
netstat -an 2>nul | find "25580" >nul
if %errorlevel% neq 0 goto wait_agent
echo        PacketAgent ready!
echo.

:: Start Python Monitor
echo [2/2] Starting X-Ray Monitor...
start "HMCL X-Ray Monitor" cmd /c "title HMCL X-Ray Monitor && python %HMCL_DIR%\tools\packet_monitor.py && pause"

echo.
echo ============================================
echo   Both components launched!
echo - Minecraft: Minecraft 26.2 - X-Ray
echo - Monitor:   HMCL X-Ray Monitor
echo ============================================
echo.
pause
