@echo off
setlocal
call "%~dp0_env.bat"

echo [PDFr] Stopping the running emulator(s)...
"%ADB%" start-server >nul 2>&1

rem Kill every emulator serial, not just one, so a stray second AVD from an
rem earlier session cannot keep holding RAM. Physical devices are left alone.
set "KILLED=0"
for /f "tokens=1" %%A in ('"%ADB%" devices ^| findstr emulator-') do (
  "%ADB%" -s %%A emu kill >nul 2>&1
  if not errorlevel 1 (
    echo [PDFr] Stopped %%A.
    set /a KILLED+=1
  )
)

if "%KILLED%"=="0" (
  echo [HINT] Could not stop an emulator. Is one running, and is adb available?
  exit /b 1
)
echo [PDFr] Emulator stopped.
exit /b 0
