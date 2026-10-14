@echo off
rem 仅用于本地验证 diag_capture.bat 的流程与引用格式，模拟 adb 行为
if "%1"=="devices" (
  echo List of devices attached
  echo TESTSERIAL	device
  exit /b 0
)
if "%1"=="root" (
  echo adbd cannot run as root in production builds
  exit /b 1
)
if "%1"=="wait-for-device" exit /b 0
if "%1"=="pull" (
  for /l %%i in (1,1,1000) do echo 012345678901234567890123456789012345678901234567890123456789>> %3
  exit /b 0
)
if "%1"=="shell" (
  echo uid=2000^(shell^) gid=2000^(shell^)
  exit /b 0
)
exit /b 0
