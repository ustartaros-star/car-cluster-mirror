@echo off
chcp 936 >nul
setlocal enabledelayedexpansion
title ClusterMirror T2 - 取回测试结果与日志

rem ============================================================
rem  用途：T2 测试做完后，把车机切回【adb 模式】、插上数据线，
rem        双击本文件即可把结果与完整日志取回来。
rem
rem  取三样：
rem    1) App 自动落盘的结论  t2_result.txt（含完整诊断日志）
rem    2) 实时日志            clustermirror_diag_live.txt
rem    3) 当前权限授予状态（复核用）
rem
rem  全部存到 %USERPROFILE%\Desktop\cm_t2_result\ 目录，方便打包发我。
rem ============================================================

set "PKG=com.driver.clustermirror.rs"
set "PWD_TXT=adb36987"
set "OUT=%USERPROFILE%\Desktop\cm_t2_result"
set "TMPF=%TEMP%\cm_t2"
rem ---- Python 探测（仅用于把 UTF-8 日志转成 GBK，让控制台中文不乱码）----
set "PY="
where python >nul 2>nul && set "PY=python"
if not defined PY where py >nul 2>nul && set "PY=py"
if not defined PY if exist "%USERPROFILE%\AppData\Local\Programs\Python\Python313\python.exe" set "PY=%USERPROFILE%\AppData\Local\Programs\Python\Python313\python.exe"
if not defined PY if exist "%USERPROFILE%\AppData\Local\Programs\Python\Python312\python.exe" set "PY=%USERPROFILE%\AppData\Local\Programs\Python\Python312\python.exe"
if not defined PY if exist "%USERPROFILE%\.workbuddy\binaries\python\versions\3.13.12\python.exe" set "PY=%USERPROFILE%\.workbuddy\binaries\python\versions\3.13.12\python.exe"
set "LOGCONV=%~dp0logconv.py"
rem ------------------------------------------------------------------

echo ============================================================
echo   ClusterMirror T2 - 取回测试结果
echo ============================================================
echo.

where adb >nul 2>nul
if errorlevel 1 goto NO_ADB
if not exist "%OUT%" mkdir "%OUT%" >nul 2>nul
if not exist "%TMPF%" mkdir "%TMPF%" >nul 2>nul

set N=0
for /f "skip=1 tokens=1,2" %%a in ('adb devices') do if "%%b"=="device" set /a N+=1
if %N%==0 goto NO_DEV
set "ADB=adb"
if %N% GTR 1 (
  echo 检测到多台设备，请选一台：
  echo.
  adb devices
  echo.
  set /p SERIAL=输入要安装的序列号后回车：
  set "ADB=adb -s !SERIAL!"
)

echo [1/3] 获取 root ...
%ADB% root > "%TMPF%\root.txt" 2>&1
%ADB% wait-for-device >nul 2>nul
ping 127.0.0.1 -n 3 >nul
echo %PWD_TXT%| %ADB% shell "id" 2>nul > "%TMPF%\id.txt"
type "%TMPF%\id.txt"
findstr /c:"uid=0" "%TMPF%\id.txt" >nul
if errorlevel 1 goto MANUAL
echo   [OK] 已获得 root
echo.

echo [2/3] 拉取结果文件 ...
rem App 主动落盘的结论（推荐：这个最直接）
echo %PWD_TXT%| %ADB% shell "cat /sdcard/Android/data/%PKG%/files/diagnostic-reports/t2_result.txt" 2>nul > "%OUT%\t2_result.txt"
rem 实时日志（备用/完整）
echo %PWD_TXT%| %ADB% shell "cat /data/data/%PKG%/files/diagnostic-reports/clustermirror_diag_live.txt" 2>nul > "%OUT%\clustermirror_diag_live.txt"
rem 外部备份目录清单
echo %PWD_TXT%| %ADB% shell "ls -la /sdcard/Android/data/%PKG%/files/diagnostic-reports/" 2>nul > "%OUT%\导出目录清单.txt"
rem 权限状态复核
echo %PWD_TXT%| %ADB% shell "dumpsys package %PKG%" 2>nul > "%TMPF%\perm.txt"
echo %PWD_TXT%| %ADB% shell "getprop init.svc.clustermirror" 2>nul > "%TMPF%\svc.txt"

for %%F in ("%OUT%\t2_result.txt") do if %%~zF LSS 10 del "%%F" >nul 2>nul
for %%F in ("%OUT%\clustermirror_diag_live.txt") do if %%~zF LSS 10 del "%%F" >nul 2>nul
echo   完成
echo.

echo [3/3] 结果汇总
echo.
echo ============================================================
echo   * T2 结论（App 自报）
echo ============================================================
if exist "%OUT%\t2_result.txt" (
  type "%OUT%\t2_result.txt"
) else (
  echo   （没取到 t2_result.txt）
  echo   可能原因：App 没启动过 / 没点开始投屏 / 结论还没产生。
  echo   下面的实时日志里能看到 [T2-结论] 行。
)
echo.
echo ============================================================
echo   日志里的 [T2] / [T2-结论] 行
echo ============================================================
if exist "%OUT%\clustermirror_diag_live.txt" (
  findstr /c:"[T2" "%OUT%\clustermirror_diag_live.txt"
) else (
  echo   （没取到实时日志）
)
echo.
echo ============================================================
echo   权限与守护进程状态（复核）
echo ============================================================
findstr /i "CAPTURE_VIDEO_OUTPUT CAPTURE_SECURE_VIDEO_OUTPUT" "%TMPF%\perm.txt"
echo   守护进程 init.svc.clustermirror =
type "%TMPF%\svc.txt"
echo.
echo ============================================================
echo   全部结果已存到：
echo     %OUT%
echo ============================================================
echo   请把这个目录里的文件发我。谢谢！
echo.
pause
goto :EOF

:MANUAL
echo.
echo   [注意] adb root 不可用，回退手动模式。进入终端后依次：
echo     1) please input verify password:  输入 %PWD_TXT%
echo     2) 提示符变 $ 后输入： su
echo     3) 再输入一次 %PWD_TXT% 直到变成 #
echo     4) 执行： cat /sdcard/Android/data/%PKG%/files/diagnostic-reports/t2_result.txt
echo.
pause
%ADB% shell
echo.
pause
goto :EOF

:NO_ADB
echo [错误] 找不到 adb。请安装 platform-tools 并加入 PATH，然后重开窗口。
pause
exit /b 1

:NO_DEV
echo [错误] 没有检测到车机设备。
echo        请确认：车机已【切回 adb 模式】、数据线已连接。
pause
exit /b 1
