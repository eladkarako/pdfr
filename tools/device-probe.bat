@echo off
setlocal
call "%~dp0_env.bat"

rem Prints the facts the focus/D-pad checks need, for example:
rem   device-probe.bat -Action info
rem   device-probe.bat -Action ime
rem   device-probe.bat -Action pid
rem   device-probe.bat -Action log -Tag PDFrDpad -Lines 40 -Clear
rem   device-probe.bat -Action selftest
where node >nul 2>nul
if errorlevel 1 (
  echo [PDFr] Node.js was not found on PATH.
  exit /b 1
)

node "%~dp0device-probe.js" %*
exit /b %ERRORLEVEL%
