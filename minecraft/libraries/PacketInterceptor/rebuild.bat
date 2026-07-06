@echo off
cd /d "f:\HMCL\minecraft\libraries\PacketInterceptor"

rmdir /s /q "build\out" 2>nul
rmdir /s /q "build\tmp" 2>nul
mkdir "build\out" 2>nul
mkdir "build\tmp" 2>nul

set "CP=f:\HMCL\minecraft\libraries\PacketInterceptor\build\classpath.jar"
D:\Java\jdk-17\bin\jar cf "%CP%" -C "%USERPROFILE%\.gradle\caches\modules-2\files-2.1\org.ow2.asm\asm\9.8" . 2>nul

rem Use the ASM from gradle cache directly
for /f "delims=" %%f in ('dir /s /b "%USERPROFILE%\.gradle\caches\modules-2\files-2.1\org.ow2.asm\asm\9.8\*\asm-9.8.jar" 2^>nul') do set "ASMJAR=%%f"
for /f "delims=" %%f in ('dir /s /b "%USERPROFILE%\.gradle\caches\modules-2\files-2.1\org.ow2.asm\asm-commons\9.8\*\asm-commons-9.8.jar" 2^>nul') do set "ASMCJAR=%%f"

echo ASM: %ASMJAR% > "build\compile.log"
echo ASMC: %ASMCJAR% >> "build\compile.log"

D:\Java\jdk-17\bin\javac -encoding UTF-8 -cp "%ASMJAR%;%ASMCJAR%" -d "build\out" src\main\java\org\jackhuang\hmcl\agent\*.java >> "build\compile.log" 2>&1

if %ERRORLEVEL% neq 0 (
    echo COMPILE_FAILED >> "build\compile.log"
    exit /b 1
)

echo COMPILE_OK >> "build\compile.log"

copy "%ASMJAR%" "build\tmp\asm.jar" >nul
copy "%ASMCJAR%" "build\tmp\asmc.jar" >nul

cd build\tmp
D:\Java\jdk-17\bin\jar xf asm.jar
D:\Java\jdk-17\bin\jar xf asmc.jar
del *.jar
cd ..\..

D:\Java\jdk-17\bin\jar cfm "build\packet-interceptor.jar" "src\main\resources\META-INF\MANIFEST.MF" -C "build\out" . -C "build\tmp" . >> "build\compile.log" 2>&1

echo BUILD_DONE >> "build\compile.log"
