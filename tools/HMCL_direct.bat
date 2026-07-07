@echo off
title HMCL X-Ray Direct Launcher
set HMCL_DIR=F:\HMCL
set HMCL_JAR=%HMCL_DIR%\HMCL\build\libs\HMCL-3.16.SNAPSHOT.jar
set JAVA_BIN=C:\Users\LEO\AppData\Roaming\.hmcl\java\windows-x86_64\mojang-java-runtime-epsilon\bin\java.exe
set JAVA_FX=%HMCL_DIR%\.hmcl\dependencies\windows-x86_64\openjfx
set AGENT_JAR=%HMCL_DIR%\minecraft\libraries\PacketInterceptor\build\packet-interceptor.jar

:: Build classpath
set CP=%HMCL_JAR%
for %%j in ("%JAVA_FX%\*.jar") do set CP=!CP!;%%j

echo Classpath: %CP%
echo.
echo Starting Minecraft 26.2 with Agent...
"%JAVA_BIN%" --add-exports javafx.base/com.sun.javafx=ALL-UNNAMED --add-exports javafx.graphics/com.sun.prism=ALL-UNNAMED --add-opens javafx.graphics/com.sun.prism=ALL-UNNAMED -cp "%CP%" -Dhmcl.offline.auth.restricted=false org.jackhuang.hmcl.HeadlessCLI --launch 26.2 --ai --account 3pileo --java "%JAVA_BIN%"

if %errorlevel% neq 0 (
    echo.
    echo Exit code: %errorlevel%
    pause
)
