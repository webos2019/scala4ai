@echo off
rem Detach the java process so it survives this shell/console exiting.
cd /d D:\aicscala
set CP=target\classes;tools\jars\*
start "" /MIN C:\Java\jdk11\bin\java.exe -Dfile.encoding=UTF-8 -cp "%CP%" com.aicscala.Main
echo Server starting on port 8003 (detached). Open http://localhost:8003/hello
