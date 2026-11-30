@echo off
setlocal
call "%~dp0_env.bat"

rem Drives a TV remote and reads the focus back, for example:
rem   tv-remote.bat -Action dump
rem   tv-remote.bat -Action walk -Steps 12
rem   tv-remote.bat -Action key -Keys RIGHT,DOWN,CENTER
rem   tv-remote.bat -Action open -Fixture sample.pdf
where node >nul 2>nul
if errorlevel 1 (
  echo [PDFr] Node.js was not found on PATH.
  exit /b 1
)

node "%~dp0tv-remote.js" %*
exit /b %ERRORLEVEL%
