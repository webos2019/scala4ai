@echo off
cd /d D:\aicscala

rem ============================================================
rem  Start params (3 ways, pick one):
rem
rem  Way 1: command line args (highest priority)
rem     start.bat [port] [model] [apiBase] [staticDir]
rem     start.bat 8009 TestModel https://api.example.com/v1
rem
rem  Way 2: .env file (recommended for long-term config)
rem     edit D:\aicscala\.env:
rem       DEEPSEEK_API_KEY=sk-xxx
rem       DEEPSEEK_API_BASE=https://api-maas.teleai.com.cn/v1
rem       DEEPSEEK_MODEL=Xing4.1-Preview
rem       DEEPSEEK_CONTEXT_WINDOW=65536
rem       AICSCALA_PORT=8003
rem       AICSCALA_STATIC_DIR=D:/aiagten/new-agten/static/dist
rem
rem  Way 3: environment vars (temporary override)
rem     set AICSCALA_PORT=8009
rem     set DEEPSEEK_MODEL=Xing4.1-Preview
rem
rem  Priority: cli args ^> .env ^> env vars ^> defaults
rem ============================================================

set JAVA_HOME=C:\Java\jdk11
set PATH=C:\Java\jdk11\bin;%PATH%

set JVM_OPTS=-Xms128m -Xmx768m -Dfile.encoding=UTF-8

rem compile .scala sources (needed on first run or after edits)
java %JVM_OPTS% -cp "tools\jars\scala-compiler-2.12.20.jar;tools\jars\scala-library-2.12.20.jar;tools\jars\scala-reflect-2.12.20.jar" ^
  scala.tools.nsc.Main -encoding UTF-8 -classpath "tools\jars\*" -d target\classes src\main\scala\com\aicscala\*.scala
if errorlevel 1 (
  echo [ERROR] compile failed, see messages above
  pause
  exit /b 1
)

rem start server (pass %* through to Main)
java %JVM_OPTS% -cp "target\classes;tools\jars\*" com.aicscala.Main %*

pause
