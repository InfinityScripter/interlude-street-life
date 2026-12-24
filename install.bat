@echo off
rem Drag your Living Worlds server folder onto this file, or start it and paste the folder.
setlocal
set "SERVER=%~1"
if "%SERVER%"=="" set /p "SERVER=Living Worlds server folder: "
set "SERVER=%SERVER:"=%"
if "%SERVER:~-1%"=="\" set "SERVER=%SERVER:~0,-1%"
set "JAVA=%SERVER%\jre\bin\java.exe"
if not exist "%JAVA%" set "JAVA=java"
"%JAVA%" "-Dstreet.home=%~dp0." "%~dp0Install.java" "%SERVER%" %2
set "CODE=%ERRORLEVEL%"
pause
exit /b %CODE%
