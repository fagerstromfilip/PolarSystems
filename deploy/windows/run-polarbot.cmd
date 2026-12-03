@echo off
rem PolarBot launcher, run by the Scheduled Task \PolarSystems\PolarBot as LOCAL SERVICE
rem (installed by deploy\windows\install.ps1). Runs the bot with its output appended to
rem the log and starts it again 10 s after it exits, except on exit status 78 (a
rem configuration error, like RestartPreventExitStatus=78 on Linux): fix config.toml and
rem start the task again.
setlocal
set "CREDENTIALS_DIRECTORY=%ProgramData%\PolarBot\credentials"
set "POLARBOT_JAVA=%ProgramFiles%\PolarSystems\jre\bin\java.exe"
set "POLARBOT_JAR=%ProgramFiles%\PolarSystems\PolarBot\polarbot.jar"
set "POLARBOT_CONFIG=%ProgramData%\PolarBot\config.toml"
set "POLARBOT_LOG=%ProgramData%\PolarBot\logs\polarbot.log"

:loop
"%POLARBOT_JAVA%" -XX:+UseSerialGC -Xss512k -XX:MaxRAMPercentage=50 -Djava.awt.headless=true -jar "%POLARBOT_JAR%" --config "%POLARBOT_CONFIG%" >> "%POLARBOT_LOG%" 2>&1
if "%ERRORLEVEL%"=="78" exit 78
rem timeout refuses to run without a console; ping waits the same 10 s then.
timeout /t 10 /nobreak >nul 2>&1 || ping -n 11 127.0.0.1 >nul
goto loop
