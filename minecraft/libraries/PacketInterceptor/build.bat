@echo off
cd /d f:\HMCL\minecraft\libraries\PacketInterceptor
rmdir /s /q build\out build\tmp 2>nul
mkdir build\out build\tmp

set ASM=C:\Users\LEO\.gradle\caches\modules-2\files-2.1\org.ow2.asm\asm\9.8\dc19ecb3f7889b7860697215cae99c0f9b6f6b4b\asm-9.8.jar
set ASMC=C:\Users\LEO\.gradle\caches\modules-2\files-2.1\org.ow2.asm\asm-commons\9.8\36e4d212970388e5bd2c5180292012502df461bb\asm-commons-9.8.jar

D:\Java\jdk-17\bin\javac -encoding UTF-8 -cp "%ASM%;%ASMC%" -d build\out src\main\java\org\jackhuang\hmcl\agent\*.java > build\compile.log 2>&1

copy "%ASM%" build\tmp\asm.jar
copy "%ASMC%" build\tmp\asmc.jar
cd build\tmp
D:\Java\jdk-17\bin\jar xf asm.jar
D:\Java\jdk-17\bin\jar xf asmc.jar
del *.jar
cd ..\..

D:\Java\jdk-17\bin\jar cfm build\packet-interceptor.jar src\main\resources\META-INF\MANIFEST.MF -C build\out . -C build\tmp .
echo %ERRORLEVEL% > build\result.txt
