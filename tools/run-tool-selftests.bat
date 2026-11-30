@echo off
setlocal
rem Runs every device-free self-test the tools ship. These are the checks that
rem used to be ad-hoc one-liners, promoted so a regression fails loudly.
rem
rem   tools\run-tool-selftests.bat
rem
rem No emulator is needed; only Node.js on PATH.

call "%~dp0_env.bat"
where node >nul 2>nul
if errorlevel 1 (
  echo [PDFr] Node.js was not found on PATH.
  exit /b 1
)

set "FAILED=0"

echo [PDFr] png-selftest...
call "%~dp0png-selftest.bat"
if errorlevel 1 set "FAILED=1"

echo [PDFr] device-probe selftest...
call "%~dp0device-probe.bat" -Action selftest
if errorlevel 1 set "FAILED=1"

if "%FAILED%"=="1" (
  echo [FAIL] One or more tool self-tests failed.
  exit /b 1
)

echo [OK] All tool self-tests passed.
exit /b 0
